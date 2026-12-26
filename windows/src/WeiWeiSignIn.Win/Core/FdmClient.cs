using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace WeiWeiSignIn.Win.Core;

public sealed class FdmException(string message, bool isAuth = false) : Exception(message)
{
    public bool IsAuth { get; } = isAuth;
}

public sealed class CasSessionExpiredException(string message) : Exception(message);

/// <summary>
/// 兰州大学辅导猫（fdm.lzu.edu.cn）查寝签到 HTTP 客户端（每账号独占 CookieContainer，彻底隔离）。
/// </summary>
public sealed class FdmClient : IDisposable
{
    public const string DefaultBase = "https://fdm.lzu.edu.cn/wec-counselor-attendance-apps";
    public const string DefaultEntry = DefaultBase + "/student/mobileStudent/index.html";
    public const string WeChatUserAgent = "Mozilla/5.0 (Linux; Android 15; wv) MicroMessenger/8.0.47";

    private static readonly Regex Hex32 = new("^[0-9A-Fa-f]{32}$", RegexOptions.Compiled);

    private readonly string _baseUrl;
    private readonly Uri _baseOrigin;
    private readonly CookieContainer _cookies = new();
    private readonly HttpClient _http;
    private readonly HttpClient _uploadHttp;

    public FdmClient(string baseUrl = DefaultBase)
    {
        _baseUrl = baseUrl.TrimEnd('/');
        var parsed = new Uri(_baseUrl);
        _baseOrigin = new Uri($"{parsed.Scheme}://{parsed.Host}{(parsed.IsDefaultPort ? "" : ":" + parsed.Port)}/");

        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = false,
            CookieContainer = _cookies,
            UseCookies = true,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
        };
        _http = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(20) };
        _uploadHttp = new HttpClient { Timeout = TimeSpan.FromSeconds(60) };
    }

    public bool HasSession() => !string.IsNullOrWhiteSpace(ExtractCookieValue(ExportCookieBundle(), "MOD_AUTH_CAS"));

    public void RestoreCookies(string rawBundle)
    {
        var raw = rawBundle.Trim();
        if (string.IsNullOrWhiteSpace(raw)) return;
        if (raw.Contains('='))
        {
            foreach (var (k, v) in ParseCookiePairs(raw))
            {
                _cookies.Add(_baseOrigin, new Cookie(k, v, "/", _baseOrigin.Host));
            }
        }
        else
        {
            _cookies.Add(_baseOrigin, new Cookie("MOD_AUTH_CAS", raw, "/", _baseOrigin.Host));
        }
    }

    public string ExportCookieBundle()
    {
        var col = _cookies.GetCookies(_baseOrigin);
        var map = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (Cookie c in col)
        {
            if (!c.Expired && !string.IsNullOrWhiteSpace(c.Name) && !string.IsNullOrWhiteSpace(c.Value))
            {
                map[c.Name] = c.Value;
            }
        }
        return string.Join("; ", map.Select(kv => $"{kv.Key}={kv.Value}"));
    }

    public void ClearSession()
    {
        foreach (Cookie c in _cookies.GetCookies(_baseOrigin))
        {
            c.Expired = true;
        }
    }

    public static Dictionary<string, string> ParseCookiePairs(string header)
    {
        var map = new Dictionary<string, string>(StringComparer.Ordinal);
        if (string.IsNullOrWhiteSpace(header)) return map;
        foreach (var part in header.Split(';'))
        {
            var trimmed = part.Trim();
            var idx = trimmed.IndexOf('=');
            if (idx <= 0) continue;
            var k = trimmed[..idx].Trim();
            var v = trimmed[(idx + 1)..].Trim();
            if (!string.IsNullOrEmpty(k) && !string.IsNullOrEmpty(v))
            {
                map[k] = v;
            }
        }
        return map;
    }

    public static string ExtractCookieValue(string bundle, string name) =>
        ParseCookiePairs(bundle).TryGetValue(name, out var val) ? val : "";

    public static string ExtractModAuthCas(string raw)
    {
        var t = raw.Trim();
        if (string.IsNullOrEmpty(t)) return "";
        return t.Contains('=') ? ExtractCookieValue(t, "MOD_AUTH_CAS") : t;
    }

    public async Task<JsonObject> IntervalMonthsAsync(CancellationToken ct = default)
    {
        var obj = await PostApiAsync("/student/attendance/getStuIntervalMonths", new JsonObject(), ct);
        return obj["datas"] as JsonObject ?? new JsonObject();
    }

    public async Task<string> FetchStudentNameAsync(CancellationToken ct = default)
    {
        try
        {
            var month = DateTime.Now.ToString("yyyy-MM", CultureInfo.InvariantCulture);
            var env = await PostApiAsync(
                "/student/attendance/getSignStatisticsInfoByMonth",
                new JsonObject { ["statisticYearMonth"] = month },
                ct);
            var datas = env["datas"] as JsonObject;
            var stuInfo = datas?["stuInfo"] as JsonObject;
            return GetStr(stuInfo, "stuName");
        }
        catch
        {
            return "";
        }
    }

    public async Task<IReadOnlyList<FdmTask>> GetTodayTasksAsync(CancellationToken ct = default)
    {
        var env = await PostApiAsync("/student/attendance/getStuAttendacesInOneDay", new JsonObject(), ct);
        var datas = env["datas"] as JsonObject ?? new JsonObject();
        var list = new List<FdmTask>();
        CollectTasks(datas, "signedTasks", FdmCategory.Signed, list);
        CollectTasks(datas, "unSignedTasks", FdmCategory.Unsigned, list);
        CollectTasks(datas, "leaveTasks", FdmCategory.Leave, list);
        CollectTasks(datas, "registerLeaveTasks", FdmCategory.RegisterLeave, list);
        return list;
    }

    public async Task<FdmTaskDetail> GetDetailAsync(string signInstanceWid, string signWid, CancellationToken ct = default)
    {
        var env = await PostApiAsync(
            "/student/attendance/detailSignInstance",
            new JsonObject
            {
                ["signInstanceWid"] = signInstanceWid,
                ["signWid"] = signWid,
            },
            ct);
        var datas = env["datas"] as JsonObject ?? new JsonObject();
        var fences = new List<FdmFence>();
        if (datas["signPlaceSelected"] is JsonArray arr)
        {
            foreach (var node in arr)
            {
                if (node is not JsonObject p) continue;
                if (double.TryParse(GetStr(p, "longitude"), NumberStyles.Float, CultureInfo.InvariantCulture, out var lng) &&
                    double.TryParse(GetStr(p, "latitude"), NumberStyles.Float, CultureInfo.InvariantCulture, out var lat))
                {
                    double.TryParse(GetStr(p, "radius"), NumberStyles.Float, CultureInfo.InvariantCulture, out var rad);
                    fences.Add(new FdmFence(GetStr(p, "address"), lng, lat, rad));
                }
            }
        }
        var photoTip = "";
        if (datas["photograph"] is JsonArray photos && photos.Count > 0 && photos[0] is JsonObject p0)
        {
            photoTip = GetStr(p0, "content");
        }

        return new FdmTaskDetail(
            SignMode: GetInt(datas, "signMode"),
            IsPhoto: GetInt(datas, "isPhoto") == 1,
            PhotoTip: photoTip,
            Fences: fences,
            AllowOutOfFence: GetInt(datas, "signCondition") == 1,
            SignInstanceWid: GetStr(datas, "signInstanceWid"),
            TaskName: GetStr(datas, "taskName"),
            SenderUserName: GetStr(datas, "senderUserName"),
            BeginTime: GetStr(datas, "singleTaskBeginTime"),
            EndTime: GetStr(datas, "singleTaskEndTime"));
    }

    public async Task<bool> CheckValidationAsync(CancellationToken ct = default)
    {
        var env = await PostApiAsync(
            "/student/attendance/checkValidation",
            new JsonObject
            {
                ["deviceId"] = "",
                ["qrUuid"] = "",
            },
            ct);
        var datas = env["datas"] as JsonObject;
        if (datas?["validation"] is JsonValue v && v.TryGetValue<bool>(out var flag))
        {
            return flag;
        }
        return false;
    }

    public async Task<string> UploadPhotoAsync(byte[] jpegBytes, CancellationToken ct = default)
    {
        var env = await PostApiAsync("/student/attendance/getUploadPolicy", new JsonObject { ["fileType"] = 1 }, ct);
        var policy = env["datas"] as JsonObject ?? throw new FdmException("获取拍照上传凭证失败");
        var host = GetStr(policy, "host");
        var formData = policy["formData"] as JsonObject;
        if (string.IsNullOrWhiteSpace(host) || formData is null) throw new FdmException("获取拍照上传凭证失败");

        var fileName = GetStr(policy, "fileName");
        if (string.IsNullOrWhiteSpace(fileName)) fileName = "photo";
        var ossKey = $"{fileName}.png";

        using var multipart = new MultipartFormDataContent();
        foreach (var kv in formData)
        {
            var val = kv.Key == "key" ? ossKey : kv.Value?.ToString() ?? "";
            multipart.Add(new StringContent(val), kv.Key);
        }
        var fileContent = new ByteArrayContent(jpegBytes);
        fileContent.Headers.ContentType = new MediaTypeHeaderValue("image/jpeg");
        multipart.Add(fileContent, "file", ossKey.Split('/').Last());

        using var req = new HttpRequestMessage(HttpMethod.Post, host) { Content = multipart };
        req.Headers.TryAddWithoutValidation("User-Agent", WeChatUserAgent);
        using var resp = await _uploadHttp.SendAsync(req, ct);
        if (!resp.IsSuccessStatusCode) throw new FdmException($"照片 OSS 上传失败 (HTTP {(int)resp.StatusCode})");

        var prevEnv = await PostApiAsync("/student/attendance/previewAttachment", new JsonObject { ["ossKey"] = ossKey }, ct);
        var prevData = prevEnv["datas"];
        var url = prevData switch
        {
            JsonValue jv => jv.ToString(),
            JsonObject jo => GetStr(jo, "url"),
            _ => "",
        };
        if (string.IsNullOrWhiteSpace(url)) throw new FdmException("获取照片访问地址失败");
        return url;
    }

    public async Task SubmitSignAsync(
        string signInstanceWid,
        double longitude,
        double latitude,
        string photoUrl,
        string position,
        CancellationToken ct = default)
    {
        await PostApiAsync(
            "/student/attendance/submitSign",
            new JsonObject
            {
                ["signInstanceWid"] = signInstanceWid,
                ["longitude"] = longitude,
                ["latitude"] = latitude,
                ["isMalposition"] = 0,
                ["abnormalReason"] = "",
                ["signPhotoUrl"] = photoUrl,
                ["position"] = position,
                ["ticket"] = "",
                ["uaIsCpadaily"] = false,
                ["deviceId"] = "",
                ["systemName"] = "",
                ["systemVersion"] = "",
                ["model"] = "",
            },
            ct);
    }

    private async Task<JsonObject> PostApiAsync(string path, JsonObject body, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, _baseUrl + path)
        {
            Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json"),
        };
        req.Headers.TryAddWithoutValidation("User-Agent", WeChatUserAgent);
        req.Headers.TryAddWithoutValidation("X-Requested-With", "XMLHttpRequest");

        using var resp = await _http.SendAsync(req, ct);
        var status = (int)resp.StatusCode;
        if (status is >= 300 and <= 399)
        {
            throw new FdmException($"查寝会话已失效 (HTTP {status})", isAuth: true);
        }

        var text = await resp.Content.ReadAsStringAsync(ct);
        if (!resp.IsSuccessStatusCode)
        {
            if (status >= 500) throw new HttpRequestException($"查寝服务繁忙 (HTTP {status})");
            throw new FdmException($"查寝请求失败 (HTTP {status})");
        }

        JsonObject? obj;
        try
        {
            obj = JsonNode.Parse(text) as JsonObject;
        }
        catch
        {
            obj = null;
        }
        if (obj is null)
        {
            throw new FdmException("会话失效（非 JSON 响应）", isAuth: true);
        }

        var datas = obj["datas"] as JsonObject;
        if (datas is not null && datas.TryGetPropertyValue("WEC-HASLOGIN", out var hasLoginNode) && hasLoginNode is not null)
        {
            if (string.Equals(hasLoginNode.ToString(), "false", StringComparison.OrdinalIgnoreCase))
            {
                throw new FdmException("查寝会话脱钩（WEC-HASLOGIN=false）", isAuth: true);
            }
        }

        var codeStr = GetStr(obj, "code");
        if (codeStr != "0")
        {
            var msg = GetStr(obj, "message");
            if (string.IsNullOrWhiteSpace(msg)) msg = "操作失败";
            var isAuth = Hex32.IsMatch(codeStr) ||
                         msg.Contains("登录") || msg.Contains("权限") || msg.Contains("失效");
            throw new FdmException(msg, isAuth: isAuth);
        }

        if (path.Contains("getStuIntervalMonths", StringComparison.OrdinalIgnoreCase))
        {
            var rows = datas?["rows"] as JsonArray;
            if (rows is null || rows.Count == 0)
            {
                throw new FdmException("会话探活返回空壳", isAuth: true);
            }
        }

        return obj;
    }

    private static void CollectTasks(JsonObject datas, string field, FdmCategory category, List<FdmTask> target)
    {
        if (datas[field] is not JsonArray arr) return;
        foreach (var node in arr)
        {
            if (node is not JsonObject obj) continue;
            target.Add(new FdmTask(
                Category: category,
                StuSignWid: GetStr(obj, "stuSignWid"),
                SignInstanceWid: GetStr(obj, "signInstanceWid"),
                SignWid: GetStr(obj, "signWid"),
                TaskName: GetStr(obj, "taskName"),
                SenderUserName: GetStr(obj, "senderUserName"),
                BeginTime: GetStr(obj, "singleTaskBeginTime"),
                EndTime: GetStr(obj, "singleTaskEndTime"),
                RateSignDate: GetStr(obj, "rateSignDate"),
                IsLate: GetStr(obj, "late") == "1"));
        }
    }

    private static string GetStr(JsonObject? obj, string key)
    {
        if (obj is null || !obj.TryGetPropertyValue(key, out var node) || node is null) return "";
        return node.ToString();
    }

    private static int GetInt(JsonObject? obj, string key) =>
        int.TryParse(GetStr(obj, key), out var v) ? v : 0;

    public void Dispose()
    {
        _http.Dispose();
        _uploadHttp.Dispose();
    }
}

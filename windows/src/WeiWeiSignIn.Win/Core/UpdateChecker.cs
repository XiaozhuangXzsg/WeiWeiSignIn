using System.Text.Json.Nodes;

namespace WeiWeiSignIn.Win.Core;

public sealed record UpdateCheckInfo(
    string CurrentVersion,
    string LatestVersion,
    bool HasUpdate,
    string ReleaseUrl,
    string Notes
);

public sealed class UpdateChecker : IDisposable
{
    public const string CurrentVersion = "2.1.3";
    public const string RepoUrl = "https://github.com/XiaozhuangXzsg/WeiWeiSignIn";
    public const string ScheduleRepoUrl = "https://github.com/XiaozhuangXzsg/Schedule";
    private const string LatestReleaseApi = "https://api.github.com/repos/XiaozhuangXzsg/WeiWeiSignIn/releases/latest";

    private readonly HttpClient _http;

    public UpdateChecker()
    {
        _http = new HttpClient { Timeout = TimeSpan.FromSeconds(12) };
        _http.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", $"WeiWeiSignIn-Win/{CurrentVersion}");
        _http.DefaultRequestHeaders.TryAddWithoutValidation("Accept", "application/vnd.github+json");
    }

    public async Task<UpdateCheckInfo> CheckAsync(CancellationToken ct = default)
    {
        using var resp = await _http.GetAsync(LatestReleaseApi, ct);
        resp.EnsureSuccessStatusCode();
        var body = await resp.Content.ReadAsStringAsync(ct);
        var obj = JsonNode.Parse(body) as JsonObject ?? new JsonObject();
        var tag = (obj["tag_name"]?.ToString() ?? "").TrimStart('v', 'V');
        var htmlUrl = obj["html_url"]?.ToString() ?? $"{RepoUrl}/releases/latest";
        var notes = obj["body"]?.ToString() ?? "";
        var hasUpdate = !string.IsNullOrWhiteSpace(tag) && CompareSemver(tag, CurrentVersion) > 0;
        return new UpdateCheckInfo(CurrentVersion, string.IsNullOrWhiteSpace(tag) ? CurrentVersion : tag, hasUpdate, htmlUrl, notes);
    }

    public static int CompareSemver(string a, string b)
    {
        var pa = a.Split('.').Select(s => int.TryParse(s, out var n) ? n : 0).ToArray();
        var pb = b.Split('.').Select(s => int.TryParse(s, out var n) ? n : 0).ToArray();
        var len = Math.Max(pa.Length, pb.Length);
        for (var i = 0; i < len; i++)
        {
            var va = i < pa.Length ? pa[i] : 0;
            var vb = i < pb.Length ? pb[i] : 0;
            if (va != vb) return va.CompareTo(vb);
        }
        return 0;
    }

    public void Dispose() => _http.Dispose();
}

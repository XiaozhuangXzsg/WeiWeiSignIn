using System.Diagnostics;
using System.Text;
using System.Text.Json.Nodes;

namespace WeiWeiSignIn.Win.Core;

/// <summary>
/// 推送通知器：支持 Windows 原生系统 Toast 气泡 + PushPlus / Server酱 / 企微群机器人 / 自定义 Webhook。
/// </summary>
public sealed class RemoteNotifier : IDisposable
{
    private readonly HttpClient _http = new() { Timeout = TimeSpan.FromSeconds(15) };

    public async Task<(bool Ok, string Message)> SendWebhookAsync(
        WebhookType type,
        string target,
        string title,
        string content,
        SignLogStatus status,
        CancellationToken ct = default)
    {
        var clean = target.Trim();
        if (type == WebhookType.None || string.IsNullOrWhiteSpace(clean))
            return (true, "未配置远程推送");

        try
        {
            return type switch
            {
                WebhookType.PushPlus => await PostJsonAsync(
                    "https://www.pushplus.plus/send",
                    new JsonObject { ["token"] = clean, ["title"] = title, ["content"] = content, ["template"] = "txt" },
                    ct),

                WebhookType.ServerChan => await PostFormAsync(
                    clean.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? clean : $"https://sctapi.ftqq.com/{clean}.send",
                    new Dictionary<string, string> { ["title"] = title, ["desp"] = content },
                    ct),

                WebhookType.WecomBot => await PostJsonAsync(
                    clean.StartsWith("http", StringComparison.OrdinalIgnoreCase)
                        ? clean
                        : $"https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key={clean}",
                    new JsonObject
                    {
                        ["msgtype"] = "text",
                        ["text"] = new JsonObject { ["content"] = $"【薇薇签到·Win】{title}\n{content}" },
                    },
                    ct),

                WebhookType.CustomWebhook => await PostJsonAsync(
                    clean,
                    new JsonObject
                    {
                        ["app"] = "WeiWeiSignIn.Win",
                        ["title"] = title,
                        ["content"] = content,
                        ["status"] = status.ToString(),
                        ["timestamp"] = DateTimeOffset.Now.ToUnixTimeMilliseconds(),
                    },
                    ct),

                _ => (true, "跳过"),
            };
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
    }

    /// <summary>轻量 Windows 10/11 原生 Toast 通知（通过 WinRT 静默触发，失败自动忽略绝不阻塞命令行）。</summary>
    public static void TryShowWindowsToast(string title, string body)
    {
        try
        {
            static string XmlEsc(string s) => s
                .Replace("&", "&amp;")
                .Replace("<", "&lt;")
                .Replace(">", "&gt;")
                .Replace("\"", "&quot;")
                .Replace("'", "&apos;");

            var t = XmlEsc(title).Replace("'", "''");
            var b = XmlEsc(body.Length > 240 ? body[..240] + "…" : body).Replace("'", "''");
            var script =
                "[Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null;" +
                "[Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null;" +
                $"$xml = New-Object Windows.Data.Xml.Dom.XmlDocument; $xml.LoadXml('<toast><visual><binding template=\"ToastGeneric\"><text>{t}</text><text>{b}</text></binding></visual></toast>');" +
                "$toast = [Windows.UI.Notifications.ToastNotification]::new($xml);" +
                "[Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('Microsoft.Windows.Explorer').Show($toast);";

            var psi = new ProcessStartInfo("powershell.exe")
            {
                Arguments = $"-NoProfile -NonInteractive -WindowStyle Hidden -Command \"{script}\"",
                CreateNoWindow = true,
                UseShellExecute = false,
            };
            using var proc = Process.Start(psi);
            proc?.WaitForExit(4000);
        }
        catch
        {
            // 非交互会话或精简版 Windows 下静默跳过 Toast
        }
    }

    private async Task<(bool, string)> PostJsonAsync(string url, JsonObject payload, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, url)
        {
            Content = new StringContent(payload.ToJsonString(), Encoding.UTF8, "application/json"),
        };
        using var resp = await _http.SendAsync(req, ct);
        return resp.IsSuccessStatusCode ? (true, "推送成功") : (false, $"HTTP {(int)resp.StatusCode}");
    }

    private async Task<(bool, string)> PostFormAsync(string url, Dictionary<string, string> fields, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, url)
        {
            Content = new FormUrlEncodedContent(fields),
        };
        using var resp = await _http.SendAsync(req, ct);
        return resp.IsSuccessStatusCode ? (true, "推送成功") : (false, $"HTTP {(int)resp.StatusCode}");
    }

    public void Dispose() => _http.Dispose();
}

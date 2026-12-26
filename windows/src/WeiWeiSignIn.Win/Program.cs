using System.Globalization;
using System.Text;
using System.Text.Json;
using WeiWeiSignIn.Win.Core;

namespace WeiWeiSignIn.Win;

public static class Program
{
    private static readonly JsonSerializerOptions JsonOutOpts = new()
    {
        WriteIndented = true,
        Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
    };

    public static async Task<int> Main(string[] args)
    {
        Console.OutputEncoding = Encoding.UTF8;
        Console.InputEncoding = Encoding.UTF8;

        var parsed = CliOptions.Parse(args);
        if (string.IsNullOrWhiteSpace(parsed.Command) || parsed.Command is "help" or "-h" or "--help")
        {
            PrintHelp();
            return 0;
        }
        if (parsed.Command is "about" or "--about" or "version" or "--version" or "-v")
        {
            PrintAbout();
            return 0;
        }

        var store = new DpapiStore(parsed.DataDir);
        var auth = new WebView2CasAuth(store);
        var engine = new SignInEngine(store, auth);
        using var notifier = new RemoteNotifier();

        return parsed.Command switch
        {
            "login" => await HandleLoginAsync(store, auth, engine, parsed),
            "signin" => await HandleSignInAsync(store, engine, notifier, parsed),
            "keepalive" => await HandleKeepAliveAsync(store, engine, notifier, parsed),
            "status" => HandleStatus(store, parsed),
            "accounts" => HandleAccounts(store, parsed),
            "remove" => HandleRemove(store, parsed),
            "toggle" => HandleToggle(store, parsed),
            "history" => HandleHistory(store, parsed),
            "config" => await HandleConfigAsync(store, notifier, parsed),
            "schedule" => HandleSchedule(store, parsed),
            "update-check" => await HandleUpdateCheckAsync(parsed),
            _ => UnknownCommand(parsed.Command),
        };
    }

    private static async Task<int> HandleLoginAsync(DpapiStore store, WebView2CasAuth auth, SignInEngine engine, CliOptions opts)
    {
        var accounts = store.ListAccounts();
        var addNew = opts.HasFlag("--add") || accounts.Count == 0;
        var targetId = opts.GetValue("--account");
        var alias = opts.GetValue("--alias") ?? "";

        AccountProfile? existing = null;
        if (!addNew)
        {
            existing = !string.IsNullOrWhiteSpace(targetId)
                ? store.GetAccount(targetId)
                : accounts.FirstOrDefault();
        }

        var accountId = existing?.Id ?? Guid.NewGuid().ToString("N")[..12];
        var title = existing is null ? "薇薇签到 · 添加兰大零冲突 CAS 账号" : $"薇薇签到 · 刷新授权 ({existing.DisplayName})";

        if (!opts.JsonOutput)
        {
            Console.WriteLine($"正在打开兰大官方统一身份认证窗口（隔离目录：{accountId}，100% 不顶掉官方兰大 App）...");
        }

        var login = await auth.InteractiveLoginAsync(accountId, title);
        if (!login.Succeeded)
        {
            OutputResult(opts.JsonOutput, new { ok = false, message = login.ErrorMessage }, $"登录未完成：{login.ErrorMessage}");
            return 2;
        }

        using var api = new FdmClient();
        api.RestoreCookies(login.FdmCookieBundle);
        var stuName = await api.FetchStudentNameAsync();
        var now = DateTimeOffset.Now.ToUnixTimeMilliseconds();

        var profile = (existing ?? new AccountProfile { Id = accountId }) with
        {
            StudentName = !string.IsNullOrWhiteSpace(stuName) ? stuName : existing?.StudentName ?? "",
            Alias = !string.IsNullOrWhiteSpace(alias) ? alias : existing?.Alias ?? "",
            FdmCookieBundle = login.FdmCookieBundle,
            AutoEnabled = existing?.AutoEnabled ?? true,
            LastSsoTouchAt = now,
            LastHealthCheckAt = now,
            LastHealthOk = true,
            LastHealthSummary = "账号状态正常（零冲突 CAS）",
            LastRefreshDiagnostic = login.DiagnosticSummary,
        };
        store.UpsertAccount(profile);

        var health = await engine.CheckAccountHealthAsync(profile.Id);
        store.UpdateAccountHealth(profile.Id, DateTimeOffset.Now.ToUnixTimeMilliseconds(), health.IsHealthy, health.Summary);

        OutputResult(
            opts.JsonOutput,
            new
            {
                ok = true,
                accountId = profile.Id,
                displayName = profile.DisplayName,
                healthy = health.IsHealthy,
                diagnostic = profile.LastRefreshDiagnostic,
            },
            $"授权成功：{profile.DisplayName} (ID={profile.Id})\n诊断：{profile.LastRefreshDiagnostic}\n提示：运行 `vvsignin schedule install` 即可开启每天 {store.GetConfig().FormattedScheduleTime} 零常驻自动打卡。");
        return 0;
    }

    private static async Task<int> HandleSignInAsync(DpapiStore store, SignInEngine engine, RemoteNotifier notifier, CliOptions opts)
    {
        var source = opts.GetValue("--source") ?? "命令行触发";
        var isFallback = opts.HasFlag("--fallback");
        var accountId = opts.GetValue("--account");
        var cfg = store.GetConfig();

        if (!isFallback && cfg.RandomJitterSeconds > 0 && source.Contains("任务计划"))
        {
            var jitter = Random.Shared.Next(0, cfg.RandomJitterSeconds + 1);
            if (jitter > 0) await Task.Delay(jitter * 1000);
        }

        BatchSignReport report;
        if (!string.IsNullOrWhiteSpace(accountId))
        {
            var acc = store.GetAccount(accountId);
            var outcome = await engine.RunSignInSingleAsync(accountId, source);
            report = new BatchSignReport([new AccountSignResult(accountId, acc?.DisplayName ?? accountId, outcome)]);
        }
        else
        {
            report = await engine.RunSignInAllEnabledAsync(source, skipAlreadySignedToday: isFallback);
        }

        if (isFallback && report.Items.Count == 0 && report.SkippedAlreadySignedCount > 0)
        {
            OutputResult(opts.JsonOutput, new { ok = true, skipped = report.SkippedAlreadySignedCount, message = "全部账号今日已签，兜底零请求跳过" },
                $"兜底巡检：{report.SkippedAlreadySignedCount} 个账号今日已签，无需重复请求。");
            return 0;
        }

        var shouldNotify = report.OverallStatus switch
        {
            SignLogStatus.Success => cfg.NotifyOnSuccess,
            SignLogStatus.AlreadySigned or SignLogStatus.NoActiveTask => cfg.NotifyOnSkip,
            _ => true,
        };
        if (shouldNotify && !opts.HasFlag("--quiet"))
        {
            if (cfg.EnableWindowsToast)
            {
                RemoteNotifier.TryShowWindowsToast($"薇薇签到 · {report.NotificationTitle}", report.NotificationSummary);
            }
            await notifier.SendWebhookAsync(cfg.WebhookType, cfg.WebhookTarget, report.NotificationTitle, report.NotificationSummary, report.OverallStatus);
        }

        OutputResult(
            opts.JsonOutput,
            new
            {
                exitCode = report.ExitCode,
                overallStatus = report.OverallStatus.ToString(),
                title = report.NotificationTitle,
                summary = report.NotificationSummary,
                skippedAlreadySigned = report.SkippedAlreadySignedCount,
                items = report.Items.Select(i => new
                {
                    accountId = i.AccountId,
                    accountName = i.AccountName,
                    status = i.Outcome.Status.ToString(),
                    title = i.Outcome.Title,
                    summary = i.Outcome.Summary,
                    retryable = i.Outcome.ShouldRetryLater,
                }),
            },
            $"[{report.OverallStatus}] {report.NotificationTitle}\n{report.NotificationSummary}");
        return report.ExitCode;
    }

    private static async Task<int> HandleKeepAliveAsync(DpapiStore store, SignInEngine engine, RemoteNotifier notifier, CliOptions opts)
    {
        var accounts = store.ListAccounts().Where(a => a.IsLoggedIn && a.AutoEnabled).ToList();
        if (accounts.Count == 0)
        {
            OutputResult(opts.JsonOutput, new { ok = true, count = 0, message = "暂无已启用账号" }, "暂无已启用账号，跳过保活。");
            return 0;
        }

        var cfg = store.GetConfig();
        var results = new List<object>();
        var lines = new List<string>();
        var alertLines = new List<string>();
        var anyFatal = false;

        foreach (var acc in accounts)
        {
            var res = await engine.KeepAliveAccountAsync(acc.Id);
            var fresh = store.GetAccount(acc.Id) ?? acc;
            results.Add(new
            {
                accountId = acc.Id,
                displayName = acc.DisplayName,
                healthy = res.IsHealthy,
                isNetwork = res.IsNetwork,
                summary = res.Summary,
                diagnostic = fresh.LastRefreshDiagnostic,
            });
            lines.Add($"{acc.DisplayName} ({acc.Id}) | {(res.IsHealthy ? "OK" : res.IsNetwork ? "临时波动" : "需补登")} | {res.Summary} | {fresh.LastRefreshDiagnostic}");
            if (!res.IsHealthy && !res.IsNetwork)
            {
                anyFatal = true;
                alertLines.Add($"{acc.DisplayName}：{res.Summary}");
            }
        }

        if (alertLines.Count > 0 && !opts.HasFlag("--quiet"))
        {
            var body = string.Join("\n", alertLines) + $"\n请运行 vvsignin login 刷新授权（计划打卡：{cfg.FormattedScheduleTime}）";
            if (cfg.EnableWindowsToast) RemoteNotifier.TryShowWindowsToast("薇薇签到 · 账号需重新授权", body);
            await notifier.SendWebhookAsync(cfg.WebhookType, cfg.WebhookTarget, "账号会话已过期，请提前补登", body, SignLogStatus.NeedCasRelogin);
        }

        OutputResult(opts.JsonOutput, new { ok = !anyFatal, accounts = results }, string.Join(Environment.NewLine, lines));
        return anyFatal ? 2 : 0;
    }

    private static int HandleStatus(DpapiStore store, CliOptions opts)
    {
        var accounts = store.ListAccounts();
        var cfg = store.GetConfig();
        var today = DateTimeOffset.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var tasks = WindowsScheduler.QueryStatus();
        var nextLabel = ComputeNextCountdown(cfg.ScheduleHour, cfg.ScheduleMinute);

        if (opts.JsonOutput)
        {
            Console.WriteLine(JsonSerializer.Serialize(new
            {
                version = UpdateChecker.CurrentVersion,
                dataDir = store.DataDir,
                scheduleTime = cfg.FormattedScheduleTime,
                nextCountdown = nextLabel,
                webhookType = cfg.WebhookType.ToString(),
                scheduledTasks = tasks,
                accounts = accounts.Select(a => new
                {
                    a.Id,
                    a.DisplayName,
                    a.AutoEnabled,
                    signedToday = a.LastSuccessDate == today,
                    a.LastSuccessDate,
                    a.LastSuccessTime,
                    a.LastHealthOk,
                    a.LastHealthSummary,
                    a.LastRefreshDiagnostic,
                }),
            }, JsonOutOpts));
            return 0;
        }

        Console.WriteLine($"薇薇签到 Windows 命令行版 v{UpdateChecker.CurrentVersion}  |  数据目录：{store.DataDir}");
        Console.WriteLine($"计划打卡：{cfg.FormattedScheduleTime}（距下次：{nextLabel}） | 推送：{cfg.WebhookType}");
        Console.WriteLine("Windows 零常驻计划任务：");
        foreach (var t in tasks) Console.WriteLine($"  - {t.Name,-24} : {(t.Installed ? "已注册" : "未注册")} ({t.Summary})");
        Console.WriteLine($"已授权隔离账号（{accounts.Count} 个）：");
        if (accounts.Count == 0)
        {
            Console.WriteLine("  (暂无账号，请运行 `vvsignin login` 登录)");
        }
        foreach (var a in accounts)
        {
            var signMark = a.LastSuccessDate == today ? $"今日已签 {a.LastSuccessTime}" : "今日待签";
            var healthMark = a.LastHealthOk ? "正常" : "异常";
            Console.WriteLine($"  - [{a.Id}] {a.DisplayName} | {(a.AutoEnabled ? "已启用" : "已暂停")} | {signMark} | 状态={healthMark}");
            if (!string.IsNullOrWhiteSpace(a.LastRefreshDiagnostic))
                Console.WriteLine($"      诊断：{a.LastRefreshDiagnostic}");
        }
        return 0;
    }

    private static int HandleAccounts(DpapiStore store, CliOptions opts) => HandleStatus(store, opts);

    private static int HandleRemove(DpapiStore store, CliOptions opts)
    {
        var id = opts.Positional.FirstOrDefault() ?? opts.GetValue("--account") ?? "";
        if (string.IsNullOrWhiteSpace(id))
        {
            Console.Error.WriteLine("用法：vvsignin remove <accountId>");
            return 1;
        }
        var ok = store.RemoveAccount(id);
        OutputResult(opts.JsonOutput, new { ok, accountId = id }, ok ? $"已删除隔离账号及其 Profile 目录：{id}" : $"未找到账号：{id}");
        return ok ? 0 : 1;
    }

    private static int HandleToggle(DpapiStore store, CliOptions opts)
    {
        var id = opts.Positional.FirstOrDefault() ?? opts.GetValue("--account") ?? "";
        var acc = store.GetAccount(id);
        if (acc is null)
        {
            Console.Error.WriteLine("用法：vvsignin toggle <accountId> [--on|--off]");
            return 1;
        }
        var next = opts.HasFlag("--on") ? true : opts.HasFlag("--off") ? false : !acc.AutoEnabled;
        store.UpsertAccount(acc with { AutoEnabled = next });
        OutputResult(opts.JsonOutput, new { ok = true, accountId = acc.Id, autoEnabled = next },
            $"账号 {acc.DisplayName} ({acc.Id}) 自动打卡已{(next ? "开启" : "暂停")}。");
        return 0;
    }

    private static int HandleHistory(DpapiStore store, CliOptions opts)
    {
        var limit = int.TryParse(opts.GetValue("--limit"), out var n) ? n : 15;
        var list = store.ListHistory(limit);
        if (opts.JsonOutput)
        {
            Console.WriteLine(JsonSerializer.Serialize(list, JsonOutOpts));
            return 0;
        }
        if (list.Count == 0)
        {
            Console.WriteLine("暂无打卡历史日志。");
            return 0;
        }
        foreach (var item in list)
        {
            var ts = DateTimeOffset.FromUnixTimeMilliseconds(item.TimestampMillis).ToLocalTime().ToString("MM-dd HH:mm:ss");
            Console.WriteLine($"{ts} | {item.AccountName} | [{item.Status}] | {item.TriggerSource} | {item.Summary} ({item.DurationMs}ms)");
        }
        return 0;
    }

    private static async Task<int> HandleConfigAsync(DpapiStore store, RemoteNotifier notifier, CliOptions opts)
    {
        var cfg = store.GetConfig();
        var updated = cfg;

        if (opts.GetValue("--time") is { } timeStr)
        {
            var parts = timeStr.Split(':');
            if (parts.Length == 2 && int.TryParse(parts[0], out var h) && int.TryParse(parts[1], out var m))
            {
                updated = updated with { ScheduleHour = Math.Clamp(h, 0, 23), ScheduleMinute = Math.Clamp(m, 0, 59) };
            }
            else
            {
                Console.Error.WriteLine("时间格式错误，请使用 HH:mm（例如 --time 21:05）");
                return 1;
            }
        }
        if (opts.GetValue("--jitter") is { } jitterStr && int.TryParse(jitterStr, out var j))
            updated = updated with { RandomJitterSeconds = Math.Clamp(j, 0, 300) };
        if (opts.GetValue("--webhook-type") is { } wt && Enum.TryParse<WebhookType>(wt, ignoreCase: true, out var parsedWt))
            updated = updated with { WebhookType = parsedWt };
        if (opts.GetValue("--webhook-target") is { } target)
            updated = updated with { WebhookTarget = target.Trim() };
        if (opts.GetValue("--photo-dir") is { } photoDir)
            updated = updated with { PhotoDir = photoDir.Trim() };
        if (opts.HasFlag("--toast-on")) updated = updated with { EnableWindowsToast = true };
        if (opts.HasFlag("--toast-off")) updated = updated with { EnableWindowsToast = false };

        if (updated != cfg)
        {
            store.SaveConfig(updated);
        }

        if (opts.HasFlag("--test-webhook"))
        {
            var (ok, msg) = await notifier.SendWebhookAsync(
                updated.WebhookType,
                updated.WebhookTarget,
                "测试推送",
                "这是一条来自薇薇签到 Windows 命令行版的测试消息。",
                SignLogStatus.Success);
            OutputResult(opts.JsonOutput, new { ok, message = msg }, ok ? $"Webhook 测试成功：{msg}" : $"Webhook 测试失败：{msg}");
            return ok ? 0 : 1;
        }

        OutputResult(
            opts.JsonOutput,
            new
            {
                updated.ScheduleHour,
                updated.ScheduleMinute,
                updated.RandomJitterSeconds,
                webhookType = updated.WebhookType.ToString(),
                webhookConfigured = !string.IsNullOrWhiteSpace(updated.WebhookTarget),
                updated.EnableWindowsToast,
                updated.PhotoDir,
            },
            $"当前配置：打卡时间={updated.FormattedScheduleTime} | 随机抖动={updated.RandomJitterSeconds}s | 推送={updated.WebhookType}({(string.IsNullOrWhiteSpace(updated.WebhookTarget) ? "未填" : "已加密保存")}) | 系统Toast={(updated.EnableWindowsToast ? "开" : "关")} | 照片目录={(string.IsNullOrWhiteSpace(updated.PhotoDir) ? "未配置" : updated.PhotoDir)}");
        return 0;
    }

    private static int HandleSchedule(DpapiStore store, CliOptions opts)
    {
        var action = opts.Positional.FirstOrDefault()?.ToLowerInvariant() ?? "status";
        switch (action)
        {
            case "install":
                var exePath = Environment.ProcessPath ?? "";
                var (ok, msg) = WindowsScheduler.Install(exePath, store.GetConfig(), opts.DataDir);
                OutputResult(opts.JsonOutput, new { ok, message = msg, exePath }, msg);
                return ok ? 0 : 1;

            case "uninstall":
                var (uOk, uMsg) = WindowsScheduler.Uninstall();
                OutputResult(opts.JsonOutput, new { ok = uOk, message = uMsg }, uMsg);
                return uOk ? 0 : 1;

            case "status":
                var tasks = WindowsScheduler.QueryStatus();
                OutputResult(opts.JsonOutput, tasks,
                    string.Join(Environment.NewLine, tasks.Select(t => $"{t.Name,-24} : {(t.Installed ? "已注册" : "未注册")} ({t.Summary})")));
                return 0;

            default:
                Console.Error.WriteLine("用法：vvsignin schedule <install|uninstall|status>");
                return 1;
        }
    }

    private static async Task<int> HandleUpdateCheckAsync(CliOptions opts)
    {
        try
        {
            using var checker = new UpdateChecker();
            var info = await checker.CheckAsync();
            OutputResult(opts.JsonOutput, info, info.HasUpdate
                ? $"发现新版本 v{info.LatestVersion}（当前 v{info.CurrentVersion}）：{info.ReleaseUrl}"
                : $"当前已是最新版本 v{info.CurrentVersion}。");
            return 0;
        }
        catch (Exception ex)
        {
            OutputResult(opts.JsonOutput, new { ok = false, error = ex.Message }, $"检查更新失败：{ex.Message}");
            return 1;
        }
    }

    private static int UnknownCommand(string cmd)
    {
        Console.Error.WriteLine($"未知子命令：{cmd}。运行 `vvsignin --help` 查看全部命令。");
        return 1;
    }

    private static void OutputResult(bool asJson, object payload, string plainText)
    {
        if (asJson) Console.WriteLine(JsonSerializer.Serialize(payload, JsonOutOpts));
        else Console.WriteLine(plainText);
    }

    private static string ComputeNextCountdown(int hour, int minute)
    {
        var now = DateTime.Now;
        var target = new DateTime(now.Year, now.Month, now.Day, Math.Clamp(hour, 0, 23), Math.Clamp(minute, 0, 59), 0);
        if (target <= now.AddSeconds(1)) target = target.AddDays(1);
        var span = target - now;
        return $"{(int)span.TotalHours:D2}小时 {span.Minutes:D2}分 {span.Seconds:D2}秒";
    }

    private static void PrintHelp()
    {
        Console.WriteLine($"""
            薇薇签到 Windows 极简命令行版 v{UpdateChecker.CurrentVersion}（兰大辅导猫查寝专用 · 零常驻）
            开发者：兰州大学数学与统计学院 zza  |  开源协议：GPL-3.0-or-later

            常用命令：
              vvsignin login [--add] [--account <id>] [--alias <备注>]
                  打开兰大官方 CAS 网页登录（100% 不顶官方兰大 App，每账号独立物理目录隔离）
              vvsignin signin [--fallback] [--account <id>] [--source <来源>] [--quiet] [--json]
                  立即执行一次静默查寝打卡（纯围栏随机点，退出码：0=正常 1=临时失败 2=需人工）
              vvsignin keepalive [--quiet] [--json]
                  执行双层低功耗保活（45 分钟 fdm 探活 + 4 小时主动 SSO 无头轻触）
              vvsignin status [--json]
                  查看计划时间、倒计时、Windows 任务计划及全部账号健康/诊断状态
              vvsignin schedule <install|uninstall|status>
                  一键注册/卸载/查询 Windows 零常驻任务计划（21:05 主打卡 + 21:20 兜底 + 45m 保活）
              vvsignin config [--time HH:mm] [--jitter 秒] [--webhook-type None|PushPlus|ServerChan|WecomBot|CustomWebhook]
                              [--webhook-target <token/url>] [--photo-dir <目录>] [--toast-on|--toast-off] [--test-webhook]
                  查看或修改配置（修改时间后请重新执行 `vvsignin schedule install`）
              vvsignin accounts | remove <id> | toggle <id> [--on|--off] | history [--limit N]
              vvsignin update-check [--json]   检查 GitHub 新版本
              vvsignin --about                 查看声明、GitHub 仓库与同作者课表软件

            全局参数：
              --json               以标准 JSON 输出（便于脚本或外部 AI/自动化工具调用）
              --data-dir <目录>    自定义加密数据与 WebView2 Profile 存放目录
            """);
    }

    private static void PrintAbout()
    {
        Console.WriteLine($"""
            薇薇签到 Windows 命令行版 v{UpdateChecker.CurrentVersion}
            - 用途：专为兰州大学本科生辅导猫晚点名查寝开发（纯围栏 BD-09 随机点、零冲突 CAS、平时 0 常驻）
            - 作者：兰州大学数学与统计学院 zza
            - 项目地址：{UpdateChecker.RepoUrl}
            - 同作者课表软件：{UpdateChecker.ScheduleRepoUrl}
            - 协议：GPL-3.0-or-later（所有凭据仅经 Windows DPAPI 加密存于本机）
            """);
    }
}

public sealed class CliOptions
{
    public string Command { get; private init; } = "";
    public List<string> Positional { get; } = [];
    public Dictionary<string, string?> Flags { get; } = new(StringComparer.OrdinalIgnoreCase);

    public bool JsonOutput => HasFlag("--json");
    public string? DataDir => GetValue("--data-dir");

    public bool HasFlag(string name) => Flags.ContainsKey(name);
    public string? GetValue(string name) => Flags.TryGetValue(name, out var v) ? v : null;

    private static readonly HashSet<string> ValueFlags = new(StringComparer.OrdinalIgnoreCase)
    {
        "--data-dir", "--account", "--alias", "--source", "--limit",
        "--time", "--jitter", "--webhook-type", "--webhook-target", "--photo-dir",
    };

    public static CliOptions Parse(string[] args)
    {
        var opts = new CliOptions();
        if (args.Length == 0) return opts;

        var start = 0;
        if (!args[0].StartsWith('-'))
        {
            opts = new CliOptions { Command = args[0].ToLowerInvariant() };
            start = 1;
        }
        else if (args[0] is "-h" or "--help" or "--about" or "-v" or "--version")
        {
            opts = new CliOptions { Command = args[0].ToLowerInvariant() };
            start = 1;
        }

        for (var i = start; i < args.Length; i++)
        {
            var cur = args[i];
            if (cur.StartsWith("--", StringComparison.Ordinal) || cur is "-h" or "-v")
            {
                var eq = cur.IndexOf('=');
                if (eq > 0)
                {
                    opts.Flags[cur[..eq]] = cur[(eq + 1)..];
                }
                else if (ValueFlags.Contains(cur) && i + 1 < args.Length)
                {
                    opts.Flags[cur] = args[++i];
                }
                else
                {
                    opts.Flags[cur] = null;
                }
            }
            else
            {
                opts.Positional.Add(cur);
            }
        }
        return opts;
    }
}

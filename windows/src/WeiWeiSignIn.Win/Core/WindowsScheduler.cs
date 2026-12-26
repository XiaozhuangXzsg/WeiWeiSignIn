using System.Diagnostics;
using System.Security;
using System.Text;

namespace WeiWeiSignIn.Win.Core;

public sealed record ScheduledTaskInfo(string Name, bool Installed, string Summary);

/// <summary>
/// Windows 任务计划程序零常驻调度管理（纯当前用户权限，无需管理员 UAC）：
/// 1) WeiWeiSignIn_Primary   : 每日主打卡（默认 21:05，StartWhenAvailable=true 休眠唤醒后自动补跑）；
/// 2) WeiWeiSignIn_Fallback  : +15 分钟兜底打卡（今日已签零请求秒退）；
/// 3) WeiWeiSignIn_KeepAlive : 每 45 分钟仅联网运行一次双层保活（45m fdm + 4h 主动 SSO）。
/// </summary>
public static class WindowsScheduler
{
    public const string TaskPrimary = "WeiWeiSignIn_Primary";
    public const string TaskFallback = "WeiWeiSignIn_Fallback";
    public const string TaskKeepAlive = "WeiWeiSignIn_KeepAlive";

    public static (bool Ok, string Message) Install(string exePath, AppConfig config, string? customDataDir = null)
    {
        var fullExe = Path.GetFullPath(exePath);
        if (!File.Exists(fullExe)) return (false, $"可执行文件不存在：{fullExe}");

        var dataDirArg = string.IsNullOrWhiteSpace(customDataDir) ? "" : $" --data-dir \"{customDataDir}\"";
        var hour = Math.Clamp(config.ScheduleHour, 0, 23);
        var min = Math.Clamp(config.ScheduleMinute, 0, 59);

        var primaryStart = new DateTime(DateTime.Now.Year, DateTime.Now.Month, DateTime.Now.Day, hour, min, 0);
        var fallbackStart = primaryStart.AddMinutes(15);

        var tasks = new (string Name, string Xml)[]
        {
            (TaskPrimary, BuildDailyTaskXml(
                description: "薇薇签到每日准点静默查寝打卡",
                startBoundary: primaryStart.ToString("yyyy-MM-dd'T'HH:mm:ss"),
                exePath: fullExe,
                arguments: $"signin --source \"任务计划\"{dataDirArg}",
                requireNetwork: false,
                repeatMinutes: null)),
            (TaskFallback, BuildDailyTaskXml(
                description: "薇薇签到 +15 分钟兜底巡检（已签零请求秒退）",
                startBoundary: fallbackStart.ToString("yyyy-MM-dd'T'HH:mm:ss"),
                exePath: fullExe,
                arguments: $"signin --fallback --source \"兜底任务\"{dataDirArg}",
                requireNetwork: false,
                repeatMinutes: null)),
            (TaskKeepAlive, BuildDailyTaskXml(
                description: "薇薇签到每 45 分钟极轻量 CAS 会话双保活",
                startBoundary: DateTime.Now.AddMinutes(2).ToString("yyyy-MM-dd'T'HH:mm:ss"),
                exePath: fullExe,
                arguments: $"keepalive{dataDirArg}",
                requireNetwork: true,
                repeatMinutes: 45)),
        };

        var errors = new List<string>();
        foreach (var (name, xml) in tasks)
        {
            var tmpXml = Path.Combine(Path.GetTempPath(), $"{name}_{Guid.NewGuid():N}.xml");
            try
            {
                File.WriteAllText(tmpXml, xml, Encoding.Unicode);
                var (code, output) = RunSchtasks($"/Create /TN \"{name}\" /XML \"{tmpXml}\" /F");
                if (code != 0) errors.Add($"{name}: {output}");
            }
            finally
            {
                try { if (File.Exists(tmpXml)) File.Delete(tmpXml); } catch { }
            }
        }

        return errors.Count == 0
            ? (true, $"已注册 3 项 Windows 零常驻计划任务：主打卡 {hour:D2}:{min:D2}、兜底 {fallbackStart:HH:mm}、保活每 45 分钟（平时 0 内存占用）")
            : (false, string.Join("; ", errors));
    }

    public static (bool Ok, string Message) Uninstall()
    {
        string[] names = [TaskPrimary, TaskFallback, TaskKeepAlive];
        var removed = 0;
        foreach (var name in names)
        {
            var (code, _) = RunSchtasks($"/Delete /TN \"{name}\" /F");
            if (code == 0) removed++;
        }
        return (true, $"已移除 {removed} 项薇薇签到计划任务");
    }

    public static IReadOnlyList<ScheduledTaskInfo> QueryStatus()
    {
        string[] names = [TaskPrimary, TaskFallback, TaskKeepAlive];
        var list = new List<ScheduledTaskInfo>();
        foreach (var name in names)
        {
            var (code, output) = RunSchtasks($"/Query /TN \"{name}\" /FO LIST");
            if (code != 0)
            {
                list.Add(new ScheduledTaskInfo(name, false, "未注册"));
            }
            else
            {
                var nextRun = output.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries)
                    .FirstOrDefault(l => l.Contains("下次运行时间") || l.Contains("Next Run Time", StringComparison.OrdinalIgnoreCase))
                    ?.Trim() ?? "已注册";
                list.Add(new ScheduledTaskInfo(name, true, nextRun));
            }
        }
        return list;
    }

    public static string BuildDailyTaskXml(
        string description,
        string startBoundary,
        string exePath,
        string arguments,
        bool requireNetwork,
        int? repeatMinutes)
    {
        var escDesc = SecurityElement.Escape(description) ?? "";
        var escExe = SecurityElement.Escape(exePath) ?? "";
        var escArgs = SecurityElement.Escape(arguments) ?? "";
        var repetition = repeatMinutes is > 0
            ? $"""
                <Repetition>
                  <Interval>PT{repeatMinutes}M</Interval>
                  <StopAtDurationEnd>false</StopAtDurationEnd>
                </Repetition>
              """
            : "";

        var triggerBlock = repeatMinutes is > 0
            ? $"""
              <TimeTrigger>
                {repetition}
                <StartBoundary>{startBoundary}</StartBoundary>
                <Enabled>true</Enabled>
              </TimeTrigger>
              """
            : $"""
              <CalendarTrigger>
                <StartBoundary>{startBoundary}</StartBoundary>
                <Enabled>true</Enabled>
                <ScheduleByDay>
                  <DaysInterval>1</DaysInterval>
                </ScheduleByDay>
              </CalendarTrigger>
              """;

        return $"""
            <?xml version="1.0" encoding="UTF-16"?>
            <Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
              <RegistrationInfo>
                <Description>{escDesc}</Description>
              </RegistrationInfo>
              <Triggers>
                {triggerBlock}
              </Triggers>
              <Principals>
                <Principal id="Author">
                  <LogonType>InteractiveToken</LogonType>
                  <RunLevel>LeastPrivilege</RunLevel>
                </Principal>
              </Principals>
              <Settings>
                <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
                <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
                <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
                <AllowHardTerminate>true</AllowHardTerminate>
                <StartWhenAvailable>true</StartWhenAvailable>
                <RunOnlyIfNetworkAvailable>{(requireNetwork ? "true" : "false")}</RunOnlyIfNetworkAvailable>
                <AllowStartOnDemand>true</AllowStartOnDemand>
                <Enabled>true</Enabled>
                <Hidden>true</Hidden>
                <ExecutionTimeLimit>PT5M</ExecutionTimeLimit>
              </Settings>
              <Actions Context="Author">
                <Exec>
                  <Command>{escExe}</Command>
                  <Arguments>{escArgs}</Arguments>
                </Exec>
              </Actions>
            </Task>
            """;
    }

    private static (int ExitCode, string Output) RunSchtasks(string arguments)
    {
        var psi = new ProcessStartInfo("schtasks.exe", arguments)
        {
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        using var proc = Process.Start(psi);
        if (proc is null) return (-1, "无法启动 schtasks.exe");
        var stdout = proc.StandardOutput.ReadToEnd();
        var stderr = proc.StandardError.ReadToEnd();
        proc.WaitForExit(10_000);
        return (proc.ExitCode, string.IsNullOrWhiteSpace(stderr) ? stdout.Trim() : stderr.Trim());
    }
}

using System.Text.Json.Serialization;

namespace WeiWeiSignIn.Win.Core;

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum WebhookType
{
    None,
    PushPlus,
    ServerChan,
    WecomBot,
    CustomWebhook,
}

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum SignLogStatus
{
    Success,
    AlreadySigned,
    NoActiveTask,
    ManualRequired,
    NeedCasRelogin,
    Failed,
}

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum FdmCategory
{
    Signed,
    Unsigned,
    Leave,
    RegisterLeave,
}

/// <summary>
/// 单个物理隔离账号档案（每个账号对应独立的 WebView2 profiles/&lt;Id&gt;/ 目录与独立 Cookie 包）。
/// </summary>
public sealed record AccountProfile
{
    public string Id { get; init; } = Guid.NewGuid().ToString("N")[..12];
    public string StudentName { get; init; } = "";
    public string Alias { get; init; } = "";
    public string FdmCookieBundle { get; init; } = "";
    public bool AutoEnabled { get; init; } = true;
    public string LastSuccessDate { get; init; } = "";
    public string LastSuccessTime { get; init; } = "";
    public long LastHealthCheckAt { get; init; }
    public bool LastHealthOk { get; init; } = true;
    public string LastHealthSummary { get; init; } = "等待首次检测";
    public long LastSsoTouchAt { get; init; }
    public string LastRefreshDiagnostic { get; init; } = "";

    [JsonIgnore]
    public bool IsLoggedIn => !string.IsNullOrWhiteSpace(FdmCookieBundle);

    [JsonIgnore]
    public string DisplayName =>
        !string.IsNullOrWhiteSpace(Alias) ? Alias :
        !string.IsNullOrWhiteSpace(StudentName) ? StudentName :
        $"账号-{Id[..Math.Min(4, Id.Length)]}";
}

public sealed record AppConfig
{
    public bool AutoEnabled { get; init; } = true;
    public int ScheduleHour { get; init; } = 21;
    public int ScheduleMinute { get; init; } = 5;
    public int RandomJitterSeconds { get; init; } = 0;
    public WebhookType WebhookType { get; init; } = WebhookType.None;
    public string WebhookTarget { get; init; } = "";
    public bool NotifyOnSuccess { get; init; } = true;
    public bool NotifyOnSkip { get; init; } = false;
    public bool EnableWindowsToast { get; init; } = true;
    public string PhotoDir { get; init; } = "";
    public long LastUpdateCheckAt { get; init; }
    public string LastNotifiedVersion { get; init; } = "";

    [JsonIgnore]
    public string FormattedScheduleTime => $"{Math.Clamp(ScheduleHour, 0, 23):D2}:{Math.Clamp(ScheduleMinute, 0, 59):D2}";
}

public sealed record SignHistoryItem(
    string Id,
    long TimestampMillis,
    string AccountId,
    string AccountName,
    string TriggerSource,
    SignLogStatus Status,
    string TaskName,
    string Summary,
    string LocationSource,
    long DurationMs
);

public sealed record FdmFence(
    string Address,
    double Longitude,
    double Latitude,
    double Radius
);

public sealed record FdmTask(
    FdmCategory Category,
    string StuSignWid,
    string SignInstanceWid,
    string SignWid,
    string TaskName,
    string SenderUserName,
    string BeginTime,
    string EndTime,
    string RateSignDate,
    bool IsLate
)
{
    public string TimeRange => $"{BeginTime} ~ {EndTime}".Trim(' ', '~');

    public bool IsSignableAt(DateTimeOffset nowLocal)
    {
        if (Category != FdmCategory.Unsigned) return false;
        var begin = ParseLocalTime(BeginTime);
        var end = ParseLocalTime(EndTime);
        if (begin is not null && nowLocal < begin.Value) return false;
        if (end is not null && nowLocal > end.Value) return false;
        return true;
    }

    private static DateTimeOffset? ParseLocalTime(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return null;
        string[] formats = ["yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm"];
        foreach (var fmt in formats)
        {
            if (DateTime.TryParseExact(raw.Trim(), fmt, System.Globalization.CultureInfo.InvariantCulture,
                System.Globalization.DateTimeStyles.AssumeLocal, out var dt))
            {
                return new DateTimeOffset(dt);
            }
        }
        return null;
    }
}

public sealed record FdmTaskDetail(
    int SignMode,
    bool IsPhoto,
    string PhotoTip,
    IReadOnlyList<FdmFence> Fences,
    bool AllowOutOfFence,
    string SignInstanceWid,
    string TaskName,
    string SenderUserName,
    string BeginTime,
    string EndTime
)
{
    public string? UnsupportedHint => SignMode switch
    {
        2 => "该任务要求扫码签到，请前往企业微信手动完成",
        3 => "该任务要求拍照/人脸核验模式，请前往企业微信手动完成",
        4 => "该任务要求签到码，请前往企业微信手动完成",
        _ => null,
    };
}

public abstract record CasRefreshResult
{
    public sealed record Success(string FdmCookieBundle, string Trace) : CasRefreshResult;
    public sealed record SessionExpired(string Trace) : CasRefreshResult;
    public sealed record TransientFailure(string Reason, string Trace) : CasRefreshResult;
}

public abstract record SignRunOutcome(SignLogStatus Status, string Title, string Summary, bool ShouldRetryLater)
{
    public sealed record Success(IReadOnlyList<string> SignedTaskNames, string LocationSource)
        : SignRunOutcome(SignLogStatus.Success, "晚点名签到成功", $"已完成：{string.Join("、", SignedTaskNames)}（{LocationSource}）", false);

    public sealed record AlreadySigned(IReadOnlyList<string> TaskNames)
        : SignRunOutcome(SignLogStatus.AlreadySigned, "今日晚点名已签到", $"无需重复打卡：{string.Join("、", TaskNames)}", false);

    public sealed record NoActiveTask(string Reason)
        : SignRunOutcome(SignLogStatus.NoActiveTask, "当前无进行中的签到任务", Reason, false);

    public sealed record ManualRequired(string TaskName, string Reason)
        : SignRunOutcome(SignLogStatus.ManualRequired, "需要手动前往企业微信签到",
            string.IsNullOrWhiteSpace(TaskName) ? Reason : $"{TaskName}：{Reason}", false);

    public sealed record NeedCasRelogin(string Reason)
        : SignRunOutcome(SignLogStatus.NeedCasRelogin, "CAS 登录会话已过期，请重新登录", Reason, false);

    public sealed record Failed(string Reason, bool Retryable)
        : SignRunOutcome(SignLogStatus.Failed, "晚点名签到失败", Reason, Retryable);
}

public abstract record AccountHealthResult(bool IsHealthy, string Summary, bool IsNetwork = false)
{
    public sealed record Healthy(string Detail = "账号状态正常（零冲突 CAS）") : AccountHealthResult(true, Detail);
    public sealed record NeedCasRelogin(string Reason) : AccountHealthResult(false, Reason);
    public sealed record Unhealthy(string Reason, bool Network = false) : AccountHealthResult(false, Reason, Network);
}

public sealed record AccountSignResult(string AccountId, string AccountName, SignRunOutcome Outcome);

public sealed record BatchSignReport(
    IReadOnlyList<AccountSignResult> Items,
    int SkippedAlreadySignedCount = 0
)
{
    public bool AnyRetryable => Items.Any(i => i.Outcome.ShouldRetryLater);

    public bool HasAlert => Items.Any(i => i.Outcome.Status is
        SignLogStatus.ManualRequired or SignLogStatus.NeedCasRelogin or SignLogStatus.Failed);

    public SignLogStatus OverallStatus
    {
        get
        {
            if (Items.Count == 1 && SkippedAlreadySignedCount == 0) return Items[0].Outcome.Status;
            if (Items.Any(i => i.Outcome.Status == SignLogStatus.ManualRequired)) return SignLogStatus.ManualRequired;
            if (Items.Any(i => i.Outcome.Status == SignLogStatus.NeedCasRelogin)) return SignLogStatus.NeedCasRelogin;
            if (Items.Any(i => i.Outcome.Status == SignLogStatus.Failed)) return SignLogStatus.Failed;
            if (Items.Any(i => i.Outcome.Status == SignLogStatus.Success)) return SignLogStatus.Success;
            if (Items.Any(i => i.Outcome.Status == SignLogStatus.AlreadySigned) || SkippedAlreadySignedCount > 0)
                return SignLogStatus.AlreadySigned;
            return SignLogStatus.NoActiveTask;
        }
    }

    /// <summary>
    /// 标准化退出码（供任务计划 / 脚本 / 外部工具判断）：0=正常/已签/无任务，1=临时失败可重试，2=需人工补登或风控处理。
    /// </summary>
    public int ExitCode => OverallStatus switch
    {
        SignLogStatus.Success or SignLogStatus.AlreadySigned or SignLogStatus.NoActiveTask => 0,
        SignLogStatus.ManualRequired or SignLogStatus.NeedCasRelogin => 2,
        SignLogStatus.Failed => AnyRetryable ? 1 : 2,
        _ => 1,
    };

    public string NotificationTitle => (Items.Count == 1 && SkippedAlreadySignedCount == 0)
        ? Items[0].Outcome.Title
        : HasAlert ? "多账号晚点名：存在需处理账号"
        : OverallStatus == SignLogStatus.Success ? "多账号晚点名签到成功"
        : OverallStatus == SignLogStatus.AlreadySigned ? "多账号今日晚点名已全部签到"
        : "多账号晚点名检查完成";

    public string NotificationSummary
    {
        get
        {
            if (Items.Count == 1 && SkippedAlreadySignedCount == 0) return Items[0].Outcome.Summary;
            var lines = Items.Select(r =>
            {
                var tag = r.Outcome.Status switch
                {
                    SignLogStatus.Success => "✓成功",
                    SignLogStatus.AlreadySigned => "✓已签",
                    SignLogStatus.NoActiveTask => "无任务",
                    SignLogStatus.ManualRequired => "!需人工",
                    SignLogStatus.NeedCasRelogin => "!需补登",
                    _ => "×失败",
                };
                return $"{r.AccountName} [{tag}]：{r.Outcome.Summary}";
            }).ToList();
            if (SkippedAlreadySignedCount > 0)
            {
                lines.Add($"另有 {SkippedAlreadySignedCount} 个账号今日已签自动跳过");
            }
            return string.Join(Environment.NewLine, lines);
        }
    }
}

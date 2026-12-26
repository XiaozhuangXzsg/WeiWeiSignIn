using System.Globalization;

namespace WeiWeiSignIn.Win.Core;

/// <summary>
/// 薇薇签到 Windows 多账号物理隔离打卡引擎：
/// - 每个账号独占独立 FdmClient (CookieContainer) + 独立 WebView2 profiles/&lt;id&gt;/ 目录；
/// - 电脑端采用纯围栏 80% 半径均匀随机 BD-09 坐标；
/// - 45 分钟 fdm 滑动保活 + 4 小时主动 SSO 无头双保活，三态分类绝不将临时超时误报为掉账号；
/// - 严格合规：遇风控 checkValidation=true 或未预置照片的拍照任务立即中止告警。
/// </summary>
public sealed class SignInEngine
{
    private readonly IAccountStore _store;
    private readonly ICasSessionRefresher _refresher;
    private readonly Func<FdmClient> _fdmFactory;
    private readonly Func<DateTimeOffset> _clock;
    private readonly Func<int> _interAccountDelayMs;
    private readonly SemaphoreSlim _runMutex = new(1, 1);

    public SignInEngine(
        IAccountStore store,
        ICasSessionRefresher refresher,
        Func<FdmClient>? fdmFactory = null,
        Func<DateTimeOffset>? clock = null,
        Func<int>? interAccountDelayMs = null)
    {
        _store = store;
        _refresher = refresher;
        _fdmFactory = fdmFactory ?? (() => new FdmClient());
        _clock = clock ?? (() => DateTimeOffset.Now);
        _interAccountDelayMs = interAccountDelayMs ?? (() => Random.Shared.Next(2_000, 4_500));
    }

    public async Task<AccountHealthResult> CheckAccountHealthAsync(string accountId, CancellationToken ct = default)
    {
        await _runMutex.WaitAsync(ct);
        try
        {
            var acc = _store.GetAccount(accountId);
            if (acc is null || !acc.IsLoggedIn)
                return new AccountHealthResult.Unhealthy("账号不存在或尚未授权登录");
            return await CheckHealthLockedAsync(acc, ct);
        }
        finally
        {
            _runMutex.Release();
        }
    }

    /// <summary>
    /// 双层低功耗保活：先 ~300B 探活 fdm.lzu.edu.cn，若距上次 SSO 续票已满 4 小时则主动轻触一次 WebView2 维持双活。
    /// </summary>
    public async Task<AccountHealthResult> KeepAliveAccountAsync(
        string accountId,
        TimeSpan? proactiveSsoInterval = null,
        CancellationToken ct = default)
    {
        await _runMutex.WaitAsync(ct);
        try
        {
            var acc = _store.GetAccount(accountId);
            if (acc is null || !acc.IsLoggedIn)
                return new AccountHealthResult.Unhealthy("账号不存在或尚未授权登录");

            var initial = await CheckHealthLockedAsync(acc, ct);
            var now = _clock();
            if (!initial.IsHealthy)
            {
                if (!initial.IsNetwork)
                {
                    _store.UpdateAccountHealth(acc.Id, now.ToUnixTimeMilliseconds(), false, initial.Summary);
                }
                return initial;
            }

            var latest = _store.GetAccount(acc.Id) ?? acc;
            var intervalMs = (long)(proactiveSsoInterval ?? TimeSpan.FromMinutes(70)).TotalMilliseconds;
            var elapsed = now.ToUnixTimeMilliseconds() - latest.LastSsoTouchAt;
            if (latest.LastSsoTouchAt > 0 && elapsed < intervalMs)
            {
                var prevParts = latest.LastRefreshDiagnostic.Split(" | ", 2, StringSplitOptions.None);
                var prevSso = prevParts.Length == 2 ? prevParts[1] : latest.LastRefreshDiagnostic;
                var diag = !string.IsNullOrWhiteSpace(prevSso) && !prevSso.StartsWith("fdm探活", StringComparison.Ordinal)
                    ? $"fdm探活正常({WebView2CasAuth.DiagTime(now)}) | {prevSso}"
                    : $"fdm探活正常({WebView2CasAuth.DiagTime(now)})";
                _store.UpdateAccountHealth(latest.Id, now.ToUnixTimeMilliseconds(), true, initial.Summary, diag);
                return initial;
            }

            var refreshRes = await _refresher.RefreshAsync(latest.Id, latest.FdmCookieBundle, ct);
            switch (refreshRes)
            {
                case CasRefreshResult.Success ok:
                    _store.UpdateAccountCookies(
                        latest.Id,
                        ok.FdmCookieBundle,
                        ssoTouchAt: now.ToUnixTimeMilliseconds(),
                        diagnostic: $"主动双保活 · {ok.Trace}");
                    _store.UpdateAccountHealth(latest.Id, now.ToUnixTimeMilliseconds(), true, initial.Summary);
                    return initial;

                case CasRefreshResult.TransientFailure tf:
                    _store.UpdateAccountHealth(
                        latest.Id,
                        now.ToUnixTimeMilliseconds(),
                        true,
                        initial.Summary,
                        diagnostic: $"fdm 正常，主动续 SSO 暂缓({tf.Reason})");
                    return initial;

                case CasRefreshResult.SessionExpired exp:
                    var warn = new AccountHealthResult.Healthy("账号可用 · 建议抽空 vvsignin login 刷新授权");
                    _store.UpdateAccountHealth(
                        latest.Id,
                        now.ToUnixTimeMilliseconds(),
                        true,
                        warn.Summary,
                        diagnostic: $"fdm 仍可用，但 SSO 已要求重登({exp.Trace})");
                    return warn;

                default:
                    return initial;
            }
        }
        finally
        {
            _runMutex.Release();
        }
    }

    public async Task<SignRunOutcome> RunSignInSingleAsync(string accountId, string triggerSource, CancellationToken ct = default)
    {
        await _runMutex.WaitAsync(ct);
        try
        {
            var acc = _store.GetAccount(accountId);
            if (acc is null || !acc.IsLoggedIn)
            {
                return new SignRunOutcome.Failed("指定账号不存在或尚未授权，请先运行 vvsignin login", Retryable: false);
            }
            return await RunForAccountLockedAsync(acc, triggerSource, ct);
        }
        finally
        {
            _runMutex.Release();
        }
    }

    public async Task<BatchSignReport> RunSignInAllEnabledAsync(
        string triggerSource,
        bool skipAlreadySignedToday = false,
        CancellationToken ct = default)
    {
        await _runMutex.WaitAsync(ct);
        try
        {
            var enabled = _store.ListAccounts().Where(a => a.IsLoggedIn && a.AutoEnabled).ToList();
            if (enabled.Count == 0)
            {
                return new BatchSignReport(
                    [new AccountSignResult("", "系统", new SignRunOutcome.Failed("暂无已授权且启用的账号，请先执行 vvsignin login", Retryable: false))]);
            }

            var today = _clock().ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
            var results = new List<AccountSignResult>();
            var skipped = 0;

            foreach (var acc in enabled)
            {
                if (skipAlreadySignedToday && acc.LastSuccessDate == today)
                {
                    skipped++;
                    continue;
                }
                if (results.Count > 0)
                {
                    var gap = _interAccountDelayMs();
                    if (gap > 0) await Task.Delay(gap, ct);
                }
                var outcome = await RunForAccountLockedAsync(acc, triggerSource, ct);
                results.Add(new AccountSignResult(acc.Id, acc.DisplayName, outcome));
            }

            return new BatchSignReport(results, skipped);
        }
        finally
        {
            _runMutex.Release();
        }
    }

    private async Task<AccountHealthResult> CheckHealthLockedAsync(AccountProfile acc, CancellationToken ct)
    {
        using var api = _fdmFactory();
        try
        {
            await WithSessionRetryAsync(acc.Id, api, () => api.IntervalMonthsAsync(ct), ct);
            return new AccountHealthResult.Healthy();
        }
        catch (CasSessionExpiredException ex)
        {
            return new AccountHealthResult.NeedCasRelogin(ex.Message);
        }
        catch (HttpRequestException ex)
        {
            return new AccountHealthResult.Unhealthy($"网络波动或临时受阻：{ex.Message}", Network: true);
        }
        catch (TaskCanceledException)
        {
            return new AccountHealthResult.Unhealthy("请求超时，请检查网络连接", Network: true);
        }
        catch (Exception ex)
        {
            return new AccountHealthResult.Unhealthy($"{acc.DisplayName} 会话异常：{ex.Message}");
        }
    }

    private async Task<SignRunOutcome> RunForAccountLockedAsync(AccountProfile acc, string triggerSource, CancellationToken ct)
    {
        var startMs = _clock().ToUnixTimeMilliseconds();
        var lastTaskName = "";
        var lastLocSource = "";
        using var api = _fdmFactory();

        SignRunOutcome outcome;
        try
        {
            var cfg = _store.GetConfig();
            var tasks = await WithSessionRetryAsync(acc.Id, api, () => api.GetTodayTasksAsync(ct), ct);
            var now = _clock();
            var signable = tasks.Where(t => t.IsSignableAt(now))
                .DistinctBy(t => t.SignInstanceWid)
                .ToList();

            if (signable.Count == 0)
            {
                var signed = tasks.Where(t => t.Category == FdmCategory.Signed).ToList();
                if (signed.Count > 0)
                {
                    _store.MarkAccountSuccessDate(acc.Id, now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture), now.ToString("HH:mm", CultureInfo.InvariantCulture));
                    lastTaskName = string.Join("、", signed.Select(t => t.TaskName));
                    outcome = new SignRunOutcome.AlreadySigned(signed.Select(t => t.TaskName).ToList());
                }
                else
                {
                    var upcoming = tasks.Where(t => t.Category == FdmCategory.Unsigned).ToList();
                    var msg = upcoming.Count > 0
                        ? $"今日有待签任务，但当前未到时段（{upcoming[0].TimeRange}）"
                        : "今日暂无晚点名查寝任务";
                    outcome = new SignRunOutcome.NoActiveTask(msg);
                }
            }
            else
            {
                var signedNames = new List<string>();
                SignRunOutcome.ManualRequired? manualStop = null;

                foreach (var task in signable)
                {
                    lastTaskName = task.TaskName;
                    var detail = await WithSessionRetryAsync(acc.Id, api, () => api.GetDetailAsync(task.SignInstanceWid, task.SignWid, ct), ct);

                    if (detail.UnsupportedHint is not null)
                    {
                        manualStop = new SignRunOutcome.ManualRequired(task.TaskName, detail.UnsupportedHint);
                        break;
                    }

                    var needValidation = await WithSessionRetryAsync(acc.Id, api, () => api.CheckValidationAsync(ct), ct);
                    if (needValidation)
                    {
                        manualStop = new SignRunOutcome.ManualRequired(task.TaskName, "辅导猫触发滑块/点选风控验证，请前往企业微信手动完成");
                        break;
                    }

                    var loc = FenceLocationPicker.Pick(detail.Fences);
                    lastLocSource = loc.SourceLabel;

                    var photoUrl = "";
                    if (detail.IsPhoto)
                    {
                        var jpeg = TryPickFallbackPhoto(cfg.PhotoDir);
                        if (jpeg is null)
                        {
                            manualStop = new SignRunOutcome.ManualRequired(
                                task.TaskName,
                                "今日任务要求拍照，当前未配置 --photo-dir 宿舍兜底照片目录，请手动打卡");
                            break;
                        }
                        photoUrl = await WithSessionRetryAsync(acc.Id, api, () => api.UploadPhotoAsync(jpeg, ct), ct);
                    }

                    var wid = string.IsNullOrWhiteSpace(detail.SignInstanceWid) ? task.SignInstanceWid : detail.SignInstanceWid;
                    await SubmitSafelyAsync(acc.Id, api, wid, loc.Longitude, loc.Latitude, photoUrl, loc.Address, ct);
                    signedNames.Add(task.TaskName);
                }

                if (manualStop is not null)
                {
                    outcome = manualStop;
                }
                else
                {
                    var doneTime = _clock();
                    _store.MarkAccountSuccessDate(acc.Id, doneTime.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture), doneTime.ToString("HH:mm", CultureInfo.InvariantCulture));
                    outcome = new SignRunOutcome.Success(signedNames, lastLocSource);
                }
            }
        }
        catch (CasSessionExpiredException ex)
        {
            outcome = new SignRunOutcome.NeedCasRelogin(ex.Message);
        }
        catch (HttpRequestException ex)
        {
            outcome = new SignRunOutcome.Failed($"网络或续期临时波动：{ex.Message}", Retryable: true);
        }
        catch (TaskCanceledException)
        {
            outcome = new SignRunOutcome.Failed("请求超时，请稍后重试", Retryable: true);
        }
        catch (FdmException ex)
        {
            outcome = new SignRunOutcome.Failed(ex.Message, Retryable: ex.IsAuth);
        }
        catch (Exception ex)
        {
            outcome = new SignRunOutcome.Failed(ex.Message, Retryable: false);
        }

        var endMs = _clock().ToUnixTimeMilliseconds();
        _store.AppendHistory(new SignHistoryItem(
            Id: Guid.NewGuid().ToString("N")[..10],
            TimestampMillis: endMs,
            AccountId: acc.Id,
            AccountName: acc.DisplayName,
            TriggerSource: triggerSource,
            Status: outcome.Status,
            TaskName: lastTaskName,
            Summary: outcome.Summary,
            LocationSource: lastLocSource,
            DurationMs: Math.Max(0, endMs - startMs)));

        return outcome;
    }

    private async Task SubmitSafelyAsync(
        string accountId,
        FdmClient api,
        string wid,
        double lng,
        double lat,
        string photoUrl,
        string position,
        CancellationToken ct)
    {
        try
        {
            await WithSessionRetryAsync(accountId, api, async () =>
            {
                await api.SubmitSignAsync(wid, lng, lat, photoUrl, position, ct);
                return true;
            }, ct);
        }
        catch (HttpRequestException)
        {
            var verified = false;
            try
            {
                var tasks = await api.GetTodayTasksAsync(ct);
                verified = tasks.Any(t => t.SignInstanceWid == wid && t.Category == FdmCategory.Signed);
            }
            catch { }
            if (!verified) throw;
        }
    }

    private async Task<T> WithSessionRetryAsync<T>(
        string accountId,
        FdmClient api,
        Func<Task<T>> action,
        CancellationToken ct)
    {
        await EnsureSessionAsync(accountId, api, allowPersistedRestore: true, ct);
        try
        {
            var res = await action();
            SyncUpdatedCookies(accountId, api);
            return res;
        }
        catch (FdmException ex) when (ex.IsAuth)
        {
            api.ClearSession();
            await EnsureSessionAsync(accountId, api, allowPersistedRestore: false, ct);
            var res = await action();
            SyncUpdatedCookies(accountId, api);
            return res;
        }
    }

    private void SyncUpdatedCookies(string accountId, FdmClient api)
    {
        var exported = api.ExportCookieBundle();
        if (string.IsNullOrWhiteSpace(exported) || string.IsNullOrWhiteSpace(FdmClient.ExtractCookieValue(exported, "MOD_AUTH_CAS")))
            return;
        var cur = _store.GetAccount(accountId);
        if (cur is not null && !string.Equals(exported, cur.FdmCookieBundle, StringComparison.Ordinal))
        {
            _store.UpdateAccountCookies(accountId, exported);
        }
    }

    private async Task EnsureSessionAsync(string accountId, FdmClient api, bool allowPersistedRestore, CancellationToken ct)
    {
        if (api.HasSession()) return;
        var acc = _store.GetAccount(accountId) ?? throw new FdmException("账号不存在或未登录");
        if (!acc.IsLoggedIn) throw new FdmException("账号未登录");

        if (allowPersistedRestore && !string.IsNullOrWhiteSpace(acc.FdmCookieBundle))
        {
            api.RestoreCookies(acc.FdmCookieBundle);
            if (api.HasSession()) return;
        }

        var refresh = await _refresher.RefreshAsync(acc.Id, acc.FdmCookieBundle, ct);
        switch (refresh)
        {
            case CasRefreshResult.Success ok:
                api.RestoreCookies(ok.FdmCookieBundle);
                _store.UpdateAccountCookies(acc.Id, ok.FdmCookieBundle, ssoTouchAt: _clock().ToUnixTimeMilliseconds(), diagnostic: ok.Trace);
                break;

            case CasRefreshResult.SessionExpired exp:
                _store.UpdateAccountDiagnostic(acc.Id, exp.Trace);
                throw new CasSessionExpiredException($"{acc.DisplayName} 的 CAS 会话已过期，请运行 vvsignin login --account {acc.Id} 刷新授权");

            case CasRefreshResult.TransientFailure tf:
                _store.UpdateAccountDiagnostic(acc.Id, tf.Trace);
                throw new HttpRequestException($"CAS 自动续期临时受阻：{tf.Reason}");
        }
    }

    private static byte[]? TryPickFallbackPhoto(string photoDir)
    {
        if (string.IsNullOrWhiteSpace(photoDir) || !Directory.Exists(photoDir)) return null;
        var files = Directory.EnumerateFiles(photoDir)
            .Where(f => f.EndsWith(".jpg", StringComparison.OrdinalIgnoreCase) ||
                        f.EndsWith(".jpeg", StringComparison.OrdinalIgnoreCase) ||
                        f.EndsWith(".png", StringComparison.OrdinalIgnoreCase))
            .ToList();
        if (files.Count == 0) return null;
        var picked = files[Random.Shared.Next(files.Count)];
        return File.ReadAllBytes(picked);
    }
}

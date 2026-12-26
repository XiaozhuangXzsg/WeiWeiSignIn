using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;
using WeiWeiSignIn.Win.Core;
using Xunit;

namespace WeiWeiSignIn.Win.Tests;

public sealed class FdmClientAndEngineTests
{
    private sealed class MockFdmServer : IDisposable
    {
        private readonly HttpListener _listener = new();
        private readonly CancellationTokenSource _cts = new();
        private readonly Task _loop;
        public string BaseUrl { get; }

        public MockFdmServer(Func<HttpListenerRequest, string, (int Status, string Body, string? SetCookie)> handler)
        {
            var port = GetFreePort();
            BaseUrl = $"http://127.0.0.1:{port}/wec-counselor-attendance-apps";
            _listener.Prefixes.Add($"http://127.0.0.1:{port}/");
            _listener.Start();
            _loop = Task.Run(async () =>
            {
                while (!_cts.IsCancellationRequested)
                {
                    HttpListenerContext ctx;
                    try { ctx = await _listener.GetContextAsync(); }
                    catch { break; }

                    try
                    {
                        using var reader = new StreamReader(ctx.Request.InputStream, Encoding.UTF8);
                        var reqBody = await reader.ReadToEndAsync();
                        var (status, respBody, setCookie) = handler(ctx.Request, reqBody);
                        ctx.Response.StatusCode = status;
                        ctx.Response.ContentType = "application/json; charset=utf-8";
                        if (!string.IsNullOrEmpty(setCookie))
                            ctx.Response.Headers.Add("Set-Cookie", setCookie);
                        var bytes = Encoding.UTF8.GetBytes(respBody);
                        await ctx.Response.OutputStream.WriteAsync(bytes);
                        ctx.Response.Close();
                    }
                    catch
                    {
                        try { ctx.Response.Abort(); } catch { }
                    }
                }
            });
        }

        private static int GetFreePort()
        {
            var l = new TcpListener(IPAddress.Loopback, 0);
            l.Start();
            var port = ((IPEndPoint)l.LocalEndpoint).Port;
            l.Stop();
            return port;
        }

        public void Dispose()
        {
            _cts.Cancel();
            try { _listener.Stop(); _listener.Close(); } catch { }
            try { _loop.Wait(500); } catch { }
            _cts.Dispose();
        }
    }

    private sealed class FakeRefresher(Func<string, string, CasRefreshResult> fn) : ICasSessionRefresher
    {
        public int Calls { get; private set; }
        public Task<CasRefreshResult> RefreshAsync(string accountId, string expiredModAuthCas, CancellationToken ct = default)
        {
            Calls++;
            return Task.FromResult(fn(accountId, expiredModAuthCas));
        }
    }

    private static DpapiStore CreateTempStore(out string dir)
    {
        dir = Path.Combine(Path.GetTempPath(), "vvsignin_test_" + Guid.NewGuid().ToString("N"));
        return new DpapiStore(dir);
    }

    [Fact]
    public async Task FullSignInFlowSubmitsFenceCoordinateAndRollsCookies()
    {
        var today = DateTimeOffset.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var submitCount = 0;
        var lastSubmittedBody = "";

        using var server = new MockFdmServer((req, body) =>
        {
            var p = req.Url?.AbsolutePath ?? "";
            var cookie = req.Headers["Cookie"] ?? "";
            if (!cookie.Contains("MOD_AUTH_CAS=valid-1"))
                return (200, """{"code":"0","datas":{"WEC-HASLOGIN":false}}""", null);

            if (p.EndsWith("/getStuAttendacesInOneDay"))
            {
                return (200,
                    """{"code":"0","datas":{"signedTasks":[],"unSignedTasks":[{"stuSignWid":"1","signInstanceWid":"ins-1","signWid":"sw-1","taskName":"本科生晚点名","senderUserName":"辅导员","singleTaskBeginTime":"TODAY 00:00","singleTaskEndTime":"TODAY 23:59","rateSignDate":"TODAY","late":"0"}]}}""".Replace("TODAY", today),
                    "_WEU=rolled-weu; Path=/");
            }
            if (p.EndsWith("/detailSignInstance"))
            {
                return (200,
                    """{"code":"0","datas":{"signMode":1,"isPhoto":0,"signInstanceWid":"ins-1","taskName":"本科生晚点名","signPlaceSelected":[{"address":"兰大榆中校区","longitude":"104.1563","latitude":"35.9432","radius":"150"}]}}""",
                    null);
            }
            if (p.EndsWith("/checkValidation"))
                return (200, """{"code":"0","datas":{"validation":false}}""", null);

            if (p.EndsWith("/submitSign"))
            {
                submitCount++;
                lastSubmittedBody = body;
                return (200, """{"code":"0","message":"SUCCESS"}""", null);
            }
            return (404, "{}", null);
        });

        var store = CreateTempStore(out var dir);
        try
        {
            store.UpsertAccount(new AccountProfile
            {
                Id = "acc-1",
                StudentName = "测试同学",
                FdmCookieBundle = "MOD_AUTH_CAS=valid-1",
            });

            var engine = new SignInEngine(
                store,
                new FakeRefresher((_, _) => new CasRefreshResult.SessionExpired("unused")),
                fdmFactory: () => new FdmClient(server.BaseUrl),
                interAccountDelayMs: () => 0);

            var report = await engine.RunSignInAllEnabledAsync("单测");
            Assert.Equal(0, report.ExitCode);
            Assert.Equal(SignLogStatus.Success, report.OverallStatus);
            Assert.Equal(1, submitCount);
            Assert.Contains("ins-1", lastSubmittedBody);
            Assert.Contains("_WEU=rolled-weu", store.GetAccount("acc-1")!.FdmCookieBundle);
            Assert.Equal(today, store.GetAccount("acc-1")!.LastSuccessDate);
            Assert.Single(store.ListHistory());
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
        }
    }

    [Fact]
    public async Task MultiAccountIsolationAndValidationChallengeDoesNotBlockSecondAccount()
    {
        var today = DateTimeOffset.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var submittedCookies = new List<string>();

        using var server = new MockFdmServer((req, _) =>
        {
            var p = req.Url?.AbsolutePath ?? "";
            var cookie = req.Headers["Cookie"] ?? "";
            if (p.EndsWith("/getStuAttendacesInOneDay"))
            {
                return (200,
                    """{"code":"0","datas":{"signedTasks":[],"unSignedTasks":[{"stuSignWid":"1","signInstanceWid":"ins-m","signWid":"sw-m","taskName":"晚点名","senderUserName":"老师","singleTaskBeginTime":"TODAY 00:00","singleTaskEndTime":"TODAY 23:59","rateSignDate":"TODAY","late":"0"}]}}""".Replace("TODAY", today),
                    null);
            }
            if (p.EndsWith("/detailSignInstance"))
            {
                return (200,
                    """{"code":"0","datas":{"signMode":1,"isPhoto":0,"signInstanceWid":"ins-m","taskName":"晚点名","signPlaceSelected":[{"address":"宿舍","longitude":"104.1563","latitude":"35.9432","radius":"120"}]}}""",
                    null);
            }
            if (p.EndsWith("/checkValidation"))
            {
                // 账号1触发风控，账号2放行
                var blocked = cookie.Contains("MOD_AUTH_CAS=token-a");
                return (200, blocked ? """{"code":"0","datas":{"validation":true}}""" : """{"code":"0","datas":{"validation":false}}""", null);
            }
            if (p.EndsWith("/submitSign"))
            {
                submittedCookies.Add(cookie);
                return (200, """{"code":"0","message":"SUCCESS"}""", null);
            }
            return (404, "{}", null);
        });

        var store = CreateTempStore(out var dir);
        try
        {
            store.UpsertAccount(new AccountProfile { Id = "a", StudentName = "甲", FdmCookieBundle = "MOD_AUTH_CAS=token-a" });
            store.UpsertAccount(new AccountProfile { Id = "b", StudentName = "乙", FdmCookieBundle = "MOD_AUTH_CAS=token-b" });

            var engine = new SignInEngine(
                store,
                new FakeRefresher((_, _) => new CasRefreshResult.SessionExpired("unused")),
                fdmFactory: () => new FdmClient(server.BaseUrl),
                interAccountDelayMs: () => 0);

            var report = await engine.RunSignInAllEnabledAsync("多号单测");
            Assert.Equal(2, report.Items.Count);
            Assert.Equal(SignLogStatus.ManualRequired, report.Items[0].Outcome.Status);
            Assert.Equal(SignLogStatus.Success, report.Items[1].Outcome.Status);
            Assert.Equal(2, report.ExitCode);
            Assert.Single(submittedCookies);
            Assert.Contains("MOD_AUTH_CAS=token-b", submittedCookies[0]);
            Assert.DoesNotContain("token-a", submittedCookies[0]);
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
        }
    }

    [Fact]
    public async Task TransientRefreshFailureDoesNotFalseAlertAndProactiveKeepAlivePreservesHealth()
    {
        var serverHealthy = false;
        using var server = new MockFdmServer((req, _) =>
        {
            var cookie = req.Headers["Cookie"] ?? "";
            if (serverHealthy && cookie.Contains("MOD_AUTH_CAS=alive-ok"))
                return (200, """{"code":"0","datas":{"rows":[{"month":"2026-12"}]}}""", null);
            return (200, """{"code":"0","datas":{"WEC-HASLOGIN":false}}""", null);
        });

        var store = CreateTempStore(out var dir);
        try
        {
            var baseNow = new DateTimeOffset(2026, 12, 21, 14, 0, 0, TimeSpan.FromHours(8));
            store.UpsertAccount(new AccountProfile
            {
                Id = "acc-t",
                StudentName = "保活测试",
                FdmCookieBundle = "MOD_AUTH_CAS=stale",
                LastSsoTouchAt = baseNow.ToUnixTimeMilliseconds(),
            });

            var timeoutRefresher = new FakeRefresher((_, _) =>
                new CasRefreshResult.TransientFailure("等待跳转超时(25s)", "12-21 19:00 超时"));

            var engine = new SignInEngine(
                store,
                timeoutRefresher,
                fdmFactory: () => new FdmClient(server.BaseUrl),
                clock: () => baseNow.AddHours(5),
                interAccountDelayMs: () => 0);

            // 1. 失效后遇临时超时 -> 归类为可重试网络波动，不误报 NeedCasRelogin
            var h1 = await engine.KeepAliveAccountAsync("acc-t");
            Assert.False(h1.IsHealthy);
            Assert.True(h1.IsNetwork);
            Assert.IsNotType<AccountHealthResult.NeedCasRelogin>(h1);

            // 2. fdm 健康时触发 4h 主动 SSO 轻触，若轻触临时超时 -> 仍保持 Healthy 不降级
            serverHealthy = true;
            store.UpdateAccountCookies("acc-t", "MOD_AUTH_CAS=alive-ok");
            var h2 = await engine.KeepAliveAccountAsync("acc-t");
            Assert.True(h2.IsHealthy);
            Assert.Equal(2, timeoutRefresher.Calls);
            Assert.Contains("主动续 SSO 暂缓", store.GetAccount("acc-t")!.LastRefreshDiagnostic);
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
        }
    }
}

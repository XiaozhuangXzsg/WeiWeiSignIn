using WeiWeiSignIn.Win.Core;
using Xunit;

namespace WeiWeiSignIn.Win.Tests;

public sealed class CliParserAndStoreTests
{
    [Fact]
    public void DpapiStoreEncryptsAndRoundTripsAccountsAndConfig()
    {
        var dir = Path.Combine(Path.GetTempPath(), "vvsignin_dpapi_" + Guid.NewGuid().ToString("N"));
        try
        {
            var store = new DpapiStore(dir);
            var acc = new AccountProfile
            {
                Id = "u1",
                StudentName = "张三",
                FdmCookieBundle = "MOD_AUTH_CAS=secret-val-123; _WEU=xyz",
            };
            store.UpsertAccount(acc);
            store.SaveConfig(new AppConfig
            {
                ScheduleHour = 21,
                ScheduleMinute = 5,
                WebhookType = WebhookType.PushPlus,
                WebhookTarget = "my-secret-token",
            });

            // 磁盘原始密文绝不能包含明文 Cookie 或 Token
            var rawAccBytes = File.ReadAllText(Path.Combine(dir, "accounts.dpapi"));
            var rawCfgBytes = File.ReadAllText(Path.Combine(dir, "config.dpapi"));
            Assert.DoesNotContain("secret-val-123", rawAccBytes);
            Assert.DoesNotContain("my-secret-token", rawCfgBytes);

            var loaded = store.GetAccount("u1");
            Assert.NotNull(loaded);
            Assert.Equal("张三", loaded!.StudentName);
            Assert.Equal("MOD_AUTH_CAS=secret-val-123; _WEU=xyz", loaded.FdmCookieBundle);

            var cfg = store.GetConfig();
            Assert.Equal(WebhookType.PushPlus, cfg.WebhookType);
            Assert.Equal("my-secret-token", cfg.WebhookTarget);
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
        }
    }

    [Fact]
    public void CliOptionsParsesCommandsAndFlags()
    {
        var opts = CliOptions.Parse(["signin", "--fallback", "--account", "a1", "--source=任务计划", "--json", "--data-dir", @"D:\tmp"]);
        Assert.Equal("signin", opts.Command);
        Assert.True(opts.HasFlag("--fallback"));
        Assert.True(opts.JsonOutput);
        Assert.Equal("a1", opts.GetValue("--account"));
        Assert.Equal("任务计划", opts.GetValue("--source"));
        Assert.Equal(@"D:\tmp", opts.DataDir);
    }

    [Fact]
    public void TaskSchedulerXmlContainsStartWhenAvailableAndInterval()
    {
        var xml = WindowsScheduler.BuildDailyTaskXml(
            description: "测试保活",
            startBoundary: "2026-12-21T21:05:00",
            exePath: @"D:\Codex\VV签到\windows\publish\vvsignin.exe",
            arguments: "keepalive",
            requireNetwork: true,
            repeatMinutes: 45);

        Assert.Contains("<StartWhenAvailable>true</StartWhenAvailable>", xml);
        Assert.Contains("<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>", xml);
        Assert.Contains("<Interval>PT45M</Interval>", xml);
        Assert.Contains("<RunOnlyIfNetworkAvailable>true</RunOnlyIfNetworkAvailable>", xml);
        Assert.Contains("<Hidden>true</Hidden>", xml);
    }

    [Fact]
    public void SemverCompareWorks()
    {
        Assert.True(UpdateChecker.CompareSemver("2.2.0", "2.1.2") > 0);
        Assert.True(UpdateChecker.CompareSemver("2.1.2", "2.1.2") == 0);
        Assert.True(UpdateChecker.CompareSemver("2.1.1", "2.1.2") < 0);
    }
}

using System.Drawing;
using System.Globalization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace WeiWeiSignIn.Win.Core;

public interface ICasSessionRefresher
{
    Task<CasRefreshResult> RefreshAsync(string accountId, string expiredModAuthCas, CancellationToken ct = default);
}

public sealed record InteractiveLoginResult(
    bool Succeeded,
    string FdmCookieBundle,
    string DiagnosticSummary,
    string ErrorMessage = ""
);

/// <summary>
/// 基于系统内置 Microsoft Edge WebView2 的零冲突 CAS 认证与后台无头续期器：
/// - 每个账号独占独立物理目录 profiles/&lt;accountId&gt;/，天然保留完整原生 HttpOnly Cookie 与瑞数 localStorage；
/// - 交互登录时自动注入微信 UA 与 sso.lzu.edu.cn 二次认证弹窗高度修复脚本，登录成功后自动关闭窗口；
/// - 后台续期时仅精准删除 fdm.lzu.edu.cn 旧 Cookie，保留 sso.lzu.edu.cn 原生环境，通过 1.5s 只读 DOM 探测区分真过期与临时超时。
/// </summary>
public sealed class WebView2CasAuth(DpapiStore store) : ICasSessionRefresher
{
    private const int HeadlessTimeoutMs = 25_000;
    private const int LoginFormProbeDelayMs = 1_500;

    private const string LzuSsoModalFixJs = """
        (function() {
          if (window.__vvCasModalFixInstalled) {
            if (typeof window.__vvApplyCasModalFix === 'function') window.__vvApplyCasModalFix();
            return;
          }
          window.__vvCasModalFixInstalled = true;
          var applying = false;
          function applyFix() {
            if (applying) return;
            applying = true;
            try {
              var vh = Math.max(window.innerHeight || 640, 480);
              var m1 = Math.round(vh * 0.86) + 'px';
              var m2 = Math.round(vh * 0.80) + 'px';
              var pop = document.getElementById('layer-pop');
              var zoom = document.getElementById('layer-pop-zoom');
              var cnt = document.getElementById('layer-content');
              if (pop) {
                pop.style.setProperty('height', 'auto', 'important');
                pop.style.setProperty('max-height', m1, 'important');
                pop.style.setProperty('width', 'calc(100vw - 32px)', 'important');
                pop.style.setProperty('max-width', '390px', 'important');
                pop.style.setProperty('top', '50%', 'important');
                pop.style.setProperty('left', '50%', 'important');
                pop.style.setProperty('transform', 'translate(-50%, -50%)', 'important');
                pop.style.setProperty('overflow', 'visible', 'important');
                pop.style.setProperty('border-radius', '14px', 'important');
              }
              if (zoom) {
                zoom.style.setProperty('height', 'auto', 'important');
                zoom.style.setProperty('max-height', m1, 'important');
                zoom.style.setProperty('overflow', 'visible', 'important');
              }
              if (cnt) {
                cnt.style.setProperty('height', 'auto', 'important');
                cnt.style.setProperty('max-height', m2, 'important');
                cnt.style.setProperty('overflow-y', 'auto', 'important');
              }
            } finally { applying = false; }
          }
          window.__vvApplyCasModalFix = applyFix;
          applyFix();
          var target = document.body || document.documentElement;
          if (target && typeof MutationObserver !== 'undefined') {
            new MutationObserver(function() { applyFix(); }).observe(target, {
              childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class']
            });
          }
          window.addEventListener('resize', applyFix);
        })();
        """;

    private readonly SemaphoreSlim _mutex = new(1, 1);

    public async Task<InteractiveLoginResult> InteractiveLoginAsync(
        string accountId,
        string windowTitle = "薇薇签到 · 兰大官方零冲突 CAS 认证",
        bool clearFdmFirst = true)
    {
        await _mutex.WaitAsync();
        try
        {
            var profileDir = store.GetProfileDir(accountId);
            return await RunOnStaThreadAsync(() => ShowLoginForm(profileDir, windowTitle, clearFdmFirst));
        }
        finally
        {
            _mutex.Release();
        }
    }

    public async Task<CasRefreshResult> RefreshAsync(string accountId, string expiredModAuthCas, CancellationToken ct = default)
    {
        await _mutex.WaitAsync(ct);
        try
        {
            var profileDir = store.GetProfileDir(accountId);
            var expiredPure = FdmClient.ExtractModAuthCas(expiredModAuthCas);
            return await RunOnStaThreadAsync(() => RunHeadlessRefresh(profileDir, expiredPure));
        }
        finally
        {
            _mutex.Release();
        }
    }

    private static InteractiveLoginResult ShowLoginForm(string profileDir, string title, bool clearFdmFirst)
    {
        InteractiveLoginResult result = new(false, "", "", "用户已取消登录");

        using var form = new Form
        {
            Text = title,
            Width = 460,
            Height = 760,
            StartPosition = FormStartPosition.CenterScreen,
            MinimizeBox = true,
            MaximizeBox = true,
            TopMost = false,
        };

        var tipLabel = new Label
        {
            Dock = DockStyle.Top,
            Height = 32,
            Text = " 正在加载兰州大学官方统一身份认证页（登录完成后自动关闭窗口）...",
            TextAlign = ContentAlignment.MiddleLeft,
            BackColor = Color.FromArgb(242, 247, 250),
            ForeColor = Color.FromArgb(30, 80, 95),
        };
        var webView = new WebView2 { Dock = DockStyle.Fill };
        form.Controls.Add(webView);
        form.Controls.Add(tipLabel);

        var captured = false;

        async Task TryCaptureAsync(string? url)
        {
            if (captured || webView.CoreWebView2 is null) return;
            var onFdm = url is not null &&
                        url.Contains("fdm.lzu.edu.cn", StringComparison.OrdinalIgnoreCase) &&
                        !url.Contains("/iap/login", StringComparison.OrdinalIgnoreCase) &&
                        !url.Contains("sso.lzu.edu.cn", StringComparison.OrdinalIgnoreCase);
            if (!onFdm) return;

            var fdmBundle = await CollectCookieBundleAsync(webView.CoreWebView2.CookieManager, "https://fdm.lzu.edu.cn");
            var mod = FdmClient.ExtractCookieValue(fdmBundle, "MOD_AUTH_CAS");
            if (string.IsNullOrWhiteSpace(mod)) return;

            var ssoCookies = await webView.CoreWebView2.CookieManager.GetCookiesAsync("https://sso.lzu.edu.cn");
            var fdmKeys = FdmClient.ParseCookiePairs(fdmBundle).Keys;
            var diag = $"{DiagTime()} 官方登录成功 · fdm={string.Join(",", fdmKeys)} · sso={ssoCookies.Count}项";

            captured = true;
            result = new InteractiveLoginResult(true, fdmBundle, diag);
            form.BeginInvoke(form.Close);
        }

        form.Shown += async (_, _) =>
        {
            try
            {
                var env = await CoreWebView2Environment.CreateAsync(userDataFolder: profileDir);
                await webView.EnsureCoreWebView2Async(env);
                webView.CoreWebView2.Settings.UserAgent = FdmClient.WeChatUserAgent;
                webView.CoreWebView2.Settings.AreDevToolsEnabled = false;

                if (clearFdmFirst)
                {
                    await DeleteHostCookiesAsync(webView.CoreWebView2.CookieManager, "https://fdm.lzu.edu.cn");
                }

                webView.CoreWebView2.NavigationStarting += async (_, e) =>
                {
                    if (e.Uri.Contains("sso.lzu.edu.cn", StringComparison.OrdinalIgnoreCase))
                        tipLabel.Text = " 请在下方兰大官方页面输入学号、密码与验证码（不影响官方兰大 App）";
                    else if (e.Uri.Contains("fdm.lzu.edu.cn", StringComparison.OrdinalIgnoreCase))
                        tipLabel.Text = " 正在同步辅导猫会话，请稍候...";
                    await TryCaptureAsync(e.Uri);
                };

                webView.CoreWebView2.SourceChanged += async (_, _) =>
                {
                    await TryCaptureAsync(webView.CoreWebView2.Source);
                };

                webView.CoreWebView2.NavigationCompleted += async (_, _) =>
                {
                    var curUrl = webView.CoreWebView2.Source;
                    if (curUrl.Contains("sso.lzu.edu.cn", StringComparison.OrdinalIgnoreCase))
                    {
                        try { await webView.CoreWebView2.ExecuteScriptAsync(LzuSsoModalFixJs); } catch { }
                    }
                    await TryCaptureAsync(curUrl);
                };

                webView.CoreWebView2.Navigate(FdmClient.DefaultEntry);
            }
            catch (Exception ex)
            {
                result = new InteractiveLoginResult(false, "", "", $"初始化 Edge WebView2 失败：{ex.Message}");
                form.BeginInvoke(form.Close);
            }
        };

        Application.Run(form);
        return result;
    }

    private static CasRefreshResult RunHeadlessRefresh(string profileDir, string expiredPureMod)
    {
        CasRefreshResult? finalResult = null;
        var lastUrlDesc = "init";
        var lastErrorDesc = "";

        using var form = new Form
        {
            ShowInTaskbar = false,
            FormBorderStyle = FormBorderStyle.None,
            StartPosition = FormStartPosition.Manual,
            Location = new Point(-32000, -32000),
            Size = new Size(1080, 1920),
            Opacity = 0,
        };

        var webView = new WebView2 { Dock = DockStyle.Fill };
        form.Controls.Add(webView);

        using var timeoutTimer = new System.Windows.Forms.Timer { Interval = HeadlessTimeoutMs };
        using var probeTimer = new System.Windows.Forms.Timer { Interval = LoginFormProbeDelayMs };

        void Complete(CasRefreshResult res)
        {
            if (finalResult is not null) return;
            finalResult = res;
            timeoutTimer.Stop();
            probeTimer.Stop();
            if (!form.IsDisposed) form.BeginInvoke(form.Close);
        }

        timeoutTimer.Tick += (_, _) =>
        {
            var reason = string.IsNullOrWhiteSpace(lastErrorDesc)
                ? $"等待跳转超时({HeadlessTimeoutMs / 1000}s)"
                : $"页面加载受阻({lastErrorDesc})";
            Complete(new CasRefreshResult.TransientFailure(reason, $"{DiagTime()} WebView2 无头 {reason} · 停留={lastUrlDesc}"));
        };

        probeTimer.Tick += async (_, _) =>
        {
            probeTimer.Stop();
            if (finalResult is not null || webView.CoreWebView2 is null) return;
            var cur = webView.CoreWebView2.Source;
            if (!cur.Contains("sso.lzu.edu.cn", StringComparison.OrdinalIgnoreCase)) return;

            try
            {
                var js = """
                    (function(){
                      var pwd = document.querySelector('input[type="password"]');
                      return pwd ? "HAS_LOGIN_FORM" : "NO_FORM";
                    })()
                    """;
                var raw = await webView.CoreWebView2.ExecuteScriptAsync(js);
                if (raw.Contains("HAS_LOGIN_FORM", StringComparison.Ordinal))
                {
                    var ssoCookies = await webView.CoreWebView2.CookieManager.GetCookiesAsync("https://sso.lzu.edu.cn");
                    var keys = string.Join(",", ssoCookies.Select(c => c.Name).Distinct());
                    Complete(new CasRefreshResult.SessionExpired(
                        $"{DiagTime()} 服务端返回登录页({lastUrlDesc}) · ssoKeys={keys}"));
                }
            }
            catch
            {
                // 忽略脚本探测瞬时异常，交给超时统一判 TransientFailure
            }
        };

        async Task TryCaptureAsync(string? url)
        {
            if (finalResult is not null || webView.CoreWebView2 is null) return;
            var onFdm = url is not null &&
                        url.Contains("fdm.lzu.edu.cn", StringComparison.OrdinalIgnoreCase) &&
                        !url.Contains("/iap/login", StringComparison.OrdinalIgnoreCase) &&
                        !url.Contains("sso.lzu.edu.cn", StringComparison.OrdinalIgnoreCase);
            if (!onFdm) return;

            var fdmBundle = await CollectCookieBundleAsync(webView.CoreWebView2.CookieManager, "https://fdm.lzu.edu.cn");
            var mod = FdmClient.ExtractCookieValue(fdmBundle, "MOD_AUTH_CAS");
            var isFresh = !string.IsNullOrWhiteSpace(mod) &&
                          (string.IsNullOrWhiteSpace(expiredPureMod) || !string.Equals(mod, expiredPureMod, StringComparison.Ordinal));
            if (!isFresh) return;

            var ssoCookies = await webView.CoreWebView2.CookieManager.GetCookiesAsync("https://sso.lzu.edu.cn");
            var fdmKeys = FdmClient.ParseCookiePairs(fdmBundle).Keys;
            Complete(new CasRefreshResult.Success(
                fdmBundle,
                $"{DiagTime()} 原生目录续期成功 · fdm={string.Join(",", fdmKeys)} · sso={ssoCookies.Count}项"));
        }

        form.Shown += async (_, _) =>
        {
            timeoutTimer.Start();
            try
            {
                var env = await CoreWebView2Environment.CreateAsync(userDataFolder: profileDir);
                await webView.EnsureCoreWebView2Async(env);
                webView.CoreWebView2.Settings.UserAgent = FdmClient.WeChatUserAgent;
                webView.CoreWebView2.Settings.AreDefaultScriptDialogsEnabled = false;

                // 仅精准清空 fdm.lzu.edu.cn 旧会话 Cookie，100% 保留 sso.lzu.edu.cn 原生 Cookie 与瑞数状态
                await DeleteHostCookiesAsync(webView.CoreWebView2.CookieManager, "https://fdm.lzu.edu.cn");

                webView.CoreWebView2.NavigationStarting += async (_, e) =>
                {
                    probeTimer.Stop();
                    if (Uri.TryCreate(e.Uri, UriKind.Absolute, out var u))
                        lastUrlDesc = $"{u.Host}{u.AbsolutePath}";
                    await TryCaptureAsync(e.Uri);
                };

                webView.CoreWebView2.SourceChanged += async (_, _) =>
                {
                    await TryCaptureAsync(webView.CoreWebView2.Source);
                };

                webView.CoreWebView2.NavigationCompleted += async (_, e) =>
                {
                    if (!e.IsSuccess)
                    {
                        lastErrorDesc = e.WebErrorStatus.ToString();
                    }
                    var curUrl = webView.CoreWebView2.Source;
                    await TryCaptureAsync(curUrl);
                    if (finalResult is null && curUrl.Contains("sso.lzu.edu.cn", StringComparison.OrdinalIgnoreCase))
                    {
                        probeTimer.Stop();
                        probeTimer.Start();
                    }
                };

                webView.CoreWebView2.Navigate(FdmClient.DefaultEntry);
            }
            catch (Exception ex)
            {
                Complete(new CasRefreshResult.TransientFailure(
                    "无头 WebView2 初始化异常",
                    $"{DiagTime()} 初始化异常({ex.GetType().Name})"));
            }
        };

        Application.Run(form);
        return finalResult ?? new CasRefreshResult.TransientFailure("续期被中断", $"{DiagTime()} 续期被中断");
    }

    private static async Task<string> CollectCookieBundleAsync(CoreWebView2CookieManager cm, string uri)
    {
        var cookies = await cm.GetCookiesAsync(uri);
        var map = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var c in cookies)
        {
            if (!string.IsNullOrWhiteSpace(c.Name) && !string.IsNullOrWhiteSpace(c.Value))
            {
                map[c.Name] = c.Value;
            }
        }
        return string.Join("; ", map.Select(kv => $"{kv.Key}={kv.Value}"));
    }

    private static async Task DeleteHostCookiesAsync(CoreWebView2CookieManager cm, string uri)
    {
        var cookies = await cm.GetCookiesAsync(uri);
        foreach (var c in cookies)
        {
            cm.DeleteCookie(c);
        }
    }

    private static Task<T> RunOnStaThreadAsync<T>(Func<T> func)
    {
        var tcs = new TaskCompletionSource<T>(TaskCreationOptions.RunContinuationsAsynchronously);
        var thread = new Thread(() =>
        {
            try
            {
                Application.SetHighDpiMode(HighDpiMode.SystemAware);
                tcs.SetResult(func());
            }
            catch (Exception ex)
            {
                tcs.SetException(ex);
            }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.IsBackground = true;
        thread.Start();
        return tcs.Task;
    }

    public static string DiagTime(DateTimeOffset? now = null) =>
        (now ?? DateTimeOffset.Now).ToString("MM-dd HH:mm", CultureInfo.InvariantCulture);
}

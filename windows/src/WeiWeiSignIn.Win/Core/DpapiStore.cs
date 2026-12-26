using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace WeiWeiSignIn.Win.Core;

public interface IAccountStore
{
    string DataDir { get; }
    IReadOnlyList<AccountProfile> ListAccounts();
    AccountProfile? GetAccount(string id);
    void UpsertAccount(AccountProfile account);
    bool RemoveAccount(string id);
    void UpdateAccountCookies(string id, string fdmCookieBundle, long? ssoTouchAt = null, string? diagnostic = null, string? studentName = null);
    void UpdateAccountHealth(string id, long checkedAt, bool isHealthy, string summary, string? diagnostic = null);
    void UpdateAccountDiagnostic(string id, string diagnostic, long? ssoTouchAt = null);
    void MarkAccountSuccessDate(string id, string yyyyMmDd, string hhMm);
    AppConfig GetConfig();
    void SaveConfig(AppConfig config);
    IReadOnlyList<SignHistoryItem> ListHistory(int limit = 20);
    void AppendHistory(SignHistoryItem item);
}

/// <summary>
/// Windows DPAPI (CurrentUser) 硬件级本机用户加密存储：
/// - 敏感档案（Cookie 包、Webhook Target）全部经 ProtectedData 加密落盘，换 Windows 用户/换电脑无法解密；
/// - 采用临时文件原子替换写盘，避免断电或并发导致文件损坏。
/// </summary>
public sealed class DpapiStore : IAccountStore
{
    private const int MaxHistory = 100;
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("WeiWeiSignIn.Win.DPAPI.v1");
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        WriteIndented = true,
        PropertyNameCaseInsensitive = true,
    };

    private readonly object _lock = new();
    private readonly string _accountsFile;
    private readonly string _configFile;
    private readonly string _historyFile;

    public string DataDir { get; }

    public DpapiStore(string? customDataDir = null)
    {
        DataDir = string.IsNullOrWhiteSpace(customDataDir)
            ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "WeiWeiSignIn")
            : Path.GetFullPath(customDataDir);
        Directory.CreateDirectory(DataDir);
        _accountsFile = Path.Combine(DataDir, "accounts.dpapi");
        _configFile = Path.Combine(DataDir, "config.dpapi");
        _historyFile = Path.Combine(DataDir, "history.json");
    }

    public string GetProfileDir(string accountId)
    {
        var safeId = string.Concat(accountId.Where(c => char.IsLetterOrDigit(c) || c == '-' || c == '_'));
        if (string.IsNullOrWhiteSpace(safeId)) safeId = "default";
        var dir = Path.Combine(DataDir, "profiles", safeId);
        Directory.CreateDirectory(dir);
        return dir;
    }

    public IReadOnlyList<AccountProfile> ListAccounts()
    {
        lock (_lock)
        {
            return ReadEncrypted<List<AccountProfile>>(_accountsFile) ?? [];
        }
    }

    public AccountProfile? GetAccount(string id)
    {
        lock (_lock)
        {
            return ListAccounts().FirstOrDefault(a => string.Equals(a.Id, id, StringComparison.OrdinalIgnoreCase));
        }
    }

    public void UpsertAccount(AccountProfile account)
    {
        lock (_lock)
        {
            var list = ReadEncrypted<List<AccountProfile>>(_accountsFile) ?? [];
            var idx = list.FindIndex(a => string.Equals(a.Id, account.Id, StringComparison.OrdinalIgnoreCase));
            if (idx >= 0) list[idx] = account;
            else list.Add(account);
            WriteEncrypted(_accountsFile, list);
        }
    }

    public bool RemoveAccount(string id)
    {
        lock (_lock)
        {
            var list = ReadEncrypted<List<AccountProfile>>(_accountsFile) ?? [];
            var removed = list.RemoveAll(a => string.Equals(a.Id, id, StringComparison.OrdinalIgnoreCase)) > 0;
            if (removed)
            {
                WriteEncrypted(_accountsFile, list);
                try
                {
                    var profileDir = Path.Combine(DataDir, "profiles", id);
                    if (Directory.Exists(profileDir)) Directory.Delete(profileDir, recursive: true);
                }
                catch
                {
                    // Profile 清理失败不影响主流程
                }
            }
            return removed;
        }
    }

    public void UpdateAccountCookies(string id, string fdmCookieBundle, long? ssoTouchAt = null, string? diagnostic = null, string? studentName = null)
    {
        MutateAccount(id, acc => acc with
        {
            FdmCookieBundle = fdmCookieBundle,
            LastSsoTouchAt = ssoTouchAt ?? acc.LastSsoTouchAt,
            LastRefreshDiagnostic = diagnostic ?? acc.LastRefreshDiagnostic,
            StudentName = !string.IsNullOrWhiteSpace(studentName) ? studentName : acc.StudentName,
        });
    }

    public void UpdateAccountHealth(string id, long checkedAt, bool isHealthy, string summary, string? diagnostic = null)
    {
        MutateAccount(id, acc => acc with
        {
            LastHealthCheckAt = checkedAt,
            LastHealthOk = isHealthy,
            LastHealthSummary = summary,
            LastRefreshDiagnostic = diagnostic ?? acc.LastRefreshDiagnostic,
        });
    }

    public void UpdateAccountDiagnostic(string id, string diagnostic, long? ssoTouchAt = null)
    {
        MutateAccount(id, acc => acc with
        {
            LastRefreshDiagnostic = diagnostic,
            LastSsoTouchAt = ssoTouchAt ?? acc.LastSsoTouchAt,
        });
    }

    public void MarkAccountSuccessDate(string id, string yyyyMmDd, string hhMm)
    {
        MutateAccount(id, acc => acc with
        {
            LastSuccessDate = yyyyMmDd,
            LastSuccessTime = hhMm,
        });
    }

    public AppConfig GetConfig()
    {
        lock (_lock)
        {
            return ReadEncrypted<AppConfig>(_configFile) ?? new AppConfig();
        }
    }

    public void SaveConfig(AppConfig config)
    {
        lock (_lock)
        {
            WriteEncrypted(_configFile, config);
        }
    }

    public IReadOnlyList<SignHistoryItem> ListHistory(int limit = 20)
    {
        lock (_lock)
        {
            var all = ReadPlainJson<List<SignHistoryItem>>(_historyFile) ?? [];
            return all.Take(Math.Max(1, limit)).ToList();
        }
    }

    public void AppendHistory(SignHistoryItem item)
    {
        lock (_lock)
        {
            var all = ReadPlainJson<List<SignHistoryItem>>(_historyFile) ?? [];
            all.Insert(0, item);
            if (all.Count > MaxHistory) all.RemoveRange(MaxHistory, all.Count - MaxHistory);
            WritePlainJson(_historyFile, all);
        }
    }

    private void MutateAccount(string id, Func<AccountProfile, AccountProfile> transform)
    {
        lock (_lock)
        {
            var list = ReadEncrypted<List<AccountProfile>>(_accountsFile) ?? [];
            var idx = list.FindIndex(a => string.Equals(a.Id, id, StringComparison.OrdinalIgnoreCase));
            if (idx < 0) return;
            list[idx] = transform(list[idx]);
            WriteEncrypted(_accountsFile, list);
        }
    }

    private static T? ReadEncrypted<T>(string path)
    {
        if (!File.Exists(path)) return default;
        try
        {
            var cipher = File.ReadAllBytes(path);
            if (cipher.Length == 0) return default;
            var plain = ProtectedData.Unprotect(cipher, Entropy, DataProtectionScope.CurrentUser);
            return JsonSerializer.Deserialize<T>(plain, JsonOpts);
        }
        catch
        {
            return default;
        }
    }

    private static void WriteEncrypted<T>(string path, T value)
    {
        var plain = JsonSerializer.SerializeToUtf8Bytes(value, JsonOpts);
        var cipher = ProtectedData.Protect(plain, Entropy, DataProtectionScope.CurrentUser);
        WriteAtomicBytes(path, cipher);
    }

    private static T? ReadPlainJson<T>(string path)
    {
        if (!File.Exists(path)) return default;
        try
        {
            return JsonSerializer.Deserialize<T>(File.ReadAllText(path, Encoding.UTF8), JsonOpts);
        }
        catch
        {
            return default;
        }
    }

    private static void WritePlainJson<T>(string path, T value)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(value, JsonOpts);
        WriteAtomicBytes(path, bytes);
    }

    private static void WriteAtomicBytes(string path, byte[] bytes)
    {
        var tmp = path + ".tmp";
        File.WriteAllBytes(tmp, bytes);
        File.Move(tmp, path, overwrite: true);
    }
}

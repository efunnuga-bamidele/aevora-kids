using System.Security.AccessControl;
using System.Security.Principal;
using Aevora.Agent.Core;

namespace Aevora.Agent;

/// <summary>Owns the data folder, the rules file and the engine.</summary>
public sealed class AgentHost
{
    public const string ServiceName = "AevoraAgent";

    public static readonly string DataDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "Aevora");
    public static string RulesPath => Path.Combine(DataDir, "rules.json");
    public static string SecretsPath => Path.Combine(DataDir, "secrets.json");

    private readonly ILogger<AgentHost> _log;
    private DateTime _rulesStamp;

    public AgentEngine Engine { get; }

    public AgentHost(ILogger<AgentHost> log)
    {
        _log = log;
        FolderSecurity.SecureDataFolder(DataDir, SecretsPath, _log);
        var store = new JsonAgentStore(DataDir);
        Engine = new AgentEngine(LoadRules() ?? new AgentRules(), store.Load<FunLedger>(store.LedgerPath),
            store.Load<List<TimeRequest>>(store.RequestsPath), LoadTotpSecret(), store, TimeZoneInfo.Local);
    }

    /// <summary>Reloads rules.json when its timestamp changes. A broken file keeps the previous rules.</summary>
    public void ReloadRulesIfChanged()
    {
        var stamp = File.Exists(RulesPath) ? File.GetLastWriteTimeUtc(RulesPath) : DateTime.MinValue;
        if (stamp == _rulesStamp) return;
        if (LoadRules() is { } rules) Engine.Rules = rules;
    }

    private AgentRules? LoadRules()
    {
        try
        {
            _rulesStamp = File.Exists(RulesPath) ? File.GetLastWriteTimeUtc(RulesPath) : DateTime.MinValue;
            if (!File.Exists(RulesPath))
            {
                _log.LogWarning("No rules file at {Path}; using built-in defaults", RulesPath);
                return new AgentRules();
            }
            return AgentRules.Parse(File.ReadAllText(RulesPath));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Text.Json.JsonException)
        {
            _log.LogError(ex, "Could not read {Path}; keeping previous rules", RulesPath);
            return null;
        }
    }

    private byte[]? LoadTotpSecret()
    {
        try
        {
            if (!File.Exists(SecretsPath)) { _log.LogWarning("No {Path}; offline unlock disabled", SecretsPath); return null; }
            using var doc = System.Text.Json.JsonDocument.Parse(File.ReadAllText(SecretsPath));
            // TODO(slice: supabase-sync): receive device_secret.totp_secret at enrolment instead of from the installer.
            return Convert.FromHexString(doc.RootElement.GetProperty("totp_secret_hex").GetString()!);
        }
        catch (Exception ex)
        {
            _log.LogError(ex, "Could not read {Path}; offline unlock disabled", SecretsPath);
            return null;
        }
    }
}

/// <summary>
/// %ProgramData%\Aevora: owner Administrators, inheritance off, SYSTEM + Administrators full control, Users read.
/// secrets.json: SYSTEM + Administrators only. Re-applied at every start, so a folder pre-created by a child is fixed.
/// </summary>
public static class FolderSecurity
{
    private static readonly SecurityIdentifier System = new(WellKnownSidType.LocalSystemSid, null);
    private static readonly SecurityIdentifier Admins = new(WellKnownSidType.BuiltinAdministratorsSid, null);
    private static readonly SecurityIdentifier Users = new(WellKnownSidType.BuiltinUsersSid, null);

    public static void SecureDataFolder(string dir, string secretsPath, ILogger log)
    {
        try
        {
            var di = Directory.CreateDirectory(dir);
            var inherit = InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit;
            var ds = new DirectorySecurity();
            ds.SetOwner(Admins);
            ds.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
            ds.AddAccessRule(new FileSystemAccessRule(System, FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
            ds.AddAccessRule(new FileSystemAccessRule(Admins, FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
            ds.AddAccessRule(new FileSystemAccessRule(Users, FileSystemRights.ReadAndExecute, inherit, PropagationFlags.None, AccessControlType.Allow));
            di.SetAccessControl(ds);

            foreach (var file in di.GetFiles())
            {
                if (string.Equals(file.FullName, secretsPath, StringComparison.OrdinalIgnoreCase)) continue;
                var fs = new FileSecurity();
                fs.SetOwner(Admins);
                fs.SetAccessRuleProtection(isProtected: false, preserveInheritance: false);
                file.SetAccessControl(fs);   // drops explicit entries; only the folder's inherited ones remain
            }

            if (File.Exists(secretsPath))
            {
                var ss = new FileSecurity();
                ss.SetOwner(Admins);
                ss.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
                ss.AddAccessRule(new FileSystemAccessRule(System, FileSystemRights.FullControl, AccessControlType.Allow));
                ss.AddAccessRule(new FileSystemAccessRule(Admins, FileSystemRights.FullControl, AccessControlType.Allow));
                new FileInfo(secretsPath).SetAccessControl(ss);
            }
        }
        catch (Exception ex)
        {
            log.LogCritical(ex, "Could not secure {Dir}; its files may be writable by standard users", dir);
        }
    }
}

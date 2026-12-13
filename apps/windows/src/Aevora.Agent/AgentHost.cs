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
        var replaced = FolderSecurity.SecureDataFolder(DataDir, RulesPath, SecretsPath, _log);
        var store = new JsonAgentStore(DataDir);
        Engine = new AgentEngine(LoadRules() ?? new AgentRules(), store.Load<FunLedger>(store.LedgerPath),
            store.Load<List<TimeRequest>>(store.RequestsPath), LoadTotpSecret(), store);
        if (replaced is not null) RecordStartupTamper(store, $"{DataDir} was deleted and recreated at start: {replaced}");
    }

    private void RecordStartupTamper(JsonAgentStore store, string detail)
    {
        _log.LogWarning("Tamper: {Detail}", detail);
        try { store.AppendEvent(new AgentEvent(DateTimeOffset.Now, "tamper", detail)); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { _log.LogError(ex, "Could not record the tamper event"); }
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
/// %ProgramData%\Aevora: owner Administrators, inheritance off, SYSTEM + Administrators full control only (inherited by
/// the files). rules.json: its own protected ACL adding Users read. secrets.json: protected, SYSTEM + Administrators.
/// Checked and re-applied at every start: a folder a child created before installation, or planted as a link, is
/// deleted and recreated (after taking ownership and resetting the ACLs inside it, which may deny SYSTEM). If the
/// folder cannot be made safe the service does not start.
/// </summary>
public static class FolderSecurity
{
    private static readonly SecurityIdentifier System = new(WellKnownSidType.LocalSystemSid, null);
    private static readonly SecurityIdentifier Admins = new(WellKnownSidType.BuiltinAdministratorsSid, null);
    private static readonly SecurityIdentifier Users = new(WellKnownSidType.BuiltinUsersSid, null);

    /// <returns>Why the folder was deleted and recreated, or null if it was kept.</returns>
    /// <exception cref="Exception">The folder could not be made safe (logged as critical first).</exception>
    public static string? SecureDataFolder(string dir, string rulesPath, string secretsPath, ILogger log)
    {
        try
        {
            string? replaced = null;
            if (Untrusted(dir) is { } reason)
            {
                log.LogWarning("{Dir} is not safe ({Reason}); deleting and recreating it", dir, reason);
                Delete(dir);
                replaced = reason;
            }
            var di = Directory.CreateDirectory(dir);
            if (Untrusted(dir) is { } still) throw new IOException($"{dir} is still not safe after recreating it: {still}");

            var ds = new DirectorySecurity();
            ds.SetOwner(Admins);
            ds.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
            var inherit = InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit;
            ds.AddAccessRule(new FileSystemAccessRule(System, FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
            ds.AddAccessRule(new FileSystemAccessRule(Admins, FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
            di.SetAccessControl(ds);

            foreach (var file in di.GetFiles())
            {
                var fs = new FileSecurity();
                fs.SetOwner(Admins);
                bool rules = Same(file.FullName, rulesPath);
                if (rules || Same(file.FullName, secretsPath))
                {
                    fs.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
                    fs.AddAccessRule(new FileSystemAccessRule(System, FileSystemRights.FullControl, AccessControlType.Allow));
                    fs.AddAccessRule(new FileSystemAccessRule(Admins, FileSystemRights.FullControl, AccessControlType.Allow));
                    if (rules) fs.AddAccessRule(new FileSystemAccessRule(Users, FileSystemRights.Read, AccessControlType.Allow));
                }
                else
                {
                    fs.SetAccessRuleProtection(isProtected: false, preserveInheritance: false);   // only the folder's inherited entries
                }
                file.SetAccessControl(fs);
            }
            return replaced;
        }
        catch (Exception ex)
        {
            log.LogCritical(ex, "Could not secure {Dir}; the service will not run on an insecure data folder", dir);
            throw;
        }
    }

    /// <summary>Null if <paramref name="dir"/> is absent or safe to keep; otherwise the reason it is not.</summary>
    private static string? Untrusted(string dir)
    {
        FileAttributes attributes;
        try { attributes = File.GetAttributes(dir); }
        catch (Exception ex) when (ex is FileNotFoundException or DirectoryNotFoundException) { return null; }
        if (attributes.HasFlag(FileAttributes.ReparsePoint)) return "it is a link (junction or symbolic link)";
        if (!attributes.HasFlag(FileAttributes.Directory)) return "it is a file, not a folder";
        var info = new DirectoryInfo(dir);
        try
        {
            var owner = info.GetAccessControl(AccessControlSections.Owner).GetOwner(typeof(SecurityIdentifier));
            if (owner != System && owner != Admins) return $"its owner is {owner}, not Administrators or SYSTEM";
            foreach (var entry in info.EnumerateFileSystemInfos("*", new EnumerationOptions { AttributesToSkip = 0 }))
            {
                if (entry.Attributes.HasFlag(FileAttributes.ReparsePoint)) return $"{entry.Name} inside it is a link";
            }
        }
        catch (UnauthorizedAccessException) { return "its permissions deny access to SYSTEM"; }
        return null;
    }

    /// <summary>Deletes links without following them, and real folders with everything in them.</summary>
    private static void Delete(string dir)
    {
        var attributes = File.GetAttributes(dir);
        if (!attributes.HasFlag(FileAttributes.Directory)) File.Delete(dir);
        else if (attributes.HasFlag(FileAttributes.ReparsePoint)) Directory.Delete(dir, recursive: false);
        else
        {
            // A folder a child created can deny SYSTEM and Administrators everything. Take ownership (allowed by
            // SeTakeOwnershipPrivilege whatever the ACL says) and, as owner, replace each ACL so it can be deleted.
            string[] privileges = ["SeTakeOwnershipPrivilege", "SeRestorePrivilege"];
            foreach (var p in privileges) Native.SetPrivilege(p, enable: true);
            try { TakeOwnershipAndReset(dir, isDirectory: true); }
            finally { foreach (var p in privileges) Native.SetPrivilege(p, enable: false); }
            Directory.Delete(dir, recursive: true);
        }
    }

    /// <summary>
    /// Makes Administrators the owner of <paramref name="path"/> and gives it a protected ACL of SYSTEM + Administrators
    /// full control, then does the same for everything inside it, top down. Links inside are skipped, never followed:
    /// the folder's new ACL lets <see cref="Directory.Delete(string, bool)"/> remove them as links.
    /// </summary>
    private static void TakeOwnershipAndReset(string path, bool isDirectory)
    {
        var owner = new DirectorySecurity();
        owner.SetOwner(Admins);
        Native.SetFileSecurity(path, Native.OwnerSecurityInformation, owner.GetSecurityDescriptorBinaryForm());

        FileSystemSecurity acl = isDirectory ? new DirectorySecurity() : new FileSecurity();
        acl.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        acl.AddAccessRule(new FileSystemAccessRule(System, FileSystemRights.FullControl, AccessControlType.Allow));
        acl.AddAccessRule(new FileSystemAccessRule(Admins, FileSystemRights.FullControl, AccessControlType.Allow));
        Native.SetFileSecurity(path, Native.DaclSecurityInformation, acl.GetSecurityDescriptorBinaryForm());

        File.SetAttributes(path, FileAttributes.Normal);   // a read-only item would stop the delete
        if (!isDirectory) return;
        foreach (var entry in new DirectoryInfo(path).EnumerateFileSystemInfos("*", new EnumerationOptions { AttributesToSkip = 0 }))
        {
            if (entry.Attributes.HasFlag(FileAttributes.ReparsePoint)) continue;
            TakeOwnershipAndReset(entry.FullName, entry.Attributes.HasFlag(FileAttributes.Directory));
        }
    }

    private static bool Same(string a, string b) => string.Equals(a, b, StringComparison.OrdinalIgnoreCase);
}

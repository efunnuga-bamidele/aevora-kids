using System.Security.AccessControl;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;
using Novrin.Agent.Core;

namespace Novrin.Agent;

/// <summary>Owns the data folder, the rules file and the engine.</summary>
public sealed class AgentHost
{
    public const string ServiceName = "NovrinAgent";
    /// <summary>Application event log source for the service and the updater.</summary>
    public const string EventLogSource = "Novrin.Agent";

    public static readonly string DataDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "Novrin");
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
        if (replaced is not null) RecordStartupTamper(store, $"At start: {replaced}");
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
/// %ProgramData%\Novrin: owner Administrators, inheritance off, SYSTEM + Administrators full control only (inherited by
/// the files). rules.json: its own protected ACL adding Users read. secrets.json: protected, SYSTEM + Administrators.
/// Checked and re-applied at every start. A child can create the folder before installation and keep swapping it (or
/// something inside it) for a junction to a system folder, so anything that might be the child's is handled only
/// through one handle to the folder itself, opened without following links, and never walked: a link is deleted as a
/// link; a file is deleted; a folder that is not ours is made Administrators-owned and SYSTEM + Administrators only,
/// renamed aside to Novrin.untrusted-&lt;time&gt; unopened, and a new folder is created with the right ACL already on
/// it. Only a folder owned by SYSTEM or Administrators, re-secured and then checked to still be the same folder with
/// no links in it, has its files' ACLs reset by path. If the folder cannot be made safe the service does not start.
/// </summary>
public static class FolderSecurity
{
    private static readonly SecurityIdentifier System = new(WellKnownSidType.LocalSystemSid, null);
    private static readonly SecurityIdentifier Admins = new(WellKnownSidType.BuiltinAdministratorsSid, null);
    private static readonly SecurityIdentifier Users = new(WellKnownSidType.BuiltinUsersSid, null);

    /// <summary>
    /// Replacing takes three passes (remove, create, secure); a child that keeps putting something back at the name for
    /// more than two rounds makes the service refuse to start.
    /// </summary>
    private const int Attempts = 6;

    /// <returns>What was replaced and how (for the tamper event), or null if the folder was kept.</returns>
    /// <exception cref="Exception">The folder could not be made safe (logged as critical first).</exception>
    public static string? SecureDataFolder(string dir, string rulesPath, string secretsPath, ILogger log)
    {
        // Backup + restore open the folder whatever its ACL says, take ownership sets its owner; LocalSystem holds all three.
        string[] privileges = ["SeBackupPrivilege", "SeRestorePrivilege", "SeTakeOwnershipPrivilege"];
        try
        {
            foreach (var p in privileges) Native.SetPrivilege(p, enable: true);
            try { return Secure(dir, rulesPath, secretsPath); }
            finally { foreach (var p in privileges) Native.SetPrivilege(p, enable: false); }
        }
        catch (Exception ex)
        {
            log.LogCritical(ex, "Could not secure {Dir}; the service will not run on an insecure data folder", dir);
            throw;
        }
    }

    /// <summary>
    /// The same checks and ACL for a folder inside the data folder (the self-update folder): every file in it inherits
    /// SYSTEM + Administrators only. A folder that is not ours is moved aside and a new one created.
    /// </summary>
    public static string? SecureFolder(string dir, ILogger log) => SecureDataFolder(dir, rulesPath: "", secretsPath: "", log);

    private static string? Secure(string dir, string rulesPath, string secretsPath)
    {
        byte[] folderSecurity = SecureFolderDescriptor();
        string? replaced = null;
        for (int attempt = 0; attempt < Attempts; attempt++)
        {
            using var top = Native.OpenNoFollow(dir, Native.ReadControl | Native.WriteDac | Native.WriteOwner | Native.Delete);
            if (top is null)
            {
                Native.CreateDirectory(dir, folderSecurity);   // false if someone created it first: it is looked at again
                continue;
            }
            var reason = TopReason(top);
            if (reason is null)
            {
                // Ours: re-secure it through the handle first, so no one else can add, rename or delete anything in it,
                // then make sure the path still names this folder before anything is done inside it by path.
                Native.SetSecurity(top, Native.OwnerSecurityInformation | Native.DaclSecurityInformation, folderSecurity);
                if (!SameObject(top, dir)) continue;
                reason = LinkInside(dir);
                if (reason is null)
                {
                    SecureFiles(dir, rulesPath, secretsPath);
                    return replaced;
                }
            }
            var done = Replace(top, dir, reason);
            replaced = replaced is null ? done : $"{replaced}; then {done}";
        }
        throw new IOException($"{dir} kept being replaced while it was being secured");
    }

    /// <summary>Owner Administrators, inheritance off, SYSTEM + Administrators full control inherited by everything inside.</summary>
    private static byte[] SecureFolderDescriptor()
    {
        var ds = new DirectorySecurity();
        ds.SetOwner(Admins);
        ds.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        var inherit = InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit;
        ds.AddAccessRule(new FileSystemAccessRule(System, FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
        ds.AddAccessRule(new FileSystemAccessRule(Admins, FileSystemRights.FullControl, inherit, PropagationFlags.None, AccessControlType.Allow));
        return ds.GetSecurityDescriptorBinaryForm();
    }

    /// <summary>Null if the opened item is a real folder owned by SYSTEM or Administrators; otherwise why it is not kept.</summary>
    private static string? TopReason(SafeFileHandle top)
    {
        var attributes = Native.Identity(top).Attributes;
        if (attributes.HasFlag(FileAttributes.ReparsePoint)) return "it is a link (junction or symbolic link)";
        if (!attributes.HasFlag(FileAttributes.Directory)) return "it is a file, not a folder";
        var owner = Native.Owner(top);
        if (owner != System && owner != Admins) return $"its owner is {owner}, not Administrators or SYSTEM";
        return null;
    }

    /// <summary>Whether <paramref name="dir"/> still names the opened folder itself (not a link put in its place).</summary>
    private static bool SameObject(SafeFileHandle top, string dir)
    {
        using var again = Native.OpenNoFollow(dir, Native.FileReadAttributes);
        if (again is null) return false;
        var now = Native.Identity(again);
        return !now.Attributes.HasFlag(FileAttributes.ReparsePoint) && now.SameFile(Native.Identity(top));
    }

    private static string? LinkInside(string dir)
    {
        foreach (var entry in new DirectoryInfo(dir).EnumerateFileSystemInfos("*", new EnumerationOptions { AttributesToSkip = 0 }))
        {
            if (entry.Attributes.HasFlag(FileAttributes.ReparsePoint)) return $"{entry.Name} inside it is a link";
        }
        return null;
    }

    /// <summary>
    /// Removes the opened item from <paramref name="dir"/> without following or opening anything inside it: a link or a
    /// file is deleted (only that name; a link's target is not touched); a folder is made Administrators-owned and
    /// SYSTEM + Administrators only, then renamed aside, and left there for an administrator to look at.
    /// </summary>
    /// <returns>What was done, for the tamper event.</returns>
    private static string Replace(SafeFileHandle top, string dir, string reason)
    {
        var attributes = Native.Identity(top).Attributes;
        if (attributes.HasFlag(FileAttributes.ReparsePoint) || !attributes.HasFlag(FileAttributes.Directory))
        {
            Native.DeleteOnClose(top);
            return $"{dir} was not safe ({reason}); it was deleted (a link's target is not touched) and the folder recreated";
        }
        Native.SetSecurity(top, Native.OwnerSecurityInformation | Native.DaclSecurityInformation, SecureFolderDescriptor());
        var aside = Path.Combine(Path.GetDirectoryName(dir)!, $"{Path.GetFileName(dir)}.untrusted-{DateTime.UtcNow:yyyyMMdd-HHmmssfff}");
        Native.Rename(top, aside);
        return $"{dir} was not safe ({reason}); it was moved aside, unopened, to {aside} and the folder recreated";
    }

    /// <summary>The folder's files: rules.json and secrets.json get their own protected ACLs, the rest inherit only.</summary>
    private static void SecureFiles(string dir, string rulesPath, string secretsPath)
    {
        foreach (var file in new DirectoryInfo(dir).GetFiles())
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
    }

    private static bool Same(string a, string b) => string.Equals(a, b, StringComparison.OrdinalIgnoreCase);
}

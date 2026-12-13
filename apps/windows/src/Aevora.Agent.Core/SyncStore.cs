using System.Text.Json;
using System.Text.Json.Serialization;

namespace Aevora.Agent.Core;

/// <summary>%ProgramData%\Aevora\secrets.json: written by the installer at enrolment; the agent adds the session tokens.</summary>
public sealed class DeviceSecrets
{
    public string DeviceId { get; set; } = "";
    public string ChildId { get; set; } = "";
    public string Email { get; set; } = "";
    public string Password { get; set; } = "";
    public string? HotpSecretHex { get; set; }
    public string? TotpSecretHex { get; set; }
    public string CommandKeyHex { get; set; } = "";
    public List<string> ParentNumbers { get; set; } = [];
    public string? TimeZone { get; set; }
    public string? AccessToken { get; set; }
    public string? RefreshToken { get; set; }
    /// <summary>Access token expiry, Unix seconds.</summary>
    public long? ExpiresAt { get; set; }
    /// <summary>Any other field the installer wrote, kept when the file is rewritten.</summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? Extra { get; set; }
}

/// <summary>A command id already run (or refused) and the status it was acknowledged with.</summary>
public sealed record RunCommand(string Id, string Status);

/// <summary>Sync bookkeeping kept across restarts (sync_state.json).</summary>
public sealed class SyncState
{
    /// <summary><c>rule_set.updated_at</c> of the server rules last applied and saved to rules.json.</summary>
    public string? RulesUpdatedAt { get; set; }
    /// <summary>How many times the server refused each queued upload (400, 403, 409 or 422), by ledger entry or request id.</summary>
    public Dictionary<Guid, int> UploadRejections { get; set; } = [];
}

/// <summary>What <see cref="SyncEngine"/> keeps across restarts.</summary>
public interface ISyncStore
{
    DeviceSecrets? LoadSecrets();
    void SaveSecrets(DeviceSecrets secrets);
    void SaveRules(AgentRules rules);
    IReadOnlyList<RunCommand> LoadRunCommands();
    void SaveRunCommands(IReadOnlyList<RunCommand> commands);
    SyncState LoadState();
    void SaveState(SyncState state);
}

/// <summary>The sync files in the agent's data folder.</summary>
public sealed class SyncFileStore(string dir) : ISyncStore
{
    public string SecretsPath => Path.Combine(dir, "secrets.json");
    public string RulesPath => Path.Combine(dir, "rules.json");
    public string RunCommandsPath => Path.Combine(dir, "commands_run.json");
    public string StatePath => Path.Combine(dir, "sync_state.json");

    public DeviceSecrets? LoadSecrets() => Read<DeviceSecrets>(SecretsPath);

    public void SaveSecrets(DeviceSecrets secrets) => ProtectedFile.Write(SecretsPath, JsonSerializer.Serialize(secrets, AgentRules.Json));

    public void SaveRules(AgentRules rules) => ProtectedFile.Write(RulesPath, JsonSerializer.Serialize(rules, AgentRules.Json));

    public IReadOnlyList<RunCommand> LoadRunCommands() => Read<List<RunCommand>>(RunCommandsPath) ?? [];

    public void SaveRunCommands(IReadOnlyList<RunCommand> commands) => ProtectedFile.Write(RunCommandsPath, JsonSerializer.Serialize(commands, AgentRules.Json));

    public SyncState LoadState() => Read<SyncState>(StatePath) ?? new();

    public void SaveState(SyncState state) => ProtectedFile.Write(StatePath, JsonSerializer.Serialize(state, AgentRules.Json));

    private static T? Read<T>(string path) where T : class
    {
        try { return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllText(path), AgentRules.Json) : null; }
        catch (JsonException) { return null; }
    }
}

/// <summary>
/// Rewrites a file in place keeping its protected ACL: the new text goes to a sibling file which
/// <see cref="File.Replace(string, string, string?)"/> swaps in (Windows ReplaceFile keeps the replaced file's ACL and
/// identity). Never temp-then-move, which would give the file the folder's inherited ACL instead.
/// </summary>
public static class ProtectedFile
{
    public static void Write(string path, string text)
    {
        if (!File.Exists(path))
        {
            File.WriteAllText(path, text);   // first write: the agent re-secures the folder's files at every start
            return;
        }
        var replacement = path + ".new";
        File.WriteAllText(replacement, text);
        File.Replace(replacement, path, destinationBackupFileName: null);
    }
}

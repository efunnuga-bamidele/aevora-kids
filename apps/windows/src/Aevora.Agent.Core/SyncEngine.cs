using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using Aevora.Rules;

namespace Aevora.Agent.Core;

public enum SyncOutcome { Done, NotEnrolled, Offline, Unauthorized, ServerError }

/// <summary>Device facts for the heartbeat and the sync interval.</summary>
public interface IDeviceStatus
{
    /// <summary>0-100, or null with no battery or when unknown.</summary>
    int? BatteryPercent { get; }
    /// <summary>Whether the current internet connection is metered (mobile data); false when unknown.</summary>
    bool NetworkMetered { get; }
}

/// <summary>
/// One Supabase sync cycle (DEVICE_SYNC.md sections 2-4): session, heartbeat, signed commands, rules, uploads.
/// Platform-neutral; the agent's SyncWorker runs it every <see cref="Interval"/>.
/// </summary>
public sealed class SyncEngine : IDisposable
{
    public const int MaxRunIds = 500;
    public const string Done = "done";
    public const string Failed = "failed";
    public static readonly TimeSpan UnmeteredInterval = TimeSpan.FromSeconds(60);
    public static readonly TimeSpan MeteredInterval = TimeSpan.FromMinutes(15);
    /// <summary>The access token is refreshed when it has less than this left.</summary>
    public static readonly TimeSpan RefreshMargin = TimeSpan.FromMinutes(2);

    private readonly AgentEngine _engine;
    private readonly ISyncStore _store;
    private readonly HttpClient _http;
    private readonly TimeProvider _time;
    private readonly IDeviceStatus? _status;
    private readonly List<RunCommand> _run;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private DeviceSecrets? _secrets;
    private byte[] _commandKey = [];

    /// <param name="handler">Sends the HTTP requests; the caller disposes it.</param>
    public SyncEngine(AgentEngine engine, ISyncStore store, HttpMessageHandler handler, TimeProvider time, IDeviceStatus? status = null)
    {
        _engine = engine;
        _store = store;
        _time = time;
        _status = status;
        _http = new HttpClient(handler, disposeHandler: false) { BaseAddress = new Uri(SupabaseConfig.Url + "/"), Timeout = TimeSpan.FromSeconds(30) };
        _run = store.LoadRunCommands().TakeLast(MaxRunIds).ToList();
    }

    /// <summary>Raised when sync state cannot be saved; it is kept in memory and saved again later.</summary>
    public event Action<Exception>? StoreError;

    /// <summary>Commands refused this run (bad signature, expired, unknown kind, bad payload); each is also a tamper event.</summary>
    public int TamperEvents { get; private set; }

    public static TimeSpan Interval(bool metered) => metered ? MeteredInterval : UnmeteredInterval;

    public void Dispose() => _http.Dispose();

    private sealed class SyncAbort(SyncOutcome outcome) : Exception
    {
        public SyncOutcome Outcome { get; } = outcome;
    }

    /// <summary>Runs heartbeat, commands, rules and uploads, in that order; stops at the first failure.</summary>
    public async Task<SyncOutcome> RunCycleAsync(CancellationToken ct = default)
    {
        await _gate.WaitAsync(ct);
        try
        {
            if (!LoadSecrets()) return SyncOutcome.NotEnrolled;
            await EnsureSessionAsync(ct);
            await HeartbeatAsync(ct);
            await CommandsAsync(ct);
            await RulesAsync(ct);
            await UploadsAsync(ct);
            return SyncOutcome.Done;
        }
        catch (SyncAbort a) { return a.Outcome; }
        catch (HttpRequestException) { return SyncOutcome.Offline; }
        catch (TaskCanceledException) when (!ct.IsCancellationRequested) { return SyncOutcome.Offline; }   // HTTP timeout
        finally { _gate.Release(); }
    }

    private bool LoadSecrets()
    {
        if (_secrets is not null) return true;
        var s = _store.LoadSecrets();
        if (s is null || s.DeviceId.Length == 0 || s.ChildId.Length == 0 || s.Email.Length == 0 || s.Password.Length == 0) return false;
        try { _commandKey = Convert.FromHexString(s.CommandKeyHex); }
        catch (FormatException) { return false; }
        if (_commandKey.Length == 0) return false;
        _secrets = s;
        return true;
    }

    // ---------- session ----------

    private async Task EnsureSessionAsync(CancellationToken ct)
    {
        var s = _secrets!;
        long now = _time.GetUtcNow().ToUnixTimeSeconds();
        if (s.AccessToken is { Length: > 0 } && s.ExpiresAt is { } exp && exp - now > RefreshMargin.TotalSeconds) return;
        if (s.RefreshToken is { Length: > 0 } refresh && await TokenAsync("refresh_token", new { refresh_token = refresh }, ct)) return;
        if (!await TokenAsync("password", new { email = s.Email, password = s.Password }, ct)) throw new SyncAbort(SyncOutcome.Unauthorized);
    }

    private async Task<bool> TokenAsync(string grant, object body, CancellationToken ct)
    {
        using var r = await SendAsync(HttpMethod.Post, "auth/v1/token?grant_type=" + grant, body, ct, auth: false);
        if (!r.IsSuccessStatusCode) return false;
        using var doc = JsonDocument.Parse(await r.Content.ReadAsStringAsync(ct));
        var root = doc.RootElement;
        if (!root.TryGetProperty("access_token", out var access) || access.ValueKind != JsonValueKind.String) return false;
        var s = _secrets!;
        s.AccessToken = access.GetString();
        if (root.TryGetProperty("refresh_token", out var refresh) && refresh.ValueKind == JsonValueKind.String) s.RefreshToken = refresh.GetString();
        long now = _time.GetUtcNow().ToUnixTimeSeconds();
        s.ExpiresAt = root.TryGetProperty("expires_at", out var at) && at.ValueKind == JsonValueKind.Number && at.TryGetInt64(out long a) ? a
            : root.TryGetProperty("expires_in", out var inSec) && inSec.ValueKind == JsonValueKind.Number && inSec.TryGetInt64(out long i) ? now + i
            : now + 3600;
        Save(() => _store.SaveSecrets(s));
        return true;
    }

    // ---------- steps ----------

    private async Task HeartbeatAsync(CancellationToken ct)
    {
        using var r = await SendAsync(HttpMethod.Post, "rest/v1/rpc/device_heartbeat", new { p_battery = _status?.BatteryPercent, p_push_token = (string?)null }, ct);
        Check(r);
    }

    private async Task CommandsAsync(CancellationToken ct)
    {
        string device = Uri.EscapeDataString(_secrets!.DeviceId);
        using var r = await SendAsync(HttpMethod.Get, $"rest/v1/command?device_id=eq.{device}&status=eq.queued&order=created_at.asc", null, ct);
        Check(r);
        using var doc = JsonDocument.Parse(await r.Content.ReadAsStringAsync(ct));
        if (doc.RootElement.ValueKind != JsonValueKind.Array) return;
        foreach (var row in doc.RootElement.EnumerateArray())
        {
            if (ParseCommand(row) is not { } cmd) continue;
            // Already run (its acknowledgement was lost): acknowledge again with the same status, never run it twice.
            string status = _run.FirstOrDefault(x => x.Id == cmd.Id)?.Status ?? await RunAsync(cmd, ct);
            using var ack = await SendAsync(HttpMethod.Post, "rest/v1/rpc/device_ack_command", new { p_command_id = cmd.Id, p_status = status }, ct);
            Check(ack);
        }
    }

    private static DeviceCommand? ParseCommand(JsonElement row)
    {
        if (row.ValueKind != JsonValueKind.Object) return null;
        string Str(string name) => row.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString()! : "";
        string id = Str("id");
        if (id.Length == 0) return null;
        var payload = row.TryGetProperty("payload", out var p) ? p.Clone() : default;
        return new DeviceCommand(id, Str("device_id"), Str("kind"), payload, Str("signature"));
    }

    private async Task<string> RunAsync(DeviceCommand cmd, CancellationToken ct)
    {
        var now = _time.GetUtcNow();
        string verdict = Commands.Verify(_commandKey, cmd, Commands.FormatUtc(now));
        if (verdict != Commands.Ok)
        {
            TamperEvents++;
            _engine.RecordEvent(new(now, "tamper", $"refused command {cmd.Id} ({cmd.Kind}): {verdict}"));
            Remember(cmd.Id, Failed);
            return Failed;
        }
        // Remembered before running, so a crash part-way can never make it run a second time.
        Remember(cmd.Id, Done);
        try
        {
            switch (cmd.Kind)
            {
                case "lock": _engine.Lock(now); break;
                case "unlock": _engine.RemoteUnlock(now); break;
                case "bedtime": _engine.SetBedtime(cmd.Payload.GetProperty("on").GetBoolean(), now); break;
                case "bonus": _engine.AddBonus(cmd.Payload.GetProperty("minutes").GetInt32(), now); break;
                case "status": await HeartbeatAsync(ct); break;
                case "apply_rules": break;   // the rules step of this same cycle, which runs next, fetches them now
                case "data": break;          // TODO(slice: data-limits): Windows data limits.
            }
            return Done;
        }
        catch (Exception ex) when (ex is not (SyncAbort or HttpRequestException or OperationCanceledException))
        {
            Remember(cmd.Id, Failed);
            return Failed;
        }
    }

    private void Remember(string id, string status)
    {
        _run.RemoveAll(x => x.Id == id);
        _run.Add(new(id, status));
        if (_run.Count > MaxRunIds) _run.RemoveRange(0, _run.Count - MaxRunIds);
        var copy = _run.ToList();
        Save(() => _store.SaveRunCommands(copy));
    }

    private async Task RulesAsync(CancellationToken ct)
    {
        string child = Uri.EscapeDataString(_secrets!.ChildId);
        using var r = await SendAsync(HttpMethod.Get, $"rest/v1/rule_set?child_id=eq.{child}", null, ct);
        Check(r);
        using var doc = JsonDocument.Parse(await r.Content.ReadAsStringAsync(ct));
        if (doc.RootElement.ValueKind != JsonValueKind.Array || doc.RootElement.GetArrayLength() == 0) return;   // none yet: keep the cache
        if (!doc.RootElement[0].TryGetProperty("app_categories", out var categories)) return;
        var current = _engine.Rules;
        var merged = MergeRules(current, categories);
        if (JsonSerializer.Serialize(merged, AgentRules.Json) == JsonSerializer.Serialize(current, AgentRules.Json)) return;
        _engine.Rules = merged;
        Save(() => _store.SaveRules(merged));
    }

    /// <summary>
    /// The local rules with their app lists replaced by the server's <c>app_categories</c> (program to always, study, fun
    /// or blocked). Everything else, including <c>child_accounts</c> and <c>time_zone</c>, stays as in the local file.
    /// No valid entry (a child the parent has not set up yet) keeps the local lists.
    /// </summary>
    public static AgentRules MergeRules(AgentRules local, JsonElement appCategories)
    {
        var merged = AgentRules.Parse(JsonSerializer.Serialize(local, AgentRules.Json));
        if (appCategories.ValueKind != JsonValueKind.Object) return merged;
        var apps = new AppLists();
        bool any = false;
        foreach (var p in appCategories.EnumerateObject().OrderBy(p => p.Name, StringComparer.Ordinal))
        {
            if (string.IsNullOrWhiteSpace(p.Name) || p.Value.ValueKind != JsonValueKind.String) continue;
            var list = p.Value.GetString()!.Trim().ToLowerInvariant() switch
            {
                "always" => apps.Always,
                "study" => apps.Study,
                "fun" => apps.Fun,
                "blocked" => apps.Blocked,
                _ => null,
            };
            if (list is null) continue;
            list.Add(p.Name.Trim());
            any = true;
        }
        if (any) merged.Apps = apps;
        return merged;
    }

    private async Task UploadsAsync(CancellationToken ct)
    {
        var s = _secrets!;
        var (ledger, requests) = _engine.PendingUploads();
        foreach (var e in ledger)
        {
            var body = new { id = e.Id, child_id = s.ChildId, kind = e.Kind, amount = e.Minutes, reason = e.Reason, at = Commands.FormatUtc(e.At), device_id = s.DeviceId };
            if (!await UploadAsync("rest/v1/reward_ledger", e.Id, body, ct)) return;
        }
        foreach (var q in requests)
        {
            var body = new { id = q.Id, child_id = s.ChildId, kind = "more_time", detail = new { minutes = q.Minutes } };
            if (!await UploadAsync("rest/v1/request", q.Id, body, ct)) return;
        }
    }

    /// <returns>False to stop uploading (server trouble or session expired); the item stays queued either way unless 2xx.</returns>
    private async Task<bool> UploadAsync(string path, Guid id, object body, CancellationToken ct)
    {
        using var r = await SendAsync(HttpMethod.Post, path, body, ct, prefer: "resolution=ignore-duplicates");
        if (r.IsSuccessStatusCode)
        {
            _engine.MarkUploaded(id);
            return true;
        }
        if (r.StatusCode == HttpStatusCode.Unauthorized) _secrets!.ExpiresAt = 0;   // refreshed next cycle
        return !(r.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.TooManyRequests || (int)r.StatusCode >= 500);
    }

    // ---------- HTTP ----------

    private async Task<HttpResponseMessage> SendAsync(HttpMethod method, string path, object? body, CancellationToken ct, bool auth = true, string? prefer = null)
    {
        using var req = new HttpRequestMessage(method, path);
        req.Headers.Add("apikey", SupabaseConfig.PublishableKey);
        if (auth) req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _secrets!.AccessToken);
        if (prefer is not null) req.Headers.Add("Prefer", prefer);
        if (body is not null) req.Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json");
        return await _http.SendAsync(req, ct);
    }

    private void Check(HttpResponseMessage r)
    {
        if (r.IsSuccessStatusCode) return;
        if (r.StatusCode == HttpStatusCode.Unauthorized)
        {
            _secrets!.ExpiresAt = 0;   // refreshed next cycle
            throw new SyncAbort(SyncOutcome.Unauthorized);
        }
        throw new SyncAbort(SyncOutcome.ServerError);
    }

    private void Save(Action save)
    {
        try { save(); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            try { StoreError?.Invoke(ex); }
            catch (Exception) { }
        }
    }
}

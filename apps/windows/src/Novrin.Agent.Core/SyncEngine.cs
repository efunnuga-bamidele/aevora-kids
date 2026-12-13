using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using Novrin.Rules;

namespace Novrin.Agent.Core;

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
    /// <summary>A queued upload the server refuses (400, 403, 409, 422) this many times is dropped.</summary>
    public const int MaxUploadRejections = 3;
    /// <summary>After a failed password sign-in no sign-in is tried for 1, 2, 4 ... minutes, up to this.</summary>
    public static readonly TimeSpan MaxSignInBackoff = TimeSpan.FromMinutes(60);

    private readonly AgentEngine _engine;
    private readonly ISyncStore _store;
    private readonly HttpClient _http;
    private readonly TimeProvider _time;
    private readonly IDeviceStatus? _status;
    private readonly List<RunCommand> _run;
    private readonly SyncState _state;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private DeviceSecrets? _secrets;
    private byte[] _commandKey = [];
    private TimeSpan _signInBackoff = TimeSpan.Zero;
    private DateTimeOffset _signInBlockedUntil = DateTimeOffset.MinValue;
    /// <summary>An apply_rules command ran: apply the server rules even when their updated_at is unchanged.</summary>
    private bool _forceRules;
    /// <summary>The last merged rules could not be saved to rules.json: save them again even when nothing changed.</summary>
    private bool _rulesUnsaved;

    /// <param name="handler">Sends the HTTP requests; the caller disposes it.</param>
    public SyncEngine(AgentEngine engine, ISyncStore store, HttpMessageHandler handler, TimeProvider time, IDeviceStatus? status = null)
    {
        _engine = engine;
        _store = store;
        _time = time;
        _status = status;
        _http = new HttpClient(handler, disposeHandler: false) { BaseAddress = new Uri(SupabaseConfig.Url + "/"), Timeout = TimeSpan.FromSeconds(30) };
        _run = store.LoadRunCommands().TakeLast(MaxRunIds).ToList();
        _state = store.LoadState();
    }

    /// <summary>Raised when sync state cannot be saved; it is kept in memory and saved again later.</summary>
    public event Action<Exception>? StoreError;

    /// <summary>Why a <c>release</c> command is acknowledged failed here (recorded as a command_failed event).</summary>
    public const string ReleaseUnsupported = "not supported on Windows; use uninstall.ps1";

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
        // Backing off after a failed password sign-in: no token request at all until then.
        if (_time.GetUtcNow() < _signInBlockedUntil) throw new SyncAbort(SyncOutcome.Unauthorized);
        if (s.RefreshToken is { Length: > 0 } refresh && await TokenAsync("refresh_token", new { refresh_token = refresh }, ct)) return;
        if (await TokenAsync("password", new { email = s.Email, password = s.Password }, ct)) return;
        _signInBackoff = _signInBackoff == TimeSpan.Zero ? TimeSpan.FromMinutes(1)
            : TimeSpan.FromTicks(Math.Min(_signInBackoff.Ticks * 2, MaxSignInBackoff.Ticks));
        _signInBlockedUntil = _time.GetUtcNow() + _signInBackoff;
        throw new SyncAbort(SyncOutcome.Unauthorized);
    }

    private async Task<bool> TokenAsync(string grant, object body, CancellationToken ct)
    {
        using var r = await SendAsync(HttpMethod.Post, "auth/v1/token?grant_type=" + grant, body, ct, auth: false);
        if (!r.IsSuccessStatusCode) return false;
        using var doc = JsonDocument.Parse(await r.Content.ReadAsStringAsync(ct));
        var root = doc.RootElement;
        if (!root.TryGetProperty("access_token", out var access) || access.ValueKind != JsonValueKind.String) return false;
        _signInBackoff = TimeSpan.Zero;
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
            string? status = _run.FirstOrDefault(x => x.Id == cmd.Id)?.Status ?? await RunAsync(cmd, ct);
            if (status is null) continue;   // not run (its id could not be saved): left queued for the next cycle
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

    /// <returns>The status to acknowledge, or null when the command was not run and must not be acknowledged.</returns>
    private async Task<string?> RunAsync(DeviceCommand cmd, CancellationToken ct)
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
        // release (DEVICE_SYNC.md section 4) hands an Android phone back; a laptop is removed with uninstall.ps1 on the laptop.
        if (cmd.Kind == "release")
        {
            _engine.RecordEvent(new(now, "command_failed", $"command {cmd.Id} (release): {ReleaseUnsupported}"));
            Remember(cmd.Id, Failed);
            return Failed;
        }
        // Remembered before running, so a crash part-way can never make it run a second time. When the id cannot be
        // saved the command is not run at all: a restart would forget it and run it again.
        if (!Remember(cmd.Id, Done))
        {
            _run.RemoveAll(x => x.Id == cmd.Id);
            return null;
        }
        try
        {
            switch (cmd.Kind)
            {
                case "lock": _engine.Lock(now); break;
                case "unlock": _engine.RemoteUnlock(now); break;
                case "bedtime": _engine.SetBedtime(cmd.Payload.GetProperty("on").GetBoolean(), now); break;
                case "bonus": _engine.AddBonus(cmd.Payload.GetProperty("minutes").GetInt32(), now); break;
                case "status": await HeartbeatAsync(ct); break;
                case "apply_rules": _forceRules = true; break;   // the rules step of this same cycle, which runs next, applies them now
                case "data": break;          // TODO(slice: data-limits): Windows data limits.
                case "setup_mode": break;    // Android only (accounts and USB debugging); a laptop has nothing to relax.
            }
            return Done;
        }
        catch (Exception ex) when (ex is not (SyncAbort or HttpRequestException or OperationCanceledException))
        {
            Remember(cmd.Id, Failed);
            return Failed;
        }
    }

    /// <returns>Whether commands_run.json was saved.</returns>
    private bool Remember(string id, string status)
    {
        _run.RemoveAll(x => x.Id == id);
        _run.Add(new(id, status));
        if (_run.Count > MaxRunIds) _run.RemoveRange(0, _run.Count - MaxRunIds);
        var copy = _run.ToList();
        return Save(() => _store.SaveRunCommands(copy));
    }

    private async Task RulesAsync(CancellationToken ct)
    {
        string child = Uri.EscapeDataString(_secrets!.ChildId);
        using var r = await SendAsync(HttpMethod.Get, $"rest/v1/rule_set?child_id=eq.{child}&select=app_categories,updated_at", null, ct);
        Check(r);
        using var doc = JsonDocument.Parse(await r.Content.ReadAsStringAsync(ct));
        if (doc.RootElement.ValueKind != JsonValueKind.Array || doc.RootElement.GetArrayLength() == 0) return;   // none yet: keep the cache
        var row = doc.RootElement[0];
        if (row.ValueKind != JsonValueKind.Object) return;
        string? updatedAt = row.TryGetProperty("updated_at", out var u) && u.ValueKind == JsonValueKind.String ? u.GetString() : null;
        bool force = _forceRules;
        _forceRules = false;
        if (!force && !_rulesUnsaved && updatedAt is not null && updatedAt == _state.RulesUpdatedAt) return;   // already applied
        if (!row.TryGetProperty("app_categories", out var categories)) return;
        var current = _engine.Rules;
        var merged = MergeRules(current, categories);
        bool changed = JsonSerializer.Serialize(merged, AgentRules.Json) != JsonSerializer.Serialize(current, AgentRules.Json);
        if (changed) _engine.Rules = merged;
        if (changed || _rulesUnsaved)
        {
            _rulesUnsaved = !Save(() => _store.SaveRules(merged));
            if (_rulesUnsaved)
            {
                // Forget the applied updated_at too, so after a restart (with the old rules.json) they are applied again.
                if (_state.RulesUpdatedAt is null) return;
                _state.RulesUpdatedAt = null;
                SaveState();
                return;
            }
        }
        if (updatedAt == _state.RulesUpdatedAt) return;
        _state.RulesUpdatedAt = updatedAt;
        SaveState();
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

    private enum UploadResult { Uploaded, Refused, Stop }

    private async Task UploadsAsync(CancellationToken ct)
    {
        var s = _secrets!;
        var (ledger, requests) = _engine.PendingUploads();
        var pending = ledger.Select(e => e.Id).Concat(requests.Select(q => q.Id)).ToHashSet();
        if (_state.UploadRejections.Keys.Where(id => !pending.Contains(id)).ToList() is { Count: > 0 } gone)
        {
            foreach (var id in gone) _state.UploadRejections.Remove(id);
            SaveState();
        }
        var rows = ledger.Select(e => (Id: e.Id, Row: (object)new { id = e.Id, child_id = s.ChildId, kind = e.Kind, amount = e.Minutes, reason = e.Reason, at = Commands.FormatUtc(e.At), device_id = s.DeviceId })).ToList();
        if (!await UploadBatchAsync("reward_ledger", rows, ct)) return;
        var asks = requests.Select(q => (Id: q.Id, Row: (object)new { id = q.Id, child_id = s.ChildId, kind = "more_time", detail = RequestDetail(q) })).ToList();
        await UploadBatchAsync("request", asks, ct);
    }

    private static object RequestDetail(TimeRequest q)
        => string.IsNullOrWhiteSpace(q.Note) ? new { minutes = q.Minutes } : new { minutes = q.Minutes, note = q.Note };

    /// <summary>
    /// Sends all the rows as one JSON array insert. When the server refuses the array, each row is sent alone, so only a
    /// row the server refuses counts towards being dropped.
    /// </summary>
    /// <returns>False to stop uploading this cycle (session expired, server trouble); those rows stay queued.</returns>
    private async Task<bool> UploadBatchAsync(string table, IReadOnlyList<(Guid Id, object Row)> rows, CancellationToken ct)
    {
        if (rows.Count == 0) return true;
        var (result, code) = await PostRowsAsync(table, rows, ct);
        if (result == UploadResult.Stop) return false;
        if (result == UploadResult.Uploaded || rows.Count == 1)
        {
            foreach (var row in rows) Settle(table, row.Id, result, code);
            return true;
        }
        foreach (var row in rows)
        {
            var (one, oneCode) = await PostRowsAsync(table, [row], ct);
            if (one == UploadResult.Stop) return false;
            Settle(table, row.Id, one, oneCode);
        }
        return true;
    }

    private async Task<(UploadResult, HttpStatusCode)> PostRowsAsync(string table, IReadOnlyList<(Guid Id, object Row)> rows, CancellationToken ct)
    {
        using var r = await SendAsync(HttpMethod.Post, "rest/v1/" + table, rows.Select(x => x.Row).ToArray(), ct, prefer: "resolution=ignore-duplicates");
        if (r.IsSuccessStatusCode) return (UploadResult.Uploaded, r.StatusCode);
        // Refused for the rows themselves (bad row, RLS refusal such as a retired device, conflict): retrying will not help.
        if (r.StatusCode is HttpStatusCode.BadRequest or HttpStatusCode.Forbidden or HttpStatusCode.Conflict or HttpStatusCode.UnprocessableEntity)
            return (UploadResult.Refused, r.StatusCode);
        if (r.StatusCode == HttpStatusCode.Unauthorized) _secrets!.ExpiresAt = 0;   // refreshed next cycle
        return (UploadResult.Stop, r.StatusCode);   // 401, 408, 429, 5xx or anything else: kept for the next cycle
    }

    private void Settle(string table, Guid id, UploadResult result, HttpStatusCode code)
    {
        if (result == UploadResult.Uploaded)
        {
            _engine.MarkUploaded(id);
            if (_state.UploadRejections.Remove(id)) SaveState();
            return;
        }
        int refusals = _state.UploadRejections.GetValueOrDefault(id) + 1;
        if (refusals < MaxUploadRejections)
        {
            _state.UploadRejections[id] = refusals;
            SaveState();
            return;
        }
        _engine.MarkUploaded(id);   // removed from the local queue without being uploaded
        _engine.RecordEvent(new(_time.GetUtcNow(), "upload_dropped", $"{table} row {id} refused {refusals} times (last HTTP {(int)code}); dropped"));
        _state.UploadRejections.Remove(id);
        SaveState();
    }

    private void SaveState()
    {
        var copy = new SyncState { RulesUpdatedAt = _state.RulesUpdatedAt, UploadRejections = new(_state.UploadRejections) };
        Save(() => _store.SaveState(copy));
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

    /// <returns>Whether the save succeeded.</returns>
    private bool Save(Action save)
    {
        try
        {
            save();
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            try { StoreError?.Invoke(ex); }
            catch (Exception) { }
            return false;
        }
    }
}

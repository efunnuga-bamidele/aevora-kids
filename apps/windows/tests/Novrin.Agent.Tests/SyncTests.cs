using System.Net;
using System.Text.Json;
using Novrin.Agent.Core;
using Novrin.Rules;

namespace Novrin.Agent.Tests;

internal sealed class FixedTime(DateTimeOffset now) : TimeProvider
{
    public DateTimeOffset Now { get; set; } = now;
    public override DateTimeOffset GetUtcNow() => Now;
}

internal sealed class MemorySyncStore : ISyncStore
{
    public DeviceSecrets? Secrets { get; set; }
    public AgentRules? Rules { get; private set; }
    public List<RunCommand> Run { get; private set; } = [];
    public int SecretsSaves { get; private set; }
    public int RulesSaves { get; private set; }
    public SyncState State { get; private set; } = new();
    /// <summary>While set, saving commands_run.json throws like a file a child holds open.</summary>
    public bool FailRunSaves { get; set; }
    /// <summary>While set, saving rules.json throws.</summary>
    public bool FailRulesSaves { get; set; }
    public DeviceSecrets? LoadSecrets() => Secrets;
    public void SaveSecrets(DeviceSecrets secrets) { SecretsSaves++; Secrets = secrets; }
    public void SaveRules(AgentRules rules)
    {
        if (FailRulesSaves) throw new IOException("rules.json is in use");
        RulesSaves++;
        Rules = rules;
    }
    public IReadOnlyList<RunCommand> LoadRunCommands() => Run.ToList();
    public void SaveRunCommands(IReadOnlyList<RunCommand> commands)
    {
        if (FailRunSaves) throw new IOException("The process cannot access the file because it is being used by another process.");
        Run = commands.ToList();
    }
    public SyncState LoadState() => new() { RulesUpdatedAt = State.RulesUpdatedAt, UploadRejections = new(State.UploadRejections) };
    public void SaveState(SyncState state) => State = state;
}

internal sealed class FixedStatus(int? battery, bool metered = false) : IDeviceStatus
{
    public int? BatteryPercent => battery;
    public bool NetworkMetered => metered;
}

/// <summary>A fake Supabase: tokens, queued commands, rule_set rows; everything else answers 200.</summary>
internal sealed class FakeServer : HttpMessageHandler
{
    public sealed record Call(string Method, string Path, string Body, string? Auth, string? ApiKey, string? Prefer);

    public List<Call> Calls { get; } = [];
    public List<string> Commands { get; } = [];
    public string RuleSets { get; set; } = "[]";
    public HttpStatusCode RefreshStatus { get; set; } = HttpStatusCode.OK;
    public HttpStatusCode PasswordStatus { get; set; } = HttpStatusCode.OK;
    /// <summary>Paths (without query) that fail as if the network were down.</summary>
    public Func<string, bool> Down { get; set; } = _ => false;
    /// <summary>A status to answer instead of the normal response.</summary>
    public Func<Call, HttpStatusCode?> Override { get; set; } = _ => null;
    private int _tokens;

    public IEnumerable<Call> To(string path) => Calls.Where(c => c.Path.Split('?')[0] == path);

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage req, CancellationToken ct)
    {
        string body = req.Content is null ? "" : await req.Content.ReadAsStringAsync(ct);
        static string? H(HttpRequestMessage r, string n) => r.Headers.TryGetValues(n, out var v) ? string.Join(",", v) : null;
        var call = new Call(req.Method.Method, req.RequestUri!.PathAndQuery, body, req.Headers.Authorization?.ToString(), H(req, "apikey"), H(req, "Prefer"));
        Calls.Add(call);
        string path = req.RequestUri.AbsolutePath;
        if (Down(path)) throw new HttpRequestException("network is down");
        if (Override(call) is { } code) return new HttpResponseMessage(code);
        if (path == "/auth/v1/token")
        {
            var status = call.Path.Contains("grant_type=refresh_token") ? RefreshStatus : PasswordStatus;
            if (status != HttpStatusCode.OK) return new HttpResponseMessage(status) { Content = new StringContent("{\"error\":\"invalid_grant\"}") };
            _tokens++;
            return Json($"{{\"access_token\":\"tok{_tokens}\",\"refresh_token\":\"ref{_tokens}\",\"expires_in\":3600}}");
        }
        if (path == "/rest/v1/command") return Json("[" + string.Join(",", Commands) + "]");
        if (path == "/rest/v1/rule_set") return Json(RuleSets);
        return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("") };
    }

    private static HttpResponseMessage Json(string json) => new(HttpStatusCode.OK) { Content = new StringContent(json) };
}

public class SyncEngineTests
{
    private const string DeviceId = "11111111-1111-4111-8111-111111111111";
    private const string ChildId = "22222222-2222-4222-8222-222222222222";
    private static readonly byte[] Key = Enumerable.Range(1, 32).Select(i => (byte)i).ToArray();
    private static readonly DateTimeOffset T0 = new(2027, 3, 10, 10, 0, 0, TimeSpan.Zero);   // Wednesday 11:00 in Lagos
    private const string Later = "2027-03-11T00:00:00Z";

    private readonly FakeServer _server = new();
    private readonly MemorySyncStore _syncStore = new() { Secrets = NewSecrets() };
    private readonly MemoryStore _store = new();
    private readonly FixedTime _time = new(T0);
    private AgentEngine _engine;

    public SyncEngineTests()
    {
        _engine = NewEngine();
    }

    private static DeviceSecrets NewSecrets() => new()
    {
        DeviceId = DeviceId, ChildId = ChildId, Email = $"device-{DeviceId}@devices.novrin.invalid", Password = "pw",
        CommandKeyHex = Convert.ToHexStringLower(Key), AccessToken = "tok0", RefreshToken = "ref0",
        ExpiresAt = T0.ToUnixTimeSeconds() + 3600,
    };

    private AgentEngine NewEngine(string rulesJson = "{}", IReadOnlyList<TimeRequest>? requests = null)
        => new(AgentRules.Parse(rulesJson), new FunLedger { Day = "2027-03-10", Balance = 30 }, requests ?? Array.Empty<TimeRequest>(), null, _store, new FakeExeInfo());

    private SyncEngine NewSync(IDeviceStatus? status = null) => new(_engine, _syncStore, _server, _time, status);

    private static string Cmd(string id, string kind, string payloadJson, byte[]? key = null)
    {
        var payload = JsonDocument.Parse(payloadJson).RootElement;
        string sig = Commands.Sign(key ?? Key, id, DeviceId, kind, payload);
        return $"{{\"id\":\"{id}\",\"device_id\":\"{DeviceId}\",\"kind\":\"{kind}\",\"payload\":{payloadJson},\"signature\":\"{sig}\",\"status\":\"queued\"}}";
    }

    private static string Id(int n) => $"00000000-0000-4000-8000-{n:D12}";

    private IReadOnlyList<string> Acks() => _server.To("/rest/v1/rpc/device_ack_command").Select(c => c.Body).ToList();

    [Fact]
    public async Task Valid_command_is_verified_run_and_acked_done()
    {
        _server.Commands.Add(Cmd(Id(1), "lock", $"{{\"expires_at\":\"{Later}\"}}"));
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        Assert.True(_engine.Locked);
        Assert.Equal(new[] { $"{{\"p_command_id\":\"{Id(1)}\",\"p_status\":\"done\"}}" }, Acks());
        Assert.Equal(0, sync.TamperEvents);
    }

    [Fact]
    public async Task Tampered_command_is_acked_failed_not_run_and_counted_as_tamper()
    {
        var wrongKey = Key.Select(b => (byte)(b ^ 0xff)).ToArray();
        _server.Commands.Add(Cmd(Id(2), "lock", $"{{\"expires_at\":\"{Later}\"}}", wrongKey));
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.False(_engine.Locked);
        Assert.Equal(new[] { $"{{\"p_command_id\":\"{Id(2)}\",\"p_status\":\"failed\"}}" }, Acks());
        Assert.Equal(1, sync.TamperEvents);
        Assert.Contains(_store.Events, e => e.Kind == "tamper" && e.Detail.Contains(Commands.BadSignature));
    }

    [Fact]
    public async Task Expired_command_is_acked_failed_and_not_run()
    {
        _server.Commands.Add(Cmd(Id(3), "lock", "{\"expires_at\":\"2027-03-10T10:00:00Z\"}"));   // refused from expires_at on
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.False(_engine.Locked);
        Assert.Equal(new[] { $"{{\"p_command_id\":\"{Id(3)}\",\"p_status\":\"failed\"}}" }, Acks());
        Assert.Contains(_store.Events, e => e.Kind == "tamper" && e.Detail.Contains(Commands.Expired));
    }

    [Fact]
    public async Task Duplicate_command_id_is_never_run_twice_even_after_restart()
    {
        // The server keeps returning the command, as when an acknowledgement is lost.
        _server.Commands.Add(Cmd(Id(4), "bonus", $"{{\"expires_at\":\"{Later}\",\"minutes\":10}}"));
        using (var sync = NewSync())
        {
            await sync.RunCycleAsync();
            await sync.RunCycleAsync();
        }
        using (var restarted = NewSync())   // a new engine reads the run ids back from the store
            await restarted.RunCycleAsync();
        Assert.Equal(40, _engine.Ledger.Balance);
        Assert.Equal(3, Acks().Count);
        Assert.All(Acks(), a => Assert.Contains("\"p_status\":\"done\"", a));
        Assert.Equal(new[] { new RunCommand(Id(4), SyncEngine.Done) }, _syncStore.Run);
    }

    [Fact]
    public async Task Offline_uploads_stay_queued_and_are_sent_next_cycle()
    {
        _engine = NewEngine(requests: [new TimeRequest(T0, 15, "homework done")]);
        _engine.AddBonus(5, T0);
        _server.Down = p => p is "/rest/v1/reward_ledger" or "/rest/v1/request";
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Offline, await sync.RunCycleAsync());
        var (ledger, requests) = _engine.PendingUploads();
        Assert.Single(ledger);
        Assert.Single(requests);

        _server.Down = _ => false;
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        Assert.Empty(_engine.PendingUploads().Ledger);
        Assert.Empty(_engine.PendingUploads().Requests);
        var up = _server.To("/rest/v1/reward_ledger").Last();
        Assert.Equal("resolution=ignore-duplicates", up.Prefer);
        Assert.Equal($"[{{\"id\":\"{ledger[0].Id}\",\"child_id\":\"{ChildId}\",\"kind\":\"bonus\",\"amount\":5,\"reason\":\"parent_bonus\",\"at\":\"2027-03-10T10:00:00Z\",\"device_id\":\"{DeviceId}\"}}]", up.Body);
        var req = _server.To("/rest/v1/request").Last();
        Assert.Equal("resolution=ignore-duplicates", req.Prefer);
        Assert.Equal($"[{{\"id\":\"{requests[0].Id}\",\"child_id\":\"{ChildId}\",\"kind\":\"more_time\",\"detail\":{{\"minutes\":15,\"note\":\"homework done\"}}}}]", req.Body);
    }

    [Theory]
    [InlineData(HttpStatusCode.InternalServerError)]
    [InlineData(HttpStatusCode.TooManyRequests)]
    [InlineData(HttpStatusCode.Unauthorized)]
    public async Task Uploads_stop_at_the_first_server_error(HttpStatusCode code)
    {
        _engine = NewEngine(requests: [new TimeRequest(T0, 15, null)]);
        _engine.AddBonus(5, T0);
        _engine.AddBonus(6, T0);
        _server.Override = c => c.Path == "/rest/v1/reward_ledger" ? code : null;
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Single(_server.To("/rest/v1/reward_ledger"));
        Assert.Empty(_server.To("/rest/v1/request"));
        Assert.Equal(2, _engine.PendingUploads().Ledger.Count);
    }

    [Theory]
    [InlineData(HttpStatusCode.BadRequest)]
    [InlineData(HttpStatusCode.Forbidden)]
    [InlineData(HttpStatusCode.Conflict)]
    [InlineData(HttpStatusCode.UnprocessableEntity)]
    public async Task Upload_refused_three_times_is_dropped_and_recorded(HttpStatusCode code)
    {
        _engine.AddBonus(5, T0);
        var id = _engine.PendingUploads().Ledger.Single().Id;
        _server.Override = c => c.Path == "/rest/v1/reward_ledger" ? code : null;
        using (var sync = NewSync())
        {
            Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
            Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        }
        Assert.Single(_engine.PendingUploads().Ledger);
        Assert.Equal(2, _syncStore.State.UploadRejections[id]);
        Assert.DoesNotContain(_store.Events, e => e.Kind == "upload_dropped");

        using (var restarted = NewSync())   // the refusal count survives a restart
            await restarted.RunCycleAsync();
        Assert.Empty(_engine.PendingUploads().Ledger);
        Assert.Empty(_syncStore.State.UploadRejections);
        Assert.Contains(_store.Events, e => e.Kind == "upload_dropped" && e.Detail.Contains(id.ToString()) && e.Detail.Contains(((int)code).ToString()));
        Assert.Equal(3, _server.To("/rest/v1/reward_ledger").Count());
    }

    [Theory]
    [InlineData(HttpStatusCode.ServiceUnavailable)]
    [InlineData(HttpStatusCode.RequestTimeout)]
    [InlineData(HttpStatusCode.TooManyRequests)]
    [InlineData(HttpStatusCode.Unauthorized)]
    public async Task Upload_hit_by_server_trouble_is_kept_however_often(HttpStatusCode code)
    {
        _engine.AddBonus(5, T0);
        _server.Override = c => c.Path == "/rest/v1/reward_ledger" ? code : null;
        using var sync = NewSync();
        for (int i = 0; i < 5; i++) await sync.RunCycleAsync();
        Assert.Single(_engine.PendingUploads().Ledger);
        Assert.Empty(_syncStore.State.UploadRejections);
        Assert.DoesNotContain(_store.Events, e => e.Kind == "upload_dropped");
    }

    [Fact]
    public async Task All_queued_rows_go_in_one_post_per_table()
    {
        _engine = NewEngine(requests: [new TimeRequest(T0, 10, ""), new TimeRequest(T0, 20, "maths")]);
        _engine.AddBonus(5, T0);
        _engine.AddBonus(6, T0);
        _engine.AddBonus(7, T0);
        var (ledger, requests) = _engine.PendingUploads();
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        var up = _server.To("/rest/v1/reward_ledger").Single();
        using (var rows = JsonDocument.Parse(up.Body))
            Assert.Equal(ledger.Select(e => e.Id.ToString()), rows.RootElement.EnumerateArray().Select(r => r.GetProperty("id").GetString()));
        Assert.Equal("resolution=ignore-duplicates", up.Prefer);
        var req = _server.To("/rest/v1/request").Single();
        // An empty note is left out of detail.
        Assert.Equal($"[{{\"id\":\"{requests[0].Id}\",\"child_id\":\"{ChildId}\",\"kind\":\"more_time\",\"detail\":{{\"minutes\":10}}}},"
            + $"{{\"id\":\"{requests[1].Id}\",\"child_id\":\"{ChildId}\",\"kind\":\"more_time\",\"detail\":{{\"minutes\":20,\"note\":\"maths\"}}}}]", req.Body);
        Assert.Empty(_engine.PendingUploads().Ledger);
        Assert.Empty(_engine.PendingUploads().Requests);
    }

    [Fact]
    public async Task Refused_batch_is_resent_row_by_row_so_only_the_bad_row_counts()
    {
        _engine.AddBonus(5, T0);
        _engine.AddBonus(6, T0);
        var bad = _engine.PendingUploads().Ledger[1].Id;
        _server.Override = c => c.Path == "/rest/v1/reward_ledger" && c.Body.Contains(bad.ToString()) ? HttpStatusCode.BadRequest : null;
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(3, _server.To("/rest/v1/reward_ledger").Count());   // the array, then each row alone
        Assert.Equal(bad, _engine.PendingUploads().Ledger.Single().Id);
        Assert.Equal(bad, Assert.Single(_syncStore.State.UploadRejections).Key);
        Assert.Equal(1, _syncStore.State.UploadRejections[bad]);
    }

    [Fact]
    public async Task Unchanged_rule_set_updated_at_skips_the_merge_and_the_rules_write()
    {
        _server.RuleSets = """[{"app_categories":{"roblox":"fun"},"updated_at":"2027-03-10T09:00:00+00:00"}]""";
        using (var sync = NewSync())
            await sync.RunCycleAsync();
        Assert.EndsWith("&select=app_categories,updated_at", _server.To("/rest/v1/rule_set").Single().Path);
        Assert.Equal(new[] { "roblox" }, _engine.Rules.Apps.Fun);
        Assert.Equal(1, _syncStore.RulesSaves);
        Assert.Equal("2027-03-10T09:00:00+00:00", _syncStore.State.RulesUpdatedAt);

        _engine.Rules = AgentRules.Parse("""{"apps":{"fun":["minecraft"]}}""");   // differs, so only the skip keeps it
        using (var restarted = NewSync())   // the last applied updated_at survives a restart
            await restarted.RunCycleAsync();
        Assert.Equal(1, _syncStore.RulesSaves);
        Assert.Equal(new[] { "minecraft" }, _engine.Rules.Apps.Fun);

        _server.RuleSets = """[{"app_categories":{"roblox":"fun"},"updated_at":"2027-03-10T09:05:00+00:00"}]""";
        using (var again = NewSync())
            await again.RunCycleAsync();
        Assert.Equal(2, _syncStore.RulesSaves);
        Assert.Equal(new[] { "roblox" }, _engine.Rules.Apps.Fun);
    }

    [Fact]
    public async Task Rules_that_could_not_be_saved_are_saved_next_cycle()
    {
        _server.RuleSets = """[{"app_categories":{"roblox":"fun"},"updated_at":"2027-03-10T09:00:00+00:00"}]""";
        _syncStore.FailRulesSaves = true;
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(new[] { "roblox" }, _engine.Rules.Apps.Fun);   // enforced at once from memory
        Assert.Null(_syncStore.State.RulesUpdatedAt);               // not recorded as applied

        _syncStore.FailRulesSaves = false;
        await sync.RunCycleAsync();
        Assert.Equal(new[] { "roblox" }, _syncStore.Rules!.Apps.Fun);
        Assert.Equal("2027-03-10T09:00:00+00:00", _syncStore.State.RulesUpdatedAt);
    }

    [Fact]
    public async Task Apply_rules_command_applies_the_server_rules_even_with_the_same_updated_at()
    {
        _server.RuleSets = """[{"app_categories":{"roblox":"fun"},"updated_at":"2027-03-10T09:00:00+00:00"}]""";
        using var sync = NewSync();
        await sync.RunCycleAsync();
        _engine.Rules = AgentRules.Parse("""{"apps":{"fun":["minecraft"]}}""");
        _server.Commands.Add(Cmd(Id(8), "apply_rules", $"{{\"expires_at\":\"{Later}\"}}"));
        await sync.RunCycleAsync();
        Assert.Equal(2, _syncStore.RulesSaves);
        Assert.Equal(new[] { "roblox" }, _engine.Rules.Apps.Fun);
    }

    [Fact]
    public async Task Failed_password_sign_in_backs_off_1_2_4_up_to_60_minutes_and_resets_on_success()
    {
        _syncStore.Secrets!.ExpiresAt = 0;
        _server.RefreshStatus = HttpStatusCode.BadRequest;
        _server.PasswordStatus = HttpStatusCode.BadRequest;
        int Tokens() => _server.To("/auth/v1/token").Count();
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Unauthorized, await sync.RunCycleAsync());
        Assert.Equal(2, Tokens());   // refresh, then password
        foreach (int minutes in new[] { 1, 2, 4, 8, 16, 32, 60, 60 })
        {
            int before = Tokens();
            _time.Now += TimeSpan.FromMinutes(minutes) - TimeSpan.FromSeconds(1);
            Assert.Equal(SyncOutcome.Unauthorized, await sync.RunCycleAsync());
            Assert.Equal(before, Tokens());   // still backing off: nothing sent
            _time.Now += TimeSpan.FromSeconds(1);
            Assert.Equal(SyncOutcome.Unauthorized, await sync.RunCycleAsync());
            Assert.Equal(before + 2, Tokens());
        }

        _server.PasswordStatus = HttpStatusCode.OK;
        _time.Now += TimeSpan.FromMinutes(60);
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());

        _syncStore.Secrets.ExpiresAt = 0;
        _server.PasswordStatus = HttpStatusCode.BadRequest;
        Assert.Equal(SyncOutcome.Unauthorized, await sync.RunCycleAsync());
        int afterReset = Tokens();
        _time.Now += TimeSpan.FromMinutes(1);   // back to a 1-minute wait
        await sync.RunCycleAsync();
        Assert.Equal(afterReset + 2, Tokens());
    }

    [Fact]
    public async Task Command_is_not_run_or_acked_when_its_id_cannot_be_saved()
    {
        _server.Commands.Add(Cmd(Id(9), "lock", $"{{\"expires_at\":\"{Later}\"}}"));
        _syncStore.FailRunSaves = true;
        var errors = new List<Exception>();
        using var sync = NewSync();
        sync.StoreError += errors.Add;
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        Assert.False(_engine.Locked);
        Assert.Empty(Acks());
        Assert.Single(errors);

        _syncStore.FailRunSaves = false;   // saved next cycle: run once and acknowledged
        await sync.RunCycleAsync();
        Assert.True(_engine.Locked);
        Assert.Equal(new[] { $"{{\"p_command_id\":\"{Id(9)}\",\"p_status\":\"done\"}}" }, Acks());
        Assert.Equal(new[] { new RunCommand(Id(9), SyncEngine.Done) }, _syncStore.Run);
    }

    [Fact]
    public async Task Rules_take_server_app_categories_and_keep_child_accounts_and_time_zone()
    {
        _engine = NewEngine("""{"child_accounts":["tobi"],"time_zone":"Africa/Lagos","apps":{"fun":["minecraft"]},"blocked_domains":["x.com"]}""");
        _server.RuleSets = $$$"""[{"child_id":"{{{ChildId}}}","app_categories":{"roblox":"fun","winword":"study","tiktok":"blocked","calc":"always","odd":"sometimes"}}]""";
        using var sync = NewSync();
        await sync.RunCycleAsync();
        var r = _engine.Rules;
        Assert.Equal(new[] { "tobi" }, r.ChildAccounts);
        Assert.Equal("Africa/Lagos", r.TimeZone);
        Assert.Equal(new[] { "x.com" }, r.BlockedDomains);
        Assert.Equal(new[] { "roblox" }, r.Apps.Fun);
        Assert.Equal(new[] { "winword" }, r.Apps.Study);
        Assert.Equal(new[] { "tiktok" }, r.Apps.Blocked);
        Assert.Equal(new[] { "calc" }, r.Apps.Always);
        Assert.Same(r, _syncStore.Rules);   // cached to rules.json for offline use
        Assert.StartsWith($"/rest/v1/rule_set?child_id=eq.{ChildId}", _server.To("/rest/v1/rule_set").Single().Path);
    }

    [Fact]
    public async Task Empty_server_app_categories_keep_the_local_lists()
    {
        _engine = NewEngine("""{"apps":{"fun":["minecraft"]}}""");
        _server.RuleSets = $$$"""[{"child_id":"{{{ChildId}}}","app_categories":{}}]""";
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(new[] { "minecraft" }, _engine.Rules.Apps.Fun);
        Assert.Null(_syncStore.Rules);   // unchanged, so rules.json is not rewritten
    }

    [Fact]
    public async Task Expiring_token_is_refreshed_before_use()
    {
        _syncStore.Secrets!.ExpiresAt = T0.ToUnixTimeSeconds() + 30;
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        var token = _server.To("/auth/v1/token").Single();
        Assert.Contains("grant_type=refresh_token", token.Path);
        Assert.Equal("{\"refresh_token\":\"ref0\"}", token.Body);
        Assert.Equal("Bearer tok1", _server.To("/rest/v1/rpc/device_heartbeat").Single().Auth);
        Assert.Equal("ref1", _syncStore.Secrets.RefreshToken);
        Assert.Equal(T0.ToUnixTimeSeconds() + 3600, _syncStore.Secrets.ExpiresAt);
        Assert.Equal(1, _syncStore.SecretsSaves);
    }

    [Fact]
    public async Task Failed_refresh_falls_back_to_password_sign_in()
    {
        _syncStore.Secrets!.ExpiresAt = T0.ToUnixTimeSeconds() - 10;
        _server.RefreshStatus = HttpStatusCode.BadRequest;
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Done, await sync.RunCycleAsync());
        var tokens = _server.To("/auth/v1/token").ToList();
        Assert.Equal(2, tokens.Count);
        Assert.Contains("grant_type=password", tokens[1].Path);
        Assert.Equal($"{{\"email\":\"device-{DeviceId}@devices.novrin.invalid\",\"password\":\"pw\"}}", tokens[1].Body);
        Assert.Equal("Bearer tok1", _server.To("/rest/v1/rpc/device_heartbeat").Single().Auth);
    }

    [Fact]
    public async Task Failed_password_sign_in_stops_the_cycle()
    {
        _syncStore.Secrets!.ExpiresAt = 0;
        _server.RefreshStatus = HttpStatusCode.BadRequest;
        _server.PasswordStatus = HttpStatusCode.BadRequest;
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.Unauthorized, await sync.RunCycleAsync());
        Assert.Empty(_server.To("/rest/v1/rpc/device_heartbeat"));
    }

    [Fact]
    public async Task Cycle_order_headers_and_heartbeat_body()
    {
        using var sync = NewSync(new FixedStatus(80));
        await sync.RunCycleAsync();
        Assert.Equal(new[] { "/rest/v1/rpc/device_heartbeat", "/rest/v1/command", "/rest/v1/rule_set" }, _server.Calls.Select(c => c.Path.Split('?')[0]));
        Assert.All(_server.Calls, c => Assert.Equal(SupabaseConfig.PublishableKey, c.ApiKey));
        Assert.All(_server.Calls, c => Assert.Equal("Bearer tok0", c.Auth));
        Assert.Equal("{\"p_battery\":80,\"p_push_token\":null}", _server.Calls[0].Body);
        Assert.Equal($"/rest/v1/command?device_id=eq.{DeviceId}&status=eq.queued&order=created_at.asc", _server.Calls[1].Path);
    }

    [Fact]
    public async Task Status_command_sends_a_heartbeat_at_once()
    {
        _server.Commands.Add(Cmd(Id(5), "status", $"{{\"expires_at\":\"{Later}\"}}"));
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(2, _server.To("/rest/v1/rpc/device_heartbeat").Count());
    }

    [Fact]
    public async Task Bedtime_and_bonus_commands_reach_the_engine()
    {
        _server.Commands.Add(Cmd(Id(6), "bedtime", $"{{\"expires_at\":\"{Later}\",\"on\":true}}"));
        _server.Commands.Add(Cmd(Id(7), "bonus", $"{{\"expires_at\":\"{Later}\",\"minutes\":20}}"));
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(ScheduleMode.Bedtime, _engine.Mode(T0));
        Assert.Equal(50, _engine.Ledger.Balance);
        // The bonus ledger entry is uploaded (and so leaves the local queue) in the same cycle.
        Assert.Contains(_server.To("/rest/v1/reward_ledger"), c => c.Body.Contains("\"kind\":\"bonus\",\"amount\":20"));
    }

    [Fact]
    public async Task Setup_mode_command_is_acked_done_and_changes_nothing()
    {
        _server.Commands.Add(Cmd(Id(10), "setup_mode", $"{{\"expires_at\":\"{Later}\",\"minutes\":60}}"));
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(new[] { $"{{\"p_command_id\":\"{Id(10)}\",\"p_status\":\"done\"}}" }, Acks());
        Assert.Equal(0, sync.TamperEvents);
        Assert.False(_engine.Locked);
    }

    [Fact]
    public async Task Release_command_is_acked_failed_with_the_reason_and_changes_nothing()
    {
        _server.Commands.Add(Cmd(Id(11), "release", $"{{\"expires_at\":\"{Later}\"}}"));
        using var sync = NewSync();
        await sync.RunCycleAsync();
        Assert.Equal(new[] { $"{{\"p_command_id\":\"{Id(11)}\",\"p_status\":\"failed\"}}" }, Acks());
        Assert.Equal(0, sync.TamperEvents);
        Assert.False(_engine.Locked);
        Assert.Contains(_store.Events, e => e.Kind == "command_failed" && e.Detail.Contains("not supported on Windows; use uninstall.ps1"));
    }

    [Fact]
    public async Task Not_enrolled_without_secrets_and_sends_nothing()
    {
        _syncStore.Secrets = null;
        using var sync = NewSync();
        Assert.Equal(SyncOutcome.NotEnrolled, await sync.RunCycleAsync());
        Assert.Empty(_server.Calls);
    }

    [Fact]
    public void Metered_network_syncs_every_15_minutes_otherwise_every_minute()
    {
        Assert.Equal(TimeSpan.FromMinutes(15), SyncEngine.Interval(metered: true));
        Assert.Equal(TimeSpan.FromSeconds(60), SyncEngine.Interval(metered: false));
    }

    [Fact]
    public void Lock_blocks_fun_until_remote_unlock()
    {
        Assert.True(_engine.FunAllowed(T0));
        _engine.Lock(T0);
        Assert.False(_engine.FunAllowed(T0));
        Assert.False(_engine.FunAllowed(T0.AddHours(3)));
        _engine.RemoteUnlock(T0.AddHours(3));
        Assert.True(_engine.FunAllowed(T0.AddHours(3)));
    }

    [Fact]
    public void Lock_and_bedtime_survive_a_restart()
    {
        var dir = Directory.CreateTempSubdirectory("novrin-control-").FullName;
        try
        {
            var e = new AgentEngine(new AgentRules(), new FunLedger { Day = "2027-03-10", Balance = 30 }, [], null, new JsonAgentStore(dir), new FakeExeInfo());
            e.Lock(T0);
            e.SetBedtime(true, T0);
            var again = new AgentEngine(new AgentRules(), new FunLedger { Day = "2027-03-10", Balance = 30 }, [], null, new JsonAgentStore(dir), new FakeExeInfo());
            Assert.True(again.Locked);
            Assert.Equal(ScheduleMode.Bedtime, again.Mode(T0));
            Assert.False(again.FunAllowed(T0));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public void Secrets_rewrite_replaces_the_file_in_place_and_keeps_installer_fields()
    {
        var dir = Directory.CreateTempSubdirectory("novrin-secrets-").FullName;
        try
        {
            var store = new SyncFileStore(dir);
            File.WriteAllText(store.SecretsPath, $$"""{"device_id":"{{DeviceId}}","child_id":"{{ChildId}}","email":"e","password":"p","command_key_hex":"00","installer_version":"7"}""");
            var s = store.LoadSecrets()!;
            s.AccessToken = "tok9";
            store.SaveSecrets(s);
            using var doc = JsonDocument.Parse(File.ReadAllText(store.SecretsPath));
            Assert.Equal("tok9", doc.RootElement.GetProperty("access_token").GetString());
            Assert.Equal("7", doc.RootElement.GetProperty("installer_version").GetString());
            Assert.Equal(DeviceId, doc.RootElement.GetProperty("device_id").GetString());
            Assert.Equal(new[] { "secrets.json" }, Directory.GetFiles(dir).Select(f => Path.GetFileName(f)));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public void Run_command_ids_round_trip_through_the_file_store()
    {
        var dir = Directory.CreateTempSubdirectory("novrin-run-").FullName;
        try
        {
            var store = new SyncFileStore(dir);
            store.SaveRunCommands([new(Id(1), "done"), new(Id(2), "failed")]);
            store.SaveRunCommands([new(Id(1), "done"), new(Id(2), "failed"), new(Id(3), "done")]);
            Assert.Equal(new[] { new RunCommand(Id(1), "done"), new RunCommand(Id(2), "failed"), new RunCommand(Id(3), "done") }, store.LoadRunCommands());
        }
        finally { Directory.Delete(dir, recursive: true); }
    }
}

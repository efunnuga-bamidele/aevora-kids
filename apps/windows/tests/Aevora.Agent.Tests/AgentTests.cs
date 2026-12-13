using System.Text;
using Aevora.Agent.Core;
using Aevora.Rules;

namespace Aevora.Agent.Tests;

internal sealed class MemoryStore : IAgentStore
{
    public List<AgentEvent> Events { get; } = [];
    public int LedgerSaves { get; private set; }
    public List<TimeRequest> Requests { get; private set; } = [];
    public void SaveLedger(FunLedger ledger) => LedgerSaves++;
    public void SaveRequests(IReadOnlyList<TimeRequest> requests) => Requests = requests.ToList();
    public void AppendEvent(AgentEvent e) => Events.Add(e);
}

/// <summary>A store that throws like a file a child holds open while <see cref="Fail"/> is set.</summary>
internal sealed class FlakyStore : IAgentStore
{
    public bool Fail { get; set; } = true;
    public (int Balance, int UsedToday)? SavedLedger { get; private set; }
    public List<TimeRequest> Requests { get; private set; } = [];
    public List<AgentEvent> Events { get; } = [];
    public void SaveLedger(FunLedger ledger) { Throw(); SavedLedger = (ledger.Balance, ledger.UsedToday); }
    public void SaveRequests(IReadOnlyList<TimeRequest> requests) { Throw(true); Requests = requests.ToList(); }
    public void AppendEvent(AgentEvent e) { Throw(); Events.Add(e); }
    private void Throw(bool access = false)
    {
        if (!Fail) return;
        if (access) throw new UnauthorizedAccessException("denied");
        throw new IOException("The process cannot access the file because it is being used by another process.");
    }
}

public class ProcessPolicyTests
{
    private const string Win = @"C:\Windows";
    private static readonly AgentRules Rules = AgentRules.Parse("""
        { "apps": { "fun": ["minecraft.exe", "explorer.exe"], "blocked": ["roblox.exe", "svchost.exe"] }, "child_accounts": ["tobi"] }
        """);

    private static ProcessInfo P(string name, string? path = @"C:\Games\x.exe", int session = 1, int pid = 100, string? user = "tobi")
        => new(pid, name, session, path, user);

    [Theory]
    [InlineData("svchost", @"C:\Windows\System32\svchost.exe", 1)]
    [InlineData("explorer", @"C:\Windows\explorer.exe", 1)]
    [InlineData("minecraft", @"C:\Games\minecraft.exe", 0)]
    [InlineData("csrss", @"C:\Games\csrss.exe", 1)]
    [InlineData("Aevora.Tray", @"C:\Program Files\Aevora\Aevora.Tray.exe", 1)]
    [InlineData("anything", @"C:\WINDOWS\System32\notepad.exe", 1)]
    public void NeverTouchesSystemProcessesEvenWhenListed(string name, string path, int session)
    {
        Assert.Equal(ProcessAction.Ignore, ProcessPolicy.Decide(P(name, path, session), Rules, funAllowed: false, selfPid: 999, Win));
    }

    [Fact]
    public void UnreadablePathAndOwnProcessAreIgnored()
    {
        Assert.Equal(ProcessAction.Ignore, ProcessPolicy.Decide(P("roblox", path: null), Rules, false, 999, Win));
        Assert.Equal(ProcessAction.Ignore, ProcessPolicy.Decide(P("roblox", pid: 999), Rules, false, 999, Win));
    }

    [Fact]
    public void KillsBlockedAndBuiltInWhatsAppAndPhoneLink()
    {
        foreach (var name in new[] { "roblox", "WhatsApp", "WhatsApp.Root", "PhoneExperienceHost" })
            Assert.Equal(ProcessAction.KillBlocked, ProcessPolicy.Decide(P(name), Rules, true, 999, Win));
    }

    [Fact]
    public void KillsFunOnlyWhenFunNotAllowed()
    {
        Assert.Equal(ProcessAction.Allow, ProcessPolicy.Decide(P("Minecraft"), Rules, true, 999, Win));
        Assert.Equal(ProcessAction.KillFun, ProcessPolicy.Decide(P("Minecraft"), Rules, false, 999, Win));
        Assert.Equal(ProcessAction.Allow, ProcessPolicy.Decide(P("notepad++"), Rules, false, 999, Win));
    }

    [Fact]
    public void OnlyEnforcesInChildAccounts()
    {
        Assert.Equal(ProcessAction.Ignore, ProcessPolicy.Decide(P("roblox", user: "parent"), Rules, true, 999, Win));
    }
}

public class EngineTests
{
    private static readonly TimeZoneInfo Lagos = TimeZoneInfo.CreateCustomTimeZone("Lagos", TimeSpan.FromHours(1), "Lagos", "Lagos");
    private static readonly byte[] Secret = Encoding.ASCII.GetBytes("12345678901234567890");
    // Wednesday 2027-03-10 17:00 Lagos.
    private static readonly DateTimeOffset Wed5pm = new(2027, 3, 10, 17, 0, 0, TimeSpan.FromHours(1));

    private static AgentEngine Engine(MemoryStore store, int balance = 10, int used = 0, string rulesJson = "{}")
        => new(AgentRules.Parse(rulesJson), new FunLedger { Day = "2027-03-10", Balance = balance, UsedToday = used }, [], Secret, store, Lagos);

    private static string WrongCode(DateTimeOffset now)
    {
        var good = Enumerable.Range(-1, 3).Select(s => Codes.Totp(Secret, now.ToUnixTimeSeconds() + s * 30)).ToHashSet();
        return Enumerable.Range(0, 1000).Select(i => i.ToString("D6")).First(c => !good.Contains(c));
    }

    [Fact]
    public void UnlockRejectsWrongCodeAndAcceptsRightCode()
    {
        var store = new MemoryStore();
        var e = Engine(store, balance: 0);
        Assert.False(e.FunAllowed(Wed5pm));
        Assert.Equal("wrong_code", e.Handle(new("unlock", Code: WrongCode(Wed5pm)), Wed5pm).Error);
        Assert.Equal("wrong_code", e.Handle(new("unlock", Code: "12ab"), Wed5pm).Error);
        var ok = e.Handle(new("unlock", Code: Codes.Totp(Secret, Wed5pm.ToUnixTimeSeconds())), Wed5pm);
        Assert.True(ok.Ok);
        Assert.Equal(Wed5pm.AddMinutes(30), ok.OverrideUntil);
        Assert.True(e.FunAllowed(Wed5pm.AddMinutes(29)));
        Assert.False(e.FunAllowed(Wed5pm.AddMinutes(30)));
    }

    [Fact]
    public void FiveWrongCodesInTenMinutesLockOutForTenMinutesAndRecordTamper()
    {
        var store = new MemoryStore();
        var e = Engine(store);
        var t = Wed5pm;
        for (int i = 0; i < 4; i++) Assert.Equal("wrong_code", e.Handle(new("unlock", Code: WrongCode(t.AddMinutes(i * 2))), t.AddMinutes(i * 2)).Error);
        var fifth = e.Handle(new("unlock", Code: WrongCode(t.AddMinutes(9))), t.AddMinutes(9));
        Assert.Equal("locked_out", fifth.Error);
        Assert.Equal(t.AddMinutes(19), fifth.LockedUntil);
        Assert.Single(store.Events, ev => ev.Kind == "tamper");

        var during = t.AddMinutes(18);
        Assert.Equal("locked_out", e.Handle(new("unlock", Code: Codes.Totp(Secret, during.ToUnixTimeSeconds())), during).Error);
        var after = t.AddMinutes(19);
        Assert.True(e.Handle(new("unlock", Code: Codes.Totp(Secret, after.ToUnixTimeSeconds())), after).Ok);
    }

    [Fact]
    public void WrongCodesSpreadOverMoreThanTenMinutesDoNotLockOut()
    {
        var e = Engine(new MemoryStore());
        for (int i = 0; i < 5; i++)
        {
            var t = Wed5pm.AddMinutes(i * 3);
            Assert.Equal("wrong_code", e.Handle(new("unlock", Code: WrongCode(t)), t).Error);
        }
    }

    [Fact]
    public void ForegroundFunTimeSpendsOneMinutePerMinuteUntilBalanceIsGone()
    {
        var e = Engine(new MemoryStore(), balance: 2);
        for (int i = 0; i < 45; i++) e.AccountFun(Wed5pm, funRunning: true, TimeSpan.FromSeconds(2));
        Assert.Equal(1, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
        Assert.True(e.FunAllowed(Wed5pm));
        for (int i = 0; i < 15; i++) e.AccountFun(Wed5pm, true, TimeSpan.FromSeconds(2));
        Assert.Equal(0, e.Ledger.Balance);
        Assert.False(e.FunAllowed(Wed5pm));
    }

    [Fact]
    public void DailyCapAndBedtimeStopFun()
    {
        Assert.False(Engine(new MemoryStore(), balance: 50, used: 120).FunAllowed(Wed5pm));
        var bedtime = """{ "schedule": [ { "mode": "bedtime", "days": [3], "from": "21:00", "to": "06:00" } ] }""";
        var e = Engine(new MemoryStore(), balance: 50, rulesJson: bedtime);
        Assert.True(e.FunAllowed(Wed5pm));
        Assert.False(e.FunAllowed(new DateTimeOffset(2027, 3, 10, 22, 0, 0, TimeSpan.FromHours(1))));
        Assert.False(e.FunAllowed(new DateTimeOffset(2027, 3, 11, 5, 59, 0, TimeSpan.FromHours(1))));
        Assert.Equal(ScheduleMode.Free, e.Mode(new DateTimeOffset(2027, 3, 11, 6, 0, 0, TimeSpan.FromHours(1))));
    }

    [Fact]
    public void MidnightRolloverRemovesBalanceAboveCap()
    {
        var e = Engine(new MemoryStore(), balance: 90, used: 30);
        e.RollDay(new DateTimeOffset(2027, 3, 11, 0, 0, 5, TimeSpan.FromHours(1)));
        Assert.Equal(60, e.Ledger.Balance);
        Assert.Equal(0, e.Ledger.UsedToday);
        Assert.Contains(e.Ledger.Entries, x => x.Kind == "spend" && x.Minutes == 30 && x.Reason == "rollover_expired");
    }

    private const string ChildRules = """{ "apps": { "fun": ["minecraft.exe"], "blocked": ["roblox.exe"] }, "child_accounts": ["tobi", "ada"] }""";
    private const string Win = @"C:\Windows";
    private static readonly TimeSpan Step = AgentEngine.TickInterval;

    private static ProcessInfo Proc(string name, int session = 1, string user = "tobi", int pid = 100)
        => new(pid, name, session, $@"C:\Games\{name}.exe", user);

    private static ProcessAction[] Ticks(AgentEngine e, int count, IReadOnlyList<ProcessInfo> procs, Action? beforeEach = null)
    {
        ProcessAction[] last = [];
        for (int i = 0; i < count; i++) { beforeEach?.Invoke(); last = e.Tick(Wed5pm, Step, procs, 999, Win); }
        return last;
    }

    [Fact]
    public void SpendsWheneverAnyFunAppRunsInAnyChildSession()
    {
        // Spec change: fun time is charged whenever a fun app runs, in any child session, not only when it is in front.
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        Ticks(e, 30, [Proc("notepad"), Proc("minecraft", session: 3, user: "ada")]);
        Assert.Equal(9, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);

        Ticks(e, 30, [Proc("notepad"), Proc("minecraft", user: "parent")]);
        Assert.Equal(9, e.Ledger.Balance);
    }

    [Fact]
    public void FakeForegroundReportDoesNotStopSpending()
    {
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        Ticks(e, 30, [Proc("minecraft")], () => Assert.True(e.Handle(new("foreground", Process: "WINWORD"), Wed5pm).Ok));
        Assert.Equal(9, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
    }

    [Fact]
    public void SleepIsNotChargedAsFunTime()
    {
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        e.Tick(Wed5pm, TimeSpan.FromHours(1), [Proc("minecraft")], 999, Win);
        Assert.Equal(10, e.Ledger.Balance);
        Assert.Equal(0, e.Ledger.UsedToday);
    }

    [Fact]
    public void SaveFailuresStillKillAndKeepSpendingUntilTheStoreRecovers()
    {
        var store = new FlakyStore();
        var e = new AgentEngine(AgentRules.Parse(ChildRules), new FunLedger { Day = "2027-03-10", Balance = 1 }, [], Secret, store, Lagos);
        ProcessInfo[] procs = [Proc("minecraft", pid: 101), Proc("roblox", pid: 102)];

        var first = e.Tick(Wed5pm, Step, procs, 999, Win);
        Assert.Equal(new[] { ProcessAction.Allow, ProcessAction.KillBlocked }, first);
        var last = Ticks(e, 29, procs);
        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, last);
        Assert.Equal(0, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
        e.RecordEvent(new(Wed5pm, "test", "while locked"));
        Assert.True(e.Handle(new("ask_more_time", Minutes: 15), Wed5pm).Ok);
        Assert.Null(store.SavedLedger);
        Assert.Empty(store.Events);
        Assert.Empty(store.Requests);

        store.Fail = false;
        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, e.Tick(Wed5pm, Step, procs, 999, Win));
        Assert.Equal<(int, int)?>((0, 1), store.SavedLedger);
        Assert.Equal("test", store.Events.Single().Kind);
        Assert.Equal(15, store.Requests.Single().Minutes);
    }

    [Fact]
    public void AskForMoreTimeIsRecordedAndCapped()
    {
        var store = new MemoryStore();
        var e = Engine(store);
        Assert.True(e.Handle(new("ask_more_time", Minutes: 30, Note: "homework done"), Wed5pm).Ok);
        Assert.Equal(30, store.Requests.Single().Minutes);
        Assert.Equal("bad_request", e.Handle(new("ask_more_time", Minutes: 0), Wed5pm).Error);
        for (int i = 1; i < AgentEngine.MaxPendingRequests; i++) e.Handle(new("ask_more_time", Minutes: 5), Wed5pm);
        Assert.Equal("too_many_requests", e.Handle(new("ask_more_time", Minutes: 5), Wed5pm).Error);
    }
}

public class HostsAndProtocolTests
{
    [Fact]
    public void HostsBlockIsReplacedNotDuplicatedAndKeepsUserLines()
    {
        var original = "127.0.0.1 localhost\r\n";
        var once = HostsFile.Apply(original, ["web.whatsapp.com", "bad domain; rm", "Example.COM"]);
        Assert.Contains("0.0.0.0 web.whatsapp.com", once);
        Assert.Contains("0.0.0.0 example.com", once);
        Assert.DoesNotContain("bad domain", once);
        Assert.StartsWith("127.0.0.1 localhost", once);
        Assert.Equal(once, HostsFile.Apply(once, ["web.whatsapp.com", "example.com"]));
    }

    [Fact]
    public async Task PipeMessagesRoundTripAndOverlongLinesAreRejected()
    {
        var ms = new MemoryStream();
        await PipeProtocol.WriteAsync(ms, new PipeRequest("unlock", Code: "123456"), default);
        ms.Position = 0;
        Assert.Equal(new PipeRequest("unlock", Code: "123456"), await PipeProtocol.ReadAsync<PipeRequest>(ms, default));

        var big = new MemoryStream(Encoding.UTF8.GetBytes(new string('x', PipeProtocol.MaxMessageBytes + 10) + "\n"));
        Assert.Null(await PipeProtocol.ReadAsync<PipeRequest>(big, default));
    }
}

using System.Text;
using Novrin.Agent.Core;
using Novrin.Rules;

namespace Novrin.Agent.Tests;

public class LockTests
{
    private static readonly byte[] Secret = Encoding.ASCII.GetBytes("12345678901234567890");
    private static readonly TimeSpan Lagos = TimeSpan.FromHours(1);
    // Wednesday 2027-03-10 in Lagos.
    private static readonly DateTimeOffset Wed5pm = new(2027, 3, 10, 17, 0, 0, Lagos);
    private static readonly DateTimeOffset Wed10pm = new(2027, 3, 10, 22, 0, 30, Lagos);
    private const string BedtimeRules = """{ "schedule": [ { "mode": "bedtime", "days": [1,2,3,4,5,6,7], "from": "21:00", "to": "06:00" } ] }""";

    private static AgentEngine Engine(string rulesJson = BedtimeRules)
        => new(AgentRules.Parse(rulesJson), new FunLedger { Day = "2027-03-10", Balance = 10 }, [], Secret, new MemoryStore(), new FakeExeInfo());

    [Fact]
    public void ScheduledBedtimeLocksUntilTheSlotEnds()
    {
        var e = Engine();
        var s = e.Status(Wed10pm);
        Assert.True(s.Locked);
        Assert.Equal(LockDecision.Bedtime, s.LockReason);
        Assert.Equal(new DateTimeOffset(2027, 3, 11, 6, 0, 0, Lagos), s.LockUntil);
        Assert.False(e.Status(Wed5pm).Locked);
        Assert.Null(e.Status(Wed5pm).LockReason);
        Assert.False(e.Status(new DateTimeOffset(2027, 3, 11, 6, 0, 0, Lagos)).Locked);
    }

    [Fact]
    public void ParentLockAndBedtimeCommandLockUntilAParentChangesThem()
    {
        var e = Engine("{}");
        e.Lock(Wed5pm);
        Assert.Equal(new LockState(true, LockDecision.ParentLock), e.LockNow(Wed5pm));
        e.RemoteUnlock(Wed5pm);
        Assert.Equal(LockState.Open, e.LockNow(Wed5pm));
        e.SetBedtime(true, Wed5pm);
        Assert.Equal(new LockState(true, LockDecision.Bedtime), e.LockNow(Wed5pm));
        e.SetBedtime(false, Wed5pm);
        Assert.False(e.Status(Wed5pm).Locked);
    }

    [Fact]
    public void OfflineUnlockCodeLiftsTheLockUntilTheOverrideEnds()
    {
        var e = Engine();
        Assert.True(e.Handle(new("unlock", Code: Codes.Totp(Secret, Wed10pm.ToUnixTimeSeconds())), Wed10pm).Ok);
        Assert.False(e.Status(Wed10pm.AddMinutes(29)).Locked);
        Assert.True(e.Status(Wed10pm.AddMinutes(31)).Locked);
    }

    [Fact]
    public void FunTimeUsedUpIsNotALock()
    {
        var e = new AgentEngine(AgentRules.Parse("{}"), new FunLedger { Day = "2027-03-10", Balance = 0 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        Assert.False(e.FunAllowed(Wed5pm));
        Assert.False(e.Status(Wed5pm).Locked);
    }

    [Fact]
    public void OnlyAChildSessionIsToldToLock()
    {
        var e = Engine();
        Assert.True(e.Handle(new("status"), Wed10pm).Status!.Locked);
        Assert.True(e.Handle(new("status"), Wed10pm, callerIsChild: true).Status!.Locked);
        var parent = e.Handle(new("status"), Wed10pm, callerIsChild: false).Status!;
        Assert.False(parent.Locked);
        Assert.Null(parent.LockReason);
        Assert.Null(parent.LockUntil);
    }

    [Fact]
    public void BedtimeEndIsUnknownBeyondTheLookAhead()
    {
        var rules = AgentRules.Parse("""{ "schedule": [ { "mode": "bedtime", "days": [1,2,3,4,5,6,7], "from": "00:00", "to": "23:59" }, { "mode": "bedtime", "days": [1,2,3,4,5,6,7], "from": "23:59", "to": "00:00" } ] }""");
        Assert.Null(LockDecision.ScheduledBedtimeEnd(Wed10pm, rules));
        Assert.Equal(new LockState(true, LockDecision.Bedtime), LockDecision.Decide(Wed10pm, false, false, false, rules));
    }

    [Fact]
    public async Task LockedStatusRoundTripsThroughThePipe()
    {
        var until = new DateTimeOffset(2027, 3, 11, 6, 0, 0, Lagos);
        var response = new PipeResponse(true, Status: new AgentStatus(5, 10, 60, "bedtime", false, null, "plan", true, LockDecision.Bedtime, until));
        var ms = new MemoryStream();
        await PipeProtocol.WriteAsync(ms, response, default);
        var json = Encoding.UTF8.GetString(ms.ToArray());
        Assert.Contains("\"locked\":true", json.Replace(" ", ""));
        Assert.Contains("\"lock_reason\":\"bedtime\"", json.Replace(" ", ""));
        ms.Position = 0;
        var back = await PipeProtocol.ReadAsync<PipeResponse>(ms, default);
        Assert.Equal(response.Status, back!.Status);
    }

    [Fact]
    public async Task StatusFromAnOlderServiceReadsAsUnlocked()
    {
        var old = """{"ok":true,"status":{"balance":5,"used_today":10,"daily_cap":60,"mode":"free","fun_allowed":true,"plan_today":"p"}}""" + "\n";
        var back = await PipeProtocol.ReadAsync<PipeResponse>(new MemoryStream(Encoding.UTF8.GetBytes(old)), default);
        Assert.NotNull(back?.Status);
        Assert.False(back!.Status!.Locked);
        Assert.Null(back.Status.LockReason);
        Assert.Null(back.Status.LockUntil);
    }
    private static readonly SystemPaths Paths = new(@"C:\Windows", @"C:\Program Files", @"C:\Program Files (x86)", @"C:\Program Files\Novrin");
    private const string AppRules = """{ "apps": { "always": ["zoom"], "study": ["winword"], "fun": ["minecraft"] }, "child_accounts": ["tobi"] }""";

    private static ProcessInfo P(string name, string path, string? user = "tobi", bool? admin = null, int pid = 100)
        => new(pid, name, 1, path, user, admin);

    private static readonly ProcessInfo[] Mix =
    [
        P("WINWORD", @"C:\Program Files\Microsoft Office\WINWORD.EXE", pid: 101),
        P("notepad++", @"C:\Program Files\Notepad++\notepad++.exe", pid: 102),
        P("thing", @"C:\Users\tobi\Downloads\thing.exe", pid: 103),
        P("Zoom", @"C:\Program Files\Zoom\Zoom.exe", pid: 104),
        P("explorer", @"C:\Windows\explorer.exe", pid: 105),
        P("svchost", @"C:\Windows\System32\svchost.exe", pid: 106),
        P("Novrin.Tray", @"C:\Program Files\Novrin\Tray\Novrin.Tray.exe", pid: 107),
        P("WINWORD", @"C:\Program Files\Microsoft Office\WINWORD.EXE", user: "parent", admin: true, pid: 108),
    ];

    [Fact]
    public void WhileLockedEveryProgramButAlwaysIsClosedInChildSessions()
    {
        var e = new AgentEngine(AgentRules.Parse(AppRules), new FunLedger { Day = "2027-03-10", Balance = 10 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        ProcessAction[] open = [ProcessAction.Allow, ProcessAction.Allow, ProcessAction.Allow, ProcessAction.Allow,
            ProcessAction.Ignore, ProcessAction.Ignore, ProcessAction.Ignore, ProcessAction.Ignore];
        Assert.Equal(open, e.Tick(Wed5pm, AgentEngine.TickInterval, Mix, 999, Paths));

        ProcessAction[] locked = [ProcessAction.KillLocked, ProcessAction.KillLocked, ProcessAction.KillLocked, ProcessAction.Allow,
            ProcessAction.Ignore, ProcessAction.Ignore, ProcessAction.Ignore, ProcessAction.Ignore];
        e.Lock(Wed5pm);
        Assert.Equal(locked, e.Tick(Wed5pm, AgentEngine.TickInterval, Mix, 999, Paths));
        e.RemoteUnlock(Wed5pm);
        Assert.Equal(open, e.Tick(Wed5pm, AgentEngine.TickInterval, Mix, 999, Paths));
        e.SetBedtime(true, Wed5pm);
        Assert.Equal(locked, e.Tick(Wed5pm, AgentEngine.TickInterval, Mix, 999, Paths));
    }

    [Theory]
    [InlineData(@"C:\Windows\Speech\Common\sapisvr.exe")]
    [InlineData(@"C:\Program Files\Common Files\microsoft shared\ink\TabTip.exe")]
    [InlineData(@"C:\Program Files (x86)\Common Files\microsoft shared\ink\TabTip.exe")]
    [InlineData(@"C:\Program Files\NVDA\nvda.exe")]
    [InlineData(@"C:\Program Files (x86)\NVDA\nvda_slave.exe")]
    [InlineData(@"C:\Program Files (x86)\NVDA\nvdaHelperRemoteLoader.exe")]
    [InlineData(@"C:\Program Files\Freedom Scientific\JAWS\2025\jfw.exe")]
    public void AssistiveToolsSurviveTheLock(string path)
    {
        var e = new AgentEngine(AgentRules.Parse(AppRules), new FunLedger { Day = "2027-03-10", Balance = 10 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        ProcessInfo[] procs = [P(Path.GetFileNameWithoutExtension(path), path)];
        e.Lock(Wed5pm);
        Assert.Equal(new[] { ProcessAction.Allow }, e.Tick(Wed5pm, AgentEngine.TickInterval, procs, 999, Paths));
    }

    [Theory]
    [InlineData(@"C:\Users\kid\Downloads\nvda.exe")]
    [InlineData(@"C:\Users\kid\Downloads\jfw.exe")]
    [InlineData(@"C:\Users\kid\Downloads\sapisvr.exe")]
    [InlineData(@"C:\Users\kid\Downloads\TabTip.exe")]
    [InlineData(@"C:\Games\Speech\Common\sapisvr.exe")]
    [InlineData(@"C:\Windows\Temp\nvda.exe")]
    public void AssistiveNamesInUserWritableFoldersAreStillClosed(string path)
    {
        var e = new AgentEngine(AgentRules.Parse(AppRules), new FunLedger { Day = "2027-03-10", Balance = 10 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        ProcessInfo[] procs = [P(Path.GetFileNameWithoutExtension(path), path)];
        e.Lock(Wed5pm);
        Assert.Equal(new[] { ProcessAction.KillLocked }, e.Tick(Wed5pm, AgentEngine.TickInterval, procs, 999, Paths));
    }

    [Fact]
    public void AssistiveToolsAreOnlyExemptWhileLocked()
    {
        var rules = """{ "apps": { "fun": ["nvda"] }, "child_accounts": ["tobi"] }""";
        var e = new AgentEngine(AgentRules.Parse(rules), new FunLedger { Day = "2027-03-10", Balance = 0 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        ProcessInfo[] procs = [P("nvda", @"C:\Program Files\NVDA\nvda.exe")];
        Assert.Equal(new[] { ProcessAction.KillFun }, e.Tick(Wed5pm, AgentEngine.TickInterval, procs, 999, Paths));
        e.Lock(Wed5pm);
        Assert.Equal(new[] { ProcessAction.Allow }, e.Tick(Wed5pm, AgentEngine.TickInterval, procs, 999, Paths));
    }

    [Fact]
    public void ScheduledBedtimeClosesStudyProgramsInChildSessions()
    {
        var rules = """{ "apps": { "study": ["winword"] }, "child_accounts": ["tobi"], "schedule": [ { "mode": "bedtime", "days": [1,2,3,4,5,6,7], "from": "21:00", "to": "06:00" } ] }""";
        var e = Engine(rules);
        ProcessInfo[] word = [P("WINWORD", @"C:\Program Files\Microsoft Office\WINWORD.EXE")];
        Assert.Equal(new[] { ProcessAction.Allow }, e.Tick(Wed5pm, AgentEngine.TickInterval, word, 999, Paths));
        Assert.Equal(new[] { ProcessAction.KillLocked }, e.Tick(Wed10pm, AgentEngine.TickInterval, word, 999, Paths));
    }

    [Fact]
    public void WithoutChildListOnlyAKnownStandardAccountIsLockedClosed()
    {
        var e = new AgentEngine(AgentRules.Parse("""{ "apps": { "study": ["winword"] } }"""), new FunLedger { Day = "2027-03-10", Balance = 10 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        e.Lock(Wed5pm);
        const string word = @"C:\Program Files\Microsoft Office\WINWORD.EXE";
        ProcessInfo[] procs = [P("WINWORD", word, admin: false), P("WINWORD", word, admin: null, pid: 101), P("WINWORD", word, user: null, pid: 102), P("WINWORD", word, admin: true, pid: 103)];
        Assert.Equal(new[] { ProcessAction.KillLocked, ProcessAction.Allow, ProcessAction.Allow, ProcessAction.Ignore },
            e.Tick(Wed5pm, AgentEngine.TickInterval, procs, 999, Paths));
    }

    [Fact]
    public void OnlyAPositivelyKnownChildIsAChildAccount()
    {
        var none = new AgentRules();
        Assert.True(none.IsChildAccount("tobi", false));
        Assert.False(none.IsChildAccount("tobi", null));
        Assert.False(none.IsChildAccount("tobi", true));
        Assert.False(none.IsChildAccount(null, false));
        Assert.False(none.IsChildAccount(null, null));
        var listed = AgentRules.Parse("""{ "child_accounts": ["tobi"] }""");
        Assert.True(listed.IsChildAccount("TOBI", true));
        Assert.True(listed.IsChildAccount("tobi", null));
        Assert.False(listed.IsChildAccount("ada", false));
        Assert.False(listed.IsChildAccount(null, false));
    }

    [Fact]
    public void ParentLockAfterAnOfflineUnlockLocksAgain()
    {
        var e = Engine("{}");
        Assert.True(e.Handle(new("unlock", Code: Codes.Totp(Secret, Wed5pm.ToUnixTimeSeconds())), Wed5pm).Ok);
        e.Lock(Wed5pm);
        Assert.Equal(new LockState(true, LockDecision.ParentLock), e.LockNow(Wed5pm));
    }

    [Fact]
    public void BedtimeOnAfterAnOfflineUnlockLocksAgain()
    {
        var e = Engine("{}");
        Assert.True(e.Handle(new("unlock", Code: Codes.Totp(Secret, Wed5pm.ToUnixTimeSeconds())), Wed5pm).Ok);
        Assert.Equal(LockState.Open, e.LockNow(Wed5pm));
        e.SetBedtime(true, Wed5pm);
        Assert.Equal(new LockState(true, LockDecision.Bedtime), e.LockNow(Wed5pm));
    }

    [Fact]
    public void ScheduledBedtimeEndFollowsDaylightSavingChanges()
    {
        var rules = AgentRules.Parse("""{ "time_zone": "Europe/London", "schedule": [ { "mode": "bedtime", "days": [1,2,3,4,5,6,7], "from": "21:00", "to": "06:00" } ] }""");
        Assert.Equal("Europe/London", rules.TimeZone);
        Assert.NotSame(AgentRules.FallbackZone, rules.Zone);
        // Clocks go forward at 01:00 UTC on Sunday 2027-03-28: 06:00 local is then 05:00 UTC.
        Assert.Equal(new DateTimeOffset(2027, 3, 28, 5, 0, 0, TimeSpan.Zero), LockDecision.ScheduledBedtimeEnd(new DateTimeOffset(2027, 3, 27, 22, 0, 0, TimeSpan.Zero), rules));
        // Clocks go back at 01:00 UTC on Sunday 2027-10-31: 22:00 BST is 21:00 UTC and 06:00 local is 06:00 UTC.
        Assert.Equal(new DateTimeOffset(2027, 10, 31, 6, 0, 0, TimeSpan.Zero), LockDecision.ScheduledBedtimeEnd(new DateTimeOffset(2027, 10, 30, 21, 0, 0, TimeSpan.Zero), rules));
    }
}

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
}

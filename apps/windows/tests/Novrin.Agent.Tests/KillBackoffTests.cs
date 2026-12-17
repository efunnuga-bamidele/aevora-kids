using Novrin.Agent.Core;

namespace Novrin.Agent.Tests;

public class KillBackoffTests
{
    private sealed class FakeClock : TimeProvider
    {
        public DateTimeOffset Now { get; set; } = new(2027, 3, 10, 22, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private const string Egui = @"C:\Program Files\ESET\egui.exe";

    [Fact]
    public void FailedKillSkipsThatPidForFiveMinutes()
    {
        var c = new FakeClock();
        var b = new KillBackoff(c);
        Assert.True(b.ShouldTry(10, Egui));
        b.Record(10, Egui, succeeded: false);
        Assert.False(b.ShouldTry(10, Egui));
        c.Now += TimeSpan.FromMinutes(4);
        Assert.False(b.ShouldTry(10, Egui));
        c.Now += TimeSpan.FromMinutes(1.1);
        Assert.True(b.ShouldTry(10, Egui));
    }

    [Fact]
    public void FailedPidDoesNotBlockAnotherPidOfTheSamePath()
    {
        var b = new KillBackoff(new FakeClock());
        b.Record(10, Egui, succeeded: false);
        Assert.True(b.ShouldTry(11, Egui));
    }

    [Fact]
    public void AProgramRelaunchedOverAndOverIsStillClosedEveryTime()
    {
        // A child relaunching a blocked game must earn no play time: only a pid whose kill failed is skipped.
        var c = new FakeClock();
        var b = new KillBackoff(c);
        const string game = @"C:\Users\kid\AppData\Local\Game\game.exe";
        for (int i = 0; i < 50; i++)
        {
            Assert.True(b.ShouldTry(100 + i, game));
            b.Record(100 + i, game, succeeded: true);
            c.Now += TimeSpan.FromSeconds(2);
        }
    }

    [Fact]
    public void LogsLoudlyOncePerWindowThenQuietly()
    {
        var c = new FakeClock();
        var b = new KillBackoff(c);
        Assert.Equal(KillLogNote.First, b.Record(10, Egui, false));
        Assert.Equal(KillLogNote.Repeat, b.Record(10, Egui, false));
        Assert.Equal(KillLogNote.Repeat, b.Record(11, Egui, true));
        Assert.Equal(KillLogNote.First, b.Record(12, @"C:\Other\x.exe", false));
        c.Now += KillBackoff.PidSkip + TimeSpan.FromSeconds(1);
        Assert.Equal(KillLogNote.First, b.Record(10, Egui, false));
    }

    [Fact]
    public void UnknownPathIsTrackedByPidAlone()
    {
        var b = new KillBackoff(new FakeClock());
        Assert.Equal(KillLogNote.First, b.Record(5, null, false));
        Assert.False(b.ShouldTry(5, null));
        Assert.True(b.ShouldTry(6, null));
        Assert.Equal(KillLogNote.First, b.Record(6, null, false));
    }
}

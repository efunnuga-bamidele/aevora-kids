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
    public void FailedPidDoesNotBlockAnotherPidOfTheSamePathUntilItIsBackedOff()
    {
        var b = new KillBackoff(new FakeClock());
        b.Record(10, Egui, succeeded: false);
        Assert.True(b.ShouldTry(11, Egui));
    }

    [Fact]
    public void PathKilledTooOftenIsTriedOncePerMinute()
    {
        var c = new FakeClock();
        var b = new KillBackoff(c);
        const string webview = @"C:\Program Files (x86)\Microsoft\EdgeWebView\msedgewebview2.exe";
        for (int i = 0; i < KillBackoff.MaxKillsPerWindow; i++)
        {
            Assert.True(b.ShouldTry(100 + i, webview));
            b.Record(100 + i, webview, succeeded: true);
            c.Now += TimeSpan.FromSeconds(2);
        }
        Assert.True(b.ShouldTry(200, webview));          // the limit is "more than N"
        b.Record(200, webview, succeeded: true);
        Assert.False(b.ShouldTry(201, webview));         // restarted instantly: backed off
        c.Now += TimeSpan.FromSeconds(30);
        Assert.False(b.ShouldTry(202, webview));
        c.Now += TimeSpan.FromSeconds(31);
        Assert.True(b.ShouldTry(203, webview));          // once a minute
        b.Record(203, webview, succeeded: true);
        Assert.False(b.ShouldTry(204, webview));
        Assert.True(b.ShouldTry(300, @"C:\Other\app.exe"));   // other paths are unaffected
    }

    [Fact]
    public void PathRecoversWhenKillsStopForTheWindow()
    {
        var c = new FakeClock();
        var b = new KillBackoff(c);
        for (int i = 0; i <= KillBackoff.MaxKillsPerWindow; i++) b.Record(i, Egui, succeeded: true);
        Assert.False(b.ShouldTry(99, Egui));
        c.Now += KillBackoff.PathWindow + TimeSpan.FromSeconds(1);
        Assert.True(b.ShouldTry(99, Egui));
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

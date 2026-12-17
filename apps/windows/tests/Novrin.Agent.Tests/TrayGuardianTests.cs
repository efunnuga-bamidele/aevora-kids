using Novrin.Agent.Core;

namespace Novrin.Agent.Tests;

public class TrayGuardianTests
{
    private sealed class FakeClock : TimeProvider
    {
        public DateTimeOffset Now { get; set; } = new(2027, 3, 10, 18, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private const string Tray = @"C:\Program Files\Novrin\Tray\Novrin.Tray.exe";
    private static readonly AgentRules NoList = new();   // no child_accounts: every standard account is a child
    private static readonly GuardedSession Kid = new(2, "kid", false);
    private static readonly GuardedSession Parent = new(1, "mum", true);

    private static IReadOnlyList<int> Due(TrayGuardian g, IEnumerable<GuardedSession> sessions, params SessionProcess[] running)
        => g.Due(sessions, running, Tray, NoList).Select(r => r.SessionId).ToList();

    [Fact]
    public void WaitsForTheSignInGraceBeforeTheFirstRestart()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Assert.Empty(Due(g, [Kid]));
        c.Now += TrayGuardian.Grace - TimeSpan.FromSeconds(1);
        Assert.Empty(Due(g, [Kid]));
        c.Now += TimeSpan.FromSeconds(1);
        Assert.Equal(new[] { 2 }, Due(g, [Kid]));
    }

    [Fact]
    public void NoRestartWhileTheTrayRunsInThatSession()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Due(g, [Kid]);
        c.Now += TrayGuardian.Grace;
        Assert.Empty(Due(g, [Kid], new SessionProcess(2, @"c:\program files\NOVRIN\Tray\.\Novrin.Tray.exe")));
        // The tray in another session does not count for this one (once missing at two checks in a row).
        Assert.Empty(Due(g, [Kid], new SessionProcess(3, Tray)));
        Assert.Equal(new[] { 2 }, Due(g, [Kid], new SessionProcess(3, Tray)));
    }

    [Fact]
    public void TrayIsRecognisedByFullPathNeverByName()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Due(g, [Kid]);
        c.Now += TrayGuardian.Grace;
        var fake = new SessionProcess(2, @"C:\Users\kid\Downloads\Novrin.Tray.exe");
        var unreadable = new SessionProcess(2, null);
        Assert.Equal(new[] { 2 }, Due(g, [Kid], fake, unreadable));
    }

    [Fact]
    public void NeverRestartsInAParentOrUnknownSession()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        GuardedSession[] sessions = [Parent, new(4, "guest", null), new(5, null, false), new(6, "", false)];
        Due(g, sessions);
        c.Now += TrayGuardian.Grace + TrayGuardian.BurstWindow;
        Assert.Empty(Due(g, sessions));

        // With child_accounts listed, only those accounts are children, even if another standard account is signed in.
        var listed = new AgentRules { ChildAccounts = ["tobi"] };
        var h = new TrayGuardian(c);
        GuardedSession[] two = [new(2, "kid", false), new(3, "Tobi", null)];
        h.Due(two, [], Tray, listed);
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 3 }, h.Due(two, [], Tray, listed).Select(r => r.SessionId));
    }

    [Fact]
    public void WaitsTheGraceAfterEachRestart()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Due(g, [Kid]);
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 2 }, Due(g, [Kid]));
        c.Now += TrayGuardian.Grace - TimeSpan.FromSeconds(1);
        Assert.Empty(Due(g, [Kid]));
        c.Now += TimeSpan.FromSeconds(1);
        Assert.Equal(new[] { 2 }, Due(g, [Kid]));
    }

    [Fact]
    public void BacksOffToOneRestartPerFiveMinutesAfterThreeInTenMinutes()
    {
        // A tray that ends at once (crashing, or killed in a loop) must not make the service restart it every minute.
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        var start = c.Now;
        Due(g, [Kid]);
        var restarts = new List<int>();
        for (; c.Now < start + TimeSpan.FromHours(1); c.Now += TimeSpan.FromSeconds(5))
            if (Due(g, [Kid]).Count > 0) restarts.Add((int)(c.Now - start).TotalSeconds);

        // Three a minute apart; the 4th only once the 1st is 10 minutes old; then one per 5 minutes.
        Assert.Equal(new[] { 60, 120, 180, 660, 960, 1260, 1560, 1860, 2160, 2460, 2760, 3060, 3360 }, restarts);
        for (int i = TrayGuardian.BurstLimit; i < restarts.Count; i++)
            Assert.True(restarts[i] - restarts[i - TrayGuardian.BurstLimit] >= TrayGuardian.BurstWindow.TotalSeconds);
    }

    [Fact]
    public void RestartsAgainAfterTheBurstWindowPasses()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Due(g, [Kid]);
        c.Now += TrayGuardian.Grace;
        for (int i = 1; i <= TrayGuardian.BurstLimit; i++)
        {
            var r = Assert.Single(g.Due([Kid], [], Tray, NoList));
            Assert.Equal(i, r.RecentRestarts);
            c.Now += TrayGuardian.Grace;
        }
        Assert.Empty(Due(g, [Kid]));   // a 4th within 5 minutes of the 3rd is held back

        // The tray then stays up long enough for the history to age out: quick restarts are allowed again.
        c.Now += TrayGuardian.BurstWindow;
        Assert.Empty(Due(g, [Kid], new SessionProcess(2, Tray)));
        Assert.Empty(Due(g, [Kid]));   // missing at one check only
        var again = Assert.Single(g.Due([Kid], [], Tray, NoList));
        Assert.Equal(1, again.RecentRestarts);
    }

    [Fact]
    public void ANewSignInGetsAFreshGrace()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Due(g, [Kid]);
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 2 }, Due(g, [Kid]));

        // Signed out (session gone), then signed in again: the Run entry gets its grace again.
        c.Now += TrayGuardian.Grace;
        Assert.Empty(Due(g, []));
        Assert.Empty(Due(g, [Kid]));
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 2 }, Due(g, [Kid]));

        // Another child signed in to the same session id: also a fresh grace.
        c.Now += TrayGuardian.Grace;
        Assert.Empty(Due(g, [new(2, "sis", false)]));
    }

    [Fact]
    public void SessionsAreTrackedSeparately()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        GuardedSession sis = new(3, "sis", false);
        Due(g, [Kid, sis]);
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 2, 3 }, Due(g, [Kid, sis]));
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 3 }, Due(g, [Kid, sis], new SessionProcess(2, Tray)));
    }

    private static readonly TimeSpan Check = TimeSpan.FromSeconds(5);

    /// <summary>A guardian past the sign-in grace in which the tray in the kid's session has been seen running.</summary>
    private static TrayGuardian SeenRunning(FakeClock c)
    {
        var g = new TrayGuardian(c);
        Assert.Empty(g.Due([Kid], [new SessionProcess(2, Tray, 50)], Tray, NoList));
        c.Now += TrayGuardian.Grace;
        Assert.Empty(g.Due([Kid], [new SessionProcess(2, Tray, 50)], Tray, NoList));
        return g;
    }

    [Fact]
    public void AClosedTrayIsTamperOnlyWhenMissingAtTwoChecksInARow()
    {
        var c = new FakeClock();
        var g = SeenRunning(c);
        c.Now += Check;
        Assert.Empty(g.Due([Kid], [], Tray, NoList));   // closing early (sign-out, shutdown) shows here first
        c.Now += Check;
        Assert.Empty(g.Due([Kid], [new SessionProcess(2, Tray, 51)], Tray, NoList));   // back: the count starts again
        c.Now += Check;
        Assert.Empty(g.Due([Kid], [], Tray, NoList));
        c.Now += Check;
        var a = Assert.Single(g.Due([Kid], [], Tray, NoList));
        Assert.Equal((2, true, TrayTamper.Closed), (a.SessionId, a.Start, a.Tamper));
    }

    [Fact]
    public void ATrayNeverSeenIsStartedAfterTheGraceWithoutTamper()
    {
        // A slow sign-in: the Run entry has not started the tray yet. Started, logged, but the child is not accused.
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        Assert.Empty(g.Due([Kid], [], Tray, NoList));
        c.Now += TrayGuardian.Grace;
        var a = Assert.Single(g.Due([Kid], [], Tray, NoList));
        Assert.Equal((true, TrayTamper.None), (a.Start, a.Tamper));
    }

    [Fact]
    public void ASessionSigningOutIsLeftAloneUntilANewSignIn()
    {
        var c = new FakeClock();
        var g = SeenRunning(c);
        g.SignedOut(2);   // the tray closes during sign-out while the session still looks active
        for (int i = 0; i < 40; i++, c.Now += Check) Assert.Empty(g.Due([Kid], [], Tray, NoList));

        // A new sign-in: a fresh grace, and the tray is not yet seen in it, so no tamper.
        g.SignedIn(2);
        Assert.Empty(g.Due([Kid], [], Tray, NoList));
        c.Now += TrayGuardian.Grace;
        var a = Assert.Single(g.Due([Kid], [], Tray, NoList));
        Assert.Equal((true, TrayTamper.None), (a.Start, a.Tamper));
    }

    [Fact]
    public void ASignOutNoticeEndsWithTheSession()
    {
        // A sign-in notice that never came cannot leave the session unguarded once it has ended.
        var c = new FakeClock();
        var g = SeenRunning(c);
        g.SignedOut(2);
        Assert.Empty(g.Due([], [], Tray, NoList));
        Assert.Empty(g.Due([Kid], [], Tray, NoList));
        c.Now += TrayGuardian.Grace;
        Assert.Equal(new[] { 2 }, Due(g, [Kid]));
    }

    [Fact]
    public void AStartedTrayThatClosesAtOnceIsReportedOncePerBurst()
    {
        var c = new FakeClock();
        var g = SeenRunning(c);
        c.Now += Check;
        g.Due([Kid], [], Tray, NoList);
        c.Now += Check;
        Assert.True(Assert.Single(g.Due([Kid], [], Tray, NoList)).Start);
        g.Started(2, 100);

        // Next check: the started tray is gone (another program holds Local\NovrinTray).
        c.Now += Check;
        var a = Assert.Single(g.Due([Kid], [], Tray, NoList));
        Assert.Equal((false, TrayTamper.ClosedAtOnce), (a.Start, a.Tamper));

        // Again on the next restart of the same burst: not reported again.
        c.Now += TrayGuardian.Grace;
        var b = Assert.Single(g.Due([Kid], [], Tray, NoList));
        Assert.Equal((true, TrayTamper.None), (b.Start, b.Tamper));
        g.Started(2, 101);
        c.Now += Check;
        Assert.Empty(g.Due([Kid], [], Tray, NoList));
    }

    [Fact]
    public void AStartedTrayStillRunningOrGivingWayToTheRunEntryIsNotReported()
    {
        var c = new FakeClock();
        var g = new TrayGuardian(c);
        g.Due([Kid], [], Tray, NoList);
        c.Now += TrayGuardian.Grace;
        Assert.Single(g.Due([Kid], [], Tray, NoList));
        g.Started(2, 100);
        c.Now += Check;
        Assert.Empty(g.Due([Kid], [new SessionProcess(2, Tray, 100)], Tray, NoList));

        // The started one closed because the Run entry's tray had just come up and holds the lock: not tamper.
        var h = new TrayGuardian(c);
        h.Due([Kid], [], Tray, NoList);
        c.Now += TrayGuardian.Grace;
        Assert.Single(h.Due([Kid], [], Tray, NoList));
        h.Started(2, 100);
        c.Now += Check;
        Assert.Empty(h.Due([Kid], [new SessionProcess(2, Tray, 99)], Tray, NoList));
    }

    [Fact]
    public void AKeptClosedTrayIsReportedAtTheBurstStartAndWhenRestartsSlowOnly()
    {
        // A program squatting the tray's lock for an hour: every started tray closes at once.
        var c = new FakeClock();
        var g = SeenRunning(c);
        var end = c.Now + TimeSpan.FromHours(1);
        int pid = 100, starts = 0;
        var tampers = new List<TrayTamper>();
        for (c.Now += Check; c.Now < end; c.Now += Check)
        {
            foreach (var a in g.Due([Kid], [], Tray, NoList))
            {
                if (a.Start) { starts++; g.Started(2, pid++); }
                if (a.Tamper != TrayTamper.None) tampers.Add(a.Tamper);
            }
        }
        Assert.True(starts > 10);
        Assert.Equal(new[] { TrayTamper.Closed, TrayTamper.ClosedAtOnce, TrayTamper.ClosedRepeatedly }, tampers);
    }

    [Theory]
    [InlineData(@"C:\Program Files\Novrin\Agent\", Tray)]
    [InlineData(@"C:\Program Files\Novrin\Agent", Tray)]
    [InlineData(@"\\?\C:\Program Files\Novrin\Agent\.\", Tray)]
    public void TrayPathIsNextToTheAgentInTheInstallFolder(string agentDir, string expected)
    {
        var paths = new SystemPaths(@"C:\Windows", @"C:\Program Files", @"C:\Program Files (x86)", @"C:\Program Files\Novrin");
        Assert.Equal(expected, TrayGuardian.TrayPath(agentDir, paths));
    }

    [Theory]
    [InlineData(@"C:\Users\kid\Downloads\Novrin\Agent\", @"C:\Program Files\Novrin")]   // not the install folder
    [InlineData(@"C:\Program Files\Novrin\Agent\", "")]                                // install folder unknown
    [InlineData(@"C:\Program Files\Other\Agent\", @"C:\Program Files\Novrin")]          // admin-only, but not Novrin's
    public void TrayPathIsRefusedOutsideTheAdminOnlyInstallFolder(string agentDir, string installDir)
    {
        var paths = new SystemPaths(@"C:\Windows", @"C:\Program Files", @"C:\Program Files (x86)", installDir);
        Assert.Null(TrayGuardian.TrayPath(agentDir, paths));
    }
}

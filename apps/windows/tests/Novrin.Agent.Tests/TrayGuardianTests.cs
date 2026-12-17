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
        // The tray in another session does not count for this one.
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

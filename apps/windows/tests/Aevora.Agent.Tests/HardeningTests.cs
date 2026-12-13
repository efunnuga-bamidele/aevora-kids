using System.Text;
using Aevora.Agent.Core;
using Aevora.Rules;

namespace Aevora.Agent.Tests;

public sealed class UnlockPersistenceTests : IDisposable
{
    private static readonly byte[] Secret = Encoding.ASCII.GetBytes("12345678901234567890");
    private static readonly DateTimeOffset T0 = new(2027, 3, 10, 17, 0, 0, TimeSpan.FromHours(1));
    private readonly string _dir = Directory.CreateTempSubdirectory("aevora-unlock-").FullName;

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    private static string Good(DateTimeOffset now) => Codes.Totp(Secret, now.ToUnixTimeSeconds());

    private static string Wrong(DateTimeOffset now)
    {
        var good = Enumerable.Range(-1, 3).Select(s => Codes.Totp(Secret, now.ToUnixTimeSeconds() + s * 30)).ToHashSet();
        return Enumerable.Range(0, 1000).Select(i => i.ToString("D6")).First(c => !good.Contains(c));
    }

    [Fact]
    public void LockoutSurvivesARestart()
    {
        var before = new UnlockGuard(new JsonAgentStore(_dir));
        for (int i = 0; i < 4; i++) Assert.Equal(UnlockOutcome.Rejected, before.AttemptTotp(T0.AddMinutes(i), Secret, Wrong(T0)).Outcome);
        var fifth = before.AttemptTotp(T0.AddMinutes(4), Secret, Wrong(T0));
        Assert.Equal(UnlockOutcome.LockedOut, fifth.Outcome);

        // A reboot: a new guard reading the same folder is still locked out, even for the right code.
        var after = new UnlockGuard(new JsonAgentStore(_dir));
        var during = T0.AddMinutes(10);
        var r = after.AttemptTotp(during, Secret, Good(during));
        Assert.Equal(UnlockOutcome.LockedOut, r.Outcome);
        Assert.Equal(fifth.LockedUntil, r.LockedUntil);
        var end = T0.AddMinutes(14);
        Assert.Equal(UnlockOutcome.Accepted, after.AttemptTotp(end, Secret, Good(end)).Outcome);
    }

    [Fact]
    public void FailuresBeforeARestartStillCount()
    {
        var before = new UnlockGuard(new JsonAgentStore(_dir));
        for (int i = 0; i < 4; i++) before.AttemptTotp(T0.AddMinutes(i), Secret, Wrong(T0));
        var after = new UnlockGuard(new JsonAgentStore(_dir));
        Assert.Equal(UnlockOutcome.LockedOut, after.AttemptTotp(T0.AddMinutes(5), Secret, Wrong(T0)).Outcome);
    }

    [Fact]
    public void AcceptedCodeCannotBeReusedEvenAfterARestart()
    {
        var guard = new UnlockGuard(new JsonAgentStore(_dir));
        var code = Good(T0);
        Assert.Equal(UnlockOutcome.Accepted, guard.AttemptTotp(T0, Secret, code).Outcome);
        Assert.Equal(UnlockOutcome.Rejected, guard.AttemptTotp(T0.AddSeconds(20), Secret, code).Outcome);
        Assert.Equal(UnlockOutcome.Rejected, new UnlockGuard(new JsonAgentStore(_dir)).AttemptTotp(T0.AddSeconds(25), Secret, code).Outcome);

        // A code from an earlier step, still inside the +-1 step window, is refused too; the next step's code works.
        var earlier = Codes.Totp(Secret, T0.ToUnixTimeSeconds() - 30);
        var next = T0.AddSeconds(30);
        Assert.Equal(UnlockOutcome.Rejected, guard.AttemptTotp(T0, Secret, earlier).Outcome);
        Assert.Equal(UnlockOutcome.Accepted, guard.AttemptTotp(next, Secret, Good(next)).Outcome);
    }
}

public class HostsRobustnessTests
{
    [Fact]
    public void BeginWithoutEndKeepsTheFollowingLines()
    {
        var existing = "127.0.0.1 localhost\r\n" + HostsFile.Begin + "\r\n10.0.0.1 printer\r\n10.0.0.2 nas\r\n";
        var result = HostsFile.Apply(existing, ["example.com"]);
        Assert.Contains("10.0.0.1 printer\r\n", result);
        Assert.Contains("10.0.0.2 nas\r\n", result);
        Assert.Equal(1, result.Split(HostsFile.Begin).Length - 1);
        Assert.EndsWith("0.0.0.0 example.com\r\n:: example.com\r\n" + HostsFile.End + "\r\n", result);
        Assert.Equal(result, HostsFile.Apply(result, ["example.com"]));
    }

    [Fact]
    public void LfLineEndingsAreKept()
    {
        var result = HostsFile.Apply("127.0.0.1 localhost\n", ["example.com"]);
        Assert.DoesNotContain("\r", result);
        Assert.StartsWith("127.0.0.1 localhost\n" + HostsFile.Begin + "\n", result);
    }
}

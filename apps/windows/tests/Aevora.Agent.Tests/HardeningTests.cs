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

/// <summary>The engine's pipe unlock goes through the persistent guard when its store can keep unlock state.</summary>
public sealed class EngineUnlockPersistenceTests : IDisposable
{
    private static readonly byte[] Secret = Encoding.ASCII.GetBytes("12345678901234567890");
    private static readonly DateTimeOffset T0 = new(2027, 3, 10, 17, 0, 0, TimeSpan.FromHours(1));
    private readonly string _dir = Directory.CreateTempSubdirectory("aevora-engine-unlock-").FullName;

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    /// <summary>A fresh engine over the data folder, as the service builds at every start.</summary>
    private AgentEngine Start()
        => new(AgentRules.Parse("{}"), new FunLedger { Day = "2027-03-10" }, [], Secret, new JsonAgentStore(_dir), new FakeExeInfo());

    private static PipeResponse Unlock(AgentEngine e, string code, DateTimeOffset now) => e.Handle(new("unlock", Code: code), now);

    private static string Good(DateTimeOffset now) => Codes.Totp(Secret, now.ToUnixTimeSeconds());

    private static string Wrong(DateTimeOffset now)
    {
        var good = Enumerable.Range(-1, 3).Select(s => Codes.Totp(Secret, now.ToUnixTimeSeconds() + s * 30)).ToHashSet();
        return Enumerable.Range(0, 1000).Select(i => i.ToString("D6")).First(c => !good.Contains(c));
    }

    [Fact]
    public void LockoutSurvivesRestartingTheEngine()
    {
        var before = Start();
        for (int i = 0; i < 4; i++) Assert.Equal("wrong_code", Unlock(before, Wrong(T0), T0.AddMinutes(i)).Error);
        var fifth = Unlock(before, Wrong(T0), T0.AddMinutes(4));
        Assert.Equal("locked_out", fifth.Error);

        // The service restarts (or the PC reboots): the new engine still refuses even the right code until the lockout ends.
        var after = Start();
        var during = T0.AddMinutes(10);
        var refused = Unlock(after, Good(during), during);
        Assert.Equal("locked_out", refused.Error);
        Assert.Equal(fifth.LockedUntil, refused.LockedUntil);
        Assert.False(after.OverrideActive(during));
        var end = T0.AddMinutes(14);
        Assert.True(Unlock(after, Good(end), end).Ok);
    }

    [Fact]
    public void AcceptedCodeIsRejectedWhenReusedIncludingAfterARestart()
    {
        var engine = Start();
        var code = Good(T0);
        Assert.True(Unlock(engine, code, T0).Ok);
        Assert.Equal("wrong_code", Unlock(engine, code, T0.AddSeconds(20)).Error);
        Assert.Equal("wrong_code", Unlock(Start(), code, T0.AddSeconds(25)).Error);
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

    public static TheoryData<string> Encodings => new() { "utf8-bom", "utf16le", "utf16be", "utf8", "ansi" };

    [Theory]
    [MemberData(nameof(Encodings))]
    public void UpdateKeepsTheFileEncodingAndReplacesItWhole(string kind)
    {
        // "café" in a comment shows whether the bytes of the user's lines survive.
        const string text = "# caf\u00e9\r\n127.0.0.1 localhost\r\n";
        byte[] original = kind switch
        {
            "utf8-bom" => [0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(text)],
            "utf16le" => [0xFF, 0xFE, .. Encoding.Unicode.GetBytes(text)],
            "utf16be" => [0xFE, 0xFF, .. Encoding.BigEndianUnicode.GetBytes(text)],
            "utf8" => Encoding.UTF8.GetBytes(text),
            _ => Encoding.Latin1.GetBytes(text),   // ANSI (Windows-1252): 0xE9 alone is not valid UTF-8
        };
        string dir = Directory.CreateTempSubdirectory("aevora-hosts-").FullName;
        try
        {
            string path = Path.Combine(dir, "hosts");
            File.WriteAllBytes(path, original);

            Assert.True(HostsFile.Update(path, ["example.com"]));
            byte[] written = File.ReadAllBytes(path);
            string expected = HostsFile.Apply(text, ["example.com"]);
            byte[] expectedBytes = kind switch
            {
                "utf8-bom" => [0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(expected)],
                "utf16le" => [0xFF, 0xFE, .. Encoding.Unicode.GetBytes(expected)],
                "utf16be" => [0xFE, 0xFF, .. Encoding.BigEndianUnicode.GetBytes(expected)],
                "utf8" => Encoding.UTF8.GetBytes(expected),
                _ => Encoding.Latin1.GetBytes(expected),
            };
            Assert.Equal(expectedBytes, written);
            Assert.Equal(original, written[..original.Length]);
            Assert.Equal(path, Assert.Single(Directory.GetFiles(dir)));   // no temporary file left

            Assert.False(HostsFile.Update(path, ["example.com"]));
            Assert.Equal(written, File.ReadAllBytes(path));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void LfLineEndingsAreKept()
    {
        var result = HostsFile.Apply("127.0.0.1 localhost\n", ["example.com"]);
        Assert.DoesNotContain("\r", result);
        Assert.StartsWith("127.0.0.1 localhost\n" + HostsFile.Begin + "\n", result);
    }
}

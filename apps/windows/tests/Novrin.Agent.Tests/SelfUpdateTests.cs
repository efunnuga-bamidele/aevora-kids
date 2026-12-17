using System.Security.Cryptography;
using System.Text;
using Novrin.Agent.Core;
using static Novrin.Agent.Core.SelfUpdate;

namespace Novrin.Agent.Tests;

public sealed class SelfUpdateTests : IDisposable
{
    private static readonly Version V021 = new(0, 2, 1);
    private readonly string _dir = Directory.CreateTempSubdirectory("novrin-update-").FullName;

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    private static Release Rel(string tag, bool draft = false, bool pre = false, bool zip = true, bool sums = true)
    {
        var assets = new Dictionary<string, string>();
        if (zip) assets[ZipAssetName(tag)] = $"https://example.invalid/{tag}.zip";
        if (sums) assets[SumsAsset] = "https://example.invalid/SHA256SUMS.txt";
        return new Release(tag, draft, pre, assets);
    }

    [Fact]
    public void NewerPlainTagUpdates()
    {
        var d = Decide(V021, Rel("v0.2.2"));
        Assert.Equal(Kind.Update, d.Kind);
        Assert.Equal("NovrinKids-Windows-v0.2.2.zip", d.ZipName);
        // The release answer's own URLs (example.invalid here) are never used: only the fixed repository over HTTPS.
        Assert.Equal("https://github.com/efunnuga-bamidele/novrin-kids/releases/download/v0.2.2/NovrinKids-Windows-v0.2.2.zip", d.ZipUrl);
        Assert.Equal("https://github.com/efunnuga-bamidele/novrin-kids/releases/download/v0.2.2/SHA256SUMS.txt", d.SumsUrl);
        Assert.Equal(Kind.Update, Decide(V021, Rel("v0.10.0")).Kind);   // numeric, not string, comparison
    }

    [Fact]
    public void SuffixedTagIsSkippedEvenWhenNewer()
    {
        var d = Decide(V021, Rel("v0.3.0-rc1"));
        Assert.Equal(Kind.Skip, d.Kind);
        Assert.Contains("prerelease", d.Reason);
    }

    [Fact]
    public void EqualAndOlderAreUpToDate()
    {
        Assert.Equal(Kind.UpToDate, Decide(V021, Rel("v0.2.1")).Kind);
        Assert.Equal(Kind.UpToDate, Decide(V021, Rel("v0.2.0")).Kind);
        Assert.Equal(Kind.UpToDate, Decide(V021, Rel("v0.1.9")).Kind);
    }

    [Theory]
    [InlineData("0.2.2")]
    [InlineData("v0.2")]
    [InlineData("v0.2.2.1")]
    [InlineData("release-1")]
    public void MalformedTagIsSkipped(string tag) => Assert.Equal(Kind.Skip, Decide(V021, Rel(tag)).Kind);

    [Fact]
    public void DraftsPrereleasesAndMissingAssetsAreSkipped()
    {
        Assert.Equal(Kind.Skip, Decide(V021, Rel("v0.2.2", draft: true)).Kind);
        Assert.Equal(Kind.Skip, Decide(V021, Rel("v0.2.2", pre: true)).Kind);
        Assert.Equal(Kind.Skip, Decide(V021, Rel("v0.2.2", zip: false)).Kind);
        Assert.Equal(Kind.Skip, Decide(V021, Rel("v0.2.2", sums: false)).Kind);
    }

    [Fact]
    public void DevBuildUpdatesOnlyWhenForced()
    {
        var dev = Installed(new Version(0, 0, 0, 0));
        Assert.Equal(Kind.Skip, Decide(dev, Rel("v0.2.2")).Kind);
        Assert.Equal(Kind.Update, Decide(dev, Rel("v0.2.2"), force: true).Kind);
    }

    [Fact]
    public void ATagThatFailedToApplyIsNotDownloadedAgain()
    {
        Assert.Equal(Kind.Skip, Decide(V021, Rel("v0.2.2"), failedTag: "v0.2.2").Kind);
        Assert.Equal(Kind.Update, Decide(V021, Rel("v0.2.3"), failedTag: "v0.2.2").Kind);
    }

    [Fact]
    public void InstalledVersionComesFromTheAssembly()
    {
        Assert.Equal(new Version(1, 2, 3), Installed(new Version(1, 2, 3, 0)));
        Assert.Equal(new Version(0, 0, 0), Installed(null));
        Assert.Equal(new Version(1, 2, 3), ParseTag("v1.2.3-rc1"));
        Assert.Null(ParseTag("1.2.3"));
    }

    [Fact]
    public void ParsesGitHubLatestRelease()
    {
        const string json = """
            {"tag_name":"v0.2.2","draft":false,"prerelease":false,"assets":[
              {"name":"NovrinKids-Windows-v0.2.2.zip","browser_download_url":"https://github.com/x/a.zip"},
              {"name":"SHA256SUMS.txt","browser_download_url":"https://github.com/x/SHA256SUMS.txt"},
              {"name":7}]}
            """;
        var r = ParseRelease(json)!;
        Assert.Equal("v0.2.2", r.Tag);
        Assert.False(r.Draft || r.Prerelease);
        Assert.Equal(2, r.Assets.Count);
        Assert.True(ParseRelease("""{"tag_name":"v1.0.0","prerelease":true}""")!.Prerelease);
        Assert.Null(ParseRelease("not json"));
        Assert.Null(ParseRelease("""{"message":"Not Found"}"""));
    }

    [Fact]
    public void ChecksumMismatchRefuses()
    {
        var zip = Path.Combine(_dir, "NovrinKids-Windows-v0.2.2.zip");
        File.WriteAllBytes(zip, Encoding.ASCII.GetBytes("the real zip"));
        var good = Convert.ToHexStringLower(SHA256.HashData(Encoding.ASCII.GetBytes("the real zip")));
        var bad = Convert.ToHexStringLower(SHA256.HashData(Encoding.ASCII.GetBytes("something else")));
        var other = $"{bad}  install.ps1\n";
        Assert.True(Verify(zip, other + $"{good}  NovrinKids-Windows-v0.2.2.zip\r\n", "NovrinKids-Windows-v0.2.2.zip"));
        Assert.True(Verify(zip, $"{good.ToUpperInvariant()} *NovrinKids-Windows-v0.2.2.zip\n", "NovrinKids-Windows-v0.2.2.zip"));
        Assert.False(Verify(zip, other + $"{bad}  NovrinKids-Windows-v0.2.2.zip\n", "NovrinKids-Windows-v0.2.2.zip"));
        Assert.False(Verify(zip, other, "NovrinKids-Windows-v0.2.2.zip"));   // not listed
        Assert.False(Verify(zip, $"{good}  NovrinKids-Windows-v0.2.2.zip\n{bad}  NovrinKids-Windows-v0.2.2.zip\n", "NovrinKids-Windows-v0.2.2.zip"));
    }

    [Theory]
    [InlineData(NetworkCost.Unmetered, true)]
    [InlineData(NetworkCost.Metered, false)]
    [InlineData(NetworkCost.Unknown, false)]
    public void DownloadsOnlyOnAnUnmeteredConnection(NetworkCost cost, bool allowed) => Assert.Equal(allowed, MayDownload(cost));

    [Fact]
    public void ChecksAtMostOnceADay()
    {
        var now = new DateTimeOffset(2027, 1, 10, 12, 0, 0, TimeSpan.Zero);
        Assert.True(CheckDue(now, null));
        Assert.False(CheckDue(now, now.AddHours(-23)));
        Assert.True(CheckDue(now, now.AddHours(-24)));
        Assert.True(CheckDue(now, now.AddHours(2)));   // clock moved back
    }

    [Fact]
    public void RollsBackWhenTheNewServiceIsNotHealthyInTime()
    {
        var switched = new DateTimeOffset(2027, 1, 10, 12, 0, 0, TimeSpan.Zero);
        var soak = TimeSpan.FromMinutes(2);
        var timeout = TimeSpan.FromMinutes(3);
        var report = switched.AddSeconds(30);
        var later = switched.AddMinutes(2);
        Assert.Equal(Verdict.Healthy, AfterSwitch("0.2.2", true, true, "0.2.2", report, switched, later, soak, timeout));
        Assert.Equal(Verdict.Wait, AfterSwitch("0.2.2", true, true, null, null, switched, later, soak, timeout));
        Assert.Equal(Verdict.RollBack, AfterSwitch("0.2.2", true, true, null, null, switched, switched.AddMinutes(3), soak, timeout));
        // A report from the old version, or one written before the switch, or a stopped service, is not health.
        Assert.Equal(Verdict.RollBack, AfterSwitch("0.2.2", true, true, "0.2.1", report, switched, switched.AddMinutes(4), soak, timeout));
        Assert.Equal(Verdict.RollBack, AfterSwitch("0.2.2", true, true, "0.2.2", switched.AddSeconds(-1), switched, switched.AddMinutes(4), soak, timeout));
        Assert.Equal(Verdict.RollBack, AfterSwitch("0.2.2", false, true, "0.2.2", report, switched, switched.AddMinutes(4), soak, timeout));
    }

    [Fact]
    public void HealthyOnlyAfterTheSoakAndInTheSameProcess()
    {
        var switched = new DateTimeOffset(2027, 1, 10, 12, 0, 0, TimeSpan.Zero);
        var soak = TimeSpan.FromMinutes(2);
        var timeout = TimeSpan.FromMinutes(3);
        var report = switched.AddSeconds(30);
        // A report 30 s after the start is not enough: it must still run at the end of the soak.
        Assert.Equal(Verdict.Wait, AfterSwitch("0.2.2", true, true, "0.2.2", report, switched, switched.AddSeconds(35), soak, timeout));
        Assert.Equal(Verdict.Wait, AfterSwitch("0.2.2", true, true, "0.2.2", report, switched, switched.AddSeconds(119), soak, timeout));
        Assert.Equal(Verdict.Wait, AfterSwitch("0.2.2", false, true, "0.2.2", report, switched, switched.AddMinutes(2), soak, timeout));
        // Its process ended or was restarted (by the restart-on-failure) since it was first seen: rolled back at once.
        Assert.Equal(Verdict.RollBack, AfterSwitch("0.2.2", true, false, "0.2.2", report, switched, switched.AddMinutes(1), soak, timeout));
        Assert.Equal(Verdict.RollBack, AfterSwitch("0.2.2", true, false, "0.2.2", report, switched, switched.AddMinutes(2), soak, timeout));
    }

    [Theory]
    [InlineData("\"C:\\Program Files\\Novrin\\v0.3.1\\agent\\Novrin.Agent.exe\"", "C:\\Program Files\\Novrin\\v0.3.1\\agent\\Novrin.Agent.exe")]
    [InlineData("\"C:\\Program Files\\Novrin\\Agent\\Novrin.Agent.exe\" --flag \"x\"", "C:\\Program Files\\Novrin\\Agent\\Novrin.Agent.exe")]
    [InlineData("  \"C:\\Novrin\\Agent\\Novrin.Agent.exe\"  ", "C:\\Novrin\\Agent\\Novrin.Agent.exe")]
    [InlineData("C:\\Novrin\\Agent\\Novrin.Agent.exe --flag", "C:\\Novrin\\Agent\\Novrin.Agent.exe")]
    [InlineData("\"C:\\unclosed", null)]
    [InlineData("\"\"", null)]
    [InlineData("  ", null)]
    public void ServiceImagePathIsParsed(string image, string? exe) => Assert.Equal(exe, ImageExe(image));

    [Fact]
    public void InsideMeansUnderTheFolderNotBesideIt()
    {
        var dir = Path.Combine(_dir, "v0.3.1");
        Assert.True(IsInside(Path.Combine(dir, "agent", "Novrin.Agent.exe"), dir));
        Assert.True(IsInside(dir + Path.DirectorySeparatorChar, dir));
        Assert.False(IsInside(Path.Combine(_dir, "v0.3.10", "agent", "Novrin.Agent.exe"), dir));
        Assert.False(IsInside(Path.Combine(_dir, "v0.3.0", "agent", "Novrin.Agent.exe"), dir));
        Assert.False(IsInside(null, dir));
    }

    [Fact]
    public void ZipsThatUnpackTooLargeAreRefused()
    {
        using var zip = new MemoryStream();
        using (var a = new System.IO.Compression.ZipArchive(zip, System.IO.Compression.ZipArchiveMode.Create, leaveOpen: true))
            foreach (var name in new[] { "agent/a.bin", "tray/b.bin" })
                using (var w = a.CreateEntry(name).Open()) w.Write(new byte[600]);
        zip.Position = 0;
        var target = Path.Combine(_dir, "big.partial");
        Assert.Throws<InvalidDataException>(() => Extract(zip, target, maxBytes: 1199));
        Assert.False(Directory.Exists(target));
        zip.Position = 0;
        Extract(zip, target, maxBytes: 1200);
        Assert.Equal(600, new FileInfo(Path.Combine(target, "tray", "b.bin")).Length);
        Assert.Equal(1L << 30, MaxExtractedBytes);
    }

    [Fact]
    public void InstallRootSkipsAVersionFolder()
    {
        var root = Path.Combine(_dir, "Novrin");
        Assert.Equal(root, InstallRoot(Path.Combine(root, "Agent")));
        Assert.Equal(root, InstallRoot(Path.Combine(root, "v0.2.2", "Agent") + Path.DirectorySeparatorChar));
    }

    [Theory]
    [InlineData("v1.2.3\n")]
    [InlineData("v1.2.3\r\n")]
    [InlineData("v\u0661.2.3")]   // Arabic-Indic digit one: matched by \d, refused by int.Parse
    [InlineData("v1.2.3/../../x")]
    public void TagsWithNewlinesOrNonAsciiDigitsAreRefused(string tag)
    {
        Assert.Null(ParseTag(tag));
        Assert.Equal(Kind.Skip, Decide(V021, Rel(tag)).Kind);
        Assert.False(MayApply(V021, tag));
    }

    [Fact]
    public void NeverADowngradeOrTheSameVersion()
    {
        Assert.True(MayApply(V021, "v0.2.2"));
        Assert.False(MayApply(V021, "v0.2.1"));
        Assert.False(MayApply(V021, "v0.1.9"));
        Assert.False(MayApply(V021, "v0.3.0-rc1"));
        Assert.True(MayApply(new Version(0, 0, 0), "v0.1.0"));   // development build, forced by an administrator
    }

    [Fact]
    public void VersionFolderIsUnderTheInstallRoot()
    {
        var root = Path.Combine(_dir, "Novrin");
        var p = StagedPaths(root, "v0.2.2");
        Assert.Equal(Path.Combine(root, "v0.2.2"), p.Dir);
        Assert.Equal(Path.Combine(root, "v0.2.2", "agent", "Novrin.Agent.exe"), p.AgentExe);
        Assert.Equal(Path.Combine(root, "v0.2.2", "tray", "Novrin.Tray.exe"), p.TrayExe);
    }

    [Fact]
    public async Task DownloadsLargerThanTheLimitAreRefused()
    {
        using var to = new MemoryStream();
        await CopyLimitedAsync(new MemoryStream(new byte[100]), to, 100, CancellationToken.None);
        Assert.Equal(100, to.Length);
        await Assert.ThrowsAsync<InvalidDataException>(() => CopyLimitedAsync(new MemoryStream(new byte[101]), new MemoryStream(), 100, CancellationToken.None));
        Assert.True(MaxSumsBytes < MaxZipBytes && MaxReleaseJsonBytes < MaxZipBytes);
    }

    [Fact]
    public void StreamIsVerifiedAndRewoundForExtraction()
    {
        var bytes = Encoding.ASCII.GetBytes("the real zip");
        var good = Convert.ToHexStringLower(SHA256.HashData(bytes));
        using var s = new MemoryStream(bytes);
        s.Position = 5;
        Assert.True(Verify(s, $"{good}  a.zip\n", "a.zip"));
        Assert.Equal(0, s.Position);
        Assert.False(Verify(s, $"{good}  b.zip\n", "a.zip"));
    }

    [Theory]
    [InlineData("../evil.txt")]
    [InlineData("agent/../../evil.txt")]
    public void ZipEntriesOutsideTheFolderAreRefused(string entry)
    {
        using var zip = new MemoryStream();
        using (var a = new System.IO.Compression.ZipArchive(zip, System.IO.Compression.ZipArchiveMode.Create, leaveOpen: true))
        using (var w = new StreamWriter(a.CreateEntry(entry).Open())) w.Write("x");
        zip.Position = 0;
        var target = Path.Combine(_dir, "inner", "v0.2.2.partial");
        Assert.ThrowsAny<IOException>(() => Extract(zip, target));
        Assert.False(File.Exists(Path.Combine(_dir, "inner", "evil.txt")));
        Assert.False(File.Exists(Path.Combine(_dir, "evil.txt")));
    }

    [Fact]
    public void OldVersionFolderIsInUseWhileANovrinProgramRunsFromIt()
    {
        var dir = Path.Combine(_dir, "v0.2.1");
        Assert.True(InUse(dir, [Path.Combine(_dir, "v0.2.2", "agent", "Novrin.Agent.exe"), Path.Combine(dir, "tray", "Novrin.Tray.exe")]));
        // A program that could not be read keeps every folder.
        Assert.True(InUse(dir, [Path.Combine(_dir, "v0.2.2", "agent", "Novrin.Agent.exe"), null]));
        // Not a folder beside it whose name only starts the same.
        Assert.False(InUse(dir, [Path.Combine(_dir, "v0.2.10", "tray", "Novrin.Tray.exe"), Path.Combine(_dir, "Agent", "Novrin.Agent.exe")]));
        Assert.False(InUse(dir, []));
    }

    private Pending PendingFor(string tag, DateTimeOffset at) => new(tag, $"\"{Path.Combine(_dir, "Agent", "Novrin.Agent.exe")}\"", null, at);

    [Fact]
    public void OnPendingNoneWithoutAMarker()
        => Assert.Equal(PendingAction.None, OnPending(null, Path.Combine(_dir, "v0.2.2", "agent", "Novrin.Agent.exe"), _dir, false, DateTimeOffset.UtcNow));

    [Fact]
    public void OnPendingWaitsWhileTheUpdaterRuns()
    {
        var at = DateTimeOffset.UtcNow.AddHours(-1);
        // Even long after the switch, and even from another folder: the updater decides.
        Assert.Equal(PendingAction.Wait, OnPending(PendingFor("v0.2.2", at), Path.Combine(_dir, "v0.2.2", "agent", "Novrin.Agent.exe"), _dir, true, DateTimeOffset.UtcNow));
        Assert.Equal(PendingAction.Wait, OnPending(PendingFor("v0.2.2", at), Path.Combine(_dir, "Agent", "Novrin.Agent.exe"), _dir, true, DateTimeOffset.UtcNow));
    }

    [Fact]
    public void OnPendingStaleWhenNotRunningFromTheNewFolder()
    {
        var now = DateTimeOffset.UtcNow;
        var p = PendingFor("v0.2.2", now.AddHours(-1));
        Assert.Equal(PendingAction.Stale, OnPending(p, Path.Combine(_dir, "Agent", "Novrin.Agent.exe"), _dir, false, now));
        Assert.Equal(PendingAction.Stale, OnPending(p, Path.Combine(_dir, "v0.2.20", "agent", "Novrin.Agent.exe"), _dir, false, now));
        Assert.Equal(PendingAction.Stale, OnPending(p, null, _dir, false, now));
        Assert.Equal(PendingAction.Stale, OnPending(PendingFor("v0.2.2-rc1", now.AddHours(-1)), Path.Combine(_dir, "v0.2.2-rc1", "agent", "Novrin.Agent.exe"), _dir, false, now));
        Assert.Equal(PendingAction.Stale, OnPending(PendingFor("", now.AddHours(-1)), Path.Combine(_dir, "agent", "Novrin.Agent.exe"), _dir, false, now));
    }

    [Fact]
    public void OnPendingRollsBackAnUncommittedSwitchAfterTheGrace()
    {
        var exe = Path.Combine(_dir, "v0.2.2", "agent", "Novrin.Agent.exe");
        var switched = DateTimeOffset.UtcNow;
        var p = PendingFor("v0.2.2", switched);
        Assert.Equal(PendingAction.Wait, OnPending(p, exe, _dir, false, switched));
        Assert.Equal(PendingAction.Wait, OnPending(p, exe, _dir, false, switched.AddMinutes(14)));
        Assert.Equal(PendingAction.RollBack, OnPending(p, exe, _dir, false, switched.AddMinutes(15)));
        Assert.Equal(PendingAction.RollBack, OnPending(p, exe, _dir, false, switched.AddDays(3)));
        // The clock moved back: the switch's age is unknown.
        Assert.Equal(PendingAction.RollBack, OnPending(p, exe, _dir, false, switched.AddSeconds(-1)));
        Assert.Equal(PendingAction.RollBack, OnPending(p, exe, _dir, false, switched.AddMinutes(2), TimeSpan.FromMinutes(1)));
    }

    [Fact]
    public void RollBackProgramOnlyAnExistingProgramInsideTheInstallRoot()
    {
        var oldExe = Path.Combine(_dir, "Agent", "Novrin.Agent.exe");
        var newDir = Path.Combine(_dir, "v0.2.2");
        Assert.Null(RollBackProgram($"\"{oldExe}\"", _dir, newDir));   // missing
        Directory.CreateDirectory(Path.GetDirectoryName(oldExe)!);
        File.WriteAllText(oldExe, "x");
        Assert.Equal(oldExe, RollBackProgram($"\"{oldExe}\"", _dir, newDir));
        Assert.Equal(oldExe, RollBackProgram(oldExe, _dir, newDir));
        Assert.Null(RollBackProgram(null, _dir, newDir));
        Assert.Null(RollBackProgram("\"unclosed", _dir, newDir));
        // Outside the install root, or in the new version's own folder.
        Assert.Null(RollBackProgram($"\"{oldExe}\"", Path.Combine(_dir, "elsewhere"), newDir));
        var inNew = Path.Combine(newDir, "agent", "Novrin.Agent.exe");
        Directory.CreateDirectory(Path.GetDirectoryName(inNew)!);
        File.WriteAllText(inNew, "x");
        Assert.Null(RollBackProgram($"\"{inNew}\"", _dir, newDir));
    }

    private static readonly TimeSpan Up = TimeSpan.FromHours(1);

    [Fact]
    public void ShouldRollBackOnceStoppedOrPastTheGrace()
    {
        var at = new DateTimeOffset(2026, 12, 17, 9, 0, 0, TimeSpan.Zero);
        Assert.Equal(new RollBackDecision(false, false), ShouldRollBack(false, at, at.AddMinutes(1), Up, false));   // starting or running: may still be committed
        Assert.Equal(new RollBackDecision(true, true), ShouldRollBack(true, at, at.AddMinutes(1), Up, false));      // ended without ever reporting healthy: failed
        Assert.Equal(new RollBackDecision(true, false), ShouldRollBack(false, at, at + PendingGrace, Up, true));    // running, never committed: retried later
        Assert.Equal(new RollBackDecision(true, false), ShouldRollBack(false, at, at + PendingGrace, Up, false));
        Assert.Equal(new RollBackDecision(true, false), ShouldRollBack(false, at, at.AddMinutes(-1), Up, false));   // the clock moved back
        Assert.Equal(new RollBackDecision(false, false), ShouldRollBack(false, at, at.AddMinutes(4), Up, false, TimeSpan.FromMinutes(5)));
    }

    [Fact]
    public void ShouldRollBackLeavesAStoppedServiceAloneJustAfterBoot()
    {
        var at = new DateTimeOffset(2026, 12, 17, 9, 0, 0, TimeSpan.Zero);
        // The task can run before the Service Control Manager starts the service at boot.
        Assert.Equal(new RollBackDecision(false, false), ShouldRollBack(true, at, at.AddMinutes(1), TimeSpan.FromMinutes(1), false));
        Assert.Equal(new RollBackDecision(false, false), ShouldRollBack(true, at, at.AddMinutes(1), BootGrace - TimeSpan.FromSeconds(1), false));
        Assert.Equal(new RollBackDecision(true, true), ShouldRollBack(true, at, at.AddMinutes(1), BootGrace, false));
        // Past the switch's grace it is undone even then, but not recorded as failed.
        Assert.Equal(new RollBackDecision(true, false), ShouldRollBack(true, at, at + PendingGrace, TimeSpan.FromMinutes(1), false));
    }

    [Fact]
    public void AStoppedVersionThatReportedHealthyIsRolledBackButNotRecordedAsFailed()
    {
        var at = new DateTimeOffset(2026, 12, 17, 9, 0, 0, TimeSpan.Zero);
        // A restart of the PC during the soak: it ran and reported healthy, so it is tried again at the next check.
        Assert.Equal(new RollBackDecision(true, false), ShouldRollBack(true, at, at.AddMinutes(5), Up, true));
    }

    [Fact]
    public void HealthSeenAfterOnlyForTheNewVersionSinceTheSwitch()
    {
        var at = new DateTimeOffset(2026, 12, 17, 9, 0, 0, TimeSpan.Zero);
        Assert.True(HealthSeenAfter("v0.2.2", "0.2.2", at.AddSeconds(30), at));
        Assert.True(HealthSeenAfter("v0.2.2", "0.2.2", at, at));
        Assert.False(HealthSeenAfter("v0.2.2", "0.2.2", at.AddSeconds(-1), at));   // from before the switch
        Assert.False(HealthSeenAfter("v0.2.2", "0.2.1", at.AddSeconds(30), at));   // the previous version
        Assert.False(HealthSeenAfter("v0.2.2", null, null, at));
        Assert.False(HealthSeenAfter("bad", "0.2.2", at.AddSeconds(30), at));
    }

    private string Program(params string[] parts)
    {
        var exe = Path.Combine(new[] { _dir }.Concat(parts).ToArray());
        Directory.CreateDirectory(Path.GetDirectoryName(exe)!);
        File.WriteAllText(exe, "x");
        return exe;
    }

    [Fact]
    public void UnreadablePendingRollsBackToThisProgramWhenTheServiceIsInAnotherVersionFolder()
    {
        var oldExe = Program("v0.2.1", "agent", "Novrin.Agent.exe");
        var oldTray = Program("v0.2.1", "tray", "Novrin.Tray.exe");
        var image = $"\"{Path.Combine(_dir, "v0.2.2", "agent", "Novrin.Agent.exe")}\"";
        Assert.Equal(new UnreadablePending("v0.2.2", Path.Combine(_dir, "v0.2.2"), oldExe, oldTray), ForUnreadablePending(image, oldExe, _dir));
        // From the install's own Agent folder, whose tray is <root>\Tray; no tray there: none.
        var installExe = Program("Agent", "Novrin.Agent.exe");
        Assert.Equal(new UnreadablePending("v0.2.2", Path.Combine(_dir, "v0.2.2"), installExe, null), ForUnreadablePending(image, installExe, _dir));
        var installTray = Program("Tray", "Novrin.Tray.exe");
        Assert.Equal(installTray, ForUnreadablePending(image, installExe, _dir)!.OldTray);
    }

    [Fact]
    public void UnreadablePendingIsOnlyRemovedWhenThereIsNoOtherVersionFolderToUndo()
    {
        var oldExe = Program("v0.2.1", "agent", "Novrin.Agent.exe");
        string Image(params string[] parts) => $"\"{Path.Combine(new[] { _dir }.Concat(parts).ToArray())}\"";
        // The service already points at this program's folder: the switch never happened or was undone.
        Assert.Null(ForUnreadablePending(Image("v0.2.1", "agent", "Novrin.Agent.exe"), oldExe, _dir));
        // Not a plain version folder, or not one at all.
        Assert.Null(ForUnreadablePending(Image("Agent", "Novrin.Agent.exe"), oldExe, _dir));
        Assert.Null(ForUnreadablePending(Image("v0.2.2-rc1", "agent", "Novrin.Agent.exe"), oldExe, _dir));
        Assert.Null(ForUnreadablePending(Image("v0.2.2.partial", "agent", "Novrin.Agent.exe"), oldExe, _dir));
        Assert.Null(ForUnreadablePending($"\"{Path.Combine(Path.GetTempPath(), "v0.2.2", "agent", "Novrin.Agent.exe")}\"", oldExe, _dir));
        Assert.Null(ForUnreadablePending("", oldExe, _dir));
        // This program missing, unknown, or outside the install root.
        var newImage = Image("v0.2.2", "agent", "Novrin.Agent.exe");
        Assert.Null(ForUnreadablePending(newImage, Path.Combine(_dir, "v0.2.0", "agent", "Novrin.Agent.exe"), _dir));
        Assert.Null(ForUnreadablePending(newImage, null, _dir));
        Assert.Null(ForUnreadablePending(newImage, oldExe, Path.Combine(_dir, "elsewhere")));
    }

    public sealed record Marker(string Tag);

    [Fact]
    public void JsonFileTellsAnUnreadableFileFromNone()
    {
        var path = Path.Combine(_dir, "update", "pending.json");
        Assert.Null(JsonFile.Read<Marker>(path, System.Text.Json.JsonSerializerOptions.Default, out var unreadable));
        Assert.False(unreadable);
        JsonFile.Write(path, new Marker("v0.2.2"), System.Text.Json.JsonSerializerOptions.Default);
        JsonFile.Write(path, new Marker("v0.2.3"), System.Text.Json.JsonSerializerOptions.Default);   // replaces it
        Assert.Equal(new Marker("v0.2.3"), JsonFile.Read<Marker>(path, System.Text.Json.JsonSerializerOptions.Default, out unreadable));
        Assert.False(unreadable);
        Assert.False(File.Exists(path + ".tmp"));
        foreach (var torn in new[] { "", "{\"Tag\": \"v0", "\0\0\0\0", "null" })
        {
            File.WriteAllText(path, torn);
            Assert.Null(JsonFile.Read<Marker>(path, System.Text.Json.JsonSerializerOptions.Default, out unreadable));
            Assert.True(unreadable, $"'{torn}'");
        }
    }
}

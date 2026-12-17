using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Novrin.Agent.Core;

/// <summary>
/// Pure decision rules for the agent's self-update (docs/WINDOWS_INSTALL.md, "Automatic updates"), mirroring the
/// Android app's UpdateCheck.kt: the latest published release only, plain vMAJOR.MINOR.PATCH tags, only when newer,
/// the zip checked against the same release's SHA256SUMS.txt. Platform-neutral so it runs in the Linux unit tests.
/// </summary>
public static partial class SelfUpdate
{
    /// <summary>The only repository updates come from; every URL the updater fetches is built from it (HTTPS only).</summary>
    public const string Repo = "efunnuga-bamidele/novrin-kids";
    public const string LatestUrl = $"https://api.github.com/repos/{Repo}/releases/latest";
    public const string UserAgent = "NovrinKids";
    public const string SumsAsset = "SHA256SUMS.txt";
    /// <summary>At most one check a day.</summary>
    public static readonly TimeSpan CheckInterval = TimeSpan.FromDays(1);

    public static string ZipAssetName(string tag) => $"NovrinKids-Windows-{tag}.zip";

    /// <summary>
    /// Where a release asset is downloaded from. Built from <see cref="Repo"/> and the checked tag, never taken from the
    /// release answer, so the answer cannot point the download anywhere else. GitHub redirects it to its own HTTPS storage.
    /// </summary>
    public static string DownloadUrl(string tag, string assetName) => $"https://github.com/{Repo}/releases/download/{tag}/{assetName}";

    /// <summary>Size limits: the release answer, the sums file, and the zip (about 96 MB today).</summary>
    public const long MaxReleaseJsonBytes = 1 << 20;
    public const long MaxSumsBytes = 64 << 10;
    public const long MaxZipBytes = 300L << 20;

    // ASCII digits only (\d also matches other scripts' digits, which int.Parse refuses) and \z, not $ (which also
    // matches before a final newline, letting "v1.2.3\n" through into folder names).
    [GeneratedRegex(@"^v([0-9]{1,9})\.([0-9]{1,9})\.([0-9]{1,9})(-[0-9A-Za-z._+-]+)?\z")]
    private static partial Regex TagPattern();

    [GeneratedRegex(@"^([0-9a-fA-F]{64}) [ *](.+)$")]
    private static partial Regex SumsLine();

    /// <summary>MAJOR.MINOR.PATCH of a tag such as "v0.2.3" or "v0.2.3-rc1"; null when malformed.</summary>
    public static Version? ParseTag(string tag)
    {
        var m = TagPattern().Match(tag);
        return m.Success ? new Version(int.Parse(m.Groups[1].Value), int.Parse(m.Groups[2].Value), int.Parse(m.Groups[3].Value)) : null;
    }

    /// <summary>The running agent's MAJOR.MINOR.PATCH from its assembly version (release builds carry the tag's).</summary>
    public static Version Installed(Version? assemblyVersion)
        => assemblyVersion is null ? new Version(0, 0, 0) : new Version(assemblyVersion.Major, assemblyVersion.Minor, Math.Max(assemblyVersion.Build, 0));

    /// <summary>The fields of GitHub's "latest release" response that the updater uses: asset name to download URL.</summary>
    public sealed record Release(string Tag, bool Draft, bool Prerelease, IReadOnlyDictionary<string, string> Assets);

    /// <summary>Parses GET /repos/{owner}/{repo}/releases/latest. Null when the body is not a release.</summary>
    public static Release? ParseRelease(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var o = doc.RootElement;
            if (o.ValueKind != JsonValueKind.Object || !o.TryGetProperty("tag_name", out var tag) || tag.ValueKind != JsonValueKind.String) return null;
            var assets = new Dictionary<string, string>(StringComparer.Ordinal);
            if (o.TryGetProperty("assets", out var list) && list.ValueKind == JsonValueKind.Array)
                foreach (var a in list.EnumerateArray())
                    if (a.ValueKind == JsonValueKind.Object
                        && a.TryGetProperty("name", out var n) && n.ValueKind == JsonValueKind.String
                        && a.TryGetProperty("browser_download_url", out var u) && u.ValueKind == JsonValueKind.String)
                        assets[n.GetString()!] = u.GetString()!;
            return new Release(tag.GetString()!, Flag(o, "draft"), Flag(o, "prerelease"), assets);
        }
        catch (JsonException) { return null; }
    }

    private static bool Flag(JsonElement o, string name) => o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.True;

    public enum Kind { UpToDate, Skip, Update }

    /// <param name="Reason">For the log.</param>
    public sealed record Decision(Kind Kind, string Reason, string? Tag = null, string? ZipName = null, string? ZipUrl = null, string? SumsUrl = null);

    /// <summary>
    /// Whether to install <paramref name="release"/> over the running <paramref name="installed"/> version. A dev build
    /// (0.0.0) never updates unless <paramref name="force"/>. A tag that already failed to apply on this PC
    /// (<paramref name="failedTag"/>) is not downloaded again.
    /// </summary>
    public static Decision Decide(Version installed, Release release, string? failedTag = null, bool force = false)
    {
        if (release.Draft || release.Prerelease) return new(Kind.Skip, $"release {release.Tag} is a draft or prerelease");
        var offered = ParseTag(release.Tag);
        if (offered is null) return new(Kind.Skip, $"release tag '{release.Tag}' is not vMAJOR.MINOR.PATCH");
        // v0.2.0-rc1 builds as 0.2.0, so a PC that installed it would never take the final v0.2.0.
        if (release.Tag.Contains('-')) return new(Kind.Skip, $"release tag '{release.Tag}' is a prerelease");
        if (installed == new Version(0, 0, 0) && !force) return new(Kind.Skip, "development build (0.0.0); not updated unless forced");
        if (offered <= installed) return new(Kind.UpToDate, $"{release.Tag} is not newer than {installed}");
        if (release.Tag == failedTag) return new(Kind.Skip, $"{release.Tag} already failed to apply on this PC");
        var zip = ZipAssetName(release.Tag);
        if (!release.Assets.ContainsKey(zip)) return new(Kind.Skip, $"release {release.Tag} has no {zip}");
        if (!release.Assets.ContainsKey(SumsAsset)) return new(Kind.Skip, $"release {release.Tag} has no {SumsAsset}");
        return new(Kind.Update, $"{release.Tag} is newer than {installed}", release.Tag, zip, DownloadUrl(release.Tag, zip), DownloadUrl(release.Tag, SumsAsset));
    }

    /// <summary>
    /// The SHA-256 (lowercase hex) that a sha256sum-style file lists for <paramref name="fileName"/>, or null when it is
    /// missing, malformed or listed twice with different values.
    /// </summary>
    public static string? Sha256For(string sums, string fileName)
    {
        var found = sums.Split('\n')
            .Select(l => SumsLine().Match(l.TrimEnd('\r')))
            .Where(m => m.Success && m.Groups[2].Value == fileName)
            .Select(m => m.Groups[1].Value.ToLowerInvariant())
            .Distinct()
            .ToList();
        return found.Count == 1 ? found[0] : null;
    }

    /// <summary>True only when the file's SHA-256 is the one the sums file lists for <paramref name="fileName"/>.</summary>
    public static bool Verify(string path, string sums, string fileName)
    {
        using var f = File.OpenRead(path);
        return Verify(f, sums, fileName);
    }

    /// <summary>
    /// The same check on an open stream, read from the start and left at the start. The updater opens the zip once,
    /// denying writes, checks it and extracts from that same handle, so nothing can change it in between.
    /// </summary>
    public static bool Verify(Stream zip, string sums, string fileName)
    {
        var expected = Sha256For(sums, fileName);
        if (expected is null) return false;
        zip.Position = 0;
        var ok = Convert.ToHexStringLower(SHA256.HashData(zip)) == expected;
        zip.Position = 0;
        return ok;
    }

    /// <summary>
    /// Extracts a verified zip into <paramref name="dir"/>. The framework refuses an entry whose path leads outside
    /// <paramref name="dir"/> ("../", absolute paths) with an IOException, and zip entries cannot be links.
    /// </summary>
    /// <remarks>A zip whose entries add up to more than <paramref name="maxBytes"/> unpacked
    /// (<see cref="MaxExtractedBytes"/>) is refused with an InvalidDataException before anything is written.</remarks>
    public static void Extract(Stream zip, string dir, long maxBytes = MaxExtractedBytes)
    {
        long total = 0;
        using (var archive = new ZipArchive(zip, ZipArchiveMode.Read, leaveOpen: true))
            foreach (var entry in archive.Entries)
                if ((total += entry.Length) > maxBytes) throw new InvalidDataException($"the zip unpacks to more than {maxBytes} bytes; refused");
        zip.Position = 0;
        ZipFile.ExtractToDirectory(zip, dir, overwriteFiles: false);
    }

    /// <summary>What a zip may unpack to, all entries together.</summary>
    public const long MaxExtractedBytes = 1L << 30;

    /// <summary>Copies at most <paramref name="max"/> bytes; more is refused with an InvalidDataException.</summary>
    public static async Task CopyLimitedAsync(Stream from, Stream to, long max, CancellationToken ct)
    {
        var buffer = new byte[81920];
        long total = 0;
        int n;
        while ((n = await from.ReadAsync(buffer, ct)) > 0)
        {
            total += n;
            if (total > max) throw new InvalidDataException($"download is larger than {max} bytes; refused");
            await to.WriteAsync(buffer.AsMemory(0, n), ct);
        }
    }

    /// <summary>
    /// The last check before the switch, made again by the updater on the plan it is given: a plain vMAJOR.MINOR.PATCH
    /// tag strictly newer than the running version. Never a downgrade or a reinstall of the same version. A development
    /// build (0.0.0, which only updates when an administrator forces it) may take any plain tag.
    /// </summary>
    public static bool MayApply(Version running, string tag)
    {
        if (tag.Contains('-') || ParseTag(tag) is not { } offered) return false;
        return running == new Version(0, 0, 0) || offered > running;
    }

    /// <summary>The version folder for <paramref name="tag"/> under the install root and the two programs in it.</summary>
    public sealed record Staged(string Dir, string AgentExe, string TrayExe);

    public static Staged StagedPaths(string installRoot, string tag)
    {
        var dir = Path.Combine(installRoot, tag);
        return new Staged(dir, Path.Combine(dir, "agent", "Novrin.Agent.exe"), Path.Combine(dir, "tray", "Novrin.Tray.exe"));
    }

    /// <summary>Connection cost as Windows reports it; unknown counts as metered.</summary>
    public enum NetworkCost { Unknown, Unmetered, Metered }

    /// <summary>Downloads only on a connection Windows reports as unmetered.</summary>
    public static bool MayDownload(NetworkCost cost) => cost == NetworkCost.Unmetered;

    /// <summary>Due when never checked, a day has passed, or the last check is in the future (the clock moved back).</summary>
    public static bool CheckDue(DateTimeOffset now, DateTimeOffset? lastCheck)
        => lastCheck is not { } last || last > now || now - last >= CheckInterval;

    public enum Verdict { Healthy, Wait, RollBack }

    /// <summary>
    /// After switching to the new version: healthy only once at least <paramref name="soak"/> has passed since the switch
    /// and the new service is still running, in the same process (<paramref name="sameProcess"/>: not ended or restarted
    /// since it was first seen running), and has written a health report for <paramref name="expectedVersion"/> since the
    /// switch. Roll back at once when its process ended or changed, or when it is not healthy within
    /// <paramref name="timeout"/> of the switch; otherwise keep waiting.
    /// </summary>
    public static Verdict AfterSwitch(string expectedVersion, bool serviceRunning, bool sameProcess, string? healthVersion, DateTimeOffset? healthAt,
        DateTimeOffset switchedAt, DateTimeOffset now, TimeSpan soak, TimeSpan timeout)
    {
        if (!sameProcess) return Verdict.RollBack;
        var elapsed = now - switchedAt;
        if (elapsed >= soak && serviceRunning && healthVersion == expectedVersion && healthAt is { } at && at >= switchedAt) return Verdict.Healthy;
        return elapsed >= timeout ? Verdict.RollBack : Verdict.Wait;
    }

    /// <summary>
    /// The program of a service image path: the quoted part of <c>"C:\a b\Novrin.Agent.exe" args</c>, or an unquoted
    /// path up to and including ".exe". Null when a quote is not closed or the path is empty.
    /// </summary>
    public static string? ImageExe(string imagePath)
    {
        var s = imagePath.Trim();
        if (s.StartsWith('"'))
        {
            var end = s.IndexOf('"', 1);
            return end > 1 ? s[1..end] : null;
        }
        var exe = s.IndexOf(".exe", StringComparison.OrdinalIgnoreCase);
        return exe >= 0 ? s[..(exe + 4)] : s.Length > 0 ? s : null;
    }

    /// <summary>True when <paramref name="path"/> is <paramref name="dir"/> or anything under it (not a folder beside it
    /// whose name only starts the same, such as v0.3.10 beside v0.3.1).</summary>
    public static bool IsInside(string? path, string dir)
    {
        if (string.IsNullOrWhiteSpace(path)) return false;
        var d = Path.TrimEndingDirectorySeparator(Path.GetFullPath(dir));
        var p = Path.TrimEndingDirectorySeparator(Path.GetFullPath(path));
        return string.Equals(p, d, StringComparison.OrdinalIgnoreCase) || p.StartsWith(d + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>True when a running program is in <paramref name="dir"/>, or when one could not be read (null): kept.</summary>
    public static bool InUse(string dir, IEnumerable<string?> runningPrograms) => runningPrograms.Any(exe => exe is null || IsInside(exe, dir));

    /// <summary>
    /// The folder that holds the version folders: the parent of the agent's folder (&lt;InstallDir&gt;\Agent), or its
    /// grandparent when the agent already runs from a version folder (&lt;InstallDir&gt;\v1.2.3\Agent).
    /// </summary>
    public static string InstallRoot(string agentDir)
    {
        var parent = Path.GetDirectoryName(Path.TrimEndingDirectorySeparator(agentDir)) ?? "";
        var name = Path.GetFileName(parent);
        return ParseTag(name) is not null && !name.Contains('-') ? Path.GetDirectoryName(parent) ?? parent : parent;
    }

    /// <summary>
    /// update\pending.json, written by the updater just before it switches the service to <paramref name="Tag"/>'s folder
    /// and deleted when it keeps the new version (commit) or restores the previous path (rollback). Still there after a
    /// restart of the PC means the switch was never committed.
    /// </summary>
    public sealed record Pending(string Tag, string OldImage, string? OldTray, DateTimeOffset SwitchedAt);

    public enum PendingAction { None, Wait, Stale, RollBack }

    /// <summary>How long an uncommitted switch may run without its updater before it is rolled back.</summary>
    public static readonly TimeSpan PendingGrace = TimeSpan.FromMinutes(15);

    /// <summary>
    /// What the running service does about <paramref name="pending"/>: nothing without one; wait while the updater runs
    /// (it decides); Stale (remove it) when this program is not in the new version's folder (the switch never happened,
    /// or was already undone); roll back when the switch is <paramref name="grace"/> old, or the clock moved back, and
    /// still not committed; otherwise wait.
    /// </summary>
    public static PendingAction OnPending(Pending? pending, string? runningExe, string installRoot, bool updaterRunning, DateTimeOffset now, TimeSpan? grace = null)
    {
        if (pending is null) return PendingAction.None;
        if (updaterRunning) return PendingAction.Wait;
        if (string.IsNullOrEmpty(pending.Tag) || ParseTag(pending.Tag) is null || pending.Tag.Contains('-')) return PendingAction.Stale;
        if (!IsInside(runningExe, StagedPaths(installRoot, pending.Tag).Dir)) return PendingAction.Stale;
        return now < pending.SwitchedAt || now - pending.SwitchedAt >= (grace ?? PendingGrace) ? PendingAction.RollBack : PendingAction.Wait;
    }

    /// <summary>How long after boot a stopped service is left for the Service Control Manager to start it.</summary>
    public static readonly TimeSpan BootGrace = TimeSpan.FromMinutes(3);

    /// <param name="Act">Undo the switch.</param>
    /// <param name="Blacklist">Record the tag as failed (not downloaded again): only when the new version was seen to fail.</param>
    public sealed record RollBackDecision(bool Act, bool Blacklist);

    /// <summary>
    /// Whether --roll-back undoes an uncommitted switch the service still points at. A stopped service, once the PC has
    /// been up <see cref="BootGrace"/> (before that the Service Control Manager may not have started it yet): undone, and
    /// the tag recorded as failed unless the new version reported healthy after the switch
    /// (<paramref name="newVersionHealthSeenAfterSwitch"/>: it ran, and may only have stopped for a restart of the PC, so
    /// it is tried again at the next check). The switch <paramref name="grace"/> old, or the clock moved back: undone,
    /// not recorded as failed (its updater ended, or the PC restarted, before it could commit). Otherwise nothing: its
    /// updater, or the new version itself, may still commit it.
    /// </summary>
    public static RollBackDecision ShouldRollBack(bool serviceStopped, DateTimeOffset switchedAt, DateTimeOffset now, TimeSpan uptime,
        bool newVersionHealthSeenAfterSwitch, TimeSpan? grace = null)
    {
        if (serviceStopped && uptime >= BootGrace) return new(true, !newVersionHealthSeenAfterSwitch);
        if (now < switchedAt || now - switchedAt >= (grace ?? PendingGrace)) return new(true, false);
        return new(false, false);
    }

    /// <summary>Whether the health report (<paramref name="healthVersion"/>, <paramref name="healthAt"/>) is <paramref name="tag"/>'s version reporting at or after <paramref name="switchedAt"/>.</summary>
    public static bool HealthSeenAfter(string tag, string? healthVersion, DateTimeOffset? healthAt, DateTimeOffset switchedAt)
        => ParseTag(tag) is { } v && healthVersion == v.ToString() && healthAt is { } at && at >= switchedAt;

    /// <summary>
    /// The previous program to roll back to, from its service image path: only one that exists inside the install root
    /// and not in the new version's folder; null otherwise.
    /// </summary>
    public static string? RollBackProgram(string? oldImage, string installRoot, string newDir)
    {
        var exe = string.IsNullOrWhiteSpace(oldImage) ? null : ImageExe(oldImage);
        return exe is not null && IsInside(exe, installRoot) && !IsInside(exe, newDir) && File.Exists(exe) ? exe : null;
    }

    /// <summary>What --roll-back undoes when pending.json is there but cannot be read (torn by a power cut).</summary>
    /// <param name="OldExe">The program to go back to (the one running --roll-back).</param>
    /// <param name="OldTray">Its tray program, when there.</param>
    public sealed record UnreadablePending(string Tag, string NewDir, string OldExe, string? OldTray);

    /// <summary>
    /// With an unreadable pending.json, --roll-back still undoes a switch when the service's program
    /// (<paramref name="configuredImage"/>) is in a plain version folder under <paramref name="installRoot"/> other than
    /// the folder of <paramref name="processPath"/>: the scheduled task and the new version's watch always run the
    /// previous program, so that is the one to go back to (it must exist inside the install root). The tag is the
    /// version folder's name. Null otherwise (the service already points at this program's folder, or at no version
    /// folder): the marker is only removed.
    /// </summary>
    public static UnreadablePending? ForUnreadablePending(string configuredImage, string? processPath, string installRoot)
    {
        var exe = ImageExe(configuredImage);
        if (exe is null || processPath is null || !IsInside(exe, installRoot) || !IsInside(processPath, installRoot) || !File.Exists(processPath)) return null;
        var tag = Path.GetRelativePath(Path.GetFullPath(installRoot), Path.GetFullPath(exe)).Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)[0];
        if (ParseTag(tag) is null || tag.Contains('-')) return null;
        var newDir = StagedPaths(installRoot, tag).Dir;
        if (IsInside(processPath, newDir)) return null;
        // <root>\vX.Y.Z\agent beside <root>\vX.Y.Z\tray; the install's own <root>\Agent beside <root>\Tray.
        var agentDir = Path.GetDirectoryName(processPath)!;
        var tray = Path.Combine(Path.GetDirectoryName(agentDir)!, Path.GetFileName(agentDir) == "Agent" ? "Tray" : "tray", "Novrin.Tray.exe");
        return new UnreadablePending(tag, newDir, processPath, File.Exists(tray) ? tray : null);
    }
}

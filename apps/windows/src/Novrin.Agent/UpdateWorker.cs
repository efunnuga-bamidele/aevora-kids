using System.Diagnostics;
using System.Reflection;
using System.Security.Principal;
using System.Text.Json;
using Novrin.Agent.Core;
using Windows.Networking.Connectivity;

namespace Novrin.Agent;

/// <summary>
/// Files in %ProgramData%\Novrin\update: SYSTEM and Administrators only. The service secures the folder itself at every
/// start (<see cref="UpdateWorker"/>), the same way as the data folder, so a folder planted there is not trusted.
/// </summary>
public static class UpdatePaths
{
    public static string Dir => Path.Combine(AgentHost.DataDir, "update");
    public static string State => Path.Combine(Dir, "state.json");
    public static string Health => Path.Combine(Dir, "health.json");
    public static string Plan => Path.Combine(Dir, "plan.json");
    public static string Result => Path.Combine(Dir, "result.json");
    public static string Log => Path.Combine(Dir, "update.log");
    /// <summary>An administrator creates this file to let a dev build (0.0.0) take the latest release.</summary>
    public static string Force => Path.Combine(Dir, "force");
    public static string Download => Path.Combine(Dir, "download");
    /// <summary>An update switched to but not yet committed: <see cref="SelfUpdate.Pending"/>.</summary>
    public static string Pending => Path.Combine(Dir, "pending.json");
    /// <summary>Held by the updater and --roll-back for their whole run: <see cref="UpdateLock"/>.</summary>
    public static string Lock => Path.Combine(Dir, "updater.lock");

    public static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    /// <summary>Null when there is no file or it cannot be read.</summary>
    public static T? Read<T>(string path) where T : class => JsonFile.Read<T>(path, Json, out _);

    /// <summary>As <see cref="Read{T}(string)"/>; <paramref name="unreadable"/> when a file is there that cannot be read.</summary>
    public static T? Read<T>(string path, out bool unreadable) where T : class => JsonFile.Read<T>(path, Json, out unreadable);

    /// <summary>Through to the disk, then moved over the previous file (<see cref="JsonFile.Write{T}"/>).</summary>
    public static void Write<T>(string path, T value) => JsonFile.Write(path, value, Json);
}

public sealed record UpdateState(DateTimeOffset? LastCheck, string? FailedTag);
public sealed record HealthReport(string Version, DateTimeOffset At);
/// <summary>Only the tag: the updater works out the folder and programs itself (<see cref="SelfUpdate.StagedPaths"/>).</summary>
public sealed record UpdatePlan(string Tag);
public sealed record UpdateResult(string Tag, bool Applied, string Detail, DateTimeOffset At);

/// <summary>
/// Self-update (docs/WINDOWS_INSTALL.md, "Automatic updates"): reports health 30 s after start, then checks GitHub for
/// a newer release 10 minutes after start and at most once a day, only on an unmetered connection. A verified release
/// is extracted to &lt;InstallDir&gt;\vX.Y.Z and handed to <see cref="Updater"/>, which switches the service to it.
/// </summary>
public sealed class UpdateWorker(ILogger<UpdateWorker> log) : BackgroundService
{
    private static readonly TimeSpan HealthDelay = TimeSpan.FromSeconds(30);
    private static readonly TimeSpan FirstCheckDelay = TimeSpan.FromMinutes(10);
    private static readonly TimeSpan Poll = TimeSpan.FromHours(1);
    private static readonly TimeSpan PendingPoll = TimeSpan.FromMinutes(1);

    public static Version Running => SelfUpdate.Installed(typeof(UpdateWorker).Assembly.GetName().Version);

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        try
        {
            // A folder a child planted at update\ before the data folder was secured would let them swap the plan or
            // the download: made safe (or moved aside) like the data folder, or no update at all.
            try { FolderSecurity.SecureFolder(UpdatePaths.Dir, log); }
            catch (Exception) { log.LogError("Update: {Dir} could not be made safe; no updates while this service runs", UpdatePaths.Dir); return; }
            await Task.Delay(HealthDelay, ct);
            // A file error here must not stop the service (an unhandled exception in a worker stops the whole host).
            try { UpdatePaths.Write(UpdatePaths.Health, new HealthReport(Running.ToString(), DateTimeOffset.UtcNow)); }
            catch (Exception ex) { log.LogError(ex, "Update: could not write {File}", UpdatePaths.Health); }
            // Runs beside the checks, each minute while an uncommitted switch is pending; never ends the host.
            _ = WatchPendingAsync(ct);
            log.LogInformation("Update: version {Version} running ({Informational})", Running,
                typeof(UpdateWorker).Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion);
            try { ReadLastResult(); }
            catch (Exception ex) { log.LogError(ex, "Update: could not read the updater's last result"); }
            await Task.Delay(FirstCheckDelay - HealthDelay, ct);
            while (!ct.IsCancellationRequested)
            {
                try { await CheckAsync(ct); }
                catch (OperationCanceledException) when (ct.IsCancellationRequested) { break; }
                catch (Exception ex) { log.LogError(ex, "Update: check failed"); }
                await Task.Delay(Poll, ct);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
    }

    /// <summary>
    /// A switch to this version that its updater never committed (the PC restarted, or the updater ended) is rolled
    /// back <see cref="SelfUpdate.PendingGrace"/> after it: the previous program is started with --roll-back
    /// (<see cref="Updater.RollBackPending"/>), which stops this service.
    /// </summary>
    private async Task WatchPendingAsync(CancellationToken ct)
    {
        try
        {
            var root = SelfUpdate.InstallRoot(AppContext.BaseDirectory);
            while (true)
            {
                var pending = UpdatePaths.Read<SelfUpdate.Pending>(UpdatePaths.Pending);
                switch (SelfUpdate.OnPending(pending, Environment.ProcessPath, root, Updater.IsRunning(), DateTimeOffset.UtcNow))
                {
                    case SelfUpdate.PendingAction.None: return;
                    case SelfUpdate.PendingAction.Stale:
                        log.LogInformation("Update: {File} ({Tag}) is not about this program; removed", UpdatePaths.Pending, pending!.Tag);
                        Updater.ClearPending((level, message) => log.Log(level, "Update: {Message}", message));
                        return;
                    case SelfUpdate.PendingAction.RollBack:
                        var newDir = SelfUpdate.StagedPaths(root, pending!.Tag).Dir;
                        if (SelfUpdate.RollBackProgram(pending.OldImage, root, newDir) is not { } oldExe)
                        { log.LogCritical("Update: {Tag} was never committed, but {Image} cannot be run to roll back", pending.Tag, pending.OldImage); return; }
                        log.LogError("Update: {Tag} was switched to at {At} and never committed; rolling back with {Exe}", pending.Tag, pending.SwitchedAt, oldExe);
                        var psi = new ProcessStartInfo(oldExe) { UseShellExecute = false, CreateNoWindow = true };
                        psi.ArgumentList.Add(Updater.RollBackSwitch);
                        using (Process.Start(psi)) { }
                        return;
                }
                await Task.Delay(PendingPoll, ct);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
        catch (Exception ex) { log.LogError(ex, "Update: could not check {File}", UpdatePaths.Pending); }
    }

    /// <summary>Logs what the updater did last time; a version it rolled back is not downloaded again.</summary>
    private void ReadLastResult()
    {
        if (UpdatePaths.Read<UpdateResult>(UpdatePaths.Result) is not { } r) return;
        if (r.Applied) log.LogInformation("Update: {Tag} applied at {At}: {Detail}", r.Tag, r.At, r.Detail);
        else
        {
            log.LogWarning("Update: {Tag} was not applied (rolled back or refused) at {At}: {Detail}; it is not tried again", r.Tag, r.At, r.Detail);
            RecordFailed(r.Tag);
        }
        File.Delete(UpdatePaths.Result);
    }

    /// <summary>A release that failed here (bad download, bad zip, refused or rolled back) is not downloaded again.</summary>
    private static void RecordFailed(string tag)
    {
        var s = UpdatePaths.Read<UpdateState>(UpdatePaths.State) ?? new UpdateState(null, null);
        UpdatePaths.Write(UpdatePaths.State, s with { FailedTag = tag });
    }

    private void Refused(string tag, string why)
    {
        log.LogWarning("Update: {Tag} refused: {Why}; it is not downloaded again", tag, why);
        RecordFailed(tag);
    }

    public static SelfUpdate.NetworkCost Cost()
    {
        try
        {
            var cost = NetworkInformation.GetInternetConnectionProfile()?.GetConnectionCost();
            if (cost is null || cost.NetworkCostType == NetworkCostType.Unknown) return SelfUpdate.NetworkCost.Unknown;
            return cost.NetworkCostType == NetworkCostType.Unrestricted && !cost.Roaming && !cost.OverDataLimit && !cost.ApproachingDataLimit
                ? SelfUpdate.NetworkCost.Unmetered : SelfUpdate.NetworkCost.Metered;
        }
        catch (Exception) { return SelfUpdate.NetworkCost.Unknown; }
    }

    private async Task CheckAsync(CancellationToken ct)
    {
        var state = UpdatePaths.Read<UpdateState>(UpdatePaths.State) ?? new UpdateState(null, null);
        if (!SelfUpdate.CheckDue(DateTimeOffset.UtcNow, state.LastCheck)) return;
        var cost = Cost();
        if (!SelfUpdate.MayDownload(cost)) { log.LogInformation("Update: check skipped, connection is {Cost}", cost); return; }

        // HTTPS only (.NET never follows a redirect from https to http), a few redirects, no credentials sent.
        using var http = new HttpClient(new SocketsHttpHandler { MaxAutomaticRedirections = 5, UseCookies = false }) { Timeout = TimeSpan.FromMinutes(30) };
        http.DefaultRequestHeaders.UserAgent.ParseAdd($"{SelfUpdate.UserAgent}/{Running}");
        var json = await GetTextAsync(http, SelfUpdate.LatestUrl, SelfUpdate.MaxReleaseJsonBytes, ct);
        if (json is null) return;
        UpdatePaths.Write(UpdatePaths.State, state = state with { LastCheck = DateTimeOffset.UtcNow });
        var release = SelfUpdate.ParseRelease(json);
        if (release is null) { log.LogWarning("Update: the latest-release answer is not a release"); return; }
        var d = SelfUpdate.Decide(Running, release, state.FailedTag, force: File.Exists(UpdatePaths.Force));
        log.LogInformation("Update: {Kind}: {Reason}", d.Kind, d.Reason);
        if (d.Kind != SelfUpdate.Kind.Update) return;

        // Old or partial downloads are never reused. The folder is created inside the secured update folder, so only
        // SYSTEM and Administrators can write to it.
        if (Directory.Exists(UpdatePaths.Download)) Directory.Delete(UpdatePaths.Download, recursive: true);
        Directory.CreateDirectory(UpdatePaths.Download);
        var zip = Path.Combine(UpdatePaths.Download, d.ZipName!);
        try
        {
            var sums = await GetTextAsync(http, d.SumsUrl!, SelfUpdate.MaxSumsBytes, ct);
            if (sums is null) return;
            if (SelfUpdate.Sha256For(sums, d.ZipName!) is null) { Refused(d.Tag!, $"{SelfUpdate.SumsAsset} does not list {d.ZipName}"); return; }
            if (!SelfUpdate.MayDownload(Cost())) { log.LogInformation("Update: connection became metered; download skipped"); return; }
            log.LogInformation("Update: downloading {Zip}", d.ZipName);
            using (var resp = await http.GetAsync(d.ZipUrl, HttpCompletionOption.ResponseHeadersRead, ct))
            {
                if (!Fetched(resp, d.ZipUrl!)) return;
                if (resp.Content.Headers.ContentLength > SelfUpdate.MaxZipBytes) { Refused(d.Tag!, $"{d.ZipName} is larger than {SelfUpdate.MaxZipBytes} bytes"); return; }
                await using var body = await resp.Content.ReadAsStreamAsync(ct);
                await using var file = new FileStream(zip, FileMode.CreateNew, FileAccess.Write, FileShare.None);
                await SelfUpdate.CopyLimitedAsync(body, file, SelfUpdate.MaxZipBytes, ct);
            }
            // One handle, writes denied, from the check to the end of the extraction: what is extracted is what was checked.
            using var verified = new FileStream(zip, FileMode.Open, FileAccess.Read, FileShare.Read);
            if (!SelfUpdate.Verify(verified, sums, d.ZipName!)) { Refused(d.Tag!, $"{d.ZipName} does not match its SHA-256 in {SelfUpdate.SumsAsset} (deleted)"); return; }
            log.LogInformation("Update: {Zip} verified", d.ZipName);
            if (!Stage(d.Tag!, verified, d.ZipName!, AppContext.BaseDirectory, log)) RecordFailed(d.Tag!);
        }
        // Too large a download or unpacked size, or a zip that cannot be read: the release itself is bad.
        catch (InvalidDataException ex) { Refused(d.Tag!, ex.Message); }
        finally
        {
            try { Directory.Delete(UpdatePaths.Download, recursive: true); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log.LogWarning(ex, "Update: could not delete {Dir}", UpdatePaths.Download); }
        }
    }

    /// <summary>A text answer of at most <paramref name="max"/> bytes; null (logged) on an error status.</summary>
    private async Task<string?> GetTextAsync(HttpClient http, string url, long max, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        if (url == SelfUpdate.LatestUrl) req.Headers.Accept.ParseAdd("application/vnd.github+json");
        using var resp = await http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        if (!Fetched(resp, url)) return null;
        await using var body = await resp.Content.ReadAsStreamAsync(ct);
        using var buffer = new MemoryStream();
        await SelfUpdate.CopyLimitedAsync(body, buffer, max, ct);
        return System.Text.Encoding.UTF8.GetString(buffer.GetBuffer(), 0, (int)buffer.Length);
    }

    /// <summary>A success status, still over HTTPS after any redirects.</summary>
    private bool Fetched(HttpResponseMessage resp, string url)
    {
        if (resp.RequestMessage?.RequestUri?.Scheme != Uri.UriSchemeHttps) { log.LogWarning("Update: {Url} did not end on HTTPS; refused", url); return false; }
        if (resp.IsSuccessStatusCode) return true;
        log.LogInformation("Update: {Url} answered {Status}", url, (int)resp.StatusCode);
        return false;
    }

#if NOVRIN_E2E
    /// <summary>
    /// "Novrin.Agent.exe --stage-update &lt;zip&gt; &lt;tag&gt;", for the end-to-end test in CI (.github/workflows/windows.yml)
    /// only: stages a local release zip exactly as a downloaded and verified one is staged (<see cref="Stage"/>), from the
    /// program that is run, so the switch is tested with the same code. No checksum is checked, so it needs both an
    /// administrator or SYSTEM and NOVRIN_E2E=1 in the environment (set by that workflow only), and exists only in a
    /// build with /p:NovrinE2E=true (that workflow's test builds; never release.yml).
    /// </summary>
    public const string StageSwitch = "--stage-update";

    public static int StageLocal(string zip, string tag)
    {
        if (Environment.GetEnvironmentVariable("NOVRIN_E2E") != "1") { Console.Error.WriteLine($"{StageSwitch} is for the CI end-to-end test only (NOVRIN_E2E=1)"); return 5; }
        if (!IsSystemOrAdmin()) { Console.Error.WriteLine($"{StageSwitch} needs an administrator or SYSTEM"); return 5; }
        if (SelfUpdate.ParseTag(tag) is null || tag.Contains('-')) { Console.Error.WriteLine($"'{tag}' is not vMAJOR.MINOR.PATCH"); return 2; }
        if (!File.Exists(zip)) { Console.Error.WriteLine($"no file {zip}"); return 2; }
        using var factory = LoggerFactory.Create(b => b.AddSimpleConsole(o => o.SingleLine = true));
        using var stream = new FileStream(zip, FileMode.Open, FileAccess.Read, FileShare.Read);
        return Stage(tag, stream, Path.GetFileName(zip), AppContext.BaseDirectory, factory.CreateLogger<UpdateWorker>()) ? 0 : 1;
    }
#endif

    public static bool IsSystemOrAdmin()
    {
        using var id = WindowsIdentity.GetCurrent();
        return id.IsSystem || new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator);
    }

    /// <summary>
    /// Extracts to &lt;InstallDir&gt;\vX.Y.Z (inheriting the install folder's ACL: SYSTEM and Administrators full control,
    /// Users read and run only) and starts the updater. Never a downgrade or the running version. False when nothing
    /// was started.
    /// </summary>
    private static bool Stage(string tag, Stream zip, string zipName, string agentDir, ILogger log)
    {
        if (!SelfUpdate.MayApply(Running, tag)) { log.LogWarning("Update: {Tag} is not newer than the running {Running}; refused", tag, Running); return false; }
        var paths = SelfUpdate.StagedPaths(SelfUpdate.InstallRoot(agentDir), tag);
        var newDir = paths.Dir;
        if (string.Equals(Path.TrimEndingDirectorySeparator(Path.GetFullPath(Path.Combine(agentDir, ".."))), newDir, StringComparison.OrdinalIgnoreCase))
        { log.LogWarning("Update: already running from {Dir}", newDir); return false; }
        var partial = newDir + ".partial";
        // Directory.Delete removes a link itself, never what it points to.
        foreach (var dir in new[] { partial, newDir }) if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        SelfUpdate.Extract(zip, partial);
        var agentExe = Path.Combine(partial, "agent", "Novrin.Agent.exe");
        var trayExe = Path.Combine(partial, "tray", "Novrin.Tray.exe");
        if (!File.Exists(agentExe) || !File.Exists(trayExe)) { log.LogWarning("Update: {Zip} has no agent or tray program; refused", zipName); Directory.Delete(partial, true); return false; }
        Directory.Move(partial, newDir);
        log.LogInformation("Update: {Tag} extracted to {Dir}", tag, newDir);
        UpdatePaths.Write(UpdatePaths.Plan, new UpdatePlan(tag));
        // The running program, not the new one, applies the update: it is known to work on this PC, and nothing it
        // runs from is replaced (the new version goes to its own folder; the service is pointed at it).
        var psi = new ProcessStartInfo(Environment.ProcessPath!) { UseShellExecute = false, CreateNoWindow = true };
        psi.ArgumentList.Add(Updater.Switch);
        psi.ArgumentList.Add(UpdatePaths.Plan);
        using var p = Process.Start(psi);
        log.LogInformation("Update: updater started (pid {Pid}) for {Tag}", p?.Id, tag);
        return p is not null;
    }
}

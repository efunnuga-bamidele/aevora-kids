using System.Diagnostics;
using System.IO.Compression;
using System.Reflection;
using System.Security.Principal;
using System.Text.Json;
using Novrin.Agent.Core;
using Windows.Networking.Connectivity;

namespace Novrin.Agent;

/// <summary>Files in %ProgramData%\Novrin\update (SYSTEM and Administrators only, inherited from the data folder).</summary>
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

    public static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    public static T? Read<T>(string path) where T : class
    {
        try { return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllText(path), Json) : null; }
        catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException) { return null; }
    }

    public static void Write<T>(string path, T value)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var tmp = path + ".tmp";
        File.WriteAllText(tmp, JsonSerializer.Serialize(value, Json));
        File.Move(tmp, path, overwrite: true);
    }
}

public sealed record UpdateState(DateTimeOffset? LastCheck, string? FailedTag);
public sealed record HealthReport(string Version, DateTimeOffset At);
public sealed record UpdatePlan(string Tag, string Version, string NewAgentExe, string NewTrayExe, string NewDir);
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

    public static Version Running => SelfUpdate.Installed(typeof(UpdateWorker).Assembly.GetName().Version);

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        try
        {
            await Task.Delay(HealthDelay, ct);
            UpdatePaths.Write(UpdatePaths.Health, new HealthReport(Running.ToString(), DateTimeOffset.UtcNow));
            log.LogInformation("Update: version {Version} running ({Informational})", Running,
                typeof(UpdateWorker).Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion);
            ReadLastResult();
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

    /// <summary>Logs what the updater did last time; a version it rolled back is not downloaded again.</summary>
    private void ReadLastResult()
    {
        if (UpdatePaths.Read<UpdateResult>(UpdatePaths.Result) is not { } r) return;
        if (r.Applied) log.LogInformation("Update: {Tag} applied at {At}: {Detail}", r.Tag, r.At, r.Detail);
        else
        {
            log.LogWarning("Update: {Tag} was rolled back at {At}: {Detail}; it is not tried again", r.Tag, r.At, r.Detail);
            var s = UpdatePaths.Read<UpdateState>(UpdatePaths.State) ?? new UpdateState(null, null);
            UpdatePaths.Write(UpdatePaths.State, s with { FailedTag = r.Tag });
        }
        File.Delete(UpdatePaths.Result);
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

        using var http = new HttpClient { Timeout = TimeSpan.FromMinutes(30) };
        http.DefaultRequestHeaders.UserAgent.ParseAdd($"{SelfUpdate.UserAgent}/{Running}");
        string json;
        using (var req = new HttpRequestMessage(HttpMethod.Get, SelfUpdate.LatestUrl))
        {
            req.Headers.Accept.ParseAdd("application/vnd.github+json");
            using var resp = await http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) { log.LogInformation("Update: GitHub answered {Status}", (int)resp.StatusCode); return; }
            json = await resp.Content.ReadAsStringAsync(ct);
        }
        UpdatePaths.Write(UpdatePaths.State, state = state with { LastCheck = DateTimeOffset.UtcNow });
        var release = SelfUpdate.ParseRelease(json);
        if (release is null) { log.LogWarning("Update: the latest-release answer is not a release"); return; }
        var d = SelfUpdate.Decide(Running, release, state.FailedTag, force: File.Exists(UpdatePaths.Force));
        log.LogInformation("Update: {Kind}: {Reason}", d.Kind, d.Reason);
        if (d.Kind != SelfUpdate.Kind.Update) return;

        // Old or partial downloads are never reused.
        if (Directory.Exists(UpdatePaths.Download)) Directory.Delete(UpdatePaths.Download, recursive: true);
        Directory.CreateDirectory(UpdatePaths.Download);
        var zip = Path.Combine(UpdatePaths.Download, d.ZipName!);
        try
        {
            var sums = await http.GetStringAsync(d.SumsUrl, ct);
            if (SelfUpdate.Sha256For(sums, d.ZipName!) is null) { log.LogWarning("Update: {Sums} does not list {Zip}", SelfUpdate.SumsAsset, d.ZipName); return; }
            if (!SelfUpdate.MayDownload(Cost())) { log.LogInformation("Update: connection became metered; download skipped"); return; }
            log.LogInformation("Update: downloading {Zip}", d.ZipName);
            await using (var body = await http.GetStreamAsync(d.ZipUrl, ct))
            await using (var file = File.Create(zip + ".partial"))
                await body.CopyToAsync(file, ct);
            File.Move(zip + ".partial", zip);
            if (!SelfUpdate.Verify(zip, sums, d.ZipName!)) { log.LogWarning("Update: {Zip} does not match its SHA-256 in {Sums}; refused and deleted", d.ZipName, SelfUpdate.SumsAsset); return; }
            log.LogInformation("Update: {Zip} verified", d.ZipName);
            Stage(d.Tag!, zip, AppContext.BaseDirectory, log);
        }
        finally
        {
            try { Directory.Delete(UpdatePaths.Download, recursive: true); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log.LogWarning(ex, "Update: could not delete {Dir}", UpdatePaths.Download); }
        }
    }

    /// <summary>
    /// "Novrin.Agent.exe --stage-update &lt;zip&gt; &lt;tag&gt;", for the end-to-end test in CI (.github/workflows/windows.yml)
    /// only: stages a local release zip exactly as a downloaded and verified one is staged (<see cref="Stage"/>), from the
    /// program that is run, so the switch is tested with the same code. No checksum is checked, so only an administrator
    /// or SYSTEM may use it; the install and data folders are theirs alone anyway.
    /// </summary>
    public const string StageSwitch = "--stage-update";

    public static int StageLocal(string zip, string tag)
    {
        using (var id = WindowsIdentity.GetCurrent())
            if (!id.IsSystem && !new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator))
            { Console.Error.WriteLine($"{StageSwitch} needs an administrator or SYSTEM"); return 5; }
        if (SelfUpdate.ParseTag(tag) is null || tag.Contains('-')) { Console.Error.WriteLine($"'{tag}' is not vMAJOR.MINOR.PATCH"); return 2; }
        if (!File.Exists(zip)) { Console.Error.WriteLine($"no file {zip}"); return 2; }
        using var factory = LoggerFactory.Create(b => b.AddSimpleConsole(o => o.SingleLine = true));
        return Stage(tag, Path.GetFullPath(zip), AppContext.BaseDirectory, factory.CreateLogger<UpdateWorker>()) ? 0 : 1;
    }

    /// <summary>
    /// Extracts to &lt;InstallDir&gt;\vX.Y.Z (inheriting the install folder's ACL) and starts the updater. False when
    /// nothing was started.
    /// </summary>
    private static bool Stage(string tag, string zip, string agentDir, ILogger log)
    {
        var newDir = Path.Combine(SelfUpdate.InstallRoot(agentDir), tag);
        if (string.Equals(Path.TrimEndingDirectorySeparator(Path.GetFullPath(Path.Combine(agentDir, ".."))), newDir, StringComparison.OrdinalIgnoreCase))
        { log.LogWarning("Update: already running from {Dir}", newDir); return false; }
        var partial = newDir + ".partial";
        foreach (var dir in new[] { partial, newDir }) if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        ZipFile.ExtractToDirectory(zip, partial);
        var agentExe = Path.Combine(partial, "agent", "Novrin.Agent.exe");
        var trayExe = Path.Combine(partial, "tray", "Novrin.Tray.exe");
        if (!File.Exists(agentExe) || !File.Exists(trayExe)) { log.LogWarning("Update: {Zip} has no agent or tray program; refused", Path.GetFileName(zip)); Directory.Delete(partial, true); return false; }
        Directory.Move(partial, newDir);
        log.LogInformation("Update: {Tag} extracted to {Dir}", tag, newDir);
        var plan = new UpdatePlan(tag, SelfUpdate.ParseTag(tag)!.ToString(), Path.Combine(newDir, "agent", "Novrin.Agent.exe"), Path.Combine(newDir, "tray", "Novrin.Tray.exe"), newDir);
        UpdatePaths.Write(UpdatePaths.Plan, plan);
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

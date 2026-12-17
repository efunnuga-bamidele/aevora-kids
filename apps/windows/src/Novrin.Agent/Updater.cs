using System.Diagnostics;
using System.ServiceProcess;
using Microsoft.Extensions.Logging.EventLog;
using Microsoft.Win32;
using Novrin.Agent.Core;

namespace Novrin.Agent;

/// <summary>
/// "Novrin.Agent.exe --apply-update &lt;plan&gt;", started as SYSTEM by the running service's <see cref="UpdateWorker"/>.
/// Stops the service, points it (and the tray's sign-in entry) at the new version folder and starts it. The new version
/// is kept only when, at least <see cref="HealthSoak"/> after the switch and within <see cref="HealthTimeout"/>, it has
/// reported healthy and its service still runs in the process it started with; otherwise both are pointed back at the
/// previous folder and that is started again (<see cref="RollBack"/>). No program file is overwritten, so the previous folder stays as it was. The data
/// folder (rules, ledger, secrets.json and the enrolment) is never touched. A running tray keeps its files and goes on
/// talking to the service; the new tray starts at the next sign-in. Each step goes to the Application event log
/// (source Novrin.Agent) and to %ProgramData%\Novrin\update\update.log.
/// </summary>
public static class Updater
{
    public const string Switch = "--apply-update";
    public static readonly TimeSpan HealthTimeout = TimeSpan.FromMinutes(3);
    public static readonly TimeSpan HealthSoak = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan ServiceWait = TimeSpan.FromSeconds(60);
    private const string RunKey = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Run";
    private const string TrayValue = "NovrinTray";

    public static int Run(string planPath)
    {
        using var factory = LoggerFactory.Create(b => b.AddEventLog(new EventLogSettings { SourceName = AgentHost.EventLogSource }).SetMinimumLevel(LogLevel.Information));
        var ev = factory.CreateLogger("Novrin.Agent.Updater");
        void Log(LogLevel level, string message)
        {
            ev.Log(level, "Updater: {Message}", message);
            try { File.AppendAllText(UpdatePaths.Log, $"{DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss zzz} {level}: {message}{Environment.NewLine}"); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }

        // The service starts this as SYSTEM; anyone else cannot change the service anyway.
        if (!UpdateWorker.IsSystemOrAdmin()) { Log(LogLevel.Error, $"{Switch} needs an administrator or SYSTEM"); return 5; }
        if (UpdatePaths.Read<UpdatePlan>(planPath) is not { } plan) { Log(LogLevel.Error, $"no readable plan at {planPath}"); return 2; }
        File.Delete(planPath);
        // The plan names only a tag. The folder and programs are worked out here, next to this program, never read
        // from the plan; and it is never a downgrade (checked again here, not only when staged).
        if (string.IsNullOrEmpty(plan.Tag) || !SelfUpdate.MayApply(UpdateWorker.Running, plan.Tag)) { Log(LogLevel.Error, $"{plan.Tag} is not newer than the running {UpdateWorker.Running}; nothing changed"); return 2; }
        var staged = SelfUpdate.StagedPaths(SelfUpdate.InstallRoot(AppContext.BaseDirectory), plan.Tag);
        if (!File.Exists(staged.AgentExe) || !File.Exists(staged.TrayExe)) { Log(LogLevel.Error, $"{staged.Dir} has no agent or tray program; nothing changed"); return 2; }
        var version = SelfUpdate.ParseTag(plan.Tag)!.ToString();
        using var svc = new ServiceController(AgentHost.ServiceName);
        var oldImage = ReadImage();
        string? oldTray;
        using (var key = Registry.LocalMachine.OpenSubKey(RunKey))
            oldTray = key?.GetValue(TrayValue) as string;
        if (oldImage.Length == 0) { Log(LogLevel.Error, "cannot read the service's program path; nothing changed"); return 2; }
        Log(LogLevel.Information, $"applying {plan.Tag}: {oldImage} -> \"{staged.AgentExe}\"");

        bool switched = false;
        try
        {
            StopService(svc, Log);
            SetImage(svc, $"\"{staged.AgentExe}\"");
            switched = true;
            SetTray($"\"{staged.TrayExe}\"");
            File.Delete(UpdatePaths.Health);
            var switchedAt = DateTimeOffset.UtcNow;
            svc.Refresh();
            svc.Start();
            Log(LogLevel.Information, $"service started from {staged.Dir}; it must report healthy and keep running for {HealthSoak.TotalMinutes:0} min, within {HealthTimeout.TotalMinutes:0} min");
            var firstPid = 0;
            while (true)
            {
                Thread.Sleep(TimeSpan.FromSeconds(5));
                svc.Refresh();
                var running = svc.Status == ServiceControllerStatus.Running;
                var pid = Native.ServiceProcessId(svc);
                if (firstPid == 0 && running && pid != 0) firstPid = pid;
                // Once seen running, the same process to the end: a crash the Service Control Manager restarted is not health.
                var sameProcess = firstPid == 0 || pid == firstPid;
                var health = UpdatePaths.Read<HealthReport>(UpdatePaths.Health);
                var verdict = SelfUpdate.AfterSwitch(version, running, sameProcess, health?.Version, health?.At,
                    switchedAt, DateTimeOffset.UtcNow, HealthSoak, HealthTimeout);
                if (verdict == SelfUpdate.Verdict.Wait) continue;
                if (verdict == SelfUpdate.Verdict.Healthy)
                {
                    Log(LogLevel.Information, $"{plan.Tag} is healthy; previous version kept at {oldImage}");
                    UpdatePaths.Write(UpdatePaths.Result, new UpdateResult(plan.Tag, true, $"previous: {oldImage}", DateTimeOffset.UtcNow));
                    RemoveOldVersions(staged.Dir, oldImage, Log);
                    return 0;
                }
                throw new System.TimeoutException(sameProcess
                    ? $"{plan.Tag} did not report healthy and keep running within {HealthTimeout.TotalMinutes:0} min (service {svc.Status})"
                    : $"{plan.Tag}'s service process ended or was restarted (service {svc.Status})");
            }
        }
        catch (Exception ex)
        {
            Log(LogLevel.Error, $"{ex.Message}; rolling back to {oldImage}");
            if (switched) RollBack(svc, plan.Tag, oldImage, oldTray, staged.Dir, Log);
            else
            {
                // Nothing was switched: the service path still is the previous one.
                try { svc.Refresh(); if (svc.Status == ServiceControllerStatus.Stopped) svc.Start(); Log(LogLevel.Warning, $"{plan.Tag} not applied; service started again from {oldImage}"); }
                catch (Exception sex) { Log(LogLevel.Critical, $"could not start the service again: {sex.Message}"); }
            }
            UpdatePaths.Write(UpdatePaths.Result, new UpdateResult(plan.Tag, false, ex.Message, DateTimeOffset.UtcNow));
            return 1;
        }
    }

    /// <summary>
    /// Back to the previous version, in an order that never leaves the service pointing at a missing folder: first the
    /// service path and the tray's sign-in entry are restored (sc.exe config takes effect at the next start, so from here
    /// on any restart of the PC starts the previous version); then the new version is stopped, or its process ended when
    /// it does not stop (it hangs, or is still starting); then the service is started again. The new folder is deleted
    /// only when the configured path reads back as the previous one and the running service is not in that folder.
    /// </summary>
    private static void RollBack(ServiceController svc, string tag, string oldImage, string? oldTray, string newDir, Action<LogLevel, string> log)
    {
        try
        {
            SetImage(svc, oldImage);
            if (oldTray is not null) SetTray(oldTray);
            log(LogLevel.Information, $"service path and tray entry restored to {oldImage}");
        }
        catch (Exception ex) { log(LogLevel.Critical, $"rollback failed, the service path could not be restored: {ex.Message}; {newDir} kept"); return; }
        try
        {
            StopOrEnd(svc, log);
            StartAgain(svc);
        }
        catch (Exception ex) { log(LogLevel.Critical, $"rollback incomplete: {ex.Message}; the previous version starts at the next restart; {newDir} kept"); return; }
        var configured = ReadImage();
        var runningExe = Native.ImagePath(Native.ServiceProcessId(svc));
        if (!string.Equals(configured, oldImage, StringComparison.OrdinalIgnoreCase) || SelfUpdate.IsInside(SelfUpdate.ImageExe(configured), newDir)
            || runningExe is null || SelfUpdate.IsInside(runningExe, newDir))
        { log(LogLevel.Critical, $"service path reads {configured} and the service runs {runningExe ?? "(unknown)"}; {newDir} kept"); return; }
        log(LogLevel.Warning, $"rolled back {tag}; service started from {oldImage}");
        TryDelete(newDir, log);
    }

    private static string ReadImage()
    {
        using var key = Registry.LocalMachine.OpenSubKey($@"SYSTEM\CurrentControlSet\Services\{AgentHost.ServiceName}");
        return key?.GetValue("ImagePath", null, RegistryValueOptions.DoNotExpandEnvironmentNames) as string ?? "";
    }

    private static void StopService(ServiceController svc, Action<LogLevel, string> log)
    {
        svc.Refresh();
        if (svc.Status != ServiceControllerStatus.Stopped)
        {
            if (svc.Status != ServiceControllerStatus.StopPending) svc.Stop();
            svc.WaitForStatus(ServiceControllerStatus.Stopped, ServiceWait);
        }
        log(LogLevel.Information, "service stopped");
    }

    /// <summary>Stops the service; when it does not stop in time (or cannot take a stop request yet), ends its process.</summary>
    private static void StopOrEnd(ServiceController svc, Action<LogLevel, string> log)
    {
        try { StopService(svc, log); return; }
        catch (Exception ex) { log(LogLevel.Warning, $"service did not stop ({ex.Message}); ending its process"); }
        var pid = Native.ServiceProcessId(svc);
        if (pid == 0 || pid == Environment.ProcessId) return;
        try
        {
            using var p = Process.GetProcessById(pid);
            p.Kill();
            if (!p.WaitForExit(ServiceWait)) throw new InvalidOperationException($"service process {pid} did not end");
            log(LogLevel.Information, $"ended the service process {pid}");
        }
        catch (ArgumentException) { log(LogLevel.Information, $"service process {pid} had already ended"); }
    }

    /// <summary>
    /// Starts the service and waits until it runs. After its process was ended, the Service Control Manager's
    /// restart-on-failure may start it first; either way it starts from the restored path.
    /// </summary>
    private static void StartAgain(ServiceController svc)
    {
        var until = DateTimeOffset.UtcNow + ServiceWait;
        while (true)
        {
            svc.Refresh();
            if (svc.Status == ServiceControllerStatus.Running) return;
            if (svc.Status == ServiceControllerStatus.Stopped)
            {
                try { svc.Start(); }
                catch (InvalidOperationException) { }   // started by the Service Control Manager in between
            }
            if (DateTimeOffset.UtcNow > until) throw new System.TimeoutException($"service did not start again (service {svc.Status})");
            Thread.Sleep(TimeSpan.FromSeconds(1));
        }
    }

    /// <summary>sc.exe config: the Service Control Manager reads its own copy of the path, not the registry.</summary>
    private static void SetImage(ServiceController svc, string image)
    {
        // By full path: never an sc.exe found first in the current folder or on PATH.
        var psi = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "sc.exe")) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true };
        foreach (var a in new[] { "config", svc.ServiceName, "binPath=", image }) psi.ArgumentList.Add(a);
        using var p = Process.Start(psi)!;
        var output = p.StandardOutput.ReadToEnd();
        p.WaitForExit();
        if (p.ExitCode != 0) throw new InvalidOperationException($"sc.exe config binPath failed ({p.ExitCode}): {output.Trim()}");
    }

    private static void SetTray(string value)
    {
        using var key = Registry.LocalMachine.CreateSubKey(RunKey);
        key.SetValue(TrayValue, value, RegistryValueKind.String);
    }

    /// <summary>Version folders other than the new and the previous one (the install's own Agent and Tray stay).</summary>
    private static void RemoveOldVersions(string newDir, string oldImage, Action<LogLevel, string> log)
    {
        var root = Path.GetDirectoryName(newDir)!;
        // The previous version's folder: <root>\vX.Y.Z from <root>\vX.Y.Z\agent\Novrin.Agent.exe. An unreadable path keeps
        // every version folder.
        if (SelfUpdate.ImageExe(oldImage) is not { } oldExe || Path.GetDirectoryName(Path.GetDirectoryName(oldExe)) is not { } previous)
        { log(LogLevel.Warning, $"cannot read the previous program from {oldImage}; old version folders kept"); return; }
        foreach (var dir in Directory.EnumerateDirectories(root, "v*"))
        {
            var name = Path.GetFileName(dir);
            if (SelfUpdate.ParseTag(name) is null && !name.EndsWith(".partial", StringComparison.Ordinal)) continue;
            if (string.Equals(dir, newDir, StringComparison.OrdinalIgnoreCase) || string.Equals(dir, previous, StringComparison.OrdinalIgnoreCase)) continue;
            TryDelete(dir, log);
        }
    }

    private static void TryDelete(string dir, Action<LogLevel, string> log)
    {
        try { Directory.Delete(dir, recursive: true); log(LogLevel.Information, $"removed {dir}"); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log(LogLevel.Warning, $"could not remove {dir} (in use?): {ex.Message}"); }
    }
}

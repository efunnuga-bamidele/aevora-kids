using System.Diagnostics;
using System.Globalization;
using System.ServiceProcess;
using System.Text;
using System.Xml.Linq;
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
    /// <summary>"Novrin.Agent.exe --roll-back": see <see cref="RollBackPending"/>.</summary>
    public const string RollBackSwitch = "--roll-back";
    /// <summary>
    /// The scheduled task that runs the previous program --roll-back while an update is pending (<see cref="CreateRollBackTask"/>).
    /// In its own task folder, not the root folder, where any user can register a task of the same name first.
    /// </summary>
    public const string RollBackTask = @"\Novrin\AgentRollBack";
    public static readonly TimeSpan HealthTimeout = TimeSpan.FromMinutes(3);
    public static readonly TimeSpan HealthSoak = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan ServiceWait = TimeSpan.FromSeconds(60);
    private const string RunKey = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Run";
    private const string TrayValue = "NovrinTray";

    /// <summary>Each step to the Application event log and to update.log.</summary>
    private static Action<LogLevel, string> OpenLog(out ILoggerFactory factory)
    {
        factory = LoggerFactory.Create(b => b.AddEventLog(new EventLogSettings { SourceName = AgentHost.EventLogSource }).SetMinimumLevel(LogLevel.Information));
        var ev = factory.CreateLogger("Novrin.Agent.Updater");
        return (level, message) =>
        {
            ev.Log(level, "Updater: {Message}", message);
            try { File.AppendAllText(UpdatePaths.Log, $"{DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss zzz} {level}: {message}{Environment.NewLine}"); }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        };
    }

    /// <summary>
    /// The updater's lock (<see cref="UpdateLock"/>, update\updater.lock), held for the whole run; a few seconds' wait
    /// covers the service's brief <see cref="IsRunning"/> probe. Null when another updater or --roll-back holds it.
    /// </summary>
    private static FileStream? TryHold()
    {
        Directory.CreateDirectory(UpdatePaths.Dir);
        return UpdateLock.TryAcquire(UpdatePaths.Lock, TimeSpan.FromSeconds(5));
    }

    /// <summary>True while an updater or a --roll-back runs (or when that cannot be read: the caller waits).</summary>
    public static bool IsRunning() => UpdateLock.IsHeld(UpdatePaths.Lock);

    public static int Run(string planPath)
    {
        var Log = OpenLog(out var factory);
        using var _ = factory;

        // The service starts this as SYSTEM; anyone else cannot change the service anyway.
        if (!UpdateWorker.IsSystemOrAdmin()) { Log(LogLevel.Error, $"{Switch} needs an administrator or SYSTEM"); return 5; }
        using var held = TryHold();
        if (held is null) { Log(LogLevel.Warning, "another update or rollback is running; nothing changed"); return 3; }
        return Apply(planPath, Log);
    }

    private static int Apply(string planPath, Action<LogLevel, string> Log)
    {
        if (UpdatePaths.Read<UpdatePlan>(planPath) is not { } plan) { Log(LogLevel.Error, $"no readable plan at {planPath}"); return 2; }
        File.Delete(planPath);
        if (string.IsNullOrEmpty(plan.Tag) || SelfUpdate.ParseTag(plan.Tag) is null) { Log(LogLevel.Error, $"'{plan.Tag}' is not a release tag; nothing changed"); return 2; }
        // A refused tag is recorded as failed (result.json), so the service does not download it again every day.
        int Refuse(string why)
        {
            Log(LogLevel.Error, $"{why}; nothing changed");
            WriteResult(new UpdateResult(plan.Tag, false, why, DateTimeOffset.UtcNow), Log);
            return 2;
        }
        // The plan names only a tag. The folder and programs are worked out here, next to this program, never read
        // from the plan; and it is never a downgrade (checked again here, not only when staged).
        if (!SelfUpdate.MayApply(UpdateWorker.Running, plan.Tag)) return Refuse($"{plan.Tag} is not newer than the running {UpdateWorker.Running}");
        var root = SelfUpdate.InstallRoot(AppContext.BaseDirectory);
        var staged = SelfUpdate.StagedPaths(root, plan.Tag);
        if (!File.Exists(staged.AgentExe) || !File.Exists(staged.TrayExe)) return Refuse($"{staged.Dir} has no agent or tray program");
        var version = SelfUpdate.ParseTag(plan.Tag)!.ToString();
        using var svc = new ServiceController(AgentHost.ServiceName);
        var oldImage = ReadImage();
        string? oldTray;
        using (var key = Registry.LocalMachine.OpenSubKey(RunKey))
            oldTray = key?.GetValue(TrayValue) as string;
        if (oldImage.Length == 0) return Refuse("cannot read the service's program path");
        // The program the scheduled task runs with --roll-back if the new version stops before this updater commits it
        // (after a restart of the PC, for example).
        if (SelfUpdate.RollBackProgram(oldImage, root, staged.Dir) is not { } oldExe) return Refuse($"the service's program {oldImage} is not an existing program in {root}");
        Log(LogLevel.Information, $"applying {plan.Tag}: {oldImage} -> \"{staged.AgentExe}\"");

        bool switched = false;
        try
        {
            // Until the commit: a marker, and a task that runs the previous program --roll-back each minute and at boot.
            // Written before the stop, so an updater that ends from here on still has the service started again
            // (--roll-back with the service path unchanged starts it).
            UpdatePaths.Write(UpdatePaths.Pending, new SelfUpdate.Pending(plan.Tag, oldImage, oldTray, DateTimeOffset.UtcNow));
            CreateRollBackTask(oldExe, Log);
            // A previous version that does not stop within a minute has its process ended, as in a rollback.
            StopOrEnd(svc, Log);
            SetImage(svc, $"\"{staged.AgentExe}\"");
            switched = true;
            SetTray($"\"{staged.TrayExe}\"");
            File.Delete(UpdatePaths.Health);
            var switchedAt = DateTimeOffset.UtcNow;
            // An ended process may have been restarted by the Service Control Manager (restart-on-failure) before the
            // path changed: that is still the previous version, so it is stopped again.
            svc.Refresh();
            if (svc.Status != ServiceControllerStatus.Stopped && !SelfUpdate.IsInside(Native.ImagePath(Native.ServiceProcessId(svc)), staged.Dir))
                StopOrEnd(svc, Log);
            // Started, or started by the Service Control Manager in between; a version that does not reach Running
            // within a minute is rolled back.
            StartAgain(svc);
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
                if (verdict == SelfUpdate.Verdict.Healthy) break;
                throw new System.TimeoutException(sameProcess
                    ? $"{plan.Tag} did not report healthy and keep running within {HealthTimeout.TotalMinutes:0} min (service {svc.Status})"
                    : $"{plan.Tag}'s service process ended or was restarted (service {svc.Status})");
            }
        }
        catch (Exception ex)
        {
            if (!switched)
            {
                // The new version never ran, so it is not recorded as failed: the next daily check tries it again.
                Log(LogLevel.Warning, $"{plan.Tag} not applied: {ex.Message}; the service path still is {oldImage}; tried again at the next check");
                ClearPending(Log);
                try { StartAgain(svc); Log(LogLevel.Information, $"service running again from {oldImage}"); }
                catch (Exception sex) { Log(LogLevel.Critical, $"could not start the service again: {sex.Message}"); }
                return 1;
            }
            Log(LogLevel.Error, $"{ex.Message}; rolling back to {oldImage}");
            RollBack(svc, plan.Tag, oldImage, oldTray, staged.Dir, Log);
            WriteResult(new UpdateResult(plan.Tag, false, ex.Message, DateTimeOffset.UtcNow), Log);
            return 1;
        }

        // Healthy: kept (the commit is the marker's removal). Nothing after this point rolls the new version back.
        ClearPending(Log);
        Log(LogLevel.Information, $"{plan.Tag} is healthy; previous version kept at {oldImage}");
        WriteResult(new UpdateResult(plan.Tag, true, $"previous: {oldImage}", DateTimeOffset.UtcNow), Log);
        try { RemoveOldVersions(staged.Dir, oldImage, Log); }
        catch (Exception ex) { Log(LogLevel.Warning, $"old version folders not removed: {ex.Message}"); }
        return 0;
    }

    private static void WriteResult(UpdateResult result, Action<LogLevel, string> log)
    {
        try { UpdatePaths.Write(UpdatePaths.Result, result); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log(LogLevel.Error, $"could not write {UpdatePaths.Result}: {ex.Message}"); }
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
        try { SetImage(svc, oldImage); }
        catch (Exception ex)
        {
            log(LogLevel.Critical, $"rollback failed, the service path could not be restored: {ex.Message}; {newDir} kept");
            // Whatever it points at, a running service protects more than a stopped one.
            try { StartAgain(svc); log(LogLevel.Warning, "service started again as configured"); }
            catch (Exception sex) { log(LogLevel.Critical, $"could not start the service again: {sex.Message}"); }
            return;
        }
        // From here on any start runs the previous version: no longer pending.
        ClearPending(log);
        // No entry before the update: none after it either (never one pointing into the new folder).
        try { if (oldTray is not null) SetTray(oldTray); else RemoveTray(); }
        catch (Exception ex) { log(LogLevel.Error, $"tray sign-in entry not restored: {ex.Message}"); }
        log(LogLevel.Information, $"service path and tray entry restored to {oldImage}");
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

    /// <summary>
    /// "Novrin.Agent.exe --roll-back", run as SYSTEM by the <see cref="RollBackTask"/> scheduled task while an update is
    /// pending, or started by a new version whose switch was not committed in time (<see cref="SelfUpdate.OnPending"/>).
    /// With update\pending.json for a switch the service still points at, the updater not running, and the service
    /// stopped or the switch <see cref="SelfUpdate.PendingGrace"/> old (<see cref="SelfUpdate.ShouldRollBack"/>): the same
    /// <see cref="RollBack"/> as the updater's, the tag recorded as failed only when the new version was seen to fail; before that, nothing (it may still be
    /// committed). A pending.json that is there but cannot be read (torn by a power cut) is undone the same way when
    /// <see cref="SelfUpdate.ForUnreadablePending"/> finds the service in another version folder than this program's, with
    /// the file's last-write time as the switch's. Without one: the task is removed and the service started. Anyone but
    /// SYSTEM or an administrator: nothing.
    /// </summary>
    public static int RollBackPending()
    {
        if (!UpdateWorker.IsSystemOrAdmin()) { Console.Error.WriteLine($"{RollBackSwitch} needs an administrator or SYSTEM"); return 5; }
        var Log = OpenLog(out var factory);
        using var _ = factory;
        using var held = TryHold();
        if (held is null) { Log(LogLevel.Information, $"{RollBackSwitch}: the updater is running and decides"); return 0; }
        try
        {
            using var svc = new ServiceController(AgentHost.ServiceName);
            var pending = UpdatePaths.Read<SelfUpdate.Pending>(UpdatePaths.Pending, out var unreadable);
            var root = SelfUpdate.InstallRoot(AppContext.BaseDirectory);
            string? tag = null, oldImage = null, oldTray = null, newDir = null;
            var switchedAt = DateTimeOffset.MinValue;
            if (unreadable)
            {
                // Torn by a power cut, for example: worked out from the service path and this program, which is the previous one.
                if (SelfUpdate.ForUnreadablePending(ReadImage(), Environment.ProcessPath, root) is { } u)
                {
                    (tag, newDir, oldImage, oldTray) = (u.Tag, u.NewDir, $"\"{u.OldExe}\"", u.OldTray is null ? null : $"\"{u.OldTray}\"");
                    switchedAt = new DateTimeOffset(File.GetLastWriteTimeUtc(UpdatePaths.Pending), TimeSpan.Zero);
                    Log(LogLevel.Warning, $"{RollBackSwitch}: {UpdatePaths.Pending} cannot be read; the service points at {tag}, written {switchedAt:u}");
                }
            }
            else if (pending is not null && SelfUpdate.ParseTag(pending.Tag) is not null && !pending.Tag.Contains('-'))
            {
                var dir = SelfUpdate.StagedPaths(root, pending.Tag).Dir;
                if (SelfUpdate.RollBackProgram(pending.OldImage, root, dir) is not null && SelfUpdate.IsInside(SelfUpdate.ImageExe(ReadImage()), dir))
                    (tag, newDir, oldImage, oldTray, switchedAt) = (pending.Tag, dir, pending.OldImage, pending.OldTray, pending.SwitchedAt);
            }
            if (tag is null || newDir is null || oldImage is null)
            {
                Log(LogLevel.Information, $"{RollBackSwitch}: no uncommitted update to undo; scheduled task removed, service started");
                ClearPending(Log);
                StartAgain(svc);
                return 0;
            }
            svc.Refresh();
            var health = UpdatePaths.Read<HealthReport>(UpdatePaths.Health);
            var decision = SelfUpdate.ShouldRollBack(svc.Status == ServiceControllerStatus.Stopped, switchedAt, DateTimeOffset.UtcNow,
                TimeSpan.FromMilliseconds(Environment.TickCount64), SelfUpdate.HealthSeenAfter(tag, health?.Version, health?.At, switchedAt));
            if (!decision.Act) return 0;   // still starting (or just booted), or running within its grace: it may yet be committed
            var why = $"{tag} was switched to at {switchedAt:u} and never committed";
            Log(LogLevel.Error, $"{why}; rolling back to {oldImage}{(decision.Blacklist ? "" : "; it is tried again at the next check")}");
            RollBack(svc, tag, oldImage, oldTray, newDir, Log);
            // Only a version seen to fail is recorded as failed (result.json, read by the restarted service).
            if (decision.Blacklist) WriteResult(new UpdateResult(tag, false, why, DateTimeOffset.UtcNow), Log);
            return 1;
        }
        catch (Exception ex) { Log(LogLevel.Critical, $"{RollBackSwitch} failed: {ex.Message}"); return 1; }
    }

    /// <summary>
    /// No longer pending: the marker is removed (first: it is the commit), then the scheduled task. A failure is only
    /// logged; a --roll-back the task still runs without a marker does the same.
    /// </summary>
    public static void ClearPending(Action<LogLevel, string> log)
    {
        try { File.Delete(UpdatePaths.Pending); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log(LogLevel.Error, $"could not delete {UpdatePaths.Pending}: {ex.Message}"); }
        try { RunSystemTool("schtasks.exe", "/Query", "/TN", RollBackTask); }
        catch (InvalidOperationException) { return; }   // none
        try { RunSystemTool("schtasks.exe", "/Delete", "/TN", RollBackTask, "/F"); }
        catch (Exception ex) { log(LogLevel.Error, $"scheduled task {RollBackTask} not removed: {ex.Message}"); }
    }

    /// <summary>
    /// A SYSTEM task that runs "<paramref name="oldExe"/> --roll-back" every minute and 3 min after each boot, on battery
    /// too. The service's own recovery is no use here: the Service Control Manager runs it only for a service that
    /// connected to it and then failed, never for one whose process ends while starting (CI's e2e test shows 7000/7009,
    /// no recovery). --roll-back acts only once the service has stopped or the switch is <see cref="SelfUpdate.PendingGrace"/> old.
    /// A task that cannot be registered (one of that name someone else made and SYSTEM may not replace, for example)
    /// does not stop the update: it goes on without it, and the new version's own watch
    /// (<see cref="SelfUpdate.OnPending"/>) still rolls back a switch that is never committed.
    /// </summary>
    private static void CreateRollBackTask(string oldExe, Action<LogLevel, string> log)
    {
        XNamespace t = "http://schemas.microsoft.com/windows/2004/02/mit/task";
        var doc = new XDocument(new XElement(t + "Task", new XAttribute("version", "1.2"),
            new XElement(t + "Triggers",
                new XElement(t + "BootTrigger", new XElement(t + "Delay", "PT3M")),
                new XElement(t + "TimeTrigger",
                    new XElement(t + "Repetition", new XElement(t + "Interval", "PT1M")),
                    new XElement(t + "StartBoundary", DateTime.Now.ToString("yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture)))),
            new XElement(t + "Principals", new XElement(t + "Principal", new XAttribute("id", "System"),
                new XElement(t + "UserId", "S-1-5-18"), new XElement(t + "RunLevel", "HighestAvailable"))),
            new XElement(t + "Settings",
                new XElement(t + "MultipleInstancesPolicy", "IgnoreNew"),
                new XElement(t + "DisallowStartIfOnBatteries", "false"),
                new XElement(t + "StopIfGoingOnBatteries", "false"),
                new XElement(t + "StartWhenAvailable", "true"),
                new XElement(t + "ExecutionTimeLimit", "PT1H")),
            new XElement(t + "Actions", new XAttribute("Context", "System"),
                new XElement(t + "Exec", new XElement(t + "Command", oldExe), new XElement(t + "Arguments", RollBackSwitch)))));
        var xml = Path.Combine(UpdatePaths.Dir, "rollback-task.xml");
        try
        {
            using (var w = new StreamWriter(xml, false, Encoding.Unicode)) doc.Save(w);
            try { RunSystemTool("schtasks.exe", "/Create", "/TN", RollBackTask, "/XML", xml, "/F"); }
            catch (Exception first)
            {
                // A task of that name that /F cannot replace (made by someone else): SYSTEM can delete it, then try once more.
                log(LogLevel.Warning, $"scheduled task {RollBackTask} not registered ({first.Message}); removing the old one and trying again");
                try { RunSystemTool("schtasks.exe", "/Delete", "/TN", RollBackTask, "/F"); } catch (Exception) { }
                RunSystemTool("schtasks.exe", "/Create", "/TN", RollBackTask, "/XML", xml, "/F");
            }
        }
        catch (Exception ex) { log(LogLevel.Warning, $"scheduled task {RollBackTask} not registered ({ex.Message}); going on without it"); }
        finally { File.Delete(xml); }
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
    private static void SetImage(ServiceController svc, string image) => RunSystemTool("sc.exe", "config", svc.ServiceName, "binPath=", image);

    private static void RunSystemTool(string tool, params string[] args)
    {
        // By full path: never a tool found first in the current folder or on PATH.
        var psi = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, tool)) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true };
        foreach (var a in args) psi.ArgumentList.Add(a);
        using var p = Process.Start(psi)!;
        var error = p.StandardError.ReadToEndAsync();
        var output = p.StandardOutput.ReadToEnd();
        p.WaitForExit();
        if (p.ExitCode != 0) throw new InvalidOperationException($"{tool} {args[0]} {args[1]} failed ({p.ExitCode}): {(output + error.Result).Trim()}");
    }

    private static void SetTray(string value)
    {
        using var key = Registry.LocalMachine.CreateSubKey(RunKey);
        key.SetValue(TrayValue, value, RegistryValueKind.String);
    }

    private static void RemoveTray()
    {
        using var key = Registry.LocalMachine.OpenSubKey(RunKey, writable: true);
        key?.DeleteValue(TrayValue, throwOnMissingValue: false);
    }

    /// <summary>The programs of the running Novrin.Agent and Novrin.Tray processes; null where one cannot be read.</summary>
    private static List<string?> RunningNovrinPrograms()
    {
        var exes = new List<string?>();
        foreach (var name in new[] { "Novrin.Agent", "Novrin.Tray" })
            foreach (var p in Process.GetProcessesByName(name))
                using (p) exes.Add(Native.ImagePath(p.Id));
        return exes;
    }

    /// <summary>
    /// Version folders other than the new and the previous one (the install's own Agent and Tray stay). A folder a
    /// running Novrin program (a tray still open since before the update, for example) runs from is kept.
    /// </summary>
    private static void RemoveOldVersions(string newDir, string oldImage, Action<LogLevel, string> log)
    {
        var root = Path.GetDirectoryName(newDir)!;
        // The previous version's folder: <root>\vX.Y.Z from <root>\vX.Y.Z\agent\Novrin.Agent.exe. An unreadable path keeps
        // every version folder.
        if (SelfUpdate.ImageExe(oldImage) is not { } oldExe || Path.GetDirectoryName(Path.GetDirectoryName(oldExe)) is not { } previous)
        { log(LogLevel.Warning, $"cannot read the previous program from {oldImage}; old version folders kept"); return; }
        var running = RunningNovrinPrograms();
        foreach (var dir in Directory.EnumerateDirectories(root, "v*"))
        {
            var name = Path.GetFileName(dir);
            if (SelfUpdate.ParseTag(name) is null && !name.EndsWith(".partial", StringComparison.Ordinal)) continue;
            if (string.Equals(dir, newDir, StringComparison.OrdinalIgnoreCase) || string.Equals(dir, previous, StringComparison.OrdinalIgnoreCase)) continue;
            if (SelfUpdate.InUse(dir, running)) { log(LogLevel.Information, $"{dir} kept: a Novrin program may still run from it"); continue; }
            TryDelete(dir, log);
        }
    }

    private static void TryDelete(string dir, Action<LogLevel, string> log)
    {
        try { Directory.Delete(dir, recursive: true); log(LogLevel.Information, $"removed {dir}"); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { log(LogLevel.Warning, $"could not remove {dir} (in use?): {ex.Message}"); }
    }
}

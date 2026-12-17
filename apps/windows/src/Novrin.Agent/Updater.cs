using System.Diagnostics;
using System.ServiceProcess;
using Microsoft.Extensions.Logging.EventLog;
using Microsoft.Win32;
using Novrin.Agent.Core;

namespace Novrin.Agent;

/// <summary>
/// "Novrin.Agent.exe --apply-update &lt;plan&gt;", started as SYSTEM by the running service's <see cref="UpdateWorker"/>.
/// Stops the service, points it (and the tray's sign-in entry) at the new version folder, starts it, and waits up to
/// <see cref="HealthTimeout"/> for the new version's health report; otherwise it points both back at the previous
/// folder and starts that again. No program file is overwritten, so the previous folder stays as it was. The data
/// folder (rules, ledger, secrets.json and the enrolment) is never touched. A running tray keeps its files and goes on
/// talking to the service; the new tray starts at the next sign-in. Each step goes to the Application event log
/// (source Novrin.Agent) and to %ProgramData%\Novrin\update\update.log.
/// </summary>
public static class Updater
{
    public const string Switch = "--apply-update";
    public static readonly TimeSpan HealthTimeout = TimeSpan.FromMinutes(3);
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
        string oldImage;
        string? oldTray;
        using (var key = Registry.LocalMachine.OpenSubKey($@"SYSTEM\CurrentControlSet\Services\{AgentHost.ServiceName}"))
            oldImage = key?.GetValue("ImagePath", null, RegistryValueOptions.DoNotExpandEnvironmentNames) as string ?? "";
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
            Log(LogLevel.Information, $"service started from {staged.Dir}; waiting up to {HealthTimeout.TotalMinutes:0} min for its health report");
            while (true)
            {
                Thread.Sleep(TimeSpan.FromSeconds(5));
                svc.Refresh();
                var health = UpdatePaths.Read<HealthReport>(UpdatePaths.Health);
                var verdict = SelfUpdate.AfterSwitch(version, svc.Status == ServiceControllerStatus.Running, health?.Version, health?.At,
                    switchedAt, DateTimeOffset.UtcNow, HealthTimeout);
                if (verdict == SelfUpdate.Verdict.Wait) continue;
                if (verdict == SelfUpdate.Verdict.Healthy)
                {
                    Log(LogLevel.Information, $"{plan.Tag} is healthy; previous version kept at {oldImage}");
                    UpdatePaths.Write(UpdatePaths.Result, new UpdateResult(plan.Tag, true, $"previous: {oldImage}", DateTimeOffset.UtcNow));
                    RemoveOldVersions(staged.Dir, oldImage, Log);
                    return 0;
                }
                throw new System.TimeoutException($"{plan.Tag} did not report healthy within {HealthTimeout.TotalMinutes:0} min (service {svc.Status})");
            }
        }
        catch (Exception ex)
        {
            Log(LogLevel.Error, $"{ex.Message}; rolling back to {oldImage}");
            try
            {
                if (switched)
                {
                    StopService(svc, Log);
                    SetImage(svc, oldImage);
                    if (oldTray is not null) SetTray(oldTray);
                }
                svc.Refresh();
                if (svc.Status == ServiceControllerStatus.Stopped) svc.Start();
                Log(LogLevel.Warning, $"rolled back {plan.Tag}; service started from {oldImage}");
            }
            catch (Exception rex) { Log(LogLevel.Critical, $"rollback failed: {rex.Message}"); }
            UpdatePaths.Write(UpdatePaths.Result, new UpdateResult(plan.Tag, false, ex.Message, DateTimeOffset.UtcNow));
            if (switched) TryDelete(staged.Dir, Log);
            return 1;
        }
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
        var previous = Path.GetDirectoryName(Path.GetDirectoryName(oldImage.Trim('"')) ?? "") ?? "";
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

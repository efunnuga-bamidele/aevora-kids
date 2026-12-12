using System.Diagnostics;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using Aevora.Agent.Core;

namespace Aevora.Agent;

/// <summary>Every 2 s: roll the day, count foreground fun time, kill blocked apps and fun apps that are not allowed now.</summary>
public sealed class ProcessWatcher(AgentHost host, ILogger<ProcessWatcher> log) : BackgroundService
{
    private static readonly TimeSpan Interval = TimeSpan.FromSeconds(2);

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        string windowsDir = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        int self = Environment.ProcessId;
        var last = DateTimeOffset.Now;
        using var timer = new PeriodicTimer(Interval);
        do
        {
            try
            {
                var now = DateTimeOffset.Now;
                Tick(now, now - last, windowsDir, self);
                last = now;
            }
            catch (Exception ex)
            {
                log.LogError(ex, "Process watcher tick failed");
            }
        } while (await timer.WaitForNextTickAsync(ct));
    }

    private void Tick(DateTimeOffset now, TimeSpan elapsed, string windowsDir, int self)
    {
        host.ReloadRulesIfChanged();
        var engine = host.Engine;
        engine.RollDay(now);
        var rules = engine.Rules;
        int activeSession = (int)Native.WTSGetActiveConsoleSessionId();
        var users = new Dictionary<int, string?>();

        var procs = new List<(Process P, ProcessInfo Info)>();
        foreach (var p in Process.GetProcesses())
        {
            try
            {
                int session = p.SessionId;
                if (session == 0 || p.Id <= 4) { p.Dispose(); continue; }
                if (!users.TryGetValue(session, out var user)) users[session] = user = Native.SessionUser(session);
                procs.Add((p, new ProcessInfo(p.Id, p.ProcessName, session, Native.ImagePath(p.Id), user)));
            }
            catch (Exception) { p.Dispose(); }   // exited meanwhile
        }

        var funInActive = procs
            .Where(x => x.Info.SessionId == activeSession && rules.AppliesToAccount(x.Info.SessionUser) && rules.CategoryOf(x.Info.Name) == AppCategory.Fun)
            .Select(x => x.Info.Name).ToList();
        engine.AccountFun(now, engine.FunInForeground(now, funInActive), elapsed);
        bool funAllowed = engine.FunAllowed(now);

        foreach (var (p, info) in procs)
        {
            using (p)
            {
                var action = ProcessPolicy.Decide(info, rules, funAllowed, self, windowsDir);
                if (action is not (ProcessAction.KillBlocked or ProcessAction.KillFun)) continue;
                try
                {
                    p.Kill();
                    log.LogInformation("Stopped {Name} (pid {Pid}, session {Session}): {Action}", info.Name, info.Pid, info.SessionId, action);
                }
                catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException)
                {
                    log.LogWarning(ex, "Could not stop {Name} (pid {Pid})", info.Name, info.Pid);
                }
            }
        }
        // TODO(slice: lock-screen): bedtime / time's-up lock screen in the user session.
        // TODO(slice: tray-guardian): relaunch the tray in the child's session if it is closed.
    }
}

/// <summary>Named pipe \\.\pipe\AevoraAgent for the tray: status, foreground reports, "ask for more time", offline unlock.</summary>
public sealed class PipeServer(AgentHost host, ILogger<PipeServer> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var security = new PipeSecurity();
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
        // Interactive users may read and write, but not create server instances (no pipe squatting while the service runs).
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.InteractiveSid, null), PipeAccessRights.ReadWrite, AccessControlType.Allow));

        while (!ct.IsCancellationRequested)
        {
            NamedPipeServerStream server;
            try
            {
                server = NamedPipeServerStreamAcl.Create(PipeProtocol.PipeName, PipeDirection.InOut, NamedPipeServerStream.MaxAllowedServerInstances,
                    PipeTransmissionMode.Byte, PipeOptions.Asynchronous, 0, 0, security);
                await server.WaitForConnectionAsync(ct);
            }
            catch (OperationCanceledException) { break; }
            catch (Exception ex)
            {
                log.LogError(ex, "Pipe server error");
                await Task.Delay(1000, ct);
                continue;
            }
            _ = Task.Run(() => ServeAsync(server, ct), ct);
        }
    }

    private async Task ServeAsync(NamedPipeServerStream server, CancellationToken ct)
    {
        await using (server)
        {
            try
            {
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeout.CancelAfter(TimeSpan.FromSeconds(5));
                var request = await PipeProtocol.ReadAsync<PipeRequest>(server, timeout.Token);
                var response = host.Engine.Handle(request, DateTimeOffset.Now);
                await PipeProtocol.WriteAsync(server, response, timeout.Token);
            }
            catch (Exception ex) when (ex is IOException or OperationCanceledException)
            {
                log.LogDebug(ex, "Pipe client dropped");
            }
        }
    }
}

/// <summary>Keeps web.whatsapp.com and rules.json's blocked_domains sinkholed in the hosts file. Re-checked every minute.</summary>
public sealed class HostsEnforcer(AgentHost host, ILogger<HostsEnforcer> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        string path = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "drivers", "etc", "hosts");
        using var timer = new PeriodicTimer(TimeSpan.FromMinutes(1));
        do
        {
            try
            {
                string existing = File.Exists(path) ? File.ReadAllText(path) : "";
                var domains = AgentRules.BuiltInBlockedDomains.Concat(host.Engine.Rules.BlockedDomains);
                string wanted = HostsFile.Apply(existing, domains);
                if (wanted != existing)
                {
                    File.WriteAllText(path, wanted, new UTF8Encoding(false));
                    log.LogInformation("Updated blocked domains in {Path}", path);
                }
            }
            catch (Exception ex)
            {
                log.LogError(ex, "Could not update {Path}", path);
            }
        } while (await timer.WaitForNextTickAsync(ct));
    }
}

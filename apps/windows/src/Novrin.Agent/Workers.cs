using System.Diagnostics;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using Novrin.Agent.Core;

namespace Novrin.Agent;

/// <summary>Every 2 s: list processes, let <see cref="AgentEngine.Tick"/> decide, and kill what it says.</summary>
public sealed class ProcessWatcher(AgentHost host, ILogger<ProcessWatcher> log) : BackgroundService
{
    private readonly KillBackoff _backoff = new();

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        string windowsDir = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        int self = Environment.ProcessId;
        host.Engine.StoreError += ex => log.LogWarning(ex, "Could not save agent state; it stays in memory and is retried");
        var last = DateTimeOffset.Now;
        using var timer = new PeriodicTimer(AgentEngine.TickInterval);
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
        var users = new Dictionary<int, string?>();
        var admins = new Dictionary<int, bool?>();
        var procs = new List<Process>();
        var infos = new List<ProcessInfo>();
        try
        {
            foreach (var p in Process.GetProcesses())
            {
                try
                {
                    int session = p.SessionId;
                    if (session == 0 || p.Id <= 4) { p.Dispose(); continue; }
                    if (!users.TryGetValue(session, out var user))
                    {
                        users[session] = user = Native.SessionUser(session);
                        admins[session] = user is null ? null : Native.IsLocalAdmin(user);
                    }
                    infos.Add(new ProcessInfo(p.Id, p.ProcessName, session, Native.ImagePath(p.Id), user, admins[session]));
                    procs.Add(p);
                }
                catch (Exception) { p.Dispose(); }   // exited meanwhile
            }

            var actions = host.Engine.Tick(now, elapsed, infos, self, windowsDir);
            for (int i = 0; i < procs.Count; i++)
            {
                if (actions[i] is not (ProcessAction.KillBlocked or ProcessAction.KillFun or ProcessAction.KillLocked)) continue;
                var info = infos[i];
                if (!_backoff.ShouldTry(info.Pid, info.ImagePath)) continue;
                try
                {
                    procs[i].Kill();
                    var level = _backoff.Record(info.Pid, info.ImagePath, true) == KillLogNote.First ? LogLevel.Information : LogLevel.Debug;
                    log.Log(level, "Stopped {Name} (pid {Pid}, session {Session}): {Action}", info.Name, info.Pid, info.SessionId, actions[i]);
                }
                catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException)
                {
                    // Skipped for a few minutes by the back-off; one warning per window, then debug.
                    var level = _backoff.Record(info.Pid, info.ImagePath, false) == KillLogNote.First ? LogLevel.Warning : LogLevel.Debug;
                    log.Log(level, ex, "Could not stop {Name} (pid {Pid})", info.Name, info.Pid);
                }
            }
        }
        finally
        {
            foreach (var p in procs) p.Dispose();
        }
        // Lock screen: the tray in each child session asks for status, which carries Locked (LockDecision), and shows a
        // full-screen lock form and locks Windows. Whether or not the tray runs, while locked the engine closes every
        // program except always-allowed ones in child sessions (KillLocked); Windows, explorer and Novrin's tray are
        // protected and keep running, and the parent's session is never touched.
        // TODO(slice: tray-guardian): relaunch the tray in the child's session if it is closed.
    }
}

/// <summary>
/// Named pipe \\.\pipe\NovrinAgent for the tray: status, "ask for more time", offline unlock.
/// The first instance is created with <see cref="PipeOptions.FirstPipeInstance"/>, so a pipe of the same name created
/// earlier by someone else (a child's program squatting the name to answer the tray itself) is never joined: the
/// service records a tamper event and tries again every few seconds, while enforcement keeps running. After that a
/// listening instance always exists: the next one is created before a connected client is served.
/// </summary>
public sealed class PipeServer(AgentHost host, ILogger<PipeServer> log) : BackgroundService
{
    public static readonly TimeSpan SquatRetryInterval = TimeSpan.FromSeconds(5);

    /// <summary>Instances of ours that are open; while it is zero the name is not ours and must be created as the first instance.</summary>
    private int _open;

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var security = new PipeSecurity();
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
        // Interactive users may read and write, but not create server instances (no pipe squatting while the service runs).
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.InteractiveSid, null), PipeAccessRights.ReadWrite, AccessControlType.Allow));

        NamedPipeServerStream? listening = null;
        bool squatReported = false;
        try
        {
            while (!ct.IsCancellationRequested)
            {
                bool first = Volatile.Read(ref _open) == 0;
                try
                {
                    listening ??= Create(security, first);
                    squatReported = false;
                }
                catch (Exception ex) when (first && ex is UnauthorizedAccessException or IOException)
                {
                    // The name exists although no instance of ours is open: another program created it first.
                    log.LogWarning(ex, "Pipe {Pipe} is already taken by another program; retrying in {Delay}", PipeProtocol.PipeName, SquatRetryInterval);
                    if (!squatReported)
                    {
                        squatReported = true;
                        host.Engine.RecordEvent(new AgentEvent(DateTimeOffset.Now, "tamper", $"pipe {PipeProtocol.PipeName} was created by another program; the tray cannot reach the service until it is closed"));
                    }
                    await Task.Delay(SquatRetryInterval, ct);
                    continue;
                }
                catch (Exception ex) when (ex is not OperationCanceledException)
                {
                    log.LogError(ex, "Could not create a pipe instance; retrying");
                    await Task.Delay(1000, ct);
                    continue;
                }

                try
                {
                    await listening.WaitForConnectionAsync(ct);
                }
                catch (OperationCanceledException) { break; }
                catch (Exception ex)
                {
                    log.LogError(ex, "Pipe server error");
                    Close(listening);
                    listening = null;
                    await Task.Delay(1000, ct);
                    continue;
                }

                var connected = listening;
                listening = null;
                // The next listening instance exists before this client is served, so the name is never left free.
                try { listening = Create(security, first: false); }
                catch (Exception ex) { log.LogError(ex, "Could not create the next pipe instance; retrying after serving the client"); }
                _ = Task.Run(() => ServeAsync(connected, ct), CancellationToken.None);
            }
        }
        catch (OperationCanceledException) { }
        finally
        {
            if (listening is not null) Close(listening);
        }
    }

    private NamedPipeServerStream Create(PipeSecurity security, bool first)
    {
        var options = PipeOptions.Asynchronous | (first ? PipeOptions.FirstPipeInstance : PipeOptions.None);
        var server = NamedPipeServerStreamAcl.Create(PipeProtocol.PipeName, PipeDirection.InOut, NamedPipeServerStream.MaxAllowedServerInstances,
            PipeTransmissionMode.Byte, options, 0, 0, security);
        Interlocked.Increment(ref _open);
        return server;
    }

    private void Close(NamedPipeServerStream server)
    {
        server.Dispose();
        Interlocked.Decrement(ref _open);
    }

    /// <summary>
    /// Whether the account signed in to the client's session is positively a child (<see cref="AgentRules.IsChildAccount"/>),
    /// so only a child's tray is told to lock. Unknown session or user, or admin membership that cannot be found out:
    /// not a child, so a parent's own session is never locked.
    /// </summary>
    private bool CallerIsChild(NamedPipeServerStream server)
    {
        var user = Native.PipeClientSession(server.SafePipeHandle) is { } session ? Native.SessionUser(session) : null;
        return host.Engine.Rules.IsChildAccount(user, user is null ? null : Native.IsLocalAdmin(user));
    }

    private async Task ServeAsync(NamedPipeServerStream server, CancellationToken ct)
    {
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(5));
            var request = await PipeProtocol.ReadAsync<PipeRequest>(server, timeout.Token);
            // Only "status" uses the caller's account, so the session and group lookups run for nothing else.
            var response = host.Engine.Handle(request, DateTimeOffset.Now, request?.Type == "status" && CallerIsChild(server));
            await PipeProtocol.WriteAsync(server, response, timeout.Token);
        }
        catch (Exception ex) when (ex is IOException or OperationCanceledException)
        {
            log.LogDebug(ex, "Pipe client dropped");
        }
        catch (Exception ex)
        {
            log.LogError(ex, "Pipe request failed");
        }
        finally
        {
            Close(server);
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
                var domains = AgentRules.BuiltInBlockedDomains.Concat(host.Engine.Rules.BlockedDomains);
                if (HostsFile.Update(path, domains)) log.LogInformation("Updated blocked domains in {Path}", path);
            }
            catch (Exception ex)
            {
                log.LogError(ex, "Could not update {Path}", path);
            }
        } while (await timer.WaitForNextTickAsync(ct));
    }
}

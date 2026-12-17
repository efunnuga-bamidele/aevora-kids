using System.Diagnostics;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.ServiceProcess;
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
        // protected and keep running, and the parent's session is never touched. If a child ends the tray (Task Manager),
        // TrayGuardianWorker starts it again in that session.
    }
}

/// <summary>
/// Every 5 s, outside the watcher's 2 s tick: finds active child sessions where Novrin's tray is not running and,
/// when <see cref="TrayGuardian"/> says so (after the sign-in grace, with back-off), starts it again in that session
/// as the signed-in user, records the tamper events it calls for and logs every restart. Sessions being signed out
/// (<see cref="SessionNotices"/>) are left alone. The tray is single-instance, so a duplicate is harmless.
/// The tray is only ever started from &lt;InstallDir&gt;\Tray, and only while it is an admin-placed regular file there.
/// </summary>
public sealed class TrayGuardianWorker(AgentHost host, SessionNotices notices, ILogger<TrayGuardianWorker> log) : BackgroundService
{
    public static readonly TimeSpan CheckInterval = TimeSpan.FromSeconds(5);

    private readonly TrayGuardian _guardian = new();
    private string? _lastError;

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var paths = SystemPaths.ForThisMachine(Environment.GetFolderPath(Environment.SpecialFolder.Windows));
        var tray = TrayGuardian.TrayPath(AppContext.BaseDirectory, paths);
        if (tray is null)
        {
            log.LogError("The tray is not in the install folder next to the agent ({Dir}); it will not be restarted if closed", AppContext.BaseDirectory);
            return;
        }
        // Running processes report their long path; an install folder given in 8.3 form (C:\PROGRA~1) would never match.
        var trayAsRunning = LongPath(tray);
        using var timer = new PeriodicTimer(CheckInterval);
        while (await timer.WaitForNextTickAsync(ct))
        {
            try
            {
                Check(tray, trayAsRunning, paths);
                _lastError = null;
            }
            catch (Exception ex)
            {
                // Once per distinct failure (as AgentEngine.ReportStoreError), not every 5 s while it lasts.
                var key = ex.GetType().FullName + ": " + ex.Message;
                if (key != _lastError) log.LogError(ex, "Tray guardian check failed");
                _lastError = key;
            }
        }
    }

    private string LongPath(string tray)
    {
        try
        {
            using var handle = Native.OpenNoFollow(tray, Native.FileReadAttributes);
            if (handle is not null && Native.FinalPath(handle) is { } final) return final;
        }
        catch (System.ComponentModel.Win32Exception ex) { log.LogWarning(ex, "Could not read the full path of {Tray}", tray); }
        return tray;
    }

    private void Check(string tray, string trayAsRunning, SystemPaths paths)
    {
        var sessions = Native.ActiveSessions().Select(id =>
        {
            var user = Native.SessionUser(id);
            return new GuardedSession(id, user, string.IsNullOrEmpty(user) ? null : Native.IsLocalAdmin(user));
        }).ToList();

        var running = new List<SessionProcess>();
        foreach (var p in Process.GetProcessesByName(Path.GetFileNameWithoutExtension(TrayGuardian.TrayFileName)))
        {
            using (p)
            {
                try { running.Add(new SessionProcess(p.SessionId, Native.ImagePath(p.Id), p.Id)); }
                catch (Exception) { }   // exited meanwhile
            }
        }

        while (notices.TryTake(out var notice))
        {
            if (notice.Reason == SessionChangeReason.SessionLogoff) _guardian.SignedOut(notice.SessionId);
            else if (notice.Reason == SessionChangeReason.SessionLogon) _guardian.SignedIn(notice.SessionId);
        }

        foreach (var a in _guardian.Due(sessions, running, trayAsRunning, host.Engine.Rules))
        {
            if (!a.Start)
            {
                log.LogWarning("Novrin tray started in {User}'s session {Session} closed at once; another program holds its lock", a.User, a.SessionId);
                RecordTamper($"Novrin tray started in {a.User}'s session but closed at once (another program holds its lock)");
                continue;
            }
            string outcome;
            try
            {
                if (TrustedTray(tray, paths) is { } refused) throw new InvalidOperationException(refused);
                int pid = Native.StartInSession(a.SessionId, tray);
                _guardian.Started(a.SessionId, pid);
                outcome = "started it again";
                log.LogWarning("Novrin tray was not running in {User}'s session {Session}; started it again (pid {Pid}, restart {Count} in {Window})",
                    a.User, a.SessionId, pid, a.RecentRestarts, TrayGuardian.BurstWindow);
            }
            catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException or IOException or UnauthorizedAccessException)
            {
                outcome = "could not start it again: " + ex.Message;
                log.LogError(ex, "Novrin tray was not running in {User}'s session {Session}; could not start it again", a.User, a.SessionId);
            }
            if (a.Tamper == TrayTamper.Closed) RecordTamper($"Novrin tray was closed in {a.User}'s session; {outcome}");
            else if (a.Tamper == TrayTamper.ClosedRepeatedly)
                RecordTamper($"Novrin tray was closed again in {a.User}'s session ({a.RecentRestarts} times in {TrayGuardian.BurstWindow.TotalMinutes:0} minutes); " +
                    $"{outcome}; from now on it is started again at most once every {TrayGuardian.SlowInterval.TotalMinutes:0} minutes");
        }
    }

    private void RecordTamper(string detail) => host.Engine.RecordEvent(new AgentEvent(DateTimeOffset.Now, "tamper", detail));

    /// <summary>Null when the tray file is a regular file owned by SYSTEM, Administrators or TrustedInstaller; otherwise why not.</summary>
    private static string? TrustedTray(string tray, SystemPaths paths)
    {
        using var handle = Native.OpenNoFollow(tray, Native.ReadControl | Native.FileReadAttributes);
        if (handle is null) return $"{tray} is missing";
        var attributes = Native.Identity(handle).Attributes;
        if (attributes.HasFlag(FileAttributes.ReparsePoint) || attributes.HasFlag(FileAttributes.Directory)) return $"{tray} is not a regular file";
        return paths.IsAdminPlaced(tray, Native.Owner(handle).Value) ? null : $"{tray} is not owned by an administrator";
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

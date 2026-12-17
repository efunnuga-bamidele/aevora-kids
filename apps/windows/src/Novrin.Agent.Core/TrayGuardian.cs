namespace Novrin.Agent.Core;

/// <summary>An active Windows session with a signed-in user, as the service sees it.</summary>
public sealed record GuardedSession(int Id, string? User, bool? UserIsAdmin);

/// <summary>
/// A process running in a session; <paramref name="ImagePath"/> is its full image path, or null if unreadable, and
/// <paramref name="Pid"/> its process id (0 if unknown).
/// </summary>
public sealed record SessionProcess(int SessionId, string? ImagePath, int Pid = 0);

/// <summary>Which tamper event, if any, goes with a <see cref="TrayAction"/>.</summary>
public enum TrayTamper
{
    /// <summary>None; a log line is enough (the tray never came up in this sign-in, or the burst is already reported).</summary>
    None,
    /// <summary>The tray ran in this sign-in and is gone: the first restart of a burst.</summary>
    Closed,
    /// <summary>As <see cref="Closed"/>, on the restart after which restarts slow down to one per <see cref="TrayGuardian.SlowInterval"/>.</summary>
    ClosedRepeatedly,
    /// <summary>The tray the service started was gone by the next check while no other tray ran there: another program holds its lock.</summary>
    ClosedAtOnce,
}

/// <summary>
/// What to do in one session now: start the tray when <paramref name="Start"/> (<paramref name="RecentRestarts"/> counts
/// this one), and record <paramref name="Tamper"/> unless it is <see cref="TrayTamper.None"/>.
/// </summary>
public sealed record TrayAction(int SessionId, string User, bool Start, int RecentRestarts, TrayTamper Tamper);

/// <summary>
/// Decides in which sessions Novrin's tray must be started again because a child ended it (Task Manager), so the lock
/// screen, the time-left display and the offline unlock come back. Only active sessions whose signed-in account is
/// positively a child (<see cref="AgentRules.IsChildAccount"/>) are considered; a parent's session is never touched.
/// The tray counts as running only when a process with its exact full path runs in that session, never by name.
/// Nothing happens during <see cref="Grace"/> after a session (or a new account in it) is first seen, since the Run
/// entry starts the tray at sign-in, nor during <see cref="Grace"/> after each restart. At most <see cref="BurstLimit"/>
/// restarts per session happen within any <see cref="BurstWindow"/>; once that many have happened, restarts are also at
/// least <see cref="SlowInterval"/> apart until the tray has stayed up for a whole <see cref="BurstWindow"/>, so a tray
/// that ends at once (crashing, or killed over and over) cannot make the service loop.
/// A session being signed out (<see cref="SignedOut"/>) is left alone until a new sign-in, since the tray closes early
/// during sign-out and shutdown while the session still looks active. A closed tray is tamper only when it was seen
/// running earlier in this sign-in and is missing at <see cref="MissingChecks"/> checks in a row; a tray never seen (a
/// slow sign-in) is started without one. Tamper events are recorded on the first restart of a burst and when restarts
/// slow down, and once per burst when a started tray closes at once (<see cref="TrayTamper.ClosedAtOnce"/>).
/// Used from one thread only.
/// </summary>
public sealed class TrayGuardian(TimeProvider? clock = null)
{
    public const string TrayFileName = "Novrin.Tray.exe";
    public static readonly TimeSpan Grace = TimeSpan.FromSeconds(60);
    public static readonly TimeSpan BurstWindow = TimeSpan.FromMinutes(10);
    public const int BurstLimit = 3;
    public static readonly TimeSpan SlowInterval = TimeSpan.FromMinutes(5);
    public const int MissingChecks = 2;

    private sealed class History(string user, DateTimeOffset firstSeen)
    {
        public string User { get; } = user;
        public DateTimeOffset FirstSeen { get; } = firstSeen;
        public List<DateTimeOffset> Restarts { get; } = [];
        public bool Slow { get; set; }
        public bool SeenRunning { get; set; }
        public int Missing { get; set; }
        public int? StartedPid { get; set; }
        public bool ClosedAtOnceReported { get; set; }
    }

    private readonly TimeProvider _clock = clock ?? TimeProvider.System;
    private readonly Dictionary<int, History> _sessions = [];
    private readonly HashSet<int> _signedOut = [];

    /// <summary>The session is being signed out: leave it alone until <see cref="SignedIn"/> or until it is no longer active.</summary>
    public void SignedOut(int sessionId)
    {
        _sessions.Remove(sessionId);
        _signedOut.Add(sessionId);
    }

    /// <summary>Someone signed in to the session: it is guarded again, from a fresh sign-in grace.</summary>
    public void SignedIn(int sessionId)
    {
        _sessions.Remove(sessionId);
        _signedOut.Remove(sessionId);
    }

    /// <summary>The service started the tray in the session as process <paramref name="pid"/>; the next check looks for it.</summary>
    public void Started(int sessionId, int pid)
    {
        if (_sessions.TryGetValue(sessionId, out var h)) h.StartedPid = pid;
    }

    /// <summary>
    /// The tray next to the agent: &lt;InstallDir&gt;\Tray\Novrin.Tray.exe, where the agent runs from &lt;InstallDir&gt;\Agent.
    /// Null unless that is the tray file <paramref name="paths"/> protects inside the admin-only install folder.
    /// </summary>
    public static string? TrayPath(string agentBaseDir, SystemPaths paths)
    {
        var path = SystemPaths.Normalise(agentBaseDir + @"\..\Tray\" + TrayFileName);
        return path.EndsWith(@"\Tray\" + TrayFileName, StringComparison.OrdinalIgnoreCase) && paths.IsProtected(path) ? path : null;
    }

    /// <summary>
    /// What to do now, given the active signed-in sessions and the processes running. Each start returned is counted as
    /// made, so the caller must attempt it (a failed start still counts toward the back-off), and should report a
    /// successful one with <see cref="Started"/>.
    /// </summary>
    public IReadOnlyList<TrayAction> Due(IEnumerable<GuardedSession> activeSessions, IEnumerable<SessionProcess> running, string trayPath, AgentRules rules)
    {
        var now = _clock.GetUtcNow();
        var tray = SystemPaths.Normalise(trayPath);
        var trays = running
            .Where(p => p.ImagePath is not null && string.Equals(SystemPaths.Normalise(p.ImagePath), tray, StringComparison.OrdinalIgnoreCase))
            .ToList();
        var withTray = trays.Select(p => p.SessionId).ToHashSet();

        var active = activeSessions.ToList();
        _signedOut.RemoveWhere(id => !active.Any(s => s.Id == id));   // that sign-in is over; a missed sign-in notice cannot stop guarding
        var children = active
            .Where(s => !_signedOut.Contains(s.Id) && s.User is { Length: > 0 } && rules.IsChildAccount(s.User, s.UserIsAdmin))
            .GroupBy(s => s.Id)
            .ToDictionary(g => g.Key, g => g.First().User!);

        // Sessions that ended, or are no longer a child's, are forgotten: the next sign-in starts with a fresh grace.
        foreach (var id in _sessions.Keys.Where(id => !children.ContainsKey(id)).ToList()) _sessions.Remove(id);

        var due = new List<TrayAction>();
        foreach (var (id, user) in children.OrderBy(kv => kv.Key))
        {
            if (!_sessions.TryGetValue(id, out var h) || !string.Equals(h.User, user, StringComparison.OrdinalIgnoreCase))
                _sessions[id] = h = new History(user, now);
            if (h.Restarts.Count > 0 && now - h.Restarts[^1] >= BurstWindow) h.Slow = false;   // calm for a whole window
            h.Restarts.RemoveAll(t => now - t >= BurstWindow);

            if (h.StartedPid is { } pid)
            {
                h.StartedPid = null;
                // Gone by the next check while no tray runs there: something else holds the tray's single-instance lock.
                if (!withTray.Contains(id) && !trays.Any(p => p.Pid == pid) && !h.ClosedAtOnceReported)
                {
                    h.ClosedAtOnceReported = true;
                    due.Add(new TrayAction(id, user, false, h.Restarts.Count, TrayTamper.ClosedAtOnce));
                }
            }

            if (withTray.Contains(id))
            {
                h.SeenRunning = true;
                h.Missing = 0;
                continue;
            }
            h.Missing++;
            if (now - h.FirstSeen < Grace || (h.SeenRunning && h.Missing < MissingChecks)) continue;
            if (h.Restarts.Count > 0)
            {
                var since = now - h.Restarts[^1];
                if (since < Grace || (h.Slow && since < SlowInterval)) continue;
            }
            if (h.Restarts.Count >= BurstLimit) continue;
            h.Restarts.Add(now);
            bool first = h.Restarts.Count == 1, slowing = !h.Slow && h.Restarts.Count >= BurstLimit;
            if (first) h.ClosedAtOnceReported = false;
            if (slowing) h.Slow = true;
            var tamper = !h.SeenRunning ? TrayTamper.None : first ? TrayTamper.Closed : slowing ? TrayTamper.ClosedRepeatedly : TrayTamper.None;
            due.Add(new TrayAction(id, user, true, h.Restarts.Count, tamper));
        }
        return due;
    }
}

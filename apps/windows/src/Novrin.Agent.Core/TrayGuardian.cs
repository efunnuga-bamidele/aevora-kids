namespace Novrin.Agent.Core;

/// <summary>An active Windows session with a signed-in user, as the service sees it.</summary>
public sealed record GuardedSession(int Id, string? User, bool? UserIsAdmin);

/// <summary>A process running in a session; <paramref name="ImagePath"/> is its full image path, or null if unreadable.</summary>
public sealed record SessionProcess(int SessionId, string? ImagePath);

/// <summary>A tray restart the service should make now; <paramref name="RecentRestarts"/> counts this one.</summary>
public sealed record TrayRestart(int SessionId, string User, int RecentRestarts);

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
/// Used from one thread only.
/// </summary>
public sealed class TrayGuardian(TimeProvider? clock = null)
{
    public const string TrayFileName = "Novrin.Tray.exe";
    public static readonly TimeSpan Grace = TimeSpan.FromSeconds(60);
    public static readonly TimeSpan BurstWindow = TimeSpan.FromMinutes(10);
    public const int BurstLimit = 3;
    public static readonly TimeSpan SlowInterval = TimeSpan.FromMinutes(5);

    private sealed class History(string user, DateTimeOffset firstSeen)
    {
        public string User { get; } = user;
        public DateTimeOffset FirstSeen { get; } = firstSeen;
        public List<DateTimeOffset> Restarts { get; } = [];
        public bool Slow { get; set; }
    }

    private readonly TimeProvider _clock = clock ?? TimeProvider.System;
    private readonly Dictionary<int, History> _sessions = [];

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
    /// The restarts due now, given the active signed-in sessions and the processes running. Each one returned is
    /// counted as made, so the caller must attempt it (a failed start still counts toward the back-off).
    /// </summary>
    public IReadOnlyList<TrayRestart> Due(IEnumerable<GuardedSession> activeSessions, IEnumerable<SessionProcess> running, string trayPath, AgentRules rules)
    {
        var now = _clock.GetUtcNow();
        var tray = SystemPaths.Normalise(trayPath);
        var withTray = running
            .Where(p => p.ImagePath is not null && string.Equals(SystemPaths.Normalise(p.ImagePath), tray, StringComparison.OrdinalIgnoreCase))
            .Select(p => p.SessionId)
            .ToHashSet();

        var children = activeSessions
            .Where(s => s.User is { Length: > 0 } && rules.IsChildAccount(s.User, s.UserIsAdmin))
            .GroupBy(s => s.Id)
            .ToDictionary(g => g.Key, g => g.First().User!);

        // Sessions that ended, or are no longer a child's, are forgotten: the next sign-in starts with a fresh grace.
        foreach (var id in _sessions.Keys.Where(id => !children.ContainsKey(id)).ToList()) _sessions.Remove(id);

        var due = new List<TrayRestart>();
        foreach (var (id, user) in children.OrderBy(kv => kv.Key))
        {
            if (!_sessions.TryGetValue(id, out var h) || !string.Equals(h.User, user, StringComparison.OrdinalIgnoreCase))
                _sessions[id] = h = new History(user, now);
            if (h.Restarts.Count > 0 && now - h.Restarts[^1] >= BurstWindow) h.Slow = false;   // calm for a whole window
            h.Restarts.RemoveAll(t => now - t >= BurstWindow);

            if (withTray.Contains(id) || now - h.FirstSeen < Grace) continue;
            if (h.Restarts.Count > 0)
            {
                var since = now - h.Restarts[^1];
                if (since < Grace || (h.Slow && since < SlowInterval)) continue;
            }
            if (h.Restarts.Count >= BurstLimit) continue;
            h.Restarts.Add(now);
            if (h.Restarts.Count >= BurstLimit) h.Slow = true;
            due.Add(new TrayRestart(id, user, h.Restarts.Count));
        }
        return due;
    }
}

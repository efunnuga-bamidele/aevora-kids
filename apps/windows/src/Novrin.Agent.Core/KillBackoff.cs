namespace Novrin.Agent.Core;

/// <summary>Whether a kill that was just recorded should be logged loudly (the first in its window) or quietly.</summary>
public enum KillLogNote { First, Repeat }

/// <summary>
/// Decides which kills the process watcher attempts and how loudly each is logged, so a program that cannot be closed
/// (an antivirus tray app) is not retried every 2 s tick and the event log is not flooded. A pid whose kill failed is
/// skipped for <see cref="PidSkip"/>. A new pid is always tried, even for a path that keeps coming back, so a child
/// relaunching a blocked game earns no play time; a program that restarts at once only costs one kill per tick.
/// Logging is once per path (or per pid when the path is unknown) per <see cref="PidSkip"/> window, then quiet.
/// Used from the single watcher thread only.
/// </summary>
public sealed class KillBackoff(TimeProvider? clock = null)
{
    public static readonly TimeSpan PidSkip = TimeSpan.FromMinutes(5);

    private readonly TimeProvider _clock = clock ?? TimeProvider.System;
    private readonly Dictionary<int, DateTimeOffset> _failedPids = [];
    private readonly Dictionary<string, DateTimeOffset> _loggedUntil = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>False only while this pid is in its skip period after a failed kill.</summary>
    public bool ShouldTry(int pid, string? path)
        => !(_failedPids.TryGetValue(pid, out var until) && _clock.GetUtcNow() < until);

    /// <summary>Records a kill attempt. <see cref="KillLogNote.First"/> once per log window, then <see cref="KillLogNote.Repeat"/>.</summary>
    public KillLogNote Record(int pid, string? path, bool succeeded)
    {
        var now = _clock.GetUtcNow();
        Prune(now);
        if (!succeeded) _failedPids[pid] = now + PidSkip;
        var key = path ?? "pid:" + pid;
        if (_loggedUntil.TryGetValue(key, out var until) && now < until) return KillLogNote.Repeat;
        _loggedUntil[key] = now + PidSkip;
        return KillLogNote.First;
    }

    private void Prune(DateTimeOffset now)
    {
        foreach (var pid in _failedPids.Where(kv => now >= kv.Value).Select(kv => kv.Key).ToList()) _failedPids.Remove(pid);
        foreach (var key in _loggedUntil.Where(kv => now >= kv.Value).Select(kv => kv.Key).ToList()) _loggedUntil.Remove(key);
    }
}

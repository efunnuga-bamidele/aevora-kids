namespace Novrin.Agent.Core;

/// <summary>Whether a kill that was just recorded should be logged loudly (the first in its window) or quietly.</summary>
public enum KillLogNote { First, Repeat }

/// <summary>
/// Decides which kills the process watcher attempts, so a program that cannot be closed (an antivirus tray app) or
/// that restarts at once (a web view host) is not retried every 2 s tick and logged every time. A pid whose kill
/// failed is skipped for <see cref="PidSkip"/>. A path killed more than <see cref="MaxKillsPerWindow"/> times within
/// <see cref="PathWindow"/> is tried at most once per <see cref="BackedOffInterval"/>. Logging is once per path
/// (or per pid when the path is unknown) per <see cref="PidSkip"/> window. Used from the single watcher thread only.
/// </summary>
public sealed class KillBackoff(TimeProvider? clock = null)
{
    public static readonly TimeSpan PidSkip = TimeSpan.FromMinutes(5);
    public static readonly TimeSpan PathWindow = TimeSpan.FromMinutes(10);
    public static readonly TimeSpan BackedOffInterval = TimeSpan.FromMinutes(1);
    public const int MaxKillsPerWindow = 5;

    private readonly TimeProvider _clock = clock ?? TimeProvider.System;
    private readonly Dictionary<int, DateTimeOffset> _failedPids = [];
    private readonly Dictionary<string, List<DateTimeOffset>> _attempts = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, DateTimeOffset> _loggedUntil = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>False while this pid is in its skip period after a failed kill, or its path is backed off and was tried less than a minute ago.</summary>
    public bool ShouldTry(int pid, string? path)
    {
        var now = _clock.GetUtcNow();
        if (_failedPids.TryGetValue(pid, out var until) && now < until) return false;
        if (path is null || !_attempts.TryGetValue(path, out var list)) return true;
        list.RemoveAll(t => now - t >= PathWindow);
        return list.Count <= MaxKillsPerWindow || now - list[^1] >= BackedOffInterval;
    }

    /// <summary>Records a kill attempt. <see cref="KillLogNote.First"/> once per log window, then <see cref="KillLogNote.Repeat"/>.</summary>
    public KillLogNote Record(int pid, string? path, bool succeeded)
    {
        var now = _clock.GetUtcNow();
        Prune(now);
        if (!succeeded) _failedPids[pid] = now + PidSkip;
        if (path is not null)
        {
            if (!_attempts.TryGetValue(path, out var list)) _attempts[path] = list = [];
            list.Add(now);
        }
        var key = path ?? "pid:" + pid;
        if (_loggedUntil.TryGetValue(key, out var until) && now < until) return KillLogNote.Repeat;
        _loggedUntil[key] = now + PidSkip;
        return KillLogNote.First;
    }

    private void Prune(DateTimeOffset now)
    {
        foreach (var pid in _failedPids.Where(kv => now >= kv.Value).Select(kv => kv.Key).ToList()) _failedPids.Remove(pid);
        foreach (var key in _loggedUntil.Where(kv => now >= kv.Value).Select(kv => kv.Key).ToList()) _loggedUntil.Remove(key);
        foreach (var kv in _attempts.ToList())
        {
            kv.Value.RemoveAll(t => now - t >= PathWindow);
            if (kv.Value.Count == 0) _attempts.Remove(kv.Key);
        }
    }
}

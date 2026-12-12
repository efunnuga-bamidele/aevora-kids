namespace Aevora.Agent.Core;

public enum UnlockOutcome { Accepted, Rejected, LockedOut }

/// <param name="TamperRaised">True on the attempt that started a lockout.</param>
public sealed record UnlockResult(UnlockOutcome Outcome, DateTimeOffset? LockedUntil, bool TamperRaised);

/// <summary>SHARED_RULES.md 1.2: after 5 wrong codes in 10 minutes, refuse codes for 10 minutes and record a tamper event.</summary>
public sealed class UnlockGuard
{
    public const int MaxFailures = 5;
    public static readonly TimeSpan FailureWindow = TimeSpan.FromMinutes(10);
    public static readonly TimeSpan Lockout = TimeSpan.FromMinutes(10);

    private readonly Queue<DateTimeOffset> _failures = new();
    private DateTimeOffset? _lockedUntil;

    public UnlockResult Attempt(DateTimeOffset now, Func<bool> codeIsValid)
    {
        if (_lockedUntil is { } until && now < until) return new(UnlockOutcome.LockedOut, until, false);
        _lockedUntil = null;

        if (codeIsValid())
        {
            _failures.Clear();
            return new(UnlockOutcome.Accepted, null, false);
        }

        while (_failures.Count > 0 && now - _failures.Peek() >= FailureWindow) _failures.Dequeue();
        _failures.Enqueue(now);
        if (_failures.Count >= MaxFailures)
        {
            _failures.Clear();
            _lockedUntil = now + Lockout;
            return new(UnlockOutcome.LockedOut, _lockedUntil, true);
        }
        return new(UnlockOutcome.Rejected, null, false);
    }
}

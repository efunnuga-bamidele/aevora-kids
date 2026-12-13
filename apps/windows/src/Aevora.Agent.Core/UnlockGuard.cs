using System.Security.Cryptography;
using System.Text;
using Aevora.Rules;

namespace Aevora.Agent.Core;

public enum UnlockOutcome { Accepted, Rejected, LockedOut }

/// <param name="TamperRaised">True on the attempt that started a lockout.</param>
public sealed record UnlockResult(UnlockOutcome Outcome, DateTimeOffset? LockedUntil, bool TamperRaised);

/// <summary>What <see cref="UnlockGuard"/> keeps across restarts (unlock.json, SYSTEM + Administrators only).</summary>
public sealed class UnlockState
{
    /// <summary>Times of wrong codes inside the current failure window.</summary>
    public List<DateTimeOffset> Failures { get; set; } = [];
    public DateTimeOffset? LockedUntil { get; set; }
    /// <summary>TOTP time step of the last accepted code; codes from this step or earlier are refused.</summary>
    public long? LastTotpStep { get; set; }
}

/// <summary>Persistence for <see cref="UnlockState"/>. Saves may throw <see cref="IOException"/> or <see cref="UnauthorizedAccessException"/>.</summary>
public interface IUnlockStore
{
    UnlockState LoadUnlock();
    void SaveUnlock(UnlockState state);
}

/// <summary>
/// SHARED_RULES.md 1.2: after 5 wrong codes in 10 minutes, refuse codes for 10 minutes and record a tamper event.
/// The failures, the lockout and the last accepted time step are saved after every attempt, so a restart does not
/// give more guesses and an accepted code cannot be used again. Not thread-safe; the engine calls it under its lock.
/// </summary>
public sealed class UnlockGuard
{
    public const int MaxFailures = 5;
    public static readonly TimeSpan FailureWindow = TimeSpan.FromMinutes(10);
    public static readonly TimeSpan Lockout = TimeSpan.FromMinutes(10);

    private readonly IUnlockStore? _store;
    private readonly UnlockState _state;

    /// <param name="store">Where the state is loaded from and saved to; null keeps it in memory only.</param>
    public UnlockGuard(IUnlockStore? store = null)
    {
        _store = store;
        _state = new UnlockState();   // THROWAWAY: in-memory again
    }

    /// <summary>
    /// Checks a 6-digit TOTP code against the current step and one step either side (as <see cref="Codes.AcceptTotp"/>),
    /// accepting only steps after the last accepted one. A reused code counts as a wrong code.
    /// </summary>
    public UnlockResult AttemptTotp(DateTimeOffset now, byte[] secret, string code)
        => Attempt(now, () => code.Length == Codes.Digits ? MatchStep(secret, now.ToUnixTimeSeconds(), code) : null);

    private long? MatchStep(byte[] secret, long unixSeconds, string code)
    {
        long t = Math.DivRem(unixSeconds, Codes.TotpStepSeconds, out long rem) - (rem < 0 ? 1 : 0);
        long? match = null;
        var candidate = Encoding.UTF8.GetBytes(code);
        for (long s = t - 1; s <= t + 1; s++)
        {
            if (s < 0 || s <= _state.LastTotpStep) continue;
            if (CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(Codes.Hotp(secret, s)), candidate)) match = s;
        }
        return match;
    }

    /// <summary>Checks a code with <paramref name="codeIsValid"/>; does not track time steps (use <see cref="AttemptTotp"/>).</summary>
    public UnlockResult Attempt(DateTimeOffset now, Func<bool> codeIsValid)
        => Attempt(now, () => codeIsValid() ? _state.LastTotpStep ?? long.MinValue : null);

    private UnlockResult Attempt(DateTimeOffset now, Func<long?> acceptedStep)
    {
        if (_state.LockedUntil is { } until && now < until) return new(UnlockOutcome.LockedOut, until, false);
        _state.LockedUntil = null;

        if (acceptedStep() is { } step)
        {
            _state.Failures.Clear();
            _state.LastTotpStep = step;
            Save();
            return new(UnlockOutcome.Accepted, null, false);
        }

        _state.Failures.RemoveAll(f => now - f >= FailureWindow);
        _state.Failures.Add(now);
        if (_state.Failures.Count >= MaxFailures)
        {
            _state.Failures.Clear();
            _state.LockedUntil = now + Lockout;
            Save();
            return new(UnlockOutcome.LockedOut, _state.LockedUntil, true);
        }
        Save();
        return new(UnlockOutcome.Rejected, null, false);
    }

    /// <summary>A failed save keeps the state in memory; the next attempt saves it again.</summary>
    private void Save()
    {
        try { _store?.SaveUnlock(_state); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
    }
}

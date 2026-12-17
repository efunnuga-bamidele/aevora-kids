namespace Novrin.Agent.Core;

/// <summary>
/// Whether the child's session shows the Novrin lock screen, why (<see cref="LockDecision.ParentLock"/> or
/// <see cref="LockDecision.Bedtime"/>), and until when (null: until a parent changes it, or not known).
/// </summary>
public sealed record LockState(bool Locked, string? Reason = null, DateTimeOffset? Until = null)
{
    public static readonly LockState Open = new(false);
}

/// <summary>
/// The lock screen follows the states the engine already enforces (SHARED_RULES.md 4.3 rules 1 and 2): a parent's
/// "lock" command, a parent's "bedtime on" command, or a scheduled bedtime slot. A parent's override (the offline
/// unlock code) lifts it until the override ends. Fun time running out in free time is not a lock: study and
/// always-allowed programs stay usable then, and only fun programs are closed.
/// </summary>
public static class LockDecision
{
    /// <summary>Reason for a parent's "lock" command (the shared rules' reason name).</summary>
    public const string ParentLock = "locked";
    public const string Bedtime = "bedtime";

    /// <summary>How far ahead the end of a scheduled bedtime is looked for.</summary>
    public static readonly TimeSpan MaxLookAhead = TimeSpan.FromHours(24);

    /// <param name="withEnd">Whether to look for the end of a scheduled bedtime (<see cref="ScheduledBedtimeEnd"/>);
    /// without it <see cref="LockState.Until"/> is null, for callers that only need whether it is locked.</param>
    public static LockState Decide(DateTimeOffset now, bool overrideActive, bool parentLocked, bool bedtimeCommand, AgentRules rules, bool withEnd = true)
    {
        if (overrideActive) return LockState.Open;
        if (parentLocked) return new(true, ParentLock);
        if (bedtimeCommand) return new(true, Bedtime);
        if (rules.ModeAt(Local(now, rules)) != ScheduleMode.Bedtime) return LockState.Open;
        return new(true, Bedtime, withEnd ? ScheduledBedtimeEnd(now, rules) : null);
    }

    /// <summary>
    /// The first whole minute after <paramref name="now"/> at which the schedule is no longer in bedtime, in the rules'
    /// time zone; null if bedtime lasts longer than <see cref="MaxLookAhead"/>.
    /// </summary>
    public static DateTimeOffset? ScheduledBedtimeEnd(DateTimeOffset now, AgentRules rules)
    {
        var minute = new DateTimeOffset(now.Ticks - now.Ticks % TimeSpan.TicksPerMinute, now.Offset);
        for (int m = 1; m <= (int)MaxLookAhead.TotalMinutes; m++)
        {
            var t = minute.AddMinutes(m);
            if (rules.ModeAt(Local(t, rules)) != ScheduleMode.Bedtime) return t;
        }
        return null;
    }

    private static DateTime Local(DateTimeOffset t, AgentRules rules) => TimeZoneInfo.ConvertTime(t, rules.Zone).DateTime;
}

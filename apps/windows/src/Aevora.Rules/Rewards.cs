namespace Aevora.Rules;

/// <summary>SHARED_RULES.md section 2: earned fun time.</summary>
public static class Rewards
{
    public const int PassMark = 60;
    public const double DefaultEarnRate = 0.5;
    public const int DefaultDailyCapSchoolDay = 120;
    public const int DefaultDailyCapWeekend = 180;
    public const int DefaultRolloverCap = 60;

    public static int EarnedMinutes(double activeMinutes, int? quizScore, double earnRate = DefaultEarnRate)
    {
        if (quizScore is null || quizScore < PassMark) return 0;
        return (int)Math.Floor(activeMinutes * earnRate + 1e-9);
    }

    /// <summary>Minutes of fun time that may be spent now, out of <paramref name="requested"/>.</summary>
    public static int SpendAllowed(int usedToday, int dailyCap, int requested, int balance, bool bedtime)
    {
        if (bedtime) return 0;
        return Math.Max(0, Math.Min(requested, Math.Min(dailyCap - usedToday, balance)));
    }

    /// <summary>Minutes removed at local midnight: unspent balance above the rollover cap.</summary>
    public static int RolloverExpired(int balance, int rolloverCap = DefaultRolloverCap)
        => Math.Max(0, balance - rolloverCap);
}

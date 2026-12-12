using System.Globalization;

namespace Aevora.Rules;

public sealed record TimeWindow(string From, string To);

/// <summary>One <c>data_rule</c> row. Kind is strict_allow, window, per_app, date, weekday, daily, weekly or monthly.</summary>
public sealed record DataRule(
    string Kind,
    string? App = null,
    double? LimitMb = null,
    int? Weekday = null,
    string? OnDate = null,
    TimeWindow? TimeWindow = null);

public sealed record DataUsage(IReadOnlyDictionary<string, double> TodayByAppMb, double? WeekTotalMb = null, double? MonthTotalMb = null);

public sealed class DataInput
{
    public required IReadOnlyList<DataRule> Rules { get; init; }
    public required string App { get; init; }
    /// <summary>Local date, YYYY-MM-DD.</summary>
    public required string Date { get; init; }
    /// <summary>Local time, HH:MM.</summary>
    public required string Time { get; init; }
    public required DataUsage Usage { get; init; }
    public bool Strict { get; init; } = true;
    public bool DataOff { get; init; }
    public double BonusTodayMb { get; init; }
}

public sealed record DataDecision(string Decision, string Reason, double? RemainingMb);

/// <summary>SHARED_RULES.md section 3.3. MB = 1,000,000 bytes.</summary>
public static class DataLimits
{
    public static readonly IReadOnlySet<string> AlwaysAllowed = new HashSet<string>(StringComparer.Ordinal) { "aevora", "whatsapp_approved", "calls_sms" };

    /// <summary>Monday = 1 ... Sunday = 7.</summary>
    public static int IsoWeekday(string date)
    {
        var d = DateOnly.ParseExact(date, "yyyy-MM-dd", CultureInfo.InvariantCulture);
        return d.DayOfWeek == DayOfWeek.Sunday ? 7 : (int)d.DayOfWeek;
    }

    public static DataDecision Decide(DataInput input)
    {
        string app = input.App;
        if (AlwaysAllowed.Contains(app)) return new("allow", "always_allowed", null);
        if (input.DataOff) return new("block", "data_off", 0);

        IEnumerable<DataRule> Of(string kind) => input.Rules.Where(r => r.Kind == kind);

        if (input.Strict && !Of("strict_allow").Any(r => r.App == app)) return new("block", "strict_not_allowed", 0);

        var windows = Of("window").Where(r => r.TimeWindow is not null).ToList();
        if (windows.Count > 0 && !windows.Any(r => string.CompareOrdinal(input.Time, r.TimeWindow!.From) >= 0 && string.CompareOrdinal(input.Time, r.TimeWindow!.To) < 0))
        {
            return new("block", "outside_window", 0);
        }

        var byApp = input.Usage.TodayByAppMb;
        double todayTotal = byApp.Values.Sum();
        var remaining = new List<double>();

        var perApp = Of("per_app").FirstOrDefault(r => r.App == app);
        if (perApp is not null)
        {
            double used = byApp.TryGetValue(app, out var u) ? u : 0;
            double limit = perApp.LimitMb ?? 0;
            if (used >= limit) return new("block", "per_app_limit", 0);
            remaining.Add(limit - used);
        }

        int weekday = IsoWeekday(input.Date);
        var dayRule = Of("date").FirstOrDefault(r => r.OnDate == input.Date)
            ?? Of("weekday").FirstOrDefault(r => r.Weekday == weekday)
            ?? Of("daily").FirstOrDefault();
        if (dayRule is not null)
        {
            double limit = (dayRule.LimitMb ?? 0) + input.BonusTodayMb;
            if (todayTotal >= limit) return new("block", "daily_limit", 0);
            remaining.Add(limit - todayTotal);
        }

        foreach (var (kind, total) in new[] { ("weekly", input.Usage.WeekTotalMb ?? 0), ("monthly", input.Usage.MonthTotalMb ?? 0) })
        {
            var rule = Of(kind).FirstOrDefault();
            if (rule is null) continue;
            double limit = rule.LimitMb ?? 0;
            if (total >= limit) return new("block", $"{kind}_limit", 0);
            remaining.Add(limit - total);
        }

        return new("allow", "within_limits", remaining.Count > 0 ? remaining.Min() : null);
    }
}

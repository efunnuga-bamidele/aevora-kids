using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Novrin.Rules;

/// <summary>One valid <c>modes.slots</c> entry. Kind is bedtime, quiet, school, homework or free. Days (1 = Monday) are the days the slot starts; To before From runs past midnight.</summary>
public sealed record ScheduleSlot(string Kind, IReadOnlySet<int> Days, TimeOnly From, TimeOnly To);

/// <summary>The schedule part of a <c>rule_set</c> row, as read by <see cref="Schedules.Parse"/>. Categories are always, study, fun or blocked. A null cap means no fun limit on that kind of day.</summary>
public sealed record ScheduleRuleSet(
    IReadOnlyList<ScheduleSlot> Slots,
    IReadOnlyDictionary<string, string> AppCategories,
    int? FunSchoolDay = null,
    int? FunWeekend = null);

/// <summary>Device state the commands set. BedtimeUntil is local Africa/Lagos time. Bonus and usage are for today.</summary>
public sealed record ScheduleState(bool Locked = false, DateTime? BedtimeUntil = null, int BonusMinutesToday = 0, int FunMinutesUsedToday = 0);

/// <summary>Reason is null when allowed. FunMinutesLeft is null when today has no fun cap. ModeEndsAt is null for free with no slot.</summary>
public sealed record ScheduleDecision(string Decision, string? Reason, string Mode, int? FunMinutesLeft, DateTime? ModeEndsAt);

/// <summary>SHARED_RULES.md section 4. All times are local Africa/Lagos (no daylight saving), so plain <see cref="DateTime"/> arithmetic.</summary>
public static class Schedules
{
    /// <summary>Slot kinds and modes, highest precedence first.</summary>
    public static readonly IReadOnlyList<string> Kinds = ["bedtime", "quiet", "school", "homework", "free"];
    private static readonly HashSet<string> Categories = new(StringComparer.Ordinal) { "always", "study", "fun", "blocked" };
    private static readonly Regex HhMm = new("^([01][0-9]|2[0-3]):[0-5][0-9]$", RegexOptions.CultureInvariant);

    /// <summary>
    /// Tolerant read of a <c>rule_set</c> row (<c>modes.slots</c>, <c>app_categories</c>, <c>daily_caps</c>). Invalid slots
    /// are ignored (days entries that are not 1-7 are dropped; a slot with none left is invalid; From equal to To is
    /// invalid), unknown categories are ignored (the app is then fun), and a cap that is missing or not a whole number
    /// 0-1440 is null (no fun limit).
    /// </summary>
    public static ScheduleRuleSet Parse(JsonElement row)
    {
        var slots = new List<ScheduleSlot>();
        if (Prop(row, "modes", JsonValueKind.Object) is { } modes && Prop(modes, "slots", JsonValueKind.Array) is { } list)
        {
            foreach (var s in list.EnumerateArray())
            {
                if (s.ValueKind != JsonValueKind.Object) continue;
                var kind = Str(s, "kind");
                var from = Str(s, "from");
                var to = Str(s, "to");
                var days = Prop(s, "days", JsonValueKind.Array) is { } d
                    ? d.EnumerateArray().Select(x => WholeIn(x, 1, 7)).OfType<int>().ToHashSet()
                    : new HashSet<int>();
                if (kind is null || !Kinds.Contains(kind) || days.Count == 0 || from is null || to is null || !HhMm.IsMatch(from) || !HhMm.IsMatch(to) || from == to) continue;
                slots.Add(new ScheduleSlot(kind, days, Time(from), Time(to)));
            }
        }
        var categories = new Dictionary<string, string>(StringComparer.Ordinal);
        if (Prop(row, "app_categories", JsonValueKind.Object) is { } cats)
        {
            foreach (var p in cats.EnumerateObject())
            {
                if (p.Value.ValueKind == JsonValueKind.String && p.Value.GetString() is { } c && Categories.Contains(c)) categories[p.Name] = c;
            }
        }
        var caps = Prop(row, "daily_caps", JsonValueKind.Object);
        int? Cap(string name) => caps is { } o && o.TryGetProperty(name, out var v) ? WholeIn(v, 0, 1440) : null;
        return new ScheduleRuleSet(slots, categories, Cap("fun_school_day"), Cap("fun_weekend"));
    }

    private static JsonElement? Prop(JsonElement o, string name, JsonValueKind kind)
        => o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out var p) && p.ValueKind == kind ? p : null;

    private static string? Str(JsonElement o, string name) => Prop(o, name, JsonValueKind.String)?.GetString();

    private static TimeOnly Time(string hhmm) => TimeOnly.ParseExact(hhmm, "HH:mm", CultureInfo.InvariantCulture);

    /// <summary>A JSON number with a whole value in lo..hi, else null.</summary>
    private static int? WholeIn(JsonElement e, int lo, int hi)
        => e.ValueKind == JsonValueKind.Number && e.TryGetDouble(out var d) && d == Math.Floor(d) && d >= lo && d <= hi ? (int)d : null;

    private sealed record Run(string Kind, DateTime Start, DateTime End);

    /// <summary>The slot's runs that start yesterday, today or tomorrow.</summary>
    private static IEnumerable<Run> Runs(ScheduleSlot slot, DateTime now)
    {
        for (int k = -1; k <= 1; k++)
        {
            var day = now.Date.AddDays(k);
            int weekday = day.DayOfWeek == DayOfWeek.Sunday ? 7 : (int)day.DayOfWeek;
            if (!slot.Days.Contains(weekday)) continue;
            var end = day.Add(slot.To.ToTimeSpan());
            if (slot.To <= slot.From) end = end.AddDays(1);
            yield return new Run(slot.Kind, day.Add(slot.From.ToTimeSpan()), end);
        }
    }

    /// <summary>Section 4.2: the mode at now and when its slot ends (the latest end if several slots of that kind cover now).</summary>
    public static (string Mode, DateTime? EndsAt) ModeAt(IReadOnlyList<ScheduleSlot> slots, DateTime now)
    {
        var covering = slots.SelectMany(s => Runs(s, now)).Where(r => r.Start <= now && now < r.End).ToList();
        if (covering.Count == 0) return ("free", null);
        var mode = Kinds.First(k => covering.Any(r => r.Kind == k));
        return (mode, covering.Where(r => r.Kind == mode).Max(r => r.End));
    }

    /// <summary>Today's fun allowance: the school-day or weekend cap for the date plus today's bonus, or null if that day has no cap.</summary>
    public static int? FunAllowance(ScheduleRuleSet rules, DateTime date, int bonusMinutesToday)
        => (date.DayOfWeek is DayOfWeek.Saturday or DayOfWeek.Sunday ? rules.FunWeekend : rules.FunSchoolDay) + bonusMinutesToday;

    /// <summary>
    /// Section 4.3: the decision for an app at local time now. alwaysAllowed is the platform's own list (its app, phone,
    /// SMS, contacts, clock, system essentials): those are never blocked. The first rule that blocks wins.
    /// </summary>
    public static ScheduleDecision Decide(ScheduleRuleSet rules, string app, bool alwaysAllowed, DateTime now, ScheduleState state)
    {
        int? allowance = FunAllowance(rules, now, state.BonusMinutesToday);
        int used = state.FunMinutesUsedToday;
        var (mode, endsAt) = ModeAt(rules.Slots, now);
        ScheduleDecision Out(string? reason) => new(reason is null ? "allow" : "block", reason, mode, allowance is { } a ? Math.Max(0, a - used) : null, endsAt);

        if (alwaysAllowed) return Out(null);
        var category = rules.AppCategories.TryGetValue(app, out var c) ? c : "fun";
        if (state.Locked) return Out("locked");
        bool bedtimeCommand = state.BedtimeUntil is { } until && until > now;
        if ((bedtimeCommand || mode == "bedtime") && category != "always") return Out("bedtime");
        if (category == "blocked") return Out("blocked");
        if (mode == "quiet" && category != "always") return Out("quiet");
        if ((mode == "school" || mode == "homework") && category == "fun") return Out(mode);
        if (mode == "free" && category == "fun" && allowance is { } cap && used >= cap) return Out("fun_time_used");
        return Out(null);
    }

    /// <summary>
    /// Section 4.4: <c>bedtime_until</c> for a BEDTIME command at now. The end of a bedtime slot in force now (the latest
    /// end if several), else of the earliest one starting after now and at most 12 hours ahead, else the first 06:00 after now.
    /// </summary>
    public static DateTime BedtimeUntil(IReadOnlyList<ScheduleSlot> slots, DateTime now)
    {
        var runs = slots.Where(s => s.Kind == "bedtime").SelectMany(s => Runs(s, now)).ToList();
        var pick = runs.Where(r => r.Start <= now && now < r.End).ToList();
        if (pick.Count == 0)
        {
            var soon = runs.Where(r => r.Start > now && r.Start <= now.AddHours(12)).ToList();
            if (soon.Count > 0)
            {
                var first = soon.Min(r => r.Start);
                pick = soon.Where(r => r.Start == first).ToList();
            }
        }
        if (pick.Count > 0) return pick.Max(r => r.End);
        var six = now.Date.AddHours(6);
        return six > now ? six : six.AddDays(1);
    }
}

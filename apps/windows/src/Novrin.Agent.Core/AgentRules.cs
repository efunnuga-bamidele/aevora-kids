using System.Text.Json;
using System.Text.Json.Serialization;

namespace Novrin.Agent.Core;

/// <summary>Ordered least to most restrictive.</summary>
public enum AppCategory { Unlisted, Always, Study, Fun, Blocked }

public enum ScheduleMode { Free, Study, Bedtime }

public sealed class AppLists
{
    public List<string> Always { get; set; } = [];
    public List<string> Study { get; set; } = [];
    public List<string> Fun { get; set; } = [];
    public List<string> Blocked { get; set; } = [];
}

public sealed class ScheduleEntry
{
    /// <summary>"study" or "bedtime".</summary>
    public string Mode { get; set; } = "";
    /// <summary>ISO weekdays the window starts on, Monday = 1 ... Sunday = 7.</summary>
    public List<int> Days { get; set; } = [];
    public string From { get; set; } = "";
    public string To { get; set; } = "";
}

public sealed class FunSettings
{
    public int DailyCapSchoolDay { get; set; } = Novrin.Rules.Rewards.DefaultDailyCapSchoolDay;
    public int DailyCapWeekend { get; set; } = Novrin.Rules.Rewards.DefaultDailyCapWeekend;
    public int RolloverCap { get; set; } = Novrin.Rules.Rewards.DefaultRolloverCap;
}

/// <summary>%ProgramData%\Novrin\rules.json. Format: docs/WINDOWS_RULES_FORMAT.md.</summary>
public sealed class AgentRules
{
    /// <summary>Always blocked, whatever rules.json says: WhatsApp Desktop and Phone Link (PLAN.md 7.6).</summary>
    public static readonly IReadOnlyList<string> BuiltInBlockedExe = ["whatsapp", "whatsapp.root", "phoneexperiencehost", "yourphone", "yourphoneserver"];

    /// <summary>Always sinkholed in the hosts file, whatever rules.json says.</summary>
    public static readonly IReadOnlyList<string> BuiltInBlockedDomains = ["web.whatsapp.com"];

    public static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower,
        ReadCommentHandling = JsonCommentHandling.Skip,
        AllowTrailingCommas = true,
        WriteIndented = true,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    public int Version { get; set; } = 1;
    /// <summary>Windows account names the rules apply to. Empty = every interactive session.</summary>
    public List<string> ChildAccounts { get; set; } = [];
    public AppLists Apps { get; set; } = new();
    public List<ScheduleEntry> Schedule { get; set; } = [];
    public List<string> BlockedDomains { get; set; } = [];
    public FunSettings Fun { get; set; } = new();
    public int OfflineUnlockMinutes { get; set; } = 30;
    /// <summary>IANA time zone for every local-time decision (schedule windows, daily caps, day rollover).</summary>
    public string TimeZone { get => _timeZone; set { _timeZone = value; _zone = null; } }

    public const string DefaultTimeZone = "Africa/Lagos";

    /// <summary>Used when <see cref="TimeZone"/> cannot be resolved on this PC: West Africa Time, which has no daylight saving.</summary>
    public static readonly TimeZoneInfo FallbackZone = TimeZoneInfo.CreateCustomTimeZone("UTC+01:00", TimeSpan.FromHours(1), "UTC+01:00", "UTC+01:00");

    private string _timeZone = DefaultTimeZone;
    private TimeZoneInfo? _zone;

    /// <summary>
    /// The zone named by <see cref="TimeZone"/>, never the PC's own setting (a child can change that without admin rights).
    /// </summary>
    [JsonIgnore]
    public TimeZoneInfo Zone => _zone ??= TimeZoneInfo.TryFindSystemTimeZoneById(TimeZone, out var z) ? z : FallbackZone;

    /// <summary>Parses rules.json. A <c>null</c> object, list, list item or string is treated as missing.</summary>
    public static AgentRules Parse(string json) => (JsonSerializer.Deserialize<AgentRules>(json, Json) ?? new AgentRules()).Normalised();

    private AgentRules Normalised()
    {
        static List<string> Clean(List<string>? list) => list?.Where(x => !string.IsNullOrWhiteSpace(x)).ToList() ?? [];
        ChildAccounts = Clean(ChildAccounts);
        Apps ??= new();
        Apps.Always = Clean(Apps.Always);
        Apps.Study = Clean(Apps.Study);
        Apps.Fun = Clean(Apps.Fun);
        Apps.Blocked = Clean(Apps.Blocked);
        Schedule = Schedule?.Where(e => e is not null).ToList() ?? [];
        foreach (var e in Schedule)
        {
            e.Mode ??= "";
            e.Days ??= [];
            e.From ??= "";
            e.To ??= "";
        }
        BlockedDomains = Clean(BlockedDomains);
        Fun ??= new();
        if (string.IsNullOrWhiteSpace(TimeZone)) TimeZone = DefaultTimeZone;
        return this;
    }

    /// <summary>Lower-case executable name without ".exe".</summary>
    public static string NormaliseExe(string name)
    {
        var n = name.Trim().ToLowerInvariant();
        return n.EndsWith(".exe", StringComparison.Ordinal) ? n[..^4] : n;
    }

    public AppCategory CategoryOf(string exe)
    {
        var n = NormaliseExe(exe);
        bool In(List<string> list) => list.Any(x => NormaliseExe(x) == n);
        if (BuiltInBlockedExe.Contains(n) || In(Apps.Blocked)) return AppCategory.Blocked;
        if (In(Apps.Always)) return AppCategory.Always;
        if (In(Apps.Study)) return AppCategory.Study;
        if (In(Apps.Fun)) return AppCategory.Fun;
        return AppCategory.Unlisted;
    }

    /// <summary>
    /// The most restrictive category any of the names matches (blocked, then fun, then study, then always). Empty names
    /// are skipped; a trailing ".mui" is ignored, as in version-resource names like "Explorer.EXE.MUI".
    /// </summary>
    public AppCategory CategoryOf(IEnumerable<string?> names)
    {
        var most = AppCategory.Unlisted;
        foreach (var name in names)
        {
            if (string.IsNullOrWhiteSpace(name)) continue;
            var n = name.Trim();
            if (n.EndsWith(".mui", StringComparison.OrdinalIgnoreCase)) n = n[..^4];
            var c = CategoryOf(n);
            if (c > most) most = c;
        }
        return most;
    }

    /// <summary>
    /// Listed accounts are always enforced. With no list (for example when rules.json is missing or unreadable and the
    /// defaults apply), every account that is not a local administrator is enforced: children use standard accounts,
    /// and the parent's (or any admin's) session must never have its programs closed.
    /// </summary>
    public bool AppliesToAccount(string? user, bool? userIsAdmin = null)
    {
        if (ChildAccounts.Count > 0)
            return user is not null && ChildAccounts.Any(a => string.Equals(a, user, StringComparison.OrdinalIgnoreCase));
        return userIsAdmin != true;
    }

    /// <summary>
    /// Whether <paramref name="user"/> is positively known to be a child, for the lock screen and for closing every
    /// program while locked: a listed account, or (with no list) an account known not to be a local administrator. An
    /// unknown user, or an account whose admin membership could not be found out (an Azure AD or domain account), is
    /// never treated as a child here, so the parent is never locked out of their own session.
    /// </summary>
    public bool IsChildAccount(string? user, bool? userIsAdmin)
    {
        if (user is null) return false;
        if (ChildAccounts.Count > 0) return ChildAccounts.Any(a => string.Equals(a, user, StringComparison.OrdinalIgnoreCase));
        return userIsAdmin == false;
    }

    public int DailyCap(DateTime local)
        => local.DayOfWeek is DayOfWeek.Saturday or DayOfWeek.Sunday ? Fun.DailyCapWeekend : Fun.DailyCapSchoolDay;

    /// <summary>Bedtime beats study beats free. A window with From &gt; To runs past midnight.</summary>
    public ScheduleMode ModeAt(DateTime local)
    {
        var mode = ScheduleMode.Free;
        foreach (var e in Schedule)
        {
            var m = e.Mode.ToLowerInvariant() switch { "bedtime" => ScheduleMode.Bedtime, "study" => ScheduleMode.Study, _ => ScheduleMode.Free };
            if (m > mode && IsActive(e, local)) mode = m;
        }
        return mode;
    }

    private static bool IsActive(ScheduleEntry e, DateTime local)
    {
        string t = local.ToString("HH:mm", System.Globalization.CultureInfo.InvariantCulture);
        int today = Iso(local.DayOfWeek);
        int yesterday = Iso(local.AddDays(-1).DayOfWeek);
        int cmp = string.CompareOrdinal(e.From, e.To);
        if (cmp < 0) return e.Days.Contains(today) && string.CompareOrdinal(t, e.From) >= 0 && string.CompareOrdinal(t, e.To) < 0;
        if (cmp > 0) return (e.Days.Contains(today) && string.CompareOrdinal(t, e.From) >= 0) || (e.Days.Contains(yesterday) && string.CompareOrdinal(t, e.To) < 0);
        return false;
    }

    private static int Iso(DayOfWeek d) => d == DayOfWeek.Sunday ? 7 : (int)d;
}

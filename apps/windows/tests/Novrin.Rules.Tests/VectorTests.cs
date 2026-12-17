using System.Globalization;
using System.Text;
using System.Text.Json;

namespace Novrin.Rules.Tests;

public class CodeVectorTests
{
    private const string F = "codes.json";
    private static byte[] Secret => Encoding.ASCII.GetBytes(Vectors.File(F).GetProperty("secret_ascii").GetString()!);

    public static TheoryData<int, string> HotpCases => Vectors.Cases(F, "hotp");
    public static TheoryData<int, string> TotpCases => Vectors.Cases(F, "totp");
    public static TheoryData<int, string> HotpAcceptCases => Vectors.Cases(F, "hotp_accept");
    public static TheoryData<int, string> TotpAcceptCases => Vectors.Cases(F, "totp_accept");
    public static TheoryData<int, string> ParseSmsCases => Vectors.Cases(F, "parse_sms");
    public static TheoryData<int, string> NormalisePhoneCases => Vectors.Cases(F, "normalise_phone");

    [Theory, MemberData(nameof(HotpCases))]
    public void Hotp(int i, string _)
    {
        var v = Vectors.Case(F, "hotp", i);
        Assert.Equal(v.GetProperty("code").GetString(), Codes.Hotp(Secret, v.GetProperty("counter").GetInt64()));
    }

    [Theory, MemberData(nameof(TotpCases))]
    public void Totp(int i, string _)
    {
        var v = Vectors.Case(F, "totp", i);
        Assert.Equal(v.GetProperty("code").GetString(), Codes.Totp(Secret, v.GetProperty("unix_seconds").GetInt64()));
    }

    [Theory, MemberData(nameof(HotpAcceptCases))]
    public void HotpAccept(int i, string _)
    {
        var v = Vectors.Case(F, "hotp_accept", i);
        long? expected = v.GetProperty("accepted_counter").ValueKind == JsonValueKind.Null ? null : v.GetProperty("accepted_counter").GetInt64();
        Assert.Equal(expected, Codes.AcceptHotp(Secret, v.GetProperty("last_used").GetInt64(), v.GetProperty("code").GetString()!));
    }

    [Theory, MemberData(nameof(TotpAcceptCases))]
    public void TotpAccept(int i, string _)
    {
        var v = Vectors.Case(F, "totp_accept", i);
        Assert.Equal(v.GetProperty("accepted").GetBoolean(), Codes.AcceptTotp(Secret, v.GetProperty("unix_seconds").GetInt64(), v.GetProperty("code").GetString()!));
    }

    [Theory, MemberData(nameof(ParseSmsCases))]
    public void ParseSms(int i, string _)
    {
        var v = Vectors.Case(F, "parse_sms", i);
        var e = v.GetProperty("expect");
        var expected = new SmsParseResult(e.GetProperty("result").GetString()!, e.OptString("command"), e.OptString("argument"), e.OptString("code"));
        Assert.Equal(expected, Sms.Parse(v.GetProperty("text").GetString()!));
    }

    [Theory, MemberData(nameof(NormalisePhoneCases))]
    public void NormalisePhone(int i, string _)
    {
        var v = Vectors.Case(F, "normalise_phone", i);
        Assert.Equal(v.GetProperty("expect").GetString(), Phone.Normalise(v.GetProperty("raw").GetString()!));
    }
}

public class RewardVectorTests
{
    private const string F = "rewards.json";

    public static TheoryData<int, string> EarnedCases => Vectors.Cases(F, "earned_minutes");
    public static TheoryData<int, string> SpendCases => Vectors.Cases(F, "spend_allowed");
    public static TheoryData<int, string> RolloverCases => Vectors.Cases(F, "rollover_expired");

    [Theory, MemberData(nameof(EarnedCases))]
    public void EarnedMinutes(int i, string _)
    {
        var v = Vectors.Case(F, "earned_minutes", i);
        Assert.Equal(v.GetProperty("expect").GetInt32(),
            Rewards.EarnedMinutes(v.GetProperty("active_minutes").GetDouble(), v.OptInt("quiz_score"), v.GetProperty("earn_rate").GetDouble()));
    }

    [Theory, MemberData(nameof(SpendCases))]
    public void SpendAllowed(int i, string _)
    {
        var v = Vectors.Case(F, "spend_allowed", i);
        Assert.Equal(v.GetProperty("expect").GetInt32(), Rewards.SpendAllowed(
            v.GetProperty("used_today").GetInt32(), v.GetProperty("daily_cap").GetInt32(), v.GetProperty("requested").GetInt32(),
            v.GetProperty("balance").GetInt32(), v.GetProperty("bedtime").GetBoolean()));
    }

    [Theory, MemberData(nameof(RolloverCases))]
    public void RolloverExpired(int i, string _)
    {
        var v = Vectors.Case(F, "rollover_expired", i);
        Assert.Equal(v.GetProperty("expect").GetInt32(), Rewards.RolloverExpired(v.GetProperty("balance").GetInt32(), v.GetProperty("rollover_cap").GetInt32()));
    }
}

public class DataVectorTests
{
    private const string F = "data.json";

    public static TheoryData<int, string> DataCases => Vectors.Cases(F, "cases");

    [Theory, MemberData(nameof(DataCases))]
    public void DataDecisionMatchesVector(int i, string _)
    {
        var rules = Vectors.File(F).GetProperty("rules").EnumerateArray().Select(ToRule).ToList();
        var v = Vectors.Case(F, "cases", i);
        var usage = v.GetProperty("usage");
        var byApp = usage.GetProperty("today_by_app_mb").EnumerateObject().ToDictionary(p => p.Name, p => p.Value.GetDouble());
        var input = new DataInput
        {
            Rules = rules,
            App = v.GetProperty("app").GetString()!,
            Date = v.GetProperty("date").GetString()!,
            Time = v.GetProperty("time").GetString()!,
            Strict = v.OptBool("strict") ?? true,
            DataOff = v.OptBool("data_off") ?? false,
            BonusTodayMb = v.OptDouble("bonus_today_mb") ?? 0,
            Usage = new DataUsage(byApp, usage.OptDouble("week_total_mb"), usage.OptDouble("month_total_mb")),
        };
        var e = v.GetProperty("expect");
        var expected = new DataDecision(e.GetProperty("decision").GetString()!, e.GetProperty("reason").GetString()!, e.OptDouble("remaining_mb"));
        Assert.Equal(expected, DataLimits.Decide(input));
    }

    private static DataRule ToRule(JsonElement r)
    {
        TimeWindow? window = r.TryGetProperty("time_window", out var w)
            ? new TimeWindow(w.GetProperty("from").GetString()!, w.GetProperty("to").GetString()!)
            : null;
        return new DataRule(r.GetProperty("kind").GetString()!, r.OptString("app"), r.OptDouble("limit_mb"), r.OptInt("weekday"), r.OptString("on_date"), window);
    }
}

public class ScheduleVectorTests
{
    private const string F = "schedule.json";

    public static TheoryData<int, string> DecideCases => Vectors.Cases(F, "decide");
    public static TheoryData<int, string> BedtimeUntilCases => Vectors.Cases(F, "bedtime_until");

    /// <summary>The named rule_set row, read through the same tolerant parser the agent uses.</summary>
    private static ScheduleRuleSet RuleSet(string name) => Schedules.Parse(Vectors.File(F).GetProperty("rule_sets").GetProperty(name));

    private static DateTime Local(string s) => DateTime.ParseExact(s, "yyyy-MM-dd'T'HH:mm", CultureInfo.InvariantCulture);

    [Theory, MemberData(nameof(DecideCases))]
    public void DecideMatchesVector(int i, string _)
    {
        var v = Vectors.Case(F, "decide", i);
        var st = v.GetProperty("state");
        var state = new ScheduleState(
            st.OptBool("locked") ?? false,
            st.OptString("bedtime_until") is { } until ? Local(until) : null,
            st.OptInt("bonus_minutes_today") ?? 0,
            st.OptInt("fun_minutes_used_today") ?? 0);
        var e = v.GetProperty("expect");
        var expected = new ScheduleDecision(e.GetProperty("decision").GetString()!, e.OptString("reason"), e.GetProperty("mode").GetString()!,
            e.GetProperty("fun_minutes_left") is { ValueKind: JsonValueKind.Null } ? null : e.GetProperty("fun_minutes_left").GetInt32(), e.OptString("mode_ends_at") is { } ends ? Local(ends) : null);
        var actual = Schedules.Decide(RuleSet(v.GetProperty("rule_set").GetString()!), v.GetProperty("app").GetString()!,
            v.OptBool("always_allowed") ?? false, Local(v.GetProperty("now").GetString()!), state);
        Assert.Equal(expected, actual);
    }

    [Theory, MemberData(nameof(BedtimeUntilCases))]
    public void BedtimeUntilMatchesVector(int i, string _)
    {
        var v = Vectors.Case(F, "bedtime_until", i);
        Assert.Equal(Local(v.GetProperty("expect").GetString()!),
            Schedules.BedtimeUntil(RuleSet(v.GetProperty("rule_set").GetString()!).Slots, Local(v.GetProperty("now").GetString()!)));
    }
}

public class CommandVectorTests
{
    private const string F = "commands.json";
    private static byte[] Key => Convert.FromHexString(Vectors.File(F).GetProperty("command_key_hex").GetString()!);

    public static TheoryData<int, string> SignCases => Vectors.Cases(F, "sign");
    public static TheoryData<int, string> VerifyCases => Vectors.Cases(F, "verify");

    private static DeviceCommand Command(JsonElement c) => new(c.GetProperty("id").GetString()!, c.GetProperty("device_id").GetString()!,
        c.GetProperty("kind").GetString()!, c.GetProperty("payload"), c.GetProperty("signature").GetString()!);

    [Theory, MemberData(nameof(SignCases))]
    public void Sign(int i, string _)
    {
        var v = Vectors.Case(F, "sign", i);
        var cmd = Command(v.GetProperty("command"));
        Assert.Equal(v.GetProperty("canonical_payload").GetString(), Commands.CanonicalPayload(cmd.Payload));
        Assert.Equal(v.GetProperty("signature").GetString(), Commands.Sign(Key, cmd.Id, cmd.DeviceId, cmd.Kind, cmd.Payload));
    }

    [Theory, MemberData(nameof(VerifyCases))]
    public void Verify(int i, string _)
    {
        var v = Vectors.Case(F, "verify", i);
        // Windows laptops never receive approve_install (the app does not sign it for them), so this build does not know the kind.
        if (v.GetProperty("command").GetProperty("kind").GetString() == "approve_install") return;
        Assert.Equal(v.GetProperty("expect").GetString(), Commands.Verify(Key, Command(v.GetProperty("command")), v.GetProperty("now").GetString()!));
    }
}

/// <summary>Fails if a vector file or section appears that no test above executes.</summary>
public class VectorCoverageTests
{
    private static readonly Dictionary<string, string[]> Handled = new()
    {
        ["codes.json"] = ["hotp", "totp", "hotp_accept", "totp_accept", "parse_sms", "normalise_phone"],
        ["rewards.json"] = ["earned_minutes", "spend_allowed", "rollover_expired"],
        ["data.json"] = ["rules", "cases"],
        ["commands.json"] = ["sign", "verify"],
        ["schedule.json"] = ["decide", "bedtime_until"],
    };

    [Fact]
    public void EveryVectorSectionIsTested()
    {
        // windows-user-name.json is the parent apps' suggestion for a Windows account name (website and Android parent app), not a rule the agent runs.
        var files = System.IO.Directory.GetFiles(Vectors.Directory, "*.json").Select(f => Path.GetFileName(f)).Where(n => n != "windows-user-name.json").OrderBy(n => n).ToArray();
        Assert.Equal(Handled.Keys.OrderBy(n => n).ToArray(), files);
        foreach (var (file, sections) in Handled)
        {
            var arrays = Vectors.File(file).EnumerateObject().Where(p => p.Value.ValueKind == JsonValueKind.Array).Select(p => p.Name).OrderBy(n => n);
            Assert.Equal(sections.OrderBy(n => n), arrays);
        }
    }
}

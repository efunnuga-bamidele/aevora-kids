using System.Globalization;

namespace Aevora.Rules;

/// <summary>Result of parsing an SMS command. Command, Argument and Code are set only when Result is "ok".</summary>
public sealed record SmsParseResult(string Result, string? Command = null, string? Argument = null, string? Code = null)
{
    public const string Ok = "ok";
    public const string NotAevora = "not_aevora";
    public const string UnknownCommand = "unknown_command";
    public const string BadArgument = "bad_argument";
    public const string BadCodeFormat = "bad_code_format";
}

/// <summary>SHARED_RULES.md section 1.3: <c>AEVORA &lt;COMMAND&gt; [ARGUMENT] &lt;CODE&gt;</c>.</summary>
public static class Sms
{
    private static readonly HashSet<string> Commands = new(StringComparer.Ordinal) { "LOCK", "UNLOCK", "BEDTIME", "BONUS", "DATA", "STATUS" };
    private static readonly HashSet<string> NoArgumentCommands = new(StringComparer.Ordinal) { "LOCK", "UNLOCK", "BEDTIME", "STATUS" };

    public static SmsParseResult Parse(string text)
    {
        string[] tok = (text ?? string.Empty).Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        if (tok.Length == 0 || Upper(tok[0]) != "AEVORA") return new(SmsParseResult.NotAevora);
        if (tok.Length < 2) return new(SmsParseResult.UnknownCommand);
        string cmd = Upper(tok[1]);
        if (!Commands.Contains(cmd)) return new(SmsParseResult.UnknownCommand);
        string code = tok[^1];
        if (tok.Length < 3 || code.Length != 6 || !IsAsciiDigits(code)) return new(SmsParseResult.BadCodeFormat);
        string[] args = tok[2..^1];

        if (NoArgumentCommands.Contains(cmd))
        {
            return args.Length == 0 ? new(SmsParseResult.Ok, cmd, null, code) : new(SmsParseResult.BadArgument);
        }
        if (args.Length != 1) return new(SmsParseResult.BadArgument);
        string a = Upper(args[0]);

        if (cmd == "BONUS")
        {
            if (!IsAsciiDigits(a)) return new(SmsParseResult.BadArgument);
            return TryParseInRange(a, 1, 240, out int minutes)
                ? new(SmsParseResult.Ok, cmd, minutes.ToString(CultureInfo.InvariantCulture), code)
                : new(SmsParseResult.BadArgument);
        }

        // DATA
        if (a == "ON" || a == "OFF") return new(SmsParseResult.Ok, cmd, a, code);
        if (a.Length > 1 && a[0] == '+' && IsAsciiDigits(a[1..]) && TryParseInRange(a[1..], 1, 2048, out int mb))
        {
            return new(SmsParseResult.Ok, cmd, "+" + mb.ToString(CultureInfo.InvariantCulture), code);
        }
        return new(SmsParseResult.BadArgument);
    }

    private static string Upper(string s) => s.ToUpperInvariant();

    internal static bool IsAsciiDigits(string s)
    {
        if (s.Length == 0) return false;
        foreach (char c in s)
        {
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /// <summary>Digit strings too large for an int are out of range, as in the reference.</summary>
    private static bool TryParseInRange(string digits, int min, int max, out int value)
        => int.TryParse(digits, NumberStyles.None, CultureInfo.InvariantCulture, out value) && value >= min && value <= max;
}

/// <summary>SHARED_RULES.md section 1.3: compare numbers in E.164 Nigerian form.</summary>
public static class Phone
{
    public static string Normalise(string raw)
    {
        var compact = new string((raw ?? string.Empty).Where(c => !(char.IsWhiteSpace(c) || c == '-' || c == '(' || c == ')')).ToArray());
        if (compact.StartsWith('+')) return "+" + DigitsOnly(compact[1..]);
        string d = DigitsOnly(compact);
        if (d.StartsWith("234", StringComparison.Ordinal)) return "+" + d;
        if (d.StartsWith('0') && d.Length == 11) return "+234" + d[1..];
        return "+" + d;
    }

    private static string DigitsOnly(string s) => new(s.Where(c => c >= '0' && c <= '9').ToArray());
}

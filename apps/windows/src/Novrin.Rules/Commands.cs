using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Novrin.Rules;

/// <summary>A parent command as stored in the <c>command</c> table. <see cref="Payload"/> is a JSON object.</summary>
public sealed record DeviceCommand(string Id, string DeviceId, string Kind, JsonElement Payload, string Signature);

/// <summary>Command signatures and checks (DEVICE_SYNC.md section 4; vectors in shared/test-vectors/commands.json).</summary>
public static class Commands
{
    public const string Ok = "ok";
    public const string BadSignature = "bad_signature";
    public const string Expired = "expired";
    public const string UnknownKind = "unknown_kind";
    public const string BadPayload = "bad_payload";

    private const string Prefix = "novrin-command-v1";

    /// <summary>Allowed payload keys per kind, besides <c>expires_at</c>.</summary>
    private static readonly Dictionary<string, string[]> Kinds = new()
    {
        ["lock"] = [],
        ["unlock"] = [],
        ["bedtime"] = ["on"],
        ["bonus"] = ["minutes"],
        ["data"] = ["mode", "mb"],
        ["apply_rules"] = [],
        ["status"] = [],
        ["setup_mode"] = ["minutes"],
        ["release"] = [],
    };

    /// <summary>
    /// JSON object with keys sorted by Unicode code point, no whitespace, JavaScript JSON.stringify string escaping.
    /// </summary>
    /// <exception cref="FormatException">The payload is not an object of strings, integers and booleans.</exception>
    public static string CanonicalPayload(JsonElement payload)
    {
        if (payload.ValueKind != JsonValueKind.Object) throw new FormatException("payload is not an object");
        var props = payload.EnumerateObject().ToList();
        props.Sort((a, b) => CompareCodePoints(a.Name, b.Name));
        var sb = new StringBuilder("{");
        for (int i = 0; i < props.Count; i++)
        {
            if (i > 0) sb.Append(',');
            AppendString(sb, props[i].Name);
            sb.Append(':');
            var v = props[i].Value;
            switch (v.ValueKind)
            {
                case JsonValueKind.String: AppendString(sb, v.GetString()!); break;
                case JsonValueKind.True: sb.Append("true"); break;
                case JsonValueKind.False: sb.Append("false"); break;
                case JsonValueKind.Number when v.TryGetInt64(out long n): sb.Append(n.ToString(CultureInfo.InvariantCulture)); break;
                default: throw new FormatException($"payload value {props[i].Name} is not a string, integer or boolean");
            }
        }
        return sb.Append('}').ToString();
    }

    /// <summary>Lowercase hex HMAC-SHA256 over the command message.</summary>
    public static string Sign(byte[] key, string id, string deviceId, string kind, JsonElement payload)
        => Convert.ToHexStringLower(Mac(key, id, deviceId, kind, payload));

    /// <summary>
    /// Checks, in order: signature (constant-time), kind, payload shape, then <c>expires_at</c> against
    /// <paramref name="nowIso"/> (the device clock); a command is refused from <c>expires_at</c> on.
    /// </summary>
    public static string Verify(byte[] key, DeviceCommand cmd, string nowIso)
    {
        byte[] expected;
        try { expected = Mac(key, cmd.Id, cmd.DeviceId, cmd.Kind, cmd.Payload); }
        catch (FormatException) { return BadPayload; }
        byte[] given;
        try { given = cmd.Signature.Length == 64 ? Convert.FromHexString(cmd.Signature) : []; }
        catch (FormatException) { given = []; }
        if (given.Length != expected.Length || !CryptographicOperations.FixedTimeEquals(given, expected)) return BadSignature;

        if (!Kinds.TryGetValue(cmd.Kind, out var allowed)) return UnknownKind;
        if (!PayloadValid(cmd.Kind, allowed, cmd.Payload, out var expiresAt)) return BadPayload;

        if (!TryParseUtc(nowIso, out var now)) throw new ArgumentException($"not an ISO 8601 UTC time: {nowIso}", nameof(nowIso));
        if (now >= expiresAt) return Expired;
        return Ok;
    }

    private static bool PayloadValid(string kind, string[] allowed, JsonElement p, out DateTimeOffset expiresAt)
    {
        expiresAt = default;
        foreach (var prop in p.EnumerateObject())
        {
            if (prop.Name != "expires_at" && !allowed.Contains(prop.Name)) return false;
        }
        if (!p.TryGetProperty("expires_at", out var exp) || exp.ValueKind != JsonValueKind.String
            || !TryParseUtc(exp.GetString()!, out expiresAt)) return false;
        switch (kind)
        {
            case "bedtime":
                return p.TryGetProperty("on", out var on) && on.ValueKind is JsonValueKind.True or JsonValueKind.False;
            case "bonus":
                return p.TryGetProperty("minutes", out var m) && m.ValueKind == JsonValueKind.Number && m.TryGetInt64(out long min) && min is >= 1 and <= 240;
            case "setup_mode":
                return p.TryGetProperty("minutes", out var sm) && sm.ValueKind == JsonValueKind.Number && sm.TryGetInt64(out long smin) && smin is >= 0 and <= 240;
            case "data":
                if (!p.TryGetProperty("mode", out var mode) || mode.ValueKind != JsonValueKind.String) return false;
                bool hasMb = p.TryGetProperty("mb", out var mb);
                return mode.GetString() switch
                {
                    "on" or "off" => !hasMb,
                    "add" => hasMb && mb.ValueKind == JsonValueKind.Number && mb.TryGetInt64(out long n) && n is >= 1 and <= 2048,
                    _ => false,
                };
            default:
                return true;
        }
    }

    /// <summary>Exactly <c>YYYY-MM-DDTHH:MM:SSZ</c>.</summary>
    public static bool TryParseUtc(string s, out DateTimeOffset value)
        => DateTimeOffset.TryParseExact(s, "yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture,
            DateTimeStyles.AssumeUniversal | DateTimeStyles.AdjustToUniversal, out value);

    public static string FormatUtc(DateTimeOffset t) => t.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture);

    private static byte[] Mac(byte[] key, string id, string deviceId, string kind, JsonElement payload)
    {
        string message = Prefix + "\n" + id + "\n" + deviceId + "\n" + kind + "\n" + CanonicalPayload(payload);
        return HMACSHA256.HashData(key, Encoding.UTF8.GetBytes(message));
    }

    private static int CompareCodePoints(string a, string b)
    {
        var ea = a.EnumerateRunes();
        var eb = b.EnumerateRunes();
        while (true)
        {
            bool ha = ea.MoveNext(), hb = eb.MoveNext();
            if (!ha || !hb) return ha.CompareTo(hb);
            int c = ea.Current.Value.CompareTo(eb.Current.Value);
            if (c != 0) return c;
        }
    }

    /// <summary>As JavaScript JSON.stringify: escapes quote, backslash, control characters and lone surrogates only.</summary>
    private static void AppendString(StringBuilder sb, string s)
    {
        sb.Append('"');
        for (int i = 0; i < s.Length; i++)
        {
            char c = s[i];
            switch (c)
            {
                case '"': sb.Append("\\\""); break;
                case '\\': sb.Append("\\\\"); break;
                case '\b': sb.Append("\\b"); break;
                case '\f': sb.Append("\\f"); break;
                case '\n': sb.Append("\\n"); break;
                case '\r': sb.Append("\\r"); break;
                case '\t': sb.Append("\\t"); break;
                default:
                    bool lone = char.IsHighSurrogate(c) ? !(i + 1 < s.Length && char.IsLowSurrogate(s[i + 1]))
                        : char.IsLowSurrogate(c) && !(i > 0 && char.IsHighSurrogate(s[i - 1]));
                    if (c < 0x20 || lone) sb.Append("\\u").Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                    else sb.Append(c);
                    break;
            }
        }
        sb.Append('"');
    }
}

using System.Buffers.Binary;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace Aevora.Rules;

/// <summary>SHARED_RULES.md section 1.1 and 1.2: HOTP (RFC 4226) and TOTP (RFC 6238), HMAC-SHA1.</summary>
public static class Codes
{
    /// <summary>Look-ahead window for SMS command codes: last_used + 1 ... last_used + 20.</summary>
    public const int HotpWindow = 19;

    public const int Digits = 6;
    public const int TotpStepSeconds = 30;

    public static string Hotp(ReadOnlySpan<byte> secret, long counter, int digits = Digits)
    {
        Span<byte> message = stackalloc byte[8];
        BinaryPrimitives.WriteInt64BigEndian(message, counter);
        Span<byte> hash = stackalloc byte[HMACSHA1.HashSizeInBytes];
        HMACSHA1.HashData(secret, message, hash);
        int offset = hash[^1] & 0x0f;
        int binary = ((hash[offset] & 0x7f) << 24) | (hash[offset + 1] << 16) | (hash[offset + 2] << 8) | hash[offset + 3];
        int modulus = 1;
        for (int i = 0; i < digits; i++) modulus *= 10;
        return (binary % modulus).ToString(CultureInfo.InvariantCulture).PadLeft(digits, '0');
    }

    public static string Totp(ReadOnlySpan<byte> secret, long unixSeconds, int digits = Digits, int step = TotpStepSeconds)
        => Hotp(secret, FloorDiv(unixSeconds, step), digits);

    /// <summary>Returns the new last_used counter if the code is accepted, or null if rejected.</summary>
    public static long? AcceptHotp(ReadOnlySpan<byte> secret, long lastUsed, string code, int window = HotpWindow)
    {
        for (long c = lastUsed + 1; c <= lastUsed + window; c++)
        {
            if (SameCode(Hotp(secret, c), code)) return c;
        }
        return null;
    }

    /// <summary>Accepts the code for the current 30-second step and one step either side.</summary>
    public static bool AcceptTotp(ReadOnlySpan<byte> secret, long unixSeconds, string code)
    {
        long t = FloorDiv(unixSeconds, TotpStepSeconds);
        bool accepted = false;
        for (long s = t - 1; s <= t + 1; s++)
        {
            if (s >= 0 && SameCode(Hotp(secret, s), code)) accepted = true;
        }
        return accepted;
    }

    private static bool SameCode(string expected, string candidate)
        => CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(expected), Encoding.UTF8.GetBytes(candidate ?? string.Empty));

    private static long FloorDiv(long a, long b)
    {
        long q = a / b;
        return (a % b != 0 && (a < 0) != (b < 0)) ? q - 1 : q;
    }
}

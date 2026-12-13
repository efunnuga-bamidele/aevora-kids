using System.Text;
using System.Text.RegularExpressions;

namespace Aevora.Agent.Core;

/// <summary>Keeps a marked block of sinkhole entries in the Windows hosts file (writable only by Administrators/SYSTEM).</summary>
public static partial class HostsFile
{
    public const string Begin = "# BEGIN Aevora (managed by the Aevora service; edits are overwritten)";
    public const string End = "# END Aevora";

    [GeneratedRegex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")]
    private static partial Regex DomainPattern();

    /// <summary>
    /// Returns the hosts text with our block rewritten at the end. A BEGIN line without an END line is treated as the
    /// only line of ours (the lines after it belong to the user and are kept). Keeps the file's line endings (LF if it
    /// has no CRLF but has LF, otherwise CRLF).
    /// </summary>
    public static string Apply(string existing, IEnumerable<string> domains)
    {
        string newline = !existing.Contains("\r\n") && existing.Contains('\n') ? "\n" : "\r\n";
        var lines = existing.Replace("\r\n", "\n").Split('\n').ToList();
        int b = lines.FindIndex(l => l.Trim() == Begin);
        int e = b < 0 ? -1 : lines.FindIndex(b, l => l.Trim() == End);
        if (b >= 0) lines.RemoveRange(b, e >= 0 ? e - b + 1 : 1);
        while (lines.Count > 0 && lines[^1].Length == 0) lines.RemoveAt(lines.Count - 1);

        var clean = domains.Select(d => d.Trim().ToLowerInvariant()).Where(d => DomainPattern().IsMatch(d)).Distinct().Order(StringComparer.Ordinal).ToList();
        if (clean.Count > 0)
        {
            lines.Add(Begin);
            foreach (var d in clean)
            {
                lines.Add($"0.0.0.0 {d}");
                lines.Add($":: {d}");
            }
            lines.Add(End);
        }
        return string.Join(newline, lines) + newline;
    }

    /// <summary>
    /// Rewrites our block in the hosts file at <paramref name="path"/> if it differs. The new text is written to a
    /// temporary file in the same folder and swapped in with <see cref="File.Replace(string, string, string?)"/> (which
    /// keeps the file's ACL and attributes), so the file is never left half-written. Keeps the file's encoding.
    /// </summary>
    /// <returns>True if the file was changed.</returns>
    public static bool Update(string path, IEnumerable<string> domains)
    {
        byte[] original = File.Exists(path) ? File.ReadAllBytes(path) : [];
        var (existing, encoding) = Decode(original);
        string wanted = Apply(existing, domains);
        if (wanted == existing) return false;

        string tmp = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(path))!, Path.GetFileName(path) + ".aevora-tmp");
        try
        {
            File.WriteAllBytes(tmp, [.. encoding.GetPreamble(), .. encoding.GetBytes(wanted)]);
            if (File.Exists(path)) File.Replace(tmp, path, destinationBackupFileName: null);
            else File.Move(tmp, path);
        }
        finally
        {
            if (File.Exists(tmp)) File.Delete(tmp);
        }
        return true;
    }

    /// <summary>
    /// Decodes hosts-file bytes and returns the encoding to write them back with: the one its byte order mark names
    /// (UTF-8, UTF-16 LE or BE), else UTF-8 without a mark if the bytes are valid UTF-8, else Latin-1, which gives
    /// every byte of an ANSI file back unchanged.
    /// </summary>
    public static (string Text, Encoding Encoding) Decode(byte[] bytes)
    {
        Encoding encoding = bytes switch
        {
            [0xEF, 0xBB, 0xBF, ..] => new UTF8Encoding(encoderShouldEmitUTF8Identifier: true),
            [0xFF, 0xFE, ..] => new UnicodeEncoding(bigEndian: false, byteOrderMark: true),
            [0xFE, 0xFF, ..] => new UnicodeEncoding(bigEndian: true, byteOrderMark: true),
            _ => new UTF8Encoding(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true),
        };
        int skip = encoding.GetPreamble().Length;
        try { return (encoding.GetString(bytes, skip, bytes.Length - skip), encoding); }
        catch (DecoderFallbackException) { return (Encoding.Latin1.GetString(bytes), Encoding.Latin1); }
    }
}

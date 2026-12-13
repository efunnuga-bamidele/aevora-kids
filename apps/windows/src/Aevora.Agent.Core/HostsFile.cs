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
}

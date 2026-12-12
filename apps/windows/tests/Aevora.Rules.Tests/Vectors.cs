using System.Text.Json;

namespace Aevora.Rules.Tests;

/// <summary>Loads shared/test-vectors/*.json from the repository root (the nearest parent folder containing shared/).</summary>
public static class Vectors
{
    private static readonly Lazy<string> Dir = new(FindVectorDir);
    private static readonly Dictionary<string, JsonElement> Cache = new();

    public static string Directory => Dir.Value;

    public static JsonElement File(string name)
    {
        lock (Cache)
        {
            if (!Cache.TryGetValue(name, out var root))
            {
                using var doc = JsonDocument.Parse(System.IO.File.ReadAllText(Path.Combine(Dir.Value, name)));
                root = doc.RootElement.Clone();
                Cache[name] = root;
            }
            return root;
        }
    }

    public static JsonElement Case(string file, string section, int index) => File(file).GetProperty(section)[index];

    /// <summary>One theory row per vector: (index, raw JSON of the case for the test name).</summary>
    public static TheoryData<int, string> Cases(string file, string section)
    {
        var data = new TheoryData<int, string>();
        int i = 0;
        foreach (var c in File(file).GetProperty(section).EnumerateArray())
        {
            data.Add(i++, c.GetRawText());
        }
        return data;
    }

    private static string FindVectorDir()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var candidate = Path.Combine(dir.FullName, "shared", "test-vectors");
            if (System.IO.Directory.Exists(candidate)) return candidate;
        }
        throw new DirectoryNotFoundException($"No shared/test-vectors folder above {AppContext.BaseDirectory}");
    }

    public static string? OptString(this JsonElement e, string name)
        => e.TryGetProperty(name, out var p) && p.ValueKind != JsonValueKind.Null ? p.GetString() : null;

    public static double? OptDouble(this JsonElement e, string name)
        => e.TryGetProperty(name, out var p) && p.ValueKind != JsonValueKind.Null ? p.GetDouble() : null;

    public static int? OptInt(this JsonElement e, string name)
        => e.TryGetProperty(name, out var p) && p.ValueKind != JsonValueKind.Null ? p.GetInt32() : null;

    public static bool? OptBool(this JsonElement e, string name)
        => e.TryGetProperty(name, out var p) && p.ValueKind != JsonValueKind.Null ? p.GetBoolean() : null;
}

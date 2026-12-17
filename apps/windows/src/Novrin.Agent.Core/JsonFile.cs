using System.Text.Json;

namespace Novrin.Agent.Core;

/// <summary>
/// The update folder's small JSON files (state, plan, health, result, pending.json). Written through to the disk before
/// they replace the previous file, so a power cut leaves the previous file or the new one; and read so that a file that
/// is there but cannot be read (torn anyway, or emptied) is told apart from no file.
/// </summary>
public static class JsonFile
{
    /// <summary>The value; null when there is no file or it cannot be read (<paramref name="unreadable"/> tells which).</summary>
    public static T? Read<T>(string path, JsonSerializerOptions options, out bool unreadable) where T : class
    {
        unreadable = false;
        try
        {
            if (!File.Exists(path)) return null;
            var value = JsonSerializer.Deserialize<T>(File.ReadAllText(path), options);
            unreadable = value is null;   // "null"
            return value;
        }
        catch (Exception ex) when (ex is FileNotFoundException or DirectoryNotFoundException) { return null; }   // removed in between
        catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException) { unreadable = true; return null; }
    }

    /// <summary>
    /// Written to "<paramref name="path"/>.tmp" with write-through and flushed to the disk, then moved over
    /// <paramref name="path"/>: never a renamed file whose contents were still only in the cache.
    /// </summary>
    public static void Write<T>(string path, T value, JsonSerializerOptions options)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!);
        var tmp = path + ".tmp";
        using (var f = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, 4096, FileOptions.WriteThrough))
        {
            JsonSerializer.Serialize(f, value, options);
            f.Flush(flushToDisk: true);
        }
        File.Move(tmp, path, overwrite: true);
    }
}

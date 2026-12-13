using System.Diagnostics;

namespace Aevora.Agent.Core;

/// <summary>Names from an executable's version resource; they stay the same when the file is renamed.</summary>
public sealed record ExeIdentity(string? OriginalFilename, string? InternalName);

public interface IExeInfo
{
    /// <summary>The version-resource names, or null when the file cannot be read.</summary>
    ExeIdentity? Read(string imagePath);
}

public sealed class FileVersionExeInfo : IExeInfo
{
    public static readonly FileVersionExeInfo Instance = new();

    public ExeIdentity? Read(string imagePath)
    {
        try
        {
            var v = FileVersionInfo.GetVersionInfo(imagePath);
            return new ExeIdentity(v.OriginalFilename, v.InternalName);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException)
        {
            return null;
        }
    }
}

/// <summary>
/// Remembers each executable's version-resource names by path and last-write time, so the agent's 2-second tick does
/// not re-read them for every running process. A file replaced at the same path has a new last-write time and is read
/// again. Failed reads are not remembered. Not thread-safe: the engine uses it under its lock.
/// </summary>
public sealed class CachingExeInfo(IExeInfo inner, Func<string, DateTime>? lastWrite = null) : IExeInfo
{
    /// <summary>Entries kept; the cache is emptied beyond this so a stream of new paths cannot grow it without bound.</summary>
    public const int MaxEntries = 2048;

    private readonly Func<string, DateTime> _lastWrite = lastWrite ?? LastWriteUtc;
    private readonly Dictionary<string, (DateTime Stamp, ExeIdentity Id)> _cache = new(StringComparer.OrdinalIgnoreCase);

    public ExeIdentity? Read(string imagePath)
    {
        var stamp = _lastWrite(imagePath);
        if (_cache.TryGetValue(imagePath, out var hit) && hit.Stamp == stamp) return hit.Id;
        var id = inner.Read(imagePath);
        if (id is null) { _cache.Remove(imagePath); return null; }
        if (_cache.Count >= MaxEntries) _cache.Clear();
        _cache[imagePath] = (stamp, id);
        return id;
    }

    private static DateTime LastWriteUtc(string path)
    {
        try { return File.GetLastWriteTimeUtc(path); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException) { return DateTime.MinValue; }
    }
}

namespace Novrin.Agent.Core;

/// <summary>
/// The lock the updater and --roll-back hold for their whole run: a file opened with no sharing (update\updater.lock).
/// It lives in the update folder, which only SYSTEM and Administrators can open, so a standard user cannot hold it
/// (unlike a Global\ named object, which any user can create first). Released when the handle is closed or the
/// process ends; the file itself stays.
/// </summary>
public static class UpdateLock
{
    /// <summary>The open lock, or null when another process holds it for longer than <paramref name="wait"/>.</summary>
    public static FileStream? TryAcquire(string path, TimeSpan wait)
    {
        var until = DateTime.UtcNow + wait;
        while (true)
        {
            try { return new FileStream(path, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None); }
            // A sharing violation; also a brief IsHeld probe by the service.
            catch (IOException) when (DateTime.UtcNow < until) { Thread.Sleep(200); }
            catch (IOException) { return null; }
            // Not a file we may open (a folder in its place, say): treat as held rather than crash the caller.
            catch (UnauthorizedAccessException) { return null; }
        }
    }

    /// <summary>True while someone holds the lock (or it cannot be opened: the caller waits). No file: not held.</summary>
    public static bool IsHeld(string path)
    {
        try
        {
            using var _ = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            return false;
        }
        catch (FileNotFoundException) { return false; }
        catch (DirectoryNotFoundException) { return false; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return true; }
    }
}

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

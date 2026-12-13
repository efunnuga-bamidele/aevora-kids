namespace Aevora.Agent.Core;

public enum ProcessAction { Ignore, Allow, KillBlocked, KillFun }

/// <param name="ImagePath">Full executable path, or null when it could not be read.</param>
public sealed record ProcessInfo(int Pid, string Name, int SessionId, string? ImagePath, string? SessionUser);

public static class ProcessPolicy
{
    /// <summary>Uses this PC's Program Files and install folders and reads version info from disk.</summary>
    public static ProcessAction Decide(ProcessInfo p, AgentRules rules, bool funAllowed, int selfPid, string windowsDir)
        => Decide(p, rules, funAllowed, selfPid, SystemPaths.ForThisMachine(windowsDir), FileVersionExeInfo.Instance);

    /// <summary>
    /// Never killed: session 0 (services), PIDs 0-4, the agent itself, and the protected paths in
    /// <see cref="SystemPaths.IsProtected"/>. A process whose path cannot be read is not protected: its name still
    /// matches the lists, but with no location it is never treated as an unlisted user-folder program.
    /// </summary>
    public static ProcessAction Decide(ProcessInfo p, AgentRules rules, bool funAllowed, int selfPid, SystemPaths paths, IExeInfo exeInfo)
    {
        if (p.Pid <= 4 || p.SessionId == 0 || p.Pid == selfPid) return ProcessAction.Ignore;
        if (p.ImagePath is not null && paths.IsProtected(p.ImagePath)) return ProcessAction.Ignore;
        if (p.ImagePath is not null && p.ImagePath.StartsWith(paths.WindowsDir.TrimEnd('\\', '/') + "\\", StringComparison.OrdinalIgnoreCase)) return ProcessAction.Ignore;
        if (!rules.AppliesToAccount(p.SessionUser)) return ProcessAction.Ignore;

        return CategoryOf(p, rules, paths, exeInfo) switch
        {
            AppCategory.Blocked => ProcessAction.KillBlocked,
            AppCategory.Fun => funAllowed ? ProcessAction.Allow : ProcessAction.KillFun,
            _ => ProcessAction.Allow,
        };
    }

    /// <summary>
    /// Matches the process name and the exe's OriginalFilename and InternalName; the most restrictive match wins.
    /// An unlisted program in a user-writable folder counts as fun, so renaming or copying a game does not free it.
    /// </summary>
    public static AppCategory CategoryOf(ProcessInfo p, AgentRules rules, SystemPaths paths, IExeInfo exeInfo)
    {
        if (p.ImagePath is null) return rules.CategoryOf(p.Name);
        var id = exeInfo.Read(p.ImagePath);
        var category = rules.CategoryOf([p.Name, id?.OriginalFilename, id?.InternalName]);
        return category == AppCategory.Unlisted && !paths.IsAdminOnly(p.ImagePath) ? AppCategory.Fun : category;
    }
}

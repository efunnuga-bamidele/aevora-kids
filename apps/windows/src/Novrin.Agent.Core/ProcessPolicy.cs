namespace Novrin.Agent.Core;

/// <summary><see cref="KillLocked"/>: closed because the child's session is locked (bedtime or a parent's lock).</summary>
public enum ProcessAction { Ignore, Allow, KillBlocked, KillFun, KillLocked }

/// <param name="ImagePath">Full executable path, or null when it could not be read.</param>
/// <param name="SessionUserIsAdmin">Whether the session's user is a local administrator; null if it could not be found out.</param>
public sealed record ProcessInfo(int Pid, string Name, int SessionId, string? ImagePath, string? SessionUser, bool? SessionUserIsAdmin = null);

public static class ProcessPolicy
{
    /// <summary>Uses this PC's Program Files and install folders and reads version info from disk.</summary>
    public static ProcessAction Decide(ProcessInfo p, AgentRules rules, bool funAllowed, int selfPid, string windowsDir)
        => Decide(p, rules, funAllowed, selfPid, SystemPaths.ForThisMachine(windowsDir), FileVersionExeInfo.Instance);

    /// <summary>
    /// Never killed: session 0 (services), PIDs 0-4, the agent itself, and the protected paths in
    /// <see cref="SystemPaths.IsProtected"/>. A process whose path cannot be read is not protected and is classified as
    /// a program a standard account placed (see <see cref="CategoryOf"/>).
    /// </summary>
    public static ProcessAction Decide(ProcessInfo p, AgentRules rules, bool funAllowed, int selfPid, SystemPaths paths, IExeInfo exeInfo)
        => Decide(Classify(p, rules, selfPid, paths, exeInfo), funAllowed);

    /// <summary>
    /// The category the agent enforces for this process, or null when it is never touched (see
    /// <see cref="Decide(ProcessInfo, AgentRules, bool, int, SystemPaths, IExeInfo)"/>). Fun-time spending uses the
    /// same result, so whatever would be closed as fun also spends fun time while it is allowed.
    /// </summary>
    public static AppCategory? Classify(ProcessInfo p, AgentRules rules, int selfPid, SystemPaths paths, IExeInfo exeInfo)
    {
        if (p.Pid <= 4 || p.SessionId == 0 || p.Pid == selfPid) return null;
        if (p.ImagePath is not null && paths.IsProtected(p.ImagePath)) return null;
        if (!rules.AppliesToAccount(p.SessionUser, p.SessionUserIsAdmin)) return null;
        return CategoryOf(p, rules, paths, exeInfo);
    }

    /// <summary>
    /// The action for a <see cref="Classify"/> result. With <paramref name="sessionLocked"/> (the session belongs to a
    /// child, <see cref="AgentRules.IsChildAccount"/>, and <see cref="LockDecision"/> says locked) every program except
    /// always-allowed ones is closed (SHARED_RULES.md 4.3 rules 1 and 2); protected and system programs are never
    /// classified, so Windows, explorer and Novrin's own programs keep running.
    /// </summary>
    public static ProcessAction Decide(AppCategory? category, bool funAllowed, bool sessionLocked = false) => category switch
    {
        null => ProcessAction.Ignore,
        AppCategory.Blocked => ProcessAction.KillBlocked,
        AppCategory.Always => ProcessAction.Allow,
        _ when sessionLocked => ProcessAction.KillLocked,
        AppCategory.Fun => funAllowed ? ProcessAction.Allow : ProcessAction.KillFun,
        _ => ProcessAction.Allow,
    };

    /// <summary>
    /// During a lock, assistive and input tools (<see cref="SystemPaths.IsAssistive"/>) count as always-allowed, so a
    /// screen reader or the touch keyboard keeps working on the lock screen. Blocked programs stay blocked.
    /// </summary>
    public static AppCategory? ForLock(AppCategory? category, ProcessInfo p, bool sessionLocked, SystemPaths paths)
        => sessionLocked && category is not (null or AppCategory.Blocked) && p.ImagePath is not null && paths.IsAssistive(p.ImagePath)
            ? AppCategory.Always
            : category;

    /// <summary>Whether the lock applies to <paramref name="p"/>'s session: only a positively known child's.</summary>
    public static bool SessionLocked(ProcessInfo p, AgentRules rules, bool locked)
        => locked && rules.IsChildAccount(p.SessionUser, p.SessionUserIsAdmin);

    /// <summary>
    /// Matches the process name and the exe's OriginalFilename and InternalName; the most restrictive match wins.
    /// For a program an administrator placed (<see cref="SystemPaths.IsAdminPlaced"/>) that is the whole rule.
    /// Anything else (a user-writable folder, a file a standard account owns, or a path that cannot be read) could have
    /// been copied and renamed by the child, so there the process name counts only for blocked and fun: always and
    /// study need a version-resource name, and an unlisted program counts as fun. Renaming a game to an allowed
    /// program's name therefore does not free it.
    /// </summary>
    public static AppCategory CategoryOf(ProcessInfo p, AgentRules rules, SystemPaths paths, IExeInfo exeInfo)
    {
        var id = p.ImagePath is null ? null : exeInfo.Read(p.ImagePath);
        var byVersion = rules.CategoryOf([id?.OriginalFilename, id?.InternalName]);
        var byName = rules.CategoryOf([p.Name]);
        if (p.ImagePath is not null && paths.IsAdminPlaced(p.ImagePath, id?.OwnerSid))
            return byName > byVersion ? byName : byVersion;
        if (byName is not (AppCategory.Blocked or AppCategory.Fun)) byName = AppCategory.Unlisted;
        var category = byName > byVersion ? byName : byVersion;
        return category == AppCategory.Unlisted ? AppCategory.Fun : category;
    }
}

namespace Aevora.Agent.Core;

public enum ProcessAction { Ignore, Allow, KillBlocked, KillFun }

/// <param name="ImagePath">Full executable path, or null when it could not be read.</param>
public sealed record ProcessInfo(int Pid, string Name, int SessionId, string? ImagePath, string? SessionUser);

public static class ProcessPolicy
{
    /// <summary>Never touched, whatever rules.json says (lower-case, no ".exe").</summary>
    public static readonly IReadOnlySet<string> Protected = new HashSet<string>(StringComparer.Ordinal)
    {
        "system", "idle", "registry", "secure system", "memory compression", "smss", "csrss", "wininit", "winlogon",
        "services", "lsass", "lsaiso", "svchost", "fontdrvhost", "dwm", "explorer", "sihost", "taskhostw", "ctfmon",
        "runtimebroker", "searchhost", "searchapp", "searchindexer", "startmenuexperiencehost", "shellexperiencehost",
        "textinputhost", "applicationframehost", "systemsettings", "logonui", "lockapp", "userinit", "conhost", "dllhost",
        "wudfhost", "audiodg", "spoolsv", "msmpeng", "nissrv", "securityhealthservice", "securityhealthsystray",
        "smartscreen", "taskmgr", "aevora.tray", "aevora.agent",
    };

    /// <summary>
    /// System processes are never killed: session 0 (services), PIDs 0-4, the protected names above, the agent itself,
    /// anything under the Windows folder, and anything whose path cannot be read.
    /// </summary>
    public static ProcessAction Decide(ProcessInfo p, AgentRules rules, bool funAllowed, int selfPid, string windowsDir)
    {
        if (p.Pid <= 4 || p.SessionId == 0 || p.Pid == selfPid) return ProcessAction.Ignore;
        if (Protected.Contains(AgentRules.NormaliseExe(p.Name))) return ProcessAction.Ignore;
        if (p.ImagePath is null) return ProcessAction.Ignore;
        var win = windowsDir.TrimEnd('\\', '/') + "\\";
        if (p.ImagePath.StartsWith(win, StringComparison.OrdinalIgnoreCase)) return ProcessAction.Ignore;
        if (!rules.AppliesToAccount(p.SessionUser)) return ProcessAction.Ignore;

        return rules.CategoryOf(p.Name) switch
        {
            AppCategory.Blocked => ProcessAction.KillBlocked,
            AppCategory.Fun => funAllowed ? ProcessAction.Allow : ProcessAction.KillFun,
            _ => ProcessAction.Allow,
        };
    }
}

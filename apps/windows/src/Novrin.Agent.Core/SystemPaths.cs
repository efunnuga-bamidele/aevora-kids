namespace Novrin.Agent.Core;

/// <summary>
/// Which folders a standard (child) account cannot write to, and which programs are never closed. Paths are compared
/// Windows-style (backslashes, case-insensitive) on any OS, so the rules can be unit-tested on Linux.
/// </summary>
public sealed class SystemPaths
{
    /// <summary>Folders under %SystemRoot% that standard users can create files in.</summary>
    public static readonly IReadOnlyList<string> UserWritableWindowsSubfolders =
    [
        @"Temp", @"Tasks", @"tracing", @"Registration\CRMLog",
        @"System32\Tasks", @"System32\spool\PRINTERS", @"System32\spool\SERVERS", @"System32\spool\drivers\color",
        @"System32\com\dmp", @"System32\FxsTmp", @"System32\Microsoft\Crypto\RSA\MachineKeys",
        @"SysWOW64\Tasks", @"SysWOW64\com\dmp", @"SysWOW64\FxsTmp",
    ];

    /// <summary>Owners of a file that only an administrator (or Windows itself) can have placed: SYSTEM, Administrators, TrustedInstaller.</summary>
    public static readonly IReadOnlyList<string> AdminOwnerSids =
    [
        "S-1-5-18",
        "S-1-5-32-544",
        "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464",
    ];

    /// <summary>Screen readers installed under Program Files: matched by file name and an admin-only Program Files location.</summary>
    public static readonly IReadOnlyList<string> AssistiveFileNames =
        ["nvda.exe", "nvda_slave.exe", "nvdaHelperRemoteLoader.exe", "jfw.exe"];

    private static SystemPaths? machine;

    private readonly string[] adminOnlyRoots;
    private readonly string[] userWritableRoots;
    private readonly string[] protectedRoots;
    private readonly string[] protectedFiles;
    private readonly string[] assistiveFiles;
    private readonly string[] programFilesRoots;

    /// <param name="windowsDir">%SystemRoot%, e.g. C:\Windows.</param>
    /// <param name="installDir">Novrin's install folder (holds Agent\ and Tray\). Empty strings are ignored.</param>
    public SystemPaths(string windowsDir, string programFiles, string programFilesX86, string installDir)
    {
        WindowsDir = windowsDir;
        var win = Normalise(windowsDir);
        var install = Normalise(installDir);
        adminOnlyRoots = NonEmpty(win, Normalise(programFiles), Normalise(programFilesX86), install);
        userWritableRoots = win.Length == 0 ? [] : UserWritableWindowsSubfolders.Select(s => win + "\\" + s).ToArray();
        protectedRoots = win.Length == 0 ? [] : [win + @"\System32", win + @"\SysWOW64", win + @"\SystemApps", win + @"\ImmersiveControlPanel"];
        var pf = Normalise(programFiles);
        var pf86 = Normalise(programFilesX86);
        programFilesRoots = NonEmpty(pf, pf86);
        const string tabTip = @"\Common Files\microsoft shared\ink\TabTip.exe";
        assistiveFiles = NonEmpty(
            win.Length == 0 ? "" : win + @"\Speech\Common\sapisvr.exe",
            pf.Length == 0 ? "" : pf + tabTip,
            pf86.Length == 0 ? "" : pf86 + tabTip);
        protectedFiles = NonEmpty(
            win.Length == 0 ? "" : win + @"\explorer.exe",
            install.Length == 0 ? "" : install + @"\Agent\Novrin.Agent.exe",
            install.Length == 0 ? "" : install + @"\Tray\Novrin.Tray.exe");
    }

    public string WindowsDir { get; }

    /// <summary>This PC's folders. The agent runs from &lt;InstallDir&gt;\Agent, so the install folder is its parent.</summary>
    public static SystemPaths ForThisMachine(string windowsDir)
    {
        var m = machine;
        if (m is not null && m.WindowsDir == windowsDir) return m;
        var agentDir = Path.TrimEndingDirectorySeparator(AppContext.BaseDirectory);
        m = new SystemPaths(
            windowsDir,
            Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
            Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86),
            Path.GetDirectoryName(agentDir) ?? "");
        machine = m;
        return m;
    }

    /// <summary>
    /// True for %SystemRoot% (except its user-writable subfolders), Program Files, Program Files (x86) and the install
    /// folder. Everything else (other folders on a drive, user profiles, ProgramData, removable drives) is user-writable.
    /// </summary>
    public bool IsAdminOnly(string path)
    {
        var n = Normalise(path);
        return !userWritableRoots.Any(r => IsUnder(r, n)) && adminOnlyRoots.Any(r => IsUnder(r, n));
    }

    /// <summary>
    /// Whether an administrator placed this file: it is in an admin-only folder (<see cref="IsAdminOnly"/>) and owned by
    /// SYSTEM, Administrators or TrustedInstaller. Folders such as a game launcher's under Program Files, or
    /// Program Files\WindowsApps for Store games, can be written by standard accounts, and a file a standard account
    /// creates is owned by that account. An unknown owner counts as not admin-placed.
    /// </summary>
    public bool IsAdminPlaced(string path, string? ownerSid)
        => ownerSid is not null && AdminOwnerSids.Contains(ownerSid, StringComparer.OrdinalIgnoreCase) && IsAdminOnly(path);

    /// <summary>
    /// Never closed: System32, SysWOW64, SystemApps and ImmersiveControlPanel programs, %SystemRoot%\explorer.exe, and
    /// Novrin's agent and tray. Matched by full path only, never by name.
    /// </summary>
    public bool IsProtected(string path)
    {
        var n = Normalise(path);
        if (!IsAdminOnly(n)) return false;
        return protectedRoots.Any(r => IsUnder(r, n)) || protectedFiles.Any(f => string.Equals(f, n, StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>
    /// Assistive and input tools the lock never closes (<see cref="ProcessPolicy.Classify"/> treats them as always-allowed
    /// during a lock only): Windows speech (sapisvr.exe) and the touch keyboard (TabTip.exe) by full path, and screen
    /// readers (<see cref="AssistiveFileNames"/>) by file name plus a location under Program Files or Program Files
    /// (x86). Never by name alone: the same name in a user-writable folder is not assistive.
    /// </summary>
    public bool IsAssistive(string path)
    {
        var n = Normalise(path);
        if (!IsAdminOnly(n)) return false;
        if (assistiveFiles.Any(f => string.Equals(f, n, StringComparison.OrdinalIgnoreCase))) return true;
        var name = n[(n.LastIndexOf('\\') + 1)..];
        return AssistiveFileNames.Contains(name, StringComparer.OrdinalIgnoreCase) && programFilesRoots.Any(r => IsUnder(r, n));
    }

    /// <summary>Backslashes, no \\?\ prefix, no empty, "." or ".." segments, no trailing separator.</summary>
    public static string Normalise(string path)
    {
        var p = path.Trim().Replace('/', '\\');
        if (p.StartsWith(@"\\?\UNC\", StringComparison.OrdinalIgnoreCase)) p = @"\\" + p[8..];
        else if (p.StartsWith(@"\\?\", StringComparison.Ordinal) || p.StartsWith(@"\\.\", StringComparison.Ordinal)) p = p[4..];
        bool unc = p.StartsWith(@"\\", StringComparison.Ordinal);
        var parts = new List<string>();
        foreach (var s in p.Split('\\', StringSplitOptions.RemoveEmptyEntries))
        {
            if (s == ".") continue;
            if (s == "..") { if (parts.Count > 1) parts.RemoveAt(parts.Count - 1); continue; }
            parts.Add(s);
        }
        return (unc ? @"\\" : "") + string.Join('\\', parts);
    }

    private static bool IsUnder(string root, string normalisedPath)
        => normalisedPath.StartsWith(root + "\\", StringComparison.OrdinalIgnoreCase);

    private static string[] NonEmpty(params string[] paths) => paths.Where(p => p.Length > 0).ToArray();
}

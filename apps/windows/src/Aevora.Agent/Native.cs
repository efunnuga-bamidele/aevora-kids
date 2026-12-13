using System.ComponentModel;
using System.Runtime.InteropServices;

namespace Aevora.Agent;

internal static class Native
{
    private const uint ProcessQueryLimitedInformation = 0x1000;
    private const int WtsUserName = 5;

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint access, bool inherit, int pid);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr handle);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "QueryFullProcessImageNameW")]
    private static extern bool QueryFullProcessImageName(IntPtr process, int flags, [Out] char[] buffer, ref int size);

    [DllImport("kernel32.dll")]
    public static extern uint WTSGetActiveConsoleSessionId();

    [DllImport("wtsapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "WTSQuerySessionInformationW")]
    private static extern bool WTSQuerySessionInformation(IntPtr server, int sessionId, int infoClass, out IntPtr buffer, out int bytes);

    [DllImport("wtsapi32.dll")]
    private static extern void WTSFreeMemory(IntPtr memory);

    /// <summary>
    /// Full image path, or null if it cannot be read (the policy then treats the process as one a standard account
    /// placed). Paths longer than the first buffer are read again with the longest path Windows allows.
    /// </summary>
    public static string? ImagePath(int pid)
    {
        const int ErrorInsufficientBuffer = 122, MaxPath = 32767;
        IntPtr h = OpenProcess(ProcessQueryLimitedInformation, false, pid);
        if (h == IntPtr.Zero) return null;
        try
        {
            foreach (var length in new[] { 1024, MaxPath })
            {
                var buffer = new char[length];
                int size = buffer.Length;
                if (QueryFullProcessImageName(h, 0, buffer, ref size)) return new string(buffer, 0, size);
                if (Marshal.GetLastWin32Error() != ErrorInsufficientBuffer) return null;
            }
            return null;
        }
        finally { CloseHandle(h); }
    }

    [DllImport("netapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int NetUserGetLocalGroups(string? server, string user, int level, int flags, out IntPtr buffer, int prefMaxLen, out int read, out int total);

    [DllImport("netapi32.dll")]
    private static extern int NetApiBufferFree(IntPtr buffer);

    /// <summary>
    /// Whether <paramref name="user"/> is a member (directly or through another group) of the local Administrators
    /// group, or null if that cannot be found out.
    /// </summary>
    public static bool? IsLocalAdmin(string user)
    {
        const int LgIncludeIndirect = 1, MaxPreferredLength = -1;
        string admins;
        try
        {
            var account = (System.Security.Principal.NTAccount)new System.Security.Principal.SecurityIdentifier(
                System.Security.Principal.WellKnownSidType.BuiltinAdministratorsSid, null).Translate(typeof(System.Security.Principal.NTAccount));
            admins = account.Value[(account.Value.IndexOf('\\') + 1)..];   // localised name, e.g. "Administrators"
        }
        catch (Exception) { return null; }
        if (NetUserGetLocalGroups(null, user, 0, LgIncludeIndirect, out var buffer, MaxPreferredLength, out int read, out _) != 0) return null;
        try
        {
            for (int i = 0; i < read; i++)
            {
                var name = Marshal.PtrToStringUni(Marshal.ReadIntPtr(buffer, i * IntPtr.Size));
                if (string.Equals(name, admins, StringComparison.OrdinalIgnoreCase)) return true;
            }
            return false;
        }
        finally { NetApiBufferFree(buffer); }
    }

    public static string? SessionUser(int sessionId)
    {
        if (!WTSQuerySessionInformation(IntPtr.Zero, sessionId, WtsUserName, out var buffer, out _)) return null;
        try { return Marshal.PtrToStringUni(buffer); }
        finally { WTSFreeMemory(buffer); }
    }

    private const uint TokenAdjustPrivileges = 0x20, TokenQuery = 0x8, PrivilegeEnabled = 0x2;
    private const int ErrorNotAllAssigned = 1300;
    public const uint OwnerSecurityInformation = 0x1, DaclSecurityInformation = 0x4;

    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct TokenPrivileges { public int Count; public long Luid; public uint Attributes; }

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "LookupPrivilegeValueW")]
    private static extern bool LookupPrivilegeValue(string? systemName, string name, out long luid);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool AdjustTokenPrivileges(IntPtr token, bool disableAll, ref TokenPrivileges newState, int length, IntPtr previous, IntPtr returnLength);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "SetFileSecurityW")]
    private static extern bool SetFileSecurityNative(string fileName, uint securityInformation, byte[] securityDescriptor);

    /// <summary>Enables or disables a privilege the process token holds (LocalSystem holds SeTakeOwnership and SeRestore).</summary>
    /// <exception cref="Win32Exception">The token does not hold it, or it could not be changed.</exception>
    public static void SetPrivilege(string name, bool enable)
    {
        if (!OpenProcessToken(GetCurrentProcess(), TokenAdjustPrivileges | TokenQuery, out var token)) throw new Win32Exception(Marshal.GetLastWin32Error());
        try
        {
            if (!LookupPrivilegeValue(null, name, out long luid)) throw new Win32Exception(Marshal.GetLastWin32Error(), name);
            var tp = new TokenPrivileges { Count = 1, Luid = luid, Attributes = enable ? PrivilegeEnabled : 0 };
            if (!AdjustTokenPrivileges(token, false, ref tp, 0, IntPtr.Zero, IntPtr.Zero)) throw new Win32Exception(Marshal.GetLastWin32Error(), name);
            int error = Marshal.GetLastWin32Error();
            if (error == ErrorNotAllAssigned) throw new Win32Exception(error, $"{name} is not held by this process");
        }
        finally { CloseHandle(token); }
    }

    /// <summary>Sets one part of a file's or folder's security descriptor, without propagating anything to its children.</summary>
    public static void SetFileSecurity(string path, uint securityInformation, byte[] securityDescriptor)
    {
        if (!SetFileSecurityNative(path, securityInformation, securityDescriptor)) throw new Win32Exception(Marshal.GetLastWin32Error(), $"Could not change the security of {path}");
    }
}

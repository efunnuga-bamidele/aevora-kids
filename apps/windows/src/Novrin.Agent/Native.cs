using System.ComponentModel;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Novrin.Agent;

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

    [StructLayout(LayoutKind.Sequential)]
    private struct ServiceStatusProcess
    {
        public int ServiceType, CurrentState, ControlsAccepted, Win32ExitCode, ServiceSpecificExitCode, CheckPoint, WaitHint, ProcessId, ServiceFlags;
    }

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool QueryServiceStatusEx(SafeHandle service, int infoLevel, out ServiceStatusProcess status, int size, out int needed);

    /// <summary>The process id of a service (SC_STATUS_PROCESS_INFO); 0 when it has no process or it cannot be read.</summary>
    public static int ServiceProcessId(System.ServiceProcess.ServiceController svc)
    {
        try
        {
            using var handle = svc.ServiceHandle;
            return QueryServiceStatusEx(handle, 0, out var status, Marshal.SizeOf<ServiceStatusProcess>(), out _) ? status.ProcessId : 0;
        }
        catch (Exception ex) when (ex is InvalidOperationException or Win32Exception) { return 0; }
    }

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

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetNamedPipeClientSessionId(SafePipeHandle pipe, out uint sessionId);

    /// <summary>The Windows session of the process at the other end of a connected pipe, or null.</summary>
    public static int? PipeClientSession(SafePipeHandle pipe) => GetNamedPipeClientSessionId(pipe, out uint id) ? (int)id : null;

    public static string? SessionUser(int sessionId)
    {
        if (!WTSQuerySessionInformation(IntPtr.Zero, sessionId, WtsUserName, out var buffer, out _)) return null;
        try { return Marshal.PtrToStringUni(buffer); }
        finally { WTSFreeMemory(buffer); }
    }

    [DllImport("wtsapi32.dll", SetLastError = true, EntryPoint = "WTSEnumerateSessionsW")]
    private static extern bool WTSEnumerateSessions(IntPtr server, int reserved, int version, out IntPtr sessions, out int count);

    [StructLayout(LayoutKind.Sequential)]
    private struct WtsSessionInfo { public int SessionId; public IntPtr WinStationName; public int State; }

    private const int WtsActive = 0;

    /// <summary>Ids of the sessions in the WTSActive state (a user is signed in and it is on screen or connected).</summary>
    public static List<int> ActiveSessions()
    {
        var ids = new List<int>();
        if (!WTSEnumerateSessions(IntPtr.Zero, 0, 1, out var buffer, out int count)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not list sessions");
        try
        {
            int size = Marshal.SizeOf<WtsSessionInfo>();
            for (int i = 0; i < count; i++)
            {
                var info = Marshal.PtrToStructure<WtsSessionInfo>(buffer + i * size);
                if (info.State == WtsActive && info.SessionId != 0) ids.Add(info.SessionId);
            }
        }
        finally { WTSFreeMemory(buffer); }
        return ids;
    }

    [DllImport("wtsapi32.dll", SetLastError = true)]
    private static extern bool WTSQueryUserToken(int sessionId, out IntPtr token);

    [DllImport("userenv.dll", SetLastError = true)]
    private static extern bool CreateEnvironmentBlock(out IntPtr environment, IntPtr token, bool inherit);

    [DllImport("userenv.dll", SetLastError = true)]
    private static extern bool DestroyEnvironmentBlock(IntPtr environment);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct StartupInfo
    {
        public int Size;
        public string? Reserved, Desktop, Title;
        public int X, Y, XSize, YSize, XCountChars, YCountChars, FillAttribute, Flags;
        public short ShowWindow, Reserved2;
        public IntPtr Reserved3, StdInput, StdOutput, StdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInformation { public IntPtr Process, Thread; public int ProcessId, ThreadId; }

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "CreateProcessAsUserW")]
    private static extern bool CreateProcessAsUser(IntPtr token, string application, System.Text.StringBuilder commandLine, IntPtr processAttributes,
        IntPtr threadAttributes, bool inheritHandles, uint flags, IntPtr environment, string currentDirectory, ref StartupInfo startup, out ProcessInformation info);

    /// <summary>
    /// Starts <paramref name="exe"/> as the user signed in to <paramref name="sessionId"/>, on that user's desktop
    /// (winsta0\default), with the user's own environment and no handles inherited. Returns the new process id.
    /// Needs SeTcbPrivilege (LocalSystem holds it).
    /// </summary>
    /// <exception cref="Win32Exception">The session has no user token, or the process could not be started.</exception>
    public static int StartInSession(int sessionId, string exe)
    {
        const uint CreateUnicodeEnvironment = 0x400;
        if (!WTSQueryUserToken(sessionId, out var token)) throw new Win32Exception(Marshal.GetLastWin32Error(), $"No user token for session {sessionId}");
        var environment = IntPtr.Zero;
        try
        {
            if (!CreateEnvironmentBlock(out environment, token, false)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not build the user's environment");
            var startup = new StartupInfo { Size = Marshal.SizeOf<StartupInfo>(), Desktop = @"winsta0\default" };
            var commandLine = new System.Text.StringBuilder("\"" + exe + "\"");
            if (!CreateProcessAsUser(token, exe, commandLine, IntPtr.Zero, IntPtr.Zero, false, CreateUnicodeEnvironment, environment,
                    Path.GetDirectoryName(exe)!, ref startup, out var info))
                throw new Win32Exception(Marshal.GetLastWin32Error(), $"Could not start {exe} in session {sessionId}");
            CloseHandle(info.Thread);
            CloseHandle(info.Process);
            return info.ProcessId;
        }
        finally
        {
            if (environment != IntPtr.Zero) DestroyEnvironmentBlock(environment);
            CloseHandle(token);
        }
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

    /// <summary>Enables or disables a privilege the process token holds (LocalSystem holds SeBackup, SeRestore and SeTakeOwnership).</summary>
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

    // The data folder is handled through a handle to the item itself, never by path again: a path can be swapped for a
    // junction between two calls, a handle cannot. Nothing here follows links, walks a folder or propagates ACLs.
    public const uint ReadControl = 0x20000, WriteDac = 0x40000, WriteOwner = 0x80000, Delete = 0x10000, FileReadAttributes = 0x80;
    private const uint FileShareAll = 0x7, OpenExisting = 3, FileFlagBackupSemantics = 0x02000000, FileFlagOpenReparsePoint = 0x00200000;
    private const int ErrorFileNotFound = 2, ErrorPathNotFound = 3, ErrorAlreadyExists = 183;
    private const int FileRenameInfo = 3, FileDispositionInfo = 4, SeFileObject = 1;

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "CreateFileW")]
    private static extern SafeFileHandle CreateFile(string name, uint access, uint share, IntPtr security, uint disposition, uint flags, IntPtr template);

    [StructLayout(LayoutKind.Sequential)]
    private struct ByHandleFileInformation
    {
        public uint Attributes, CreatedLow, CreatedHigh, AccessedLow, AccessedHigh, WrittenLow, WrittenHigh;
        public uint VolumeSerial, SizeHigh, SizeLow, Links, IndexHigh, IndexLow;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetFileInformationByHandle(SafeFileHandle file, out ByHandleFileInformation info);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetFileInformationByHandle(SafeFileHandle file, int infoClass, byte[] info, int size);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool SetKernelObjectSecurity(SafeFileHandle handle, uint securityInformation, byte[] securityDescriptor);

    [DllImport("advapi32.dll")]
    private static extern int GetSecurityInfo(SafeFileHandle handle, int objectType, uint securityInformation, out IntPtr owner, out IntPtr group, out IntPtr dacl, out IntPtr sacl, out IntPtr securityDescriptor);

    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr memory);

    [StructLayout(LayoutKind.Sequential)]
    private struct SecurityAttributes { public int Length; public IntPtr SecurityDescriptor; public int InheritHandle; }

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "CreateDirectoryW")]
    private static extern bool CreateDirectoryNative(string path, ref SecurityAttributes security);

    public readonly record struct FileIdentity(FileAttributes Attributes, uint Volume, ulong Index)
    {
        public bool SameFile(FileIdentity other) => Volume == other.Volume && Index == other.Index;
    }

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "GetFinalPathNameByHandleW")]
    private static extern int GetFinalPathNameByHandle(SafeFileHandle file, [Out] char[] path, int length, int flags);

    /// <summary>The opened file's full long path (\\?\C:\...), or null if it cannot be read.</summary>
    public static string? FinalPath(SafeFileHandle handle)
    {
        var buffer = new char[1024];
        int length = GetFinalPathNameByHandle(handle, buffer, buffer.Length, 0);
        if (length > buffer.Length)
        {
            buffer = new char[length];
            length = GetFinalPathNameByHandle(handle, buffer, buffer.Length, 0);
        }
        return length > 0 && length < buffer.Length ? new string(buffer, 0, length) : null;
    }

    /// <summary>
    /// Opens the item at <paramref name="path"/> itself (a link is opened as the link, not followed) with backup semantics,
    /// so with SeBackup/SeRestore/SeTakeOwnership enabled the access is granted whatever its ACL says. Every sharing mode
    /// is allowed, so a program holding it open cannot stop the open. Null if nothing is there.
    /// </summary>
    public static SafeFileHandle? OpenNoFollow(string path, uint access)
    {
        var handle = CreateFile(path, access, FileShareAll, IntPtr.Zero, OpenExisting, FileFlagBackupSemantics | FileFlagOpenReparsePoint, IntPtr.Zero);
        if (!handle.IsInvalid) return handle;
        int error = Marshal.GetLastWin32Error();
        handle.Dispose();
        if (error is ErrorFileNotFound or ErrorPathNotFound) return null;
        throw new Win32Exception(error, $"Could not open {path}");
    }

    public static FileIdentity Identity(SafeFileHandle handle)
    {
        if (!GetFileInformationByHandle(handle, out var info)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not read a file's attributes");
        return new FileIdentity((FileAttributes)info.Attributes, info.VolumeSerial, ((ulong)info.IndexHigh << 32) | info.IndexLow);
    }

    public static System.Security.Principal.SecurityIdentifier Owner(SafeFileHandle handle)
    {
        int error = GetSecurityInfo(handle, SeFileObject, OwnerSecurityInformation, out var owner, out _, out _, out _, out var descriptor);
        if (error != 0) throw new Win32Exception(error, "Could not read a file's owner");
        try { return new System.Security.Principal.SecurityIdentifier(owner); }
        finally { LocalFree(descriptor); }
    }

    /// <summary>Sets parts of the item's security descriptor through the handle, without propagating anything to its children.</summary>
    public static void SetSecurity(SafeFileHandle handle, uint securityInformation, byte[] securityDescriptor)
    {
        if (!SetKernelObjectSecurity(handle, securityInformation, securityDescriptor)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not change a file's security");
    }

    /// <summary>Marks the opened item for deletion when the handle closes: only that name, a link's target is not touched.</summary>
    public static void DeleteOnClose(SafeFileHandle handle)
    {
        byte[] info = [1];   // FILE_DISPOSITION_INFO.DeleteFile = TRUE
        if (!SetFileInformationByHandle(handle, FileDispositionInfo, info, info.Length)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not delete a file");
    }

    /// <summary>Renames the opened item to the full path <paramref name="newPath"/>; fails if something is already there.</summary>
    public static void Rename(SafeFileHandle handle, string newPath)
    {
        // FILE_RENAME_INFO: BOOLEAN ReplaceIfExists (FALSE), padding, HANDLE RootDirectory (null), DWORD FileNameLength, WCHAR FileName[].
        int lengthOffset = 2 * IntPtr.Size, nameOffset = lengthOffset + 4, nameBytes = newPath.Length * 2;
        var info = new byte[nameOffset + nameBytes + IntPtr.Size];   // room for the terminating NUL and struct padding
        BitConverter.TryWriteBytes(info.AsSpan(lengthOffset), (uint)nameBytes);
        System.Text.Encoding.Unicode.GetBytes(newPath, 0, newPath.Length, info, nameOffset);
        if (!SetFileInformationByHandle(handle, FileRenameInfo, info, info.Length)) throw new Win32Exception(Marshal.GetLastWin32Error(), $"Could not rename a folder to {newPath}");
    }

    /// <summary>Creates a folder that has <paramref name="securityDescriptor"/> from the start; false if something is already there.</summary>
    public static bool CreateDirectory(string path, byte[] securityDescriptor)
    {
        var pin = GCHandle.Alloc(securityDescriptor, GCHandleType.Pinned);
        try
        {
            var security = new SecurityAttributes { Length = Marshal.SizeOf<SecurityAttributes>(), SecurityDescriptor = pin.AddrOfPinnedObject() };
            if (CreateDirectoryNative(path, ref security)) return true;
            int error = Marshal.GetLastWin32Error();
            if (error == ErrorAlreadyExists) return false;
            throw new Win32Exception(error, $"Could not create {path}");
        }
        finally { pin.Free(); }
    }
}

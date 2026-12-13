using System.IO.Pipes;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Aevora.Tray;

/// <summary>
/// Checks that the other end of the pipe is the Aevora service, not a program a child started under the same pipe
/// name: the server process must be the AevoraAgent service's process, or run &lt;InstallDir&gt;\Agent\Aevora.Agent.exe.
/// </summary>
internal static class ServerCheck
{
    /// <summary>Must match AgentHost.ServiceName.</summary>
    private const string ServiceName = "AevoraAgent";
    private const uint ProcessQueryLimitedInformation = 0x1000;
    private const uint ScManagerConnect = 0x0001;
    private const uint ServiceQueryStatus = 0x0004;
    private const int ScStatusProcessInfo = 0;

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetNamedPipeServerProcessId(SafePipeHandle pipe, out uint processId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint access, bool inherit, uint pid);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr handle);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "QueryFullProcessImageNameW")]
    private static extern bool QueryFullProcessImageName(IntPtr process, int flags, [Out] char[] buffer, ref int size);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "OpenSCManagerW")]
    private static extern IntPtr OpenSCManager(string? machine, string? database, uint access);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "OpenServiceW")]
    private static extern IntPtr OpenService(IntPtr scm, string name, uint access);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool QueryServiceStatusEx(IntPtr service, int infoLevel, [Out] byte[] buffer, int size, out int needed);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool CloseServiceHandle(IntPtr handle);

    public static bool IsAevoraService(NamedPipeClientStream pipe)
    {
        if (!GetNamedPipeServerProcessId(pipe.SafePipeHandle, out uint pid) || pid == 0) return false;
        if (ServicePid() == pid) return true;
        var installDir = Path.GetDirectoryName(Path.TrimEndingDirectorySeparator(AppContext.BaseDirectory));
        if (installDir is null || ImagePath(pid) is not { } image) return false;
        return string.Equals(Path.GetFullPath(image), Path.Combine(installDir, "Agent", "Aevora.Agent.exe"), StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>The running service's process id from the Service Control Manager, or null.</summary>
    private static uint? ServicePid()
    {
        IntPtr scm = OpenSCManager(null, null, ScManagerConnect);
        if (scm == IntPtr.Zero) return null;
        try
        {
            IntPtr service = OpenService(scm, ServiceName, ServiceQueryStatus);
            if (service == IntPtr.Zero) return null;
            try
            {
                var buffer = new byte[36];   // SERVICE_STATUS_PROCESS: nine DWORDs, dwProcessId at offset 28
                return QueryServiceStatusEx(service, ScStatusProcessInfo, buffer, buffer.Length, out _) ? BitConverter.ToUInt32(buffer, 28) : null;
            }
            finally { CloseServiceHandle(service); }
        }
        finally { CloseServiceHandle(scm); }
    }

    private static string? ImagePath(uint pid)
    {
        IntPtr h = OpenProcess(ProcessQueryLimitedInformation, false, pid);
        if (h == IntPtr.Zero) return null;
        try
        {
            var buffer = new char[1024];
            int size = buffer.Length;
            return QueryFullProcessImageName(h, 0, buffer, ref size) ? new string(buffer, 0, size) : null;
        }
        finally { CloseHandle(h); }
    }
}

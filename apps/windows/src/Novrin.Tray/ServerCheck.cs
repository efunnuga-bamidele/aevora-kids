using System.IO.Pipes;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Novrin.Tray;

/// <summary>
/// Checks that the other end of the pipe is the Novrin service, not a program a child started under the same pipe
/// name: the server process must be the running NovrinAgent service's process, as the Service Control Manager reports it.
/// (Not the image path: a child can start a copy of Novrin.Agent.exe as a console program and create the pipe first.)
/// </summary>
internal static class ServerCheck
{
    /// <summary>Must match AgentHost.ServiceName.</summary>
    private const string ServiceName = "NovrinAgent";
    private const uint ScManagerConnect = 0x0001;
    private const uint ServiceQueryStatus = 0x0004;
    private const int ScStatusProcessInfo = 0;

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetNamedPipeServerProcessId(SafePipeHandle pipe, out uint processId);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "OpenSCManagerW")]
    private static extern IntPtr OpenSCManager(string? machine, string? database, uint access);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "OpenServiceW")]
    private static extern IntPtr OpenService(IntPtr scm, string name, uint access);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool QueryServiceStatusEx(IntPtr service, int infoLevel, [Out] byte[] buffer, int size, out int needed);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool CloseServiceHandle(IntPtr handle);

    public static bool IsNovrinService(NamedPipeClientStream pipe)
    {
        if (!GetNamedPipeServerProcessId(pipe.SafePipeHandle, out uint pid) || pid == 0) return false;
        return ServicePid() == pid;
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
}

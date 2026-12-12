using System.Diagnostics;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using Aevora.Agent.Core;

namespace Aevora.Tray;

/// <summary>Talks to the Aevora service over \\.\pipe\AevoraAgent.</summary>
internal static class AgentClient
{
    public static async Task<PipeResponse?> SendAsync(PipeRequest request)
    {
        try
        {
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var pipe = new NamedPipeClientStream(".", PipeProtocol.PipeName, PipeDirection.InOut, PipeOptions.Asynchronous);
            await pipe.ConnectAsync(2000, cts.Token);
            await PipeProtocol.WriteAsync(pipe, request, cts.Token);
            return await PipeProtocol.ReadAsync<PipeResponse>(pipe, cts.Token);
        }
        catch (Exception ex) when (ex is IOException or TimeoutException or OperationCanceledException or UnauthorizedAccessException)
        {
            return null;
        }
    }
}

internal static class Foreground
{
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);

    public static string? ProcessName()
    {
        var hwnd = GetForegroundWindow();
        if (hwnd == IntPtr.Zero) return null;
        GetWindowThreadProcessId(hwnd, out uint pid);
        try { using var p = Process.GetProcessById((int)pid); return p.ProcessName; }
        catch (ArgumentException) { return null; }
    }
}

internal sealed class TrayContext : ApplicationContext
{
    private readonly NotifyIcon _icon;
    private readonly MainForm _form = new();
    private readonly System.Windows.Forms.Timer _timer = new() { Interval = 5000 };

    public TrayContext()
    {
        var menu = new ContextMenuStrip();
        menu.Items.Add("Open Aevora", null, (_, _) => ShowForm());
        _icon = new NotifyIcon { Icon = SystemIcons.Information, Text = "Aevora Kids", ContextMenuStrip = menu, Visible = true };
        _icon.DoubleClick += (_, _) => ShowForm();
        _timer.Tick += async (_, _) => await RefreshAsync();
        _timer.Start();
        _ = RefreshAsync();
    }

    private void ShowForm()
    {
        _form.Show();
        _form.Activate();
    }

    /// <summary>Reports the foreground app (for fun-time counting) and refreshes the balance.</summary>
    private async Task RefreshAsync()
    {
        if (Foreground.ProcessName() is { } name) await AgentClient.SendAsync(new PipeRequest("foreground", Process: name));
        var response = await AgentClient.SendAsync(new PipeRequest("status"));
        _form.ShowStatus(response?.Status);
        var text = response?.Status is { } s ? $"Aevora Kids: {s.Balance} min fun time" : "Aevora Kids: service not reachable";
        _icon.Text = text.Length > 63 ? text[..63] : text;
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _timer.Dispose();
            _icon.Dispose();
            _form.Dispose();
        }
        base.Dispose(disposing);
    }
}

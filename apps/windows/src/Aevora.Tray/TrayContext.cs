using System.IO.Pipes;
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

    /// <summary>Refreshes the balance.</summary>
    private async Task RefreshAsync()
    {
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

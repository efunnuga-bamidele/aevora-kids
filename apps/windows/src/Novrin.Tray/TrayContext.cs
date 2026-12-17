using System.IO.Pipes;
using Novrin.Agent.Core;

namespace Novrin.Tray;

/// <summary>Talks to the Novrin service over \\.\pipe\NovrinAgent.</summary>
internal static class AgentClient
{
    /// <summary>Error returned without contacting the server when it is not the Novrin service.</summary>
    public const string NotVerified = "not_verified";

    public static async Task<PipeResponse?> SendAsync(PipeRequest request)
    {
        try
        {
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var pipe = new NamedPipeClientStream(".", PipeProtocol.PipeName, PipeDirection.InOut, PipeOptions.Asynchronous);
            await pipe.ConnectAsync(2000, cts.Token);
            // Never send anything (above all the parent's unlock code) to a pipe server that is not the Novrin service.
            if (!ServerCheck.IsNovrinService(pipe)) return new PipeResponse(false, NotVerified);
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
    private LockForm _lock;
    private readonly Icon _appIcon;
    /// <summary>Whether the last status said locked; Windows itself is locked once on each change to locked.</summary>
    private bool _locked;
    private readonly System.Windows.Forms.Timer _timer = new() { Interval = 5000 };
    /// <summary>A status request is on its way; another refresh meanwhile only sets <see cref="_refreshAgain"/>.</summary>
    private bool _refreshing;
    private bool _refreshAgain;

    public TrayContext()
    {
        var menu = new ContextMenuStrip();
        menu.Items.Add("Open Novrin", null, (_, _) => ShowForm());
        var appIcon = _appIcon = LoadAppIcon();
        _form.Icon = appIcon;
        _icon = new NotifyIcon { Icon = appIcon, Text = "Novrin Kids", ContextMenuStrip = menu, Visible = true };
        _icon.DoubleClick += (_, _) => ShowForm();
        _lock = NewLockForm();
        _timer.Tick += async (_, _) => await RefreshAsync();
        _timer.Start();
        _ = RefreshAsync();
    }

    /// <summary>The Novrin Kids icon embedded in this exe; the generic Windows one if it is somehow missing.</summary>
    private static Icon LoadAppIcon()
    {
        using var stream = typeof(TrayContext).Assembly.GetManifestResourceStream("Novrin.Tray.novrin-kids.ico");
        return stream is null ? SystemIcons.Information : new Icon(stream);
    }

    private LockForm NewLockForm()
    {
        var form = new LockForm { Icon = _appIcon };
        form.Unlocked += async () => await RefreshAsync();
        return form;
    }

    private void ShowForm()
    {
        _form.Show();
        _form.Activate();
    }

    /// <summary>
    /// Refreshes the balance and the lock screen. Requests never overlap, so an older "locked" answer cannot land after a
    /// newer "open" one; a refresh asked for meanwhile runs once the current one is done.
    /// </summary>
    private async Task RefreshAsync()
    {
        if (_refreshing) { _refreshAgain = true; return; }
        _refreshing = true;
        try
        {
            do
            {
                _refreshAgain = false;
                await RefreshOnceAsync();
            } while (_refreshAgain);
        }
        finally
        {
            _refreshing = false;
        }
    }

    private async Task RefreshOnceAsync()
    {
        var response = await AgentClient.SendAsync(new PipeRequest("status"));
        _form.ShowStatus(response?.Status);
        UpdateLock(response?.Status);
        var text = response switch
        {
            { Status: { } s } => $"Novrin Kids: {s.Balance} min fun time",
            { Error: AgentClient.NotVerified } => "Novrin Kids: Novrin service not verified",
            _ => "Novrin Kids: service not reachable",
        };
        _icon.Text = text.Length > 63 ? text[..63] : text;
    }

    /// <summary>
    /// Shows the lock screen while the service says locked, and locks Windows when it becomes locked. With no answer
    /// (service not reachable or not verified) whatever is shown stays as it is.
    /// </summary>
    private void UpdateLock(AgentStatus? s)
    {
        if (s is null) return;
        if (s.Locked)
        {
            // Closed anyway (only Windows shutting down or the tray exiting can close it, but never rely on that).
            if (_lock.IsDisposed) _lock = NewLockForm();
            _form.Hide();
            _lock.ShowLocked(s);
            if (!_locked) LockForm.LockWindows();
            _locked = true;
        }
        else
        {
            if (!_lock.IsDisposed) _lock.Hide();
            _locked = false;
        }
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _timer.Dispose();
            _icon.Dispose();
            _form.Dispose();
            _lock.Dispose();
        }
        base.Dispose(disposing);
    }
}

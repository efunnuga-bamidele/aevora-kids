using System.Runtime.InteropServices;
using Novrin.Agent.Core;

namespace Novrin.Tray;

/// <summary>
/// The bedtime / parent-lock screen: borderless, top-most and covering every monitor, shown in the child's session while
/// the service's status says <see cref="AgentStatus.Locked"/>. The child cannot dismiss it: Alt+F4 and Esc do nothing
/// and a close request is refused; it hides only when the service says the laptop is unlocked (bedtime over, the parent's
/// "unlock", or the parent's offline code typed here). Ending the tray process does not unlock anything either: while
/// locked the service itself closes every program except always-allowed ones in the child's session, whatever this
/// window does.
/// </summary>
internal sealed class LockForm : Form
{
    private static readonly Color Background = Color.FromArgb(28, 36, 72);

    private readonly Label _title = new() { AutoSize = true, ForeColor = Color.White, Font = new Font(SystemFonts.DefaultFont.FontFamily, 32, FontStyle.Bold) };
    private readonly Label _detail = new() { AutoSize = true, ForeColor = Color.White, Font = new Font(SystemFonts.DefaultFont.FontFamily, 16), MaximumSize = new Size(760, 0) };
    private readonly TextBox _code = new() { MaxLength = 6, Width = 140, Font = new Font(SystemFonts.DefaultFont.FontFamily, 18) };
    private readonly Label _message = new() { AutoSize = true, ForeColor = Color.White, Font = new Font(SystemFonts.DefaultFont.FontFamily, 12), MaximumSize = new Size(760, 0) };
    private readonly FlowLayoutPanel _layout = new() { FlowDirection = FlowDirection.TopDown, AutoSize = true, WrapContents = false, BackColor = Background };

    /// <summary>Raised after the parent's code was accepted, so the tray asks for status at once.</summary>
    public event Action? Unlocked;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool LockWorkStation();

    public LockForm()
    {
        Text = "Novrin Kids";
        FormBorderStyle = FormBorderStyle.None;
        StartPosition = FormStartPosition.Manual;
        ShowInTaskbar = false;
        ControlBox = false;
        TopMost = true;
        KeyPreview = true;
        BackColor = Background;
        Bounds = SystemInformation.VirtualScreen;

        var unlock = new Button { Text = "Unlock", AutoSize = true, BackColor = Color.White, ForeColor = Color.Black, Font = new Font(SystemFonts.DefaultFont.FontFamily, 14) };
        unlock.Click += async (_, _) => await UnlockAsync();
        AcceptButton = unlock;

        var row = new FlowLayoutPanel { AutoSize = true, WrapContents = false, BackColor = Background };
        row.Controls.Add(_code);
        row.Controls.Add(unlock);
        _layout.Controls.Add(_title);
        _layout.Controls.Add(_detail);
        _layout.Controls.Add(new Label { Text = "Parent unlock code (6 digits)", AutoSize = true, ForeColor = Color.White, Font = new Font(SystemFonts.DefaultFont.FontFamily, 12), Margin = new Padding(0, 36, 0, 4) });
        _layout.Controls.Add(row);
        _layout.Controls.Add(_message);
        Controls.Add(_layout);
        _layout.SizeChanged += (_, _) => Center();
        Resize += (_, _) => Center();
    }

    /// <summary>Locks Windows itself (the child signs in again to see this screen).</summary>
    public static void LockWindows() => LockWorkStation();

    /// <summary>Shows (or keeps showing) the lock screen for <paramref name="s"/> on top of everything.</summary>
    public void ShowLocked(AgentStatus s)
    {
        bool parent = s.LockReason == LockDecision.ParentLock;
        _title.Text = parent ? "This laptop is locked" : "It's bedtime";
        _detail.Text = (parent, s.LockUntil) switch
        {
            (true, _) => "Your parent has locked this laptop for now. Novrin will unlock it when your parent says so.",
            (false, { } until) => $"Time to rest. Novrin will unlock at {until.ToLocalTime():HH:mm}.",
            _ => "Time to rest. Novrin will unlock when your parent turns bedtime off.",
        };
        Bounds = SystemInformation.VirtualScreen;
        WindowState = FormWindowState.Normal;
        if (!Visible)
        {
            _message.Text = "";
            Show();
        }
        TopMost = true;
        BringToFront();
        Activate();
        Center();
    }

    /// <summary>Centres the text on the main monitor.</summary>
    private void Center()
    {
        var screen = Screen.PrimaryScreen?.Bounds ?? Bounds;
        _layout.Location = new Point(screen.Left - Bounds.Left + Math.Max(0, (screen.Width - _layout.Width) / 2),
            screen.Top - Bounds.Top + Math.Max(0, (screen.Height - _layout.Height) / 2));
    }

    /// <summary>Alt+F4 and Esc do nothing.</summary>
    protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
    {
        if (keyData == (Keys.Alt | Keys.F4) || keyData == Keys.Escape) return true;
        return base.ProcessCmdKey(ref msg, keyData);
    }

    /// <summary>
    /// The child cannot close it (Alt+F4, Task Manager's "End task", taskkill without /f, or anything else); only Windows
    /// shutting down or the tray itself exiting can. If the tray process itself is ended, the service starts it again in
    /// the child's session (TrayGuardianWorker), and the lock screen comes back.
    /// </summary>
    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (e.CloseReason is not (CloseReason.WindowsShutDown or CloseReason.ApplicationExitCall)) { e.Cancel = true; return; }
        base.OnFormClosing(e);
    }

    private async Task UnlockAsync()
    {
        var r = await AgentClient.SendAsync(new PipeRequest("unlock", Code: _code.Text.Trim()));
        _code.Clear();
        _message.Text = r switch
        {
            { Ok: true, OverrideUntil: { } u } => $"Unlocked until {u.ToLocalTime():HH:mm}.",
            { Error: "locked_out", LockedUntil: { } u } => $"Too many wrong codes. Try again after {u.ToLocalTime():HH:mm}.",
            { Error: "not_enrolled" } => "Offline unlock is not set up on this laptop.",
            { Error: AgentClient.NotVerified } => "Novrin service not verified",
            null => "The Novrin service is not reachable.",
            _ => "That code is not right.",
        };
        if (r is { Ok: true }) Unlocked?.Invoke();
    }
}

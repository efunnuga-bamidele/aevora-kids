using Aevora.Agent.Core;

namespace Aevora.Tray;

/// <summary>Balance, today's plan (placeholder), "Ask for more time" and the parent's offline unlock code.</summary>
internal sealed class MainForm : Form
{
    private readonly Label _balance = new() { AutoSize = true, Font = new Font(SystemFonts.DefaultFont.FontFamily, 14, FontStyle.Bold) };
    private readonly Label _mode = new() { AutoSize = true };
    private readonly Label _plan = new() { AutoSize = true, MaximumSize = new Size(360, 0) };
    private readonly NumericUpDown _minutes = new() { Minimum = 5, Maximum = 120, Increment = 5, Value = 30, Width = 70 };
    private readonly TextBox _code = new() { MaxLength = 6, Width = 90 };
    private readonly Label _message = new() { AutoSize = true, MaximumSize = new Size(360, 0) };

    public MainForm()
    {
        Text = "Aevora Kids";
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Padding = new Padding(12);

        var ask = new Button { Text = "Ask for more time", AutoSize = true };
        ask.Click += async (_, _) => await AskAsync();
        var unlock = new Button { Text = "Unlock", AutoSize = true };
        unlock.Click += async (_, _) => await UnlockAsync();

        var layout = new FlowLayoutPanel { FlowDirection = FlowDirection.TopDown, AutoSize = true, WrapContents = false, Dock = DockStyle.Fill };
        layout.Controls.Add(_balance);
        layout.Controls.Add(_mode);
        layout.Controls.Add(new Label { Text = "Today's plan", AutoSize = true, Font = new Font(SystemFonts.DefaultFont, FontStyle.Bold), Margin = new Padding(0, 12, 0, 0) });
        layout.Controls.Add(_plan);
        layout.Controls.Add(Row(new Label { Text = "Minutes:", AutoSize = true, Anchor = AnchorStyles.Left }, _minutes, ask));
        layout.Controls.Add(new Label { Text = "Parent unlock code (6 digits)", AutoSize = true, Margin = new Padding(0, 12, 0, 0) });
        layout.Controls.Add(Row(_code, unlock));
        layout.Controls.Add(_message);
        Controls.Add(layout);
        ShowStatus(null);
    }

    private static FlowLayoutPanel Row(params Control[] controls)
    {
        var row = new FlowLayoutPanel { AutoSize = true, WrapContents = false };
        row.Controls.AddRange(controls);
        return row;
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (e.CloseReason == CloseReason.UserClosing) { e.Cancel = true; Hide(); return; }
        base.OnFormClosing(e);
    }

    public void ShowStatus(AgentStatus? s)
    {
        if (s is null)
        {
            _balance.Text = "Fun time: --";
            _mode.Text = "The Aevora service is not reachable.";
            _plan.Text = "";
            return;
        }
        _balance.Text = $"Fun time left: {s.Balance} min";
        var over = s.OverrideUntil is { } u ? $"  Parent unlock until {u.ToLocalTime():HH:mm}." : "";
        _mode.Text = $"Mode: {s.Mode}. Used today: {s.UsedToday} of {s.DailyCap} min.{over}";
        _plan.Text = s.PlanToday;
    }

    private async Task AskAsync()
    {
        var r = await AgentClient.SendAsync(new PipeRequest("ask_more_time", Minutes: (int)_minutes.Value));
        _message.Text = r switch
        {
            { Ok: true } => "Request saved. Your parent will see it.",
            { Error: "too_many_requests" } => "You already have many requests waiting.",
            { Error: AgentClient.NotVerified } => "Aevora service not verified",
            null => "The Aevora service is not reachable.",
            _ => "The request could not be saved.",
        };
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
            { Error: AgentClient.NotVerified } => "Aevora service not verified",
            null => "The Aevora service is not reachable.",
            _ => "That code is not right.",
        };
    }
}

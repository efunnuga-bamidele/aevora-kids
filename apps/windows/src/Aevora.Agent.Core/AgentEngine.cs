using System.Globalization;
using Aevora.Rules;

namespace Aevora.Agent.Core;

public sealed record LedgerEntry(DateTimeOffset At, string Kind, int Minutes, string Reason);

/// <summary>Local fun-time ledger, persisted as ledger.json.</summary>
public sealed class FunLedger
{
    public string Day { get; set; } = "";
    public int Balance { get; set; }
    public int UsedToday { get; set; }
    // TODO(slice: supabase-sync): upload entries to the server ledger, merge earned/bonus entries, prune uploaded ones.
    public List<LedgerEntry> Entries { get; set; } = [];
}

public sealed record TimeRequest(DateTimeOffset At, int Minutes, string? Note);

public sealed record AgentEvent(DateTimeOffset At, string Kind, string Detail);

/// <summary>Persistence for the engine; the agent writes JSON files under %ProgramData%\Aevora.</summary>
public interface IAgentStore
{
    void SaveLedger(FunLedger ledger);
    void SaveRequests(IReadOnlyList<TimeRequest> requests);
    void AppendEvent(AgentEvent e);
}

/// <summary>All agent decisions that do not need Windows APIs. Thread-safe.</summary>
public sealed class AgentEngine
{
    public const int MaxPendingRequests = 20;
    /// <summary>A tray foreground report older than this is ignored and the agent fails closed.</summary>
    public static readonly TimeSpan ForegroundReportMaxAge = TimeSpan.FromSeconds(30);

    private readonly object _lock = new();
    private readonly IAgentStore _store;
    private readonly TimeZoneInfo _zone;
    private readonly byte[]? _totpSecret;
    private readonly UnlockGuard _guard = new();
    private readonly List<TimeRequest> _requests;
    private AgentRules _rules;
    private DateTimeOffset? _overrideUntil;
    private (string Name, DateTimeOffset At)? _foreground;
    private double _funSeconds;

    public FunLedger Ledger { get; }

    public AgentEngine(AgentRules rules, FunLedger ledger, IReadOnlyList<TimeRequest> requests, byte[]? totpSecret, IAgentStore store, TimeZoneInfo zone)
    {
        _rules = rules;
        Ledger = ledger;
        _requests = requests.ToList();
        _totpSecret = totpSecret;
        _store = store;
        _zone = zone;
    }

    public AgentRules Rules { get { lock (_lock) return _rules; } set { lock (_lock) _rules = value; } }

    private DateTime Local(DateTimeOffset now) => TimeZoneInfo.ConvertTime(now, _zone).DateTime;

    public bool OverrideActive(DateTimeOffset now) { lock (_lock) return _overrideUntil is { } u && now < u; }

    /// <summary>At the first tick of a new local day: remove balance above the rollover cap and reset today's use.</summary>
    public void RollDay(DateTimeOffset now)
    {
        lock (_lock)
        {
            string today = Local(now).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
            if (Ledger.Day == today) return;
            if (Ledger.Day.Length > 0)
            {
                int expired = Rewards.RolloverExpired(Ledger.Balance, _rules.Fun.RolloverCap);
                if (expired > 0)
                {
                    Ledger.Balance -= expired;
                    Ledger.Entries.Add(new(now, "spend", expired, "rollover_expired"));
                }
            }
            Ledger.Day = today;
            Ledger.UsedToday = 0;
            _store.SaveLedger(Ledger);
        }
    }

    public ScheduleMode Mode(DateTimeOffset now) { lock (_lock) return _rules.ModeAt(Local(now)); }

    /// <summary>Fun apps may run: parent override, or free mode with a minute left to spend under the shared spend rule.</summary>
    public bool FunAllowed(DateTimeOffset now)
    {
        lock (_lock)
        {
            if (_overrideUntil is { } u && now < u) return true;
            var local = Local(now);
            if (_rules.ModeAt(local) != ScheduleMode.Free) return false;
            return Rewards.SpendAllowed(Ledger.UsedToday, _rules.DailyCap(local), 1, Ledger.Balance, bedtime: false) > 0;
        }
    }

    /// <summary>
    /// Is a fun app in the foreground of the active child session? Uses the tray's report when fresh; without one
    /// (tray closed or killed) any running fun app counts.
    /// </summary>
    public bool FunInForeground(DateTimeOffset now, IReadOnlyCollection<string> funAppsInActiveSession)
    {
        lock (_lock)
        {
            if (funAppsInActiveSession.Count == 0) return false;
            if (_foreground is { } f && now - f.At <= ForegroundReportMaxAge)
            {
                var name = AgentRules.NormaliseExe(f.Name);
                return funAppsInActiveSession.Any(a => AgentRules.NormaliseExe(a) == name);
            }
            return true;
        }
    }

    /// <summary>Adds foreground seconds; every full minute spends one fun minute (none during a parent override).</summary>
    public void AccountFun(DateTimeOffset now, bool funInForeground, TimeSpan elapsed)
    {
        lock (_lock)
        {
            if (!funInForeground || (_overrideUntil is { } u && now < u)) return;
            _funSeconds += elapsed.TotalSeconds;
            while (_funSeconds >= 60)
            {
                _funSeconds -= 60;
                var local = Local(now);
                bool bedtime = _rules.ModeAt(local) == ScheduleMode.Bedtime;
                int spent = Rewards.SpendAllowed(Ledger.UsedToday, _rules.DailyCap(local), 1, Ledger.Balance, bedtime);
                if (spent == 0) { _funSeconds = 0; break; }
                Ledger.Balance -= spent;
                Ledger.UsedToday += spent;
                Ledger.Entries.Add(new(now, "spend", spent, "fun_time"));
                _store.SaveLedger(Ledger);
            }
        }
    }

    public void RecordEvent(AgentEvent e) => _store.AppendEvent(e);

    public AgentStatus Status(DateTimeOffset now)
    {
        bool fun = FunAllowed(now);
        lock (_lock)
        {
            var local = Local(now);
            DateTimeOffset? ov = _overrideUntil is { } u && now < u ? u : null;
            // TODO(slice: learning-plan): today's plan comes from the synced daily plan.
            return new(Ledger.Balance, Ledger.UsedToday, _rules.DailyCap(local), _rules.ModeAt(local).ToString().ToLowerInvariant(), fun, ov, "Today's plan will appear here.");
        }
    }

    public PipeResponse Handle(PipeRequest? req, DateTimeOffset now)
    {
        switch (req?.Type)
        {
            case "status":
                return new(true, Status: Status(now));

            case "foreground" when !string.IsNullOrWhiteSpace(req.Process):
                lock (_lock) _foreground = (req.Process!, now);
                return new(true);

            case "ask_more_time" when req.Minutes is >= 1 and <= 240:
                lock (_lock)
                {
                    if (_requests.Count >= MaxPendingRequests) return new(false, "too_many_requests");
                    var note = req.Note is { Length: > 200 } n ? n[..200] : req.Note;
                    _requests.Add(new(now, req.Minutes.Value, note));
                    // TODO(slice: supabase-sync): send pending requests to the parent app and clear them when answered.
                    _store.SaveRequests(_requests);
                }
                return new(true);

            case "unlock":
                return Unlock(req.Code ?? "", now);

            default:
                return new(false, "bad_request");
        }
    }

    private PipeResponse Unlock(string code, DateTimeOffset now)
    {
        if (_totpSecret is null) return new(false, "not_enrolled");
        lock (_lock)
        {
            var result = _guard.Attempt(now, () => code.Length == 6 && Codes.AcceptTotp(_totpSecret, now.ToUnixTimeSeconds(), code));
            if (result.TamperRaised)
            {
                _store.AppendEvent(new(now, "tamper", $"{UnlockGuard.MaxFailures} wrong unlock codes; codes refused until {result.LockedUntil:O}"));
            }
            switch (result.Outcome)
            {
                case UnlockOutcome.Accepted:
                    _overrideUntil = now + TimeSpan.FromMinutes(_rules.OfflineUnlockMinutes);
                    _store.AppendEvent(new(now, "offline_unlock", $"parent override until {_overrideUntil:O}"));
                    return new(true, OverrideUntil: _overrideUntil);
                case UnlockOutcome.LockedOut:
                    return new(false, "locked_out", LockedUntil: result.LockedUntil);
                default:
                    return new(false, "wrong_code");
            }
        }
    }
}

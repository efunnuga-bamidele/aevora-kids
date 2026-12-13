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

/// <summary>
/// Persistence for the engine; the agent writes JSON files under %ProgramData%\Aevora. Saves may throw (for example
/// <see cref="IOException"/> while a child holds a file open); the engine reports the error through
/// <see cref="AgentEngine.StoreError"/>, keeps its state in memory and retries on the next call.
/// </summary>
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
    /// <summary>Events kept in memory while the store cannot be written; the oldest are dropped beyond this.</summary>
    public const int MaxQueuedEvents = JsonAgentStore.MaxEvents;
    /// <summary>How often the agent calls <see cref="Tick"/>.</summary>
    public static readonly TimeSpan TickInterval = TimeSpan.FromSeconds(2);
    /// <summary>Longest gap between ticks that is charged as fun time; a longer gap means the PC was asleep or hibernating.</summary>
    public static readonly TimeSpan MaxChargedElapsed = TickInterval * 2;

    private readonly object _lock = new();
    private readonly IAgentStore _store;
    private readonly CachingExeInfo _exeInfo;
    private readonly byte[]? _totpSecret;
    private readonly UnlockGuard _guard;
    private readonly List<TimeRequest> _requests;
    private AgentRules _rules;
    private DateTimeOffset? _overrideUntil;
    private double _funSeconds;
    private bool _ledgerDirty;
    private bool _requestsDirty;
    private readonly Queue<AgentEvent> _pendingEvents = new();
    private readonly HashSet<string> _reportedStoreErrors = [];

    public FunLedger Ledger { get; }

    /// <param name="exeInfo">Reads version-resource names from executables; defaults to reading them from disk.</param>
    public AgentEngine(AgentRules rules, FunLedger ledger, IReadOnlyList<TimeRequest> requests, byte[]? totpSecret, IAgentStore store, IExeInfo? exeInfo = null)
    {
        _rules = rules;
        Ledger = ledger;
        _requests = requests.ToList();
        _totpSecret = totpSecret;
        _store = store;
        // A store that also keeps unlock state (JsonAgentStore) makes lockouts and used codes survive a restart.
        _guard = new UnlockGuard(store as IUnlockStore);
        _exeInfo = new CachingExeInfo(exeInfo ?? FileVersionExeInfo.Instance);
    }

    /// <summary>
    /// Raised (under the engine's lock) when saving state fails; the state is kept and saved again on the next call.
    /// A failure with the same type and message is raised once until every save succeeds again.
    /// </summary>
    public event Action<Exception>? StoreError;

    public AgentRules Rules { get { lock (_lock) return _rules; } set { lock (_lock) _rules = value; } }

    /// <summary>Wall-clock time in the rules' time zone, never the PC's own (a child can change that). Caller holds the lock.</summary>
    private DateTime Local(DateTimeOffset now) => TimeZoneInfo.ConvertTime(now, _rules.Zone).DateTime;

    public bool OverrideActive(DateTimeOffset now) { lock (_lock) return _overrideUntil is { } u && now < u; }

    /// <summary>At the first tick of a new local day: remove balance above the rollover cap and reset today's use.</summary>
    public void RollDay(DateTimeOffset now)
    {
        lock (_lock)
        {
            RollDayCore(now);
            Flush();
        }
    }

    private void RollDayCore(DateTimeOffset now)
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
        _ledgerDirty = true;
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

    /// <summary>Uses this PC's Program Files and install folders.</summary>
    public ProcessAction[] Tick(DateTimeOffset now, TimeSpan elapsed, IReadOnlyList<ProcessInfo> processes, int selfPid, string windowsDir)
        => Tick(now, elapsed, processes, selfPid, SystemPaths.ForThisMachine(windowsDir));

    /// <summary>
    /// One agent tick: roll the day, spend fun time while any process that would be closed as fun runs in any child
    /// session (the same <see cref="ProcessPolicy.Classify"/> decision as closing: renamed games and unlisted programs
    /// in user-writable folders count), then decide every process. Returns one action per process, in the same order.
    /// Save failures never stop the returned kills: state stays in memory and is saved on a later tick.
    /// </summary>
    public ProcessAction[] Tick(DateTimeOffset now, TimeSpan elapsed, IReadOnlyList<ProcessInfo> processes, int selfPid, SystemPaths paths)
    {
        lock (_lock)
        {
            RollDayCore(now);
            var categories = new AppCategory?[processes.Count];
            for (int i = 0; i < processes.Count; i++)
                categories[i] = ProcessPolicy.Classify(processes[i], _rules, selfPid, paths, _exeInfo);
            AccountFunCore(now, categories.Any(c => c == AppCategory.Fun), elapsed);
            bool funAllowed = FunAllowed(now);
            var actions = new ProcessAction[processes.Count];
            for (int i = 0; i < processes.Count; i++)
                actions[i] = ProcessPolicy.Decide(categories[i], funAllowed);
            Flush();
            return actions;
        }
    }

    /// <summary>
    /// Adds fun-app seconds (at most <see cref="MaxChargedElapsed"/> per call, so sleep is not charged); every full
    /// minute spends one fun minute (none during a parent override).
    /// </summary>
    public void AccountFun(DateTimeOffset now, bool funRunning, TimeSpan elapsed)
    {
        lock (_lock)
        {
            AccountFunCore(now, funRunning, elapsed);
            Flush();
        }
    }

    private void AccountFunCore(DateTimeOffset now, bool funRunning, TimeSpan elapsed)
    {
        if (!funRunning || (_overrideUntil is { } u && now < u)) return;
        if (elapsed > MaxChargedElapsed) elapsed = MaxChargedElapsed;
        if (elapsed < TimeSpan.Zero) elapsed = TimeSpan.Zero;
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
            _ledgerDirty = true;
        }
    }

    private void QueueEvent(AgentEvent e)
    {
        _pendingEvents.Enqueue(e);
        while (_pendingEvents.Count > MaxQueuedEvents) _pendingEvents.Dequeue();
    }

    /// <summary>
    /// Saves whatever changed. Any store exception is reported and swallowed, keeping that state pending for the next
    /// call, so a broken store can never stop <see cref="Tick"/> from returning its kills. Caller holds the lock.
    /// </summary>
    private void Flush()
    {
        bool failed = false;
        try
        {
            if (_ledgerDirty) { _store.SaveLedger(Ledger); _ledgerDirty = false; }
        }
        catch (Exception ex) { failed = true; ReportStoreError(ex); }
        try
        {
            if (_requestsDirty) { _store.SaveRequests(_requests); _requestsDirty = false; }
        }
        catch (Exception ex) { failed = true; ReportStoreError(ex); }
        try
        {
            while (_pendingEvents.Count > 0)
            {
                _store.AppendEvent(_pendingEvents.Peek());
                _pendingEvents.Dequeue();
            }
        }
        catch (Exception ex) { failed = true; ReportStoreError(ex); }
        if (!failed) _reportedStoreErrors.Clear();
    }

    private void ReportStoreError(Exception ex)
    {
        if (!_reportedStoreErrors.Add(ex.GetType().FullName + ": " + ex.Message)) return;
        try { StoreError?.Invoke(ex); }
        catch (Exception) { }   // a failing logger must not stop enforcement either
    }

    public void RecordEvent(AgentEvent e)
    {
        lock (_lock)
        {
            QueueEvent(e);
            Flush();
        }
    }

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

            case "foreground":
                // Accepted for older trays but ignored: any user can send it, so it must not affect fun-time spending.
                return new(true);

            case "ask_more_time" when req.Minutes is >= 1 and <= 240:
                lock (_lock)
                {
                    if (_requests.Count >= MaxPendingRequests) return new(false, "too_many_requests");
                    var note = req.Note is { Length: > 200 } n ? n[..200] : req.Note;
                    _requests.Add(new(now, req.Minutes.Value, note));
                    // TODO(slice: supabase-sync): send pending requests to the parent app and clear them when answered.
                    _requestsDirty = true;
                    Flush();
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
            var result = _guard.AttemptTotp(now, _totpSecret, code);
            if (result.TamperRaised)
            {
                QueueEvent(new(now, "tamper", $"{UnlockGuard.MaxFailures} wrong unlock codes; codes refused until {result.LockedUntil:O}"));
                Flush();
            }
            switch (result.Outcome)
            {
                case UnlockOutcome.Accepted:
                    _overrideUntil = now + TimeSpan.FromMinutes(_rules.OfflineUnlockMinutes);
                    QueueEvent(new(now, "offline_unlock", $"parent override until {_overrideUntil:O}"));
                    Flush();
                    return new(true, OverrideUntil: _overrideUntil);
                case UnlockOutcome.LockedOut:
                    return new(false, "locked_out", LockedUntil: result.LockedUntil);
                default:
                    return new(false, "wrong_code");
            }
        }
    }
}

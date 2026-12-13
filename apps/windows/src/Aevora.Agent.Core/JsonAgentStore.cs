using System.Text.Json;

namespace Aevora.Agent.Core;

/// <summary>JSON files in one folder, written atomically (temp file then replace).</summary>
public sealed class JsonAgentStore(string dir) : IAgentStore, IUnlockStore, IControlStore
{
    public const int MaxEvents = 500;
    private readonly object _lock = new();

    public string LedgerPath => Path.Combine(dir, "ledger.json");
    public string RequestsPath => Path.Combine(dir, "requests.json");
    public string EventsPath => Path.Combine(dir, "events.json");
    public string UnlockPath => Path.Combine(dir, "unlock.json");
    public string ControlPath => Path.Combine(dir, "control.json");

    public T Load<T>(string path) where T : new()
    {
        try { return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllText(path), AgentRules.Json) ?? new T() : new T(); }
        catch (JsonException) { return new T(); }
    }

    public void SaveLedger(FunLedger ledger) => Write(LedgerPath, ledger);

    public void SaveRequests(IReadOnlyList<TimeRequest> requests) => Write(RequestsPath, requests);

    public UnlockState LoadUnlock() => Load<UnlockState>(UnlockPath);

    public void SaveUnlock(UnlockState state) => Write(UnlockPath, state);

    public ControlState LoadControl() => Load<ControlState>(ControlPath);

    public void SaveControl(ControlState state) => Write(ControlPath, state);

    public void AppendEvent(AgentEvent e)
    {
        lock (_lock)
        {
            var events = Load<List<AgentEvent>>(EventsPath);
            events.Add(e);
            if (events.Count > MaxEvents) events.RemoveRange(0, events.Count - MaxEvents);
            Write(EventsPath, events);
        }
    }

    private void Write<T>(string path, T value)
    {
        lock (_lock)
        {
            var tmp = path + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(value, AgentRules.Json));
            File.Move(tmp, path, overwrite: true);
        }
    }
}

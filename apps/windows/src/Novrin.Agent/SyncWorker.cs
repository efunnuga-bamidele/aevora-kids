using System.Runtime.InteropServices;
using Novrin.Agent.Core;
using Windows.Networking.Connectivity;

namespace Novrin.Agent;

/// <summary>
/// Supabase sync (DEVICE_SYNC.md section 3): a cycle at once after start, then every 60 s on an unmetered connection
/// or every 15 min on a metered one.
/// </summary>
public sealed class SyncWorker(AgentHost host, ILogger<SyncWorker> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var status = new WindowsDeviceStatus();
        // Idle connections outlive the 60 s interval, so each cycle reuses the TLS connection instead of a new handshake.
        using var handler = new SocketsHttpHandler { PooledConnectionLifetime = TimeSpan.FromMinutes(5), PooledConnectionIdleTimeout = TimeSpan.FromMinutes(5) };
        using var sync = new SyncEngine(host.Engine, new SyncFileStore(AgentHost.DataDir), handler, TimeProvider.System, status);
        sync.StoreError += ex => log.LogWarning(ex, "Could not save sync state; it stays in memory and is retried");
        SyncOutcome? last = null;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var outcome = await sync.RunCycleAsync(ct);
                if (outcome != last) log.LogInformation("Sync: {Outcome}", outcome);
                last = outcome;
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { break; }
            catch (Exception ex) { log.LogError(ex, "Sync cycle failed"); }
            try { await Task.Delay(SyncEngine.Interval(status.NetworkMetered), ct); }
            catch (OperationCanceledException) { break; }
        }
    }
}

/// <summary>Battery from GetSystemPowerStatus; metered from the WinRT internet connection profile (unmetered if unknown).</summary>
public sealed class WindowsDeviceStatus : IDeviceStatus
{
    [StructLayout(LayoutKind.Sequential)]
    private struct SystemPowerStatus
    {
        public byte ACLineStatus;
        public byte BatteryFlag;
        public byte BatteryLifePercent;
        public byte SystemStatusFlag;
        public int BatteryLifeTime;
        public int BatteryFullLifeTime;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetSystemPowerStatus(out SystemPowerStatus status);

    public int? BatteryPercent
    {
        get
        {
            if (!GetSystemPowerStatus(out var s)) return null;
            if ((s.BatteryFlag & 128) != 0 || s.BatteryLifePercent > 100) return null;   // no battery, or unknown (255)
            return s.BatteryLifePercent;
        }
    }

    public bool NetworkMetered
    {
        get
        {
            try
            {
                var cost = NetworkInformation.GetInternetConnectionProfile()?.GetConnectionCost();
                return cost is not null && (cost.NetworkCostType is NetworkCostType.Fixed or NetworkCostType.Variable || cost.Roaming || cost.OverDataLimit);
            }
            catch (Exception) { return false; }
        }
    }
}

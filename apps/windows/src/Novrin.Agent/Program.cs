using Microsoft.Extensions.Hosting.WindowsServices;
using Novrin.Agent;

// Windows service "NovrinAgent", runs as LocalSystem. Installed with restart-on-failure recovery: see docs/WINDOWS_INSTALL.md.
var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddWindowsService(o => o.ServiceName = AgentHost.ServiceName);
// Replaces the lifetime AddWindowsService registered, to receive sign-in and sign-out notices for the tray guardian.
builder.Services.AddSingleton<SessionNotices>();
if (WindowsServiceHelpers.IsWindowsService()) builder.Services.AddSingleton<IHostLifetime, SessionAwareServiceLifetime>();
builder.Services.AddSingleton<AgentHost>();
builder.Services.AddHostedService<ProcessWatcher>();
builder.Services.AddHostedService<PipeServer>();
builder.Services.AddHostedService<TrayGuardianWorker>();
builder.Services.AddHostedService<HostsEnforcer>();
builder.Services.AddHostedService<SyncWorker>();
// TODO(slice: data-limits): per-program data counting and Windows Firewall blocks (PLAN.md 7.9).
// TODO(slice: hotspot-sync): phone hotspot sync.
builder.Build().Run();

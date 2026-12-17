using Microsoft.Extensions.Hosting.WindowsServices;
using Microsoft.Extensions.Logging.EventLog;
using Novrin.Agent;

// Windows service "NovrinAgent", runs as LocalSystem. Installed with restart-on-failure recovery: see docs/WINDOWS_INSTALL.md.

// The self-updater (UpdateWorker starts it as SYSTEM): see Updater.
if (args.Length == 2 && args[0] == Updater.Switch) return Updater.Run(args[1]);
// Undoing an update that was never committed (the service's recovery or the new version runs it): see Updater.RollBackPending.
if (args.Length == 1 && args[0] == Updater.RollBackSwitch) return Updater.RollBackPending();
#if NOVRIN_E2E
// CI's end-to-end update test builds only (/p:NovrinE2E=true; administrator or SYSTEM): see UpdateWorker.StageLocal.
if (args.Length == 3 && args[0] == UpdateWorker.StageSwitch) return UpdateWorker.StageLocal(args[1], args[2]);
#endif

var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddWindowsService(o => o.ServiceName = AgentHost.ServiceName);
// Replaces the lifetime AddWindowsService registered, to receive sign-in and sign-out notices for the tray guardian.
builder.Services.AddSingleton<SessionNotices>();
if (WindowsServiceHelpers.IsWindowsService()) builder.Services.AddSingleton<IHostLifetime, SessionAwareServiceLifetime>();
builder.Services.Configure<EventLogSettings>(s => s.SourceName = AgentHost.EventLogSource);
// The event log keeps warnings and errors only by default; every self-update step is kept.
builder.Logging.AddFilter<EventLogLoggerProvider>(typeof(UpdateWorker).FullName, LogLevel.Information);
builder.Services.AddSingleton<AgentHost>();
builder.Services.AddHostedService<ProcessWatcher>();
builder.Services.AddHostedService<PipeServer>();
builder.Services.AddHostedService<TrayGuardianWorker>();
builder.Services.AddHostedService<HostsEnforcer>();
builder.Services.AddHostedService<SyncWorker>();
builder.Services.AddHostedService<UpdateWorker>();
// TODO(slice: data-limits): per-program data counting and Windows Firewall blocks (PLAN.md 7.9).
// TODO(slice: hotspot-sync): phone hotspot sync.
var host = builder.Build();
#if NOVRIN_E2E_HANG_ON_STOP
// CI's self-update test build only (/p:NovrinE2EHangOnStop=true): the service's stop request never finishes, like a
// version that hangs on stop. The callback runs inside the service's OnStop, which therefore never returns.
host.Services.GetRequiredService<IHostApplicationLifetime>().ApplicationStopping.Register(() => Thread.Sleep(Timeout.Infinite));
#endif
host.Run();
return 0;

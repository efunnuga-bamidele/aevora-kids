using Microsoft.Extensions.Logging.EventLog;
using Novrin.Agent;

// Windows service "NovrinAgent", runs as LocalSystem. Installed with restart-on-failure recovery: see docs/WINDOWS_INSTALL.md.

// The self-updater (UpdateWorker starts it as SYSTEM): see Updater.
if (args.Length == 2 && args[0] == Updater.Switch) return Updater.Run(args[1]);
// CI's end-to-end update test only (administrator or SYSTEM): see UpdateWorker.StageLocal.
if (args.Length == 3 && args[0] == UpdateWorker.StageSwitch) return UpdateWorker.StageLocal(args[1], args[2]);

var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddWindowsService(o => o.ServiceName = AgentHost.ServiceName);
builder.Services.Configure<EventLogSettings>(s => s.SourceName = AgentHost.EventLogSource);
// The event log keeps warnings and errors only by default; every self-update step is kept.
builder.Logging.AddFilter<EventLogLoggerProvider>(typeof(UpdateWorker).FullName, LogLevel.Information);
builder.Services.AddSingleton<AgentHost>();
builder.Services.AddHostedService<ProcessWatcher>();
builder.Services.AddHostedService<PipeServer>();
builder.Services.AddHostedService<HostsEnforcer>();
builder.Services.AddHostedService<SyncWorker>();
builder.Services.AddHostedService<UpdateWorker>();
// TODO(slice: data-limits): per-program data counting and Windows Firewall blocks (PLAN.md 7.9).
// TODO(slice: hotspot-sync): phone hotspot sync.
builder.Build().Run();
return 0;

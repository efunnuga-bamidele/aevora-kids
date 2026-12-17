using System.Collections.Concurrent;
using System.ServiceProcess;
using Microsoft.Extensions.Hosting.WindowsServices;
using Microsoft.Extensions.Options;

namespace Novrin.Agent;

/// <summary>Session changes (sign-in, sign-out) from the service control manager, for <see cref="TrayGuardianWorker"/>.</summary>
public sealed class SessionNotices
{
    private readonly ConcurrentQueue<(int SessionId, SessionChangeReason Reason)> _queue = new();

    public void Add(int sessionId, SessionChangeReason reason) => _queue.Enqueue((sessionId, reason));

    public bool TryTake(out (int SessionId, SessionChangeReason Reason) notice) => _queue.TryDequeue(out notice);
}

/// <summary>
/// The Windows service lifetime, also accepting session change notifications (SERVICE_ACCEPT_SESSIONCHANGE), which it
/// passes to <see cref="SessionNotices"/>. They arrive on the service control manager's thread.
/// </summary>
public sealed class SessionAwareServiceLifetime : WindowsServiceLifetime
{
    private readonly SessionNotices _notices;

    public SessionAwareServiceLifetime(IHostEnvironment environment, IHostApplicationLifetime applicationLifetime, ILoggerFactory loggerFactory,
        IOptions<HostOptions> optionsAccessor, IOptions<WindowsServiceLifetimeOptions> windowsServiceOptionsAccessor, SessionNotices notices)
        : base(environment, applicationLifetime, loggerFactory, optionsAccessor, windowsServiceOptionsAccessor)
    {
        _notices = notices;
        CanHandleSessionChangeEvent = true;
    }

    protected override void OnSessionChange(SessionChangeDescription changeDescription)
    {
        _notices.Add(changeDescription.SessionId, changeDescription.Reason);
        base.OnSessionChange(changeDescription);
    }
}

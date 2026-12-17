using Novrin.Agent.Core;

namespace Novrin.Agent.Tests;

public sealed class UpdateLockTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("novrin-lock-").FullName;
    private string LockPath => Path.Combine(_dir, "updater.lock");

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Fact]
    public void ASecondAcquireFailsWhileTheLockIsHeld()
    {
        using var first = UpdateLock.TryAcquire(LockPath, TimeSpan.Zero);
        Assert.NotNull(first);
        Assert.True(UpdateLock.IsHeld(LockPath));
        Assert.Null(UpdateLock.TryAcquire(LockPath, TimeSpan.FromMilliseconds(300)));
    }

    [Fact]
    public void ReleasedLockCanBeAcquiredAgain()
    {
        UpdateLock.TryAcquire(LockPath, TimeSpan.Zero)!.Dispose();
        Assert.True(File.Exists(LockPath));
        Assert.False(UpdateLock.IsHeld(LockPath));
        using var again = UpdateLock.TryAcquire(LockPath, TimeSpan.Zero);
        Assert.NotNull(again);
    }

    [Fact]
    public void NoLockFileIsNotHeld()
    {
        Assert.False(UpdateLock.IsHeld(LockPath));
        Assert.False(UpdateLock.IsHeld(Path.Combine(_dir, "missing", "updater.lock")));
    }
}

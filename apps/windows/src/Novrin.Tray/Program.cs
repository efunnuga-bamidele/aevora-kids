namespace Novrin.Tray;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        using var single = new Mutex(true, @"Local\NovrinTray", out bool first);
        if (!first) return;
        // An exception on the UI thread (for example in a timer handler) is logged and the tray keeps running; one on
        // another thread cannot be stopped from ending the process, but is logged first.
        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
        Application.ThreadException += (_, e) => Log(e.Exception);
        AppDomain.CurrentDomain.UnhandledException += (_, e) => Log(e.ExceptionObject);
        ApplicationConfiguration.Initialize();
        Application.Run(new TrayContext());
    }

    /// <summary>Most a log file grows to before it is started again.</summary>
    private const long MaxLogBytes = 1024 * 1024;

    /// <summary>Appends to %LOCALAPPDATA%\Novrin\tray.log; never throws.</summary>
    private static void Log(object error)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Novrin");
            Directory.CreateDirectory(dir);
            var path = Path.Combine(dir, "tray.log");
            if (File.Exists(path) && new FileInfo(path).Length > MaxLogBytes) File.Delete(path);
            File.AppendAllText(path, $"{DateTimeOffset.Now:O} {error}{Environment.NewLine}");
        }
        catch (Exception) { }   // logging must never take the tray down
    }
}

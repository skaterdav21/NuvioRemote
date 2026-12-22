using System;
using System.Linq;
using System.Threading;
using System.Windows;

namespace NuvioRemote;

public sealed class App : Application
{
    [STAThread]
    public static void Main(string[] args)
    {
        using var one = new Mutex(true, "NuvioRemoteScreen", out var first);
        using var show = new EventWaitHandle(false, EventResetMode.AutoReset, "NuvioRemoteScreenShow");
        if (!first) { show.Set(); return; }        // already running (perhaps in the tray): bring that one up
        AppDomain.CurrentDomain.UnhandledException += (_, e) => Log.Add("crash: " + e.ExceptionObject);
        var app = new App { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Startup += (_, _) =>
        {
            var w = new MainWindow(Settings.Load());
            if (!args.Contains("--tray")) w.Show();
            new Thread(() => { while (show.WaitOne()) w.Dispatcher.BeginInvoke(w.Front); }) { IsBackground = true }.Start();
        };
        app.Run();
    }
}

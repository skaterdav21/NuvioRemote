using System;
using System.ComponentModel;
using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Threading;
using Forms = System.Windows.Forms;

namespace NuvioRemote;

/// <summary>The window: the "ready" page, and the party's video over it.</summary>
public partial class MainWindow : Window
{
    private readonly Settings settings;
    private readonly Player player;
    private readonly Forms.NotifyIcon tray;
    private readonly DispatcherTimer later = new() { Interval = TimeSpan.FromSeconds(90) };
    private Server? server;
    private bool quitting, full, updating;
    private bool? allowed;
    private WindowState before;

    public MainWindow(Settings settings)
    {
        this.settings = settings;
        InitializeComponent();
        var video = new VideoHost();
        VideoHolder.Child = video;
        // mpv draws in the child window, which has to exist before a video comes (also when waiting in the tray).
        new WindowInteropHelper(this).EnsureHandle();
        video.CreateIn(new WindowInteropHelper(this).Handle);
        player = new Player(video.Child, settings.OffsetMs);
        player.Opened += () => Dispatcher.BeginInvoke(ShowVideo);
        player.Changed += () => Dispatcher.BeginInvoke(Refresh);
        player.LeaveAsked += () => Dispatcher.BeginInvoke(() => { if (full) Full(false); else player.Leave(); });
        player.ToggleFullScreen += () => Dispatcher.BeginInvoke(() => Full(!full));

        NameBox.Text = settings.Name;
        FullBox.IsChecked = settings.FullScreen;
        BackgroundBox.IsChecked = Settings.Background;
        UpdateBox.IsChecked = settings.AutoUpdate;
        UpdateText.Text = $"Build {Updater.Installed}";

        tray = new Forms.NotifyIcon
        {
            Text = "Nuvio Remote: ready for the watch party", Visible = true,
            Icon = System.Drawing.Icon.ExtractAssociatedIcon(Environment.ProcessPath!),
            ContextMenuStrip = new Forms.ContextMenuStrip(),
        };
        tray.ContextMenuStrip.Items.Add("Open", null, (_, _) => Front());
        tray.ContextMenuStrip.Items.Add("Quit", null, (_, _) => Quit());
        tray.DoubleClick += (_, _) => Front();

        later.Tick += (_, _) => { later.Stop(); if (player.Phase is Phase.Ended or Phase.Failed) player.Stop(); };
        PreviewKeyDown += OnKey;
        Listen();
        // Another Wi-Fi, or back from sleep: the address may have changed.
        NetworkChange.NetworkAddressChanged += (_, _) => Dispatcher.BeginInvoke(async () =>
        {
            await Task.Delay(2_000);
            if (!Equals(Server.LocalAddress(), server?.Address)) Listen();
        });
        _ = CheckFirewall();
        _ = KeepUpdated();
    }

    private void Listen()
    {
        server?.Dispose();
        server = new Server(settings, new Protocol(settings, player));
        try { server.Start(); } catch (Exception e) { Log.Add("server: " + e); server = null; }
        Refresh();
    }

    private async Task CheckFirewall()
    {
        allowed = await Firewall.Allowed();
        Refresh();
    }

    // What shows

    private void Refresh()
    {
        var p = player.Phase;
        var video = p is Phase.Opening or Phase.Ready;
        var over = p is Phase.Ended or Phase.Failed;
        VideoHolder.Visibility = video ? Visibility.Visible : Visibility.Hidden;
        Page.Visibility = video ? Visibility.Collapsed : Visibility.Visible;
        if (!video && !over && full) Full(false);
        later.Stop();
        if (over) later.Start();        // the phone may be about to start the next episode
        Title = video ? player.Title + " - Nuvio Remote" : "Nuvio Remote";
        Options.Visibility = over ? Visibility.Collapsed : Visibility.Visible;
        CloseVideo.Visibility = over ? Visibility.Visible : Visibility.Collapsed;
        var blocked = allowed == false;
        Allow.Visibility = blocked && !over ? Visibility.Visible : Visibility.Collapsed;
        AddressText.Text = over || server?.Address == null ? "" : $"{server.Address}:{server.Port}";
        (Headline.Text, Detail.Text) = p switch
        {
            Phase.Ended => ("THE END", "Waiting for the phone."),
            Phase.Failed => ("NOT PLAYING", player.Problem ?? ""),
            _ when server?.Address == null => ("NOT CONNECTED", "Connect this PC to the same network as the phone and the TVs."),
            _ when blocked => ("ONE MORE STEP", "Windows Firewall keeps the phone out until you allow Nuvio Remote. Windows asks once."),
            _ => ("READY FOR THE PARTY", $"On the phone, open Nuvio Remote's watch party, tap Search again and tick {settings.Name}. Leave this running, and the video starts here with the TVs."),
        };
        OffsetText.Text = settings.OffsetMs == 0 ? "With the TVs" : $"{Math.Abs(settings.OffsetMs)} ms {(settings.OffsetMs > 0 ? "later" : "earlier")}";
    }

    private void ShowVideo()
    {
        Refresh();
        if (!IsVisible) Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        if (settings.FullScreen) Full(true);
        Activate();
    }

    private void Full(bool on)
    {
        if (on == full) return;
        full = on;
        if (on)
        {
            before = WindowState;
            WindowState = WindowState.Normal;       // a maximized window wouldn't cover the taskbar
            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            WindowState = WindowState.Maximized;
        }
        else
        {
            WindowStyle = WindowStyle.SingleBorderWindow;
            ResizeMode = ResizeMode.CanResize;
            WindowState = before;
        }
    }

    public void Front()
    {
        Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
    }

    // Controls

    private void OnKey(object sender, KeyEventArgs e)
    {
        if (player.Phase is not (Phase.Ready or Phase.Opening)) return;
        switch (e.Key)
        {
            case Key.Space: player.Toggle(); break;
            case Key.Left: player.Skip(-10); break;
            case Key.Right: player.Skip(30); break;
            case Key.F: Full(!full); break;
            case Key.S: player.SoundHere(); break;
            case Key.Escape: if (full) Full(false); else player.Leave(); break;
            default: return;
        }
        e.Handled = true;
    }

    private void OnCloseVideo(object sender, RoutedEventArgs e) => player.Leave();

    private async void OnAllow(object sender, RoutedEventArgs e)
    {
        Allow.IsEnabled = false;
        allowed = await Firewall.Allow();
        Allow.IsEnabled = true;
        Refresh();
    }

    private void OnNameKey(object sender, KeyEventArgs e) { if (e.Key == Key.Enter) OnName(sender, e); }

    private void OnName(object sender, RoutedEventArgs e)
    {
        var n = NameBox.Text.Trim();
        if (n.Length == 0) n = Environment.MachineName;
        NameBox.Text = n;
        if (n == settings.Name) return;
        settings.Name = n;
        settings.Save();
        Listen();
    }

    private void OnOption(object sender, RoutedEventArgs e)
    {
        settings.FullScreen = FullBox.IsChecked == true;
        settings.AutoUpdate = UpdateBox.IsChecked == true;
        settings.Save();
        if (Settings.Background != (BackgroundBox.IsChecked == true)) Settings.Background = BackgroundBox.IsChecked == true;
    }

    private void OnEarlier(object sender, RoutedEventArgs e) => Shift(-20);
    private void OnLater(object sender, RoutedEventArgs e) => Shift(20);

    private void Shift(int ms)
    {
        settings.OffsetMs = Math.Clamp(settings.OffsetMs + ms, -1000, 1000);
        settings.Save();
        player.SetOffset(settings.OffsetMs);
        Refresh();
    }

    // Updates

    private bool Busy => player.Phase != Phase.Idle;

    private async Task KeepUpdated()
    {
        await Task.Delay(TimeSpan.FromSeconds(8));
        while (true)
        {
            if (settings.AutoUpdate && !Busy) await Update(byHand: false);
            await Task.Delay(TimeSpan.FromHours(4));
        }
    }

    private async void OnUpdate(object sender, RoutedEventArgs e) => await Update(byHand: true);

    private async Task Update(bool byHand)
    {
        if (updating) return;
        updating = true;
        UpdateButton.IsEnabled = false;
        try
        {
            if (byHand) UpdateText.Text = "Checking…";
            var u = await Updater.Check();
            if (u == null) { UpdateText.Text = $"Build {Updater.Installed} is the newest."; return; }
            UpdateBar.Visibility = Visibility.Visible;
            await Updater.Install(u, !IsVisible, new Progress<double>(p =>
            {
                UpdateBar.Value = p;
                UpdateText.Text = $"Getting build {u.Build}: {p:P0}";
            }));
            Quit();
        }
        catch (Exception e)
        {
            Log.Add("update: " + e.Message);
            UpdateText.Text = byHand ? "Couldn't update: " + e.Message : $"Build {Updater.Installed}";
        }
        finally
        {
            UpdateBar.Visibility = Visibility.Collapsed;
            UpdateButton.IsEnabled = true;
            updating = false;
        }
    }

    // Closing

    protected override void OnClosing(CancelEventArgs e)
    {
        if (!quitting && Settings.Background)
        {
            e.Cancel = true;
            player.Leave();
            Hide();
            return;
        }
        base.OnClosing(e);
        tray.Dispose();
        server?.Dispose();
        Application.Current.Shutdown();
    }

    private void Quit()
    {
        quitting = true;
        Close();
    }
}

/// <summary>A plain child window for mpv to draw in.</summary>
public sealed class VideoHost : HwndHost
{
    public IntPtr Child { get; private set; }

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateWindowEx(int ex, string cls, string name, int style, int x, int y, int w, int h, IntPtr parent, IntPtr menu, IntPtr inst, IntPtr param);
    [DllImport("user32.dll")] private static extern bool DestroyWindow(IntPtr h);
    [DllImport("user32.dll")] private static extern IntPtr SetParent(IntPtr h, IntPtr parent);

    /// <summary>Made ahead of being shown, so the player has it from the start.</summary>
    public void CreateIn(IntPtr parent)
    {
        if (Child == IntPtr.Zero)
            Child = CreateWindowEx(0, "static", "", 0x40000000 | 0x02000000 | 0x04000000, 0, 0, 1280, 720, parent, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);
    }

    protected override HandleRef BuildWindowCore(HandleRef parent)
    {
        CreateIn(parent.Handle);
        SetParent(Child, parent.Handle);
        return new HandleRef(this, Child);
    }

    protected override void DestroyWindowCore(HandleRef h) => DestroyWindow(h.Handle);
}

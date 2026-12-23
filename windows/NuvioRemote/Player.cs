using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace NuvioRemote;

public enum Phase { Idle, Opening, Ready, Ended, Failed }

/// <summary>What the party's phone asks about once a second.</summary>
public sealed record Snapshot(string State, bool Failed, long PositionMs, long DurationMs, double Speed, string Url, bool SoundHere);

/// <summary>
/// The PC's own video player: mpv, drawing in a child window, with its own controls (time line, sound, subtitles).
/// mpv is only called on this class's thread: a call that waits for mpv on the window's thread can lock up with its
/// video output, which waits for the window.
/// </summary>
public sealed class Player
{
    public const string Away = "X_AWAY";

    /// <summary>On the player's thread: hop to the window's before touching it.</summary>
    public event Action? Opened, Changed, ToggleFullScreen, LeaveAsked;

    public Phase Phase { get; private set; } = Phase.Idle;
    public string Title { get; private set; } = "";
    public string? Problem { get; private set; }

    private readonly BlockingCollection<Action> work = new();
    private readonly IntPtr window;
    private IntPtr mpv;
    private string url = "";
    private Dictionary<string, string> headers = new();
    private bool paused, stalled, seeking, away;
    private double length, last;
    private double? pendingSeek;
    private int retries, offset, volume = 100, part = 100;
    private bool askSound;

    public Player(IntPtr window, int offsetMs)
    {
        this.window = window;
        offset = offsetMs;
        new Thread(() =>
        {
            foreach (var a in work.GetConsumingEnumerable())
                try { a(); } catch (Exception e) { Log.Add("player: " + e); }
        }) { IsBackground = true, Name = "player" }.Start();
    }

    private void Do(Action a) => work.Add(a);

    // From the phone, or this PC (any thread)

    public void Open(string link, string title, Dictionary<string, string> with) => Do(() =>
    {
        Problem = null;
        away = false;
        if (!Start())
        {
            Phase = Phase.Failed;
            Problem = "The video player didn't start.";
            Opened?.Invoke();
            Changed?.Invoke();
            return;
        }
        url = link;
        Title = title;
        headers = with;
        retries = 0;
        part = 100;         // a new video has sound until the phone says otherwise
        Load(0);
        Loud();
        Opened?.Invoke();
    });

    public void Play() => Do(() => Set("pause", "no"));
    public void Pause() => Do(() => Set("pause", "yes"));
    public void Toggle() => Do(() => Set("pause", paused ? "no" : "yes"));
    public void Speed(double rate) => Do(() => Set("speed", N(Math.Clamp(rate, 0.5, 2))));
    public void Volume(int percent) => Do(() => { volume = Math.Clamp(percent, 0, 100); Loud(); });
    public void VolumeStep(int step) => Do(() => { volume = Math.Clamp(volume + step, 0, 100); Loud(); });
    /// <summary>This PC's part of the party's sound, set by the phone as it moves between rooms, on top of the volume.</summary>
    public void Level(int percent) => Do(() => { part = Math.Clamp(percent, 0, 100); Loud(); });

    /// <summary>Brings the party's sound to this PC: the phone does it when it next asks.</summary>
    public void SoundHere() => Do(() =>
    {
        askSound = true;
        part = 100;
        Loud();
        if (mpv != IntPtr.Zero) Mpv.Command(mpv, "show-text", "Sound here", "1500");
    });

    private void Loud()
    {
        Set("volume", (volume * part / 100).ToString(CultureInfo.InvariantCulture));
        Set("mute", part == 0 ? "yes" : "no");
    }
    /// <summary>To a spot on the party's clock (this PC's own offset is added here).</summary>
    public void SeekParty(long ms) => Do(() => Jump(Math.Max(0, ms - offset) / 1000.0));
    public void Skip(double seconds) => Do(() => Jump(Math.Max(0, Now() + seconds)));

    public void SetOffset(int ms) => Do(() =>
    {
        var change = (offset - ms) / 1000.0;
        offset = ms;
        if (Phase == Phase.Ready) Jump(Math.Max(0, Now() + change));
    });

    /// <summary>Stopped by the phone.</summary>
    public void Stop() => Do(() => Clear(false));
    /// <summary>Closed on this PC: the others play on without it.</summary>
    public void Leave() => Do(() => Clear(true));

    private void Clear(bool left)
    {
        if (mpv != IntPtr.Zero) Mpv.Command(mpv, "stop");
        Phase = Phase.Idle;
        away = left;
        Changed?.Invoke();
    }

    /// <param name="forState">Asked for the state, which uses up "sound here".</param>
    public Snapshot Read(bool forState)
    {
        var t = new TaskCompletionSource<Snapshot>(TaskCreationOptions.RunContinuationsAsynchronously);
        Do(() =>
        {
            var s = Phase switch
            {
                Phase.Idle => away ? Away : "NO_MEDIA_PRESENT",
                Phase.Opening => "TRANSITIONING",
                Phase.Ended or Phase.Failed => "STOPPED",
                _ => paused ? "PAUSED_PLAYBACK" : stalled || seeking ? "TRANSITIONING" : "PLAYING",
            };
            var at = (long)(Now() * 1000) + (Phase == Phase.Ready ? offset : 0);
            var speed = mpv == IntPtr.Zero ? 1 : Mpv.Get(mpv, "speed") ?? 1;
            t.SetResult(new Snapshot(s, Phase == Phase.Failed, Math.Max(0, at), (long)(length * 1000), speed, url, forState && askSound));
            if (forState) askSound = false;
        });
        return t.Task.WaitAsync(TimeSpan.FromSeconds(5)).GetAwaiter().GetResult();
    }

    // mpv (on the player's thread)

    /// <summary>Keys that would take the video out of the party, or fight its timing, do nothing or go to the window.</summary>
    private const string Keys =
        "ESC script-message leave\nq script-message leave\nQ script-message leave\nCTRL+c script-message leave\nCLOSE_WIN script-message leave\n" +
        "POWER script-message leave\nSTOP script-message leave\nf script-message fullscreen\nMBTN_LEFT_DBL script-message fullscreen\n" +
        "MBTN_LEFT cycle pause\nMBTN_RIGHT script-message sound\ns script-message sound\nLEFT seek -10 exact\nRIGHT seek 30 exact\n" +
        "[ ignore\n] ignore\n{ ignore\n} ignore\nBS ignore\nl ignore\nL ignore\n< ignore\n> ignore\nENTER ignore\nMBTN_BACK ignore\nMBTN_FORWARD ignore\nPREV ignore\nNEXT ignore\n";

    private bool Start()
    {
        if (mpv != IntPtr.Zero) return true;
        // The player library wants Vulkan's loader even though the picture goes through Direct3D. Graphics drivers bring
        // it; a PC without gets the one that comes with the app.
        if (!NativeLibrary.TryLoad(Path.Combine(Environment.SystemDirectory, "vulkan-1.dll"), out _))
            NativeLibrary.TryLoad(Path.Combine(AppContext.BaseDirectory, "vulkan", "vulkan-1.dll"), out _);
        IntPtr h;
        try { h = Mpv.mpv_create(); } catch (DllNotFoundException e) { Log.Add("mpv: " + e.Message); return false; }
        if (h == IntPtr.Zero) return false;
        var conf = Path.Combine(Settings.Folder, "input.conf");
        try { File.WriteAllText(conf, Keys); } catch (IOException) { /* the last one is still there */ }
        foreach (var (k, v) in new[]
        {
            ("wid", window.ToInt64().ToString(CultureInfo.InvariantCulture)), ("vo", "gpu-next"), ("gpu-api", "d3d11"), ("hwdec", "auto-safe"),
            ("hr-seek", "yes"), ("idle", "yes"), ("keep-open", "no"), ("ytdl", "no"), ("config", "no"), ("load-scripts", "no"),
            ("osc", "yes"), ("input-default-bindings", "yes"), ("input-vo-keyboard", "yes"), ("input-cursor", "yes"), ("input-conf", conf),
            ("input-media-keys", "no"), ("audio-fallback-to-null", "yes"),     // no sound device: the video still keeps time
            ("alang", "en,eng"), ("slang", "en,eng"), ("subs-with-matching-audio", "forced"),
            ("cache", "yes"), ("demuxer-max-bytes", "400MiB"), ("demuxer-max-back-bytes", "100MiB"),
            ("network-timeout", "30"), ("user-agent", "Mozilla/5.0 (Windows NT 10.0) NuvioRemote"),
            ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5"),
        })
        {
            var r = Mpv.Option(h, k, v);
            if (r < 0) Log.Add($"mpv option {k}={v}: {Mpv.Error(r)}");
        }
        Mpv.LogLevel(h, "warn");
        var ok = Mpv.mpv_initialize(h);
        if (ok < 0)
        {
            Log.Add("mpv: " + Mpv.Error(ok));
            Mpv.mpv_terminate_destroy(h);
            return false;
        }
        foreach (var p in new[] { "pause", "paused-for-cache", "seeking" }) Mpv.Observe(h, p, Mpv.FormatFlag);
        Mpv.Observe(h, "duration", Mpv.FormatDouble);
        Mpv.Observe(h, "time-pos", Mpv.FormatDouble);
        mpv = h;
        new Thread(() => Listen(h)) { IsBackground = true, Name = "mpv events" }.Start();
        return true;
    }

    /// <summary>Events are only valid until the next is asked for: copied out here, dealt with on the player's thread.</summary>
    private void Listen(IntPtr h)
    {
        while (true)
        {
            var e = Marshal.PtrToStructure<Mpv.Event>(Mpv.mpv_wait_event(h, -1));
            switch (e.Id)
            {
                case Mpv.EvShutdown: return;
                case Mpv.EvPropertyChange:
                    var p = Marshal.PtrToStructure<Mpv.Property>(e.Data);
                    var name = Mpv.Text(p.Name);
                    double? value = p.Format == Mpv.FormatFlag ? Marshal.ReadInt32(p.Data)
                        : p.Format == Mpv.FormatDouble ? Marshal.PtrToStructure<double>(p.Data) : null;
                    if (name == "time-pos") { if (value is { } t) Do(() => { if (Phase == Phase.Ready) last = t; }); }
                    else Do(() => Property(name, value));
                    break;
                case Mpv.EvPlaybackRestart:
                    Do(() =>
                    {
                        seeking = false;
                        if (Phase != Phase.Opening) return;
                        Phase = Phase.Ready;
                        if (pendingSeek is { } s) { pendingSeek = null; Jump(s); }
                        Changed?.Invoke();
                    });
                    break;
                case Mpv.EvEndFile:
                    var end = Marshal.PtrToStructure<Mpv.EndFile>(e.Data);
                    Do(() => Ended(end));
                    break;
                case Mpv.EvClientMessage:
                    var m = Marshal.PtrToStructure<Mpv.ClientMessage>(e.Data);
                    var what = m.Count > 0 ? Mpv.Text(Marshal.ReadIntPtr(m.Args)) : "";
                    if (what == "leave") LeaveAsked?.Invoke();
                    if (what == "sound") SoundHere();
                    if (what == "fullscreen") ToggleFullScreen?.Invoke();
                    break;
                case Mpv.EvLog:
                    var l = Marshal.PtrToStructure<Mpv.LogMessage>(e.Data);
                    Log.Add($"mpv {Mpv.Text(l.Prefix)}: {Mpv.Text(l.Text).Trim()}");
                    break;
            }
        }
    }

    private void Property(string name, double? value)
    {
        var on = value is > 0;
        switch (name)
        {
            case "pause": paused = on; break;
            case "paused-for-cache": stalled = on; break;
            case "seeking": seeking = on; break;
            case "duration": if (value is { } d) length = d; break;
        }
    }

    private void Load(double from)
    {
        Phase = Phase.Opening;
        length = 0;
        last = from;
        pendingSeek = null;
        stalled = seeking = false;
        Set("start", from > 0 ? N(from) : "none");
        Set("speed", "1");
        Set("force-media-title", Title);
        // A comma separates headers, so one inside a value is escaped.
        Set("http-header-fields", string.Join(",", headers.Select(h => $"{h.Key}: {h.Value}".Replace("\\", "\\\\").Replace(",", "\\,"))));
        Set("aid", "auto");
        Set("sid", "auto");
        Set("pause", "no");
        if (Mpv.Command(mpv, "loadfile", url, "replace") < 0) Phase = Phase.Failed;
        Changed?.Invoke();
    }

    private void Jump(double seconds)
    {
        if (Phase == Phase.Opening) { pendingSeek = seconds; return; }
        if (Phase != Phase.Ready) return;
        seeking = Mpv.Command(mpv, "seek", N(seconds), "absolute+exact") >= 0;
        last = seconds;
    }

    private void Ended(Mpv.EndFile end)
    {
        if (Phase != Phase.Ready && Phase != Phase.Opening) return;
        var failed = end.Reason == Mpv.EndError;
        // Trouble in the last seconds is still the end: the next episode shouldn't hang on it.
        if (failed && Phase == Phase.Ready && length > 0 && last >= length - 10) { failed = false; end.Reason = Mpv.EndEof; }
        if (!failed && end.Reason != Mpv.EndEof) return;        // replaced or stopped by us
        var early = Phase == Phase.Ready && length > 0 && last < length - 45;
        if (early && retries < 3)
        {
            retries++;                                          // the link dropped halfway: open it again where it was
            Load(last);
            return;
        }
        Phase = failed || early ? Phase.Failed : Phase.Ended;
        if (failed) Problem = "Couldn't play this source: " + Mpv.Error(end.Error);
        else if (early) Problem = "The source stopped before the end.";
        if (Problem != null) Log.Add(Problem);
        Changed?.Invoke();
    }

    private double Now() => Phase == Phase.Ready ? Mpv.Get(mpv, "time-pos") ?? last : last;
    private static string N(double d) => d.ToString("0.######", CultureInfo.InvariantCulture);

    private void Set(string name, string value)
    {
        if (mpv == IntPtr.Zero) return;
        var r = Mpv.Set(mpv, name, value);
        if (r < 0) Log.Add($"mpv {name}={value}: {Mpv.Error(r)}");
    }
}

using System;
using System.IO;
using System.Text.Json;
using Microsoft.Win32;

namespace NuvioRemote;

/// <summary>Kept in %AppData%\NuvioRemote\settings.json.</summary>
public sealed class Settings
{
    public string Id { get; set; } = Guid.NewGuid().ToString();
    public string Name { get; set; } = Environment.MachineName;
    /// <summary>Plays this PC later (positive) or earlier than the party, in ms.</summary>
    public int OffsetMs { get; set; }
    public bool FullScreen { get; set; } = true;
    public bool AutoUpdate { get; set; } = true;

    public static string Folder { get; } = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "NuvioRemote");
    private static string File_ => Path.Combine(Folder, "settings.json");

    public static Settings Load()
    {
        Settings? s = null;
        try { s = JsonSerializer.Deserialize<Settings>(File.ReadAllText(File_)); } catch (Exception) { /* first run, or unreadable */ }
        if (s != null && Guid.TryParse(s.Id, out _)) return s;
        s = new Settings();
        s.Save();
        return s;
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(Folder);
            File.WriteAllText(File_, JsonSerializer.Serialize(this));
        }
        catch (IOException e) { Log.Add("settings not saved: " + e.Message); }
    }

    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

    /// <summary>Starts with Windows, waiting in the tray; closing the window then keeps it there.</summary>
    public static bool Background
    {
        get { using var k = Registry.CurrentUser.OpenSubKey(RunKey); return k?.GetValue("NuvioRemote") != null; }
        set
        {
            using var k = Registry.CurrentUser.CreateSubKey(RunKey);
            if (value) k.SetValue("NuvioRemote", $"\"{Environment.ProcessPath}\" --tray");
            else k.DeleteValue("NuvioRemote", false);
        }
    }
}

public static class Log
{
    private static readonly object Gate = new();

    public static void Add(string line)
    {
        lock (Gate)
        {
            try
            {
                Directory.CreateDirectory(Settings.Folder);
                var f = Path.Combine(Settings.Folder, "log.txt");
                if (File.Exists(f) && new FileInfo(f).Length > 500_000) File.Delete(f);
                File.AppendAllText(f, $"{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff} {line}{Environment.NewLine}");
            }
            catch (Exception) { /* a log line isn't worth failing for */ }
        }
    }
}

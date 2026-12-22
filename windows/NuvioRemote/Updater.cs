using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading.Tasks;

namespace NuvioRemote;

/// <summary>Checks the repo's windows-latest release, and installs a newer build by itself.</summary>
public static class Updater
{
    public sealed record Update(int Build, string Url, string? Sha256);

    private const string Release = "https://api.github.com/repos/skaterdav21/NuvioRemote/releases/tags/windows-latest";
    /// <summary>NUVIOREMOTE_BUILD: the test says it's an old one, to see it update itself.</summary>
    public static int Installed { get; } = int.TryParse(Environment.GetEnvironmentVariable("NUVIOREMOTE_BUILD"), out var b) ? b : typeof(Updater).Assembly.GetName().Version?.Build ?? 0;

    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromMinutes(20) };
    static Updater() => Http.DefaultRequestHeaders.UserAgent.ParseAdd("NuvioRemote-Windows");

    /// <summary>The newer build, or null when this is the newest. Throws when GitHub can't be reached.</summary>
    public static async Task<Update?> Check()
    {
        using var d = JsonDocument.Parse(await Http.GetStringAsync(Release));
        var m = Regex.Match(d.RootElement.GetProperty("name").GetString() ?? "", @"build (\d+)");
        if (!m.Success || int.Parse(m.Groups[1].Value) <= Installed) return null;
        var a = d.RootElement.GetProperty("assets").EnumerateArray().FirstOrDefault(x => x.GetProperty("name").GetString() == "NuvioRemote-Setup.exe");
        if (a.ValueKind == JsonValueKind.Undefined) return null;
        var digest = a.TryGetProperty("digest", out var g) ? g.GetString() : null;
        return new Update(int.Parse(m.Groups[1].Value), a.GetProperty("browser_download_url").GetString()!,
            digest?.StartsWith("sha256:", StringComparison.Ordinal) == true ? digest[7..] : null);
    }

    /// <summary>Downloads the installer and starts it; the app has to quit right after. It opens again when it's done.</summary>
    public static async Task Install(Update u, bool tray, IProgress<double> progress)
    {
        var file = Path.Combine(Path.GetTempPath(), $"NuvioRemote-Setup-{u.Build}-{Guid.NewGuid():N}.exe");
        using (var r = await Http.GetAsync(u.Url, HttpCompletionOption.ResponseHeadersRead))
        {
            r.EnsureSuccessStatusCode();
            var total = r.Content.Headers.ContentLength ?? 0;
            await using var from = await r.Content.ReadAsStreamAsync();
            await using var to = File.Create(file);
            var buf = new byte[1 << 17];
            long done = 0;
            int n;
            while ((n = await from.ReadAsync(buf)) > 0)
            {
                await to.WriteAsync(buf.AsMemory(0, n));
                done += n;
                if (total > 0) progress.Report((double)done / total);
            }
        }
        if (u.Sha256 != null)
        {
            await using var f = File.OpenRead(file);
            if (!Convert.ToHexString(await SHA256.HashDataAsync(f)).Equals(u.Sha256, StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException("The download is damaged.");
        }
        Environment.SetEnvironmentVariable("NUVIOREMOTE_BUILD", null);
        Log.Add($"updating from build {Installed} to {u.Build}");
        Process.Start(new ProcessStartInfo(file, "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART" + (tray ? " /TRAY=1" : "")) { UseShellExecute = true });
    }
}

/// <summary>Windows Firewall keeps the phone out until this app is allowed; that takes one administrator's OK.</summary>
public static class Firewall
{
    private const string Rule = "Nuvio Remote party screen";

    /// <summary>Whether a rule lets this program in, whoever made it (this app, or Windows' own question), and none blocks it.</summary>
    public static Task<bool> Allowed() => Task.Run(() =>
    {
        try
        {
            dynamic policy = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FwPolicy2")!)!;
            int profiles = policy.CurrentProfileTypes;
            var on = false;
            foreach (var bit in new[] { 1, 2, 4 }) if ((profiles & bit) != 0 && (bool)policy.FirewallEnabled[bit]) on = true;
            if (!on) return true;
            var allow = false;
            foreach (dynamic r in policy.Rules)
            {
                if ((int)r.Direction != 1 || !(bool)r.Enabled || ((int)r.Profiles & profiles) == 0) continue;
                if (!string.Equals((string?)r.ApplicationName, Environment.ProcessPath, StringComparison.OrdinalIgnoreCase)) continue;
                if ((int)r.Action == 0) return false;
                allow = true;
            }
            return allow;
        }
        catch (Exception e) { Log.Add("firewall: " + e.Message); return true; }      // can't tell: don't nag
    });

    /// <summary>Also clears the "blocked" rules Windows makes when its own question was dismissed: those win over "allowed".</summary>
    public static async Task<bool> Allow()
    {
        var exe = Environment.ProcessPath;
        var cmd = $"/c netsh advfirewall firewall delete rule name=all dir=in program=\"{exe}\" & " +
            $"netsh advfirewall firewall add rule name=\"{Rule}\" dir=in action=allow program=\"{exe}\" profile=any remoteip=localsubnet";
        try
        {
            using var p = Process.Start(new ProcessStartInfo("cmd.exe", cmd) { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden });
            if (p != null) await p.WaitForExitAsync();
        }
        catch (System.ComponentModel.Win32Exception) { /* said no */ }
        return await Allowed();
    }
}

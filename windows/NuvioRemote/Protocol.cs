using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace NuvioRemote;

/// <summary>
/// What a party screen answers: a smart TV's player (DLNA AVTransport) with exact times, a speed and request headers on
/// top, the same as the iPad and Android apps. Messages in, messages out.
/// </summary>
public sealed class Protocol
{
    public const string Transport = "urn:schemas-upnp-org:service:AVTransport:1";
    public const string Renderer = "urn:schemas-upnp-org:device:MediaRenderer:1";
    private const string Head = "<?xml version=\"1.0\" encoding=\"utf-8\"?>";
    private readonly Settings settings;
    private readonly Player player;

    public Protocol(Settings settings, Player player) { this.settings = settings; this.player = player; }

    public (int Code, string Body) Answer(string method, string path, string soapAction, string body)
    {
        if (method == "GET" && path.EndsWith("/description.xml", StringComparison.Ordinal)) return (200, Description());
        if (method != "POST" || !path.EndsWith("/control", StringComparison.Ordinal)) return (404, "");
        var action = soapAction.Trim('"', ' ').Split('#').Last();
        var values = new List<(string, string)>();
        switch (action)
        {
            case "SetAVTransportURI":
                var link = Tag(body, "CurrentURI") ?? "";
                if (!Uri.TryCreate(link, UriKind.Absolute, out var u) || (u.Scheme != "http" && u.Scheme != "https")) return Fault(716, "Resource not found");
                var meta = Tag(body, "CurrentURIMetaData") ?? "";
                var headers = new Dictionary<string, string>();
                if (Tag(meta, "desc") is { } b64)
                    try { headers = JsonSerializer.Deserialize<Dictionary<string, string>>(Convert.FromBase64String(b64)) ?? headers; }
                    catch (Exception e) when (e is FormatException or JsonException) { Log.Add("headers: " + e.Message); }
                player.Open(link, Tag(meta, "title") ?? "Watch party", headers);
                break;
            case "Play": player.Play(); break;
            case "Pause": player.Pause(); break;
            case "Stop": player.Stop(); break;
            case "Seek":
                if (ParseTime(Tag(body, "Target")) is not { } ms) return Fault(711, "Illegal seek target");
                player.SeekParty(ms);
                break;
            case "X_SetSpeed":
                if (!double.TryParse(Tag(body, "Speed"), NumberStyles.Float, CultureInfo.InvariantCulture, out var rate)) return Fault(717, "Play speed not supported");
                player.Speed(rate);
                break;
            case "X_SetLevel":
                if (!int.TryParse(Tag(body, "Level"), out var level)) return Fault(402, "Invalid Args");
                player.Level(level);
                break;
            case "X_Volume":
                if (!int.TryParse(Tag(body, "Step"), out var step)) return Fault(402, "Invalid Args");
                player.VolumeStep(Math.Clamp(step, -100, 100));
                break;
            case "SetVolume":
                if (int.TryParse(Tag(body, "DesiredVolume"), out var v)) player.Volume(v);
                break;
            case "GetTransportInfo":
                var s = player.Read(true);
                values.Add(("CurrentTransportState", s.State));
                values.Add(("CurrentTransportStatus", s.Failed ? "ERROR_OCCURRED" : "OK"));
                values.Add(("CurrentSpeed", s.Speed == 1 ? "1" : s.Speed.ToString("0.000", CultureInfo.InvariantCulture)));
                values.Add(("X_SoundHere", s.SoundHere ? "1" : "0"));
                break;
            case "GetPositionInfo":
                var p = player.Read(false);
                values.AddRange(new[]
                {
                    ("Track", "1"), ("TrackDuration", Time(p.DurationMs)), ("TrackMetaData", ""), ("TrackURI", p.Url),
                    ("RelTime", Time(p.PositionMs)), ("AbsTime", Time(p.PositionMs)), ("RelCount", "2147483647"), ("AbsCount", "2147483647"),
                });
                break;
            default: return Fault(401, "Invalid Action");
        }
        return (200, Head + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            $"<u:{action}Response xmlns:u=\"{Transport}\">" + string.Concat(values.Select(x => $"<{x.Item1}>{Escape(x.Item2)}</{x.Item1}>")) +
            $"</u:{action}Response></s:Body></s:Envelope>");
    }

    private string Description() => Head + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device>" +
        $"<deviceType>{Renderer}</deviceType><friendlyName>{Escape(settings.Name)}</friendlyName><manufacturer>NuvioRemote</manufacturer>" +
        $"<modelName>Windows PC</modelName><UDN>uuid:{settings.Id}</UDN><serviceList><service><serviceType>{Transport}</serviceType>" +
        $"<serviceId>urn:upnp-org:serviceId:AVTransport</serviceId><controlURL>/nuvio/{settings.Id}/av/control</controlURL></service></serviceList></device></root>";

    private static (int, string) Fault(int code, string text) => (500, Head + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault>" +
        "<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">" +
        $"<errorCode>{code}</errorCode><errorDescription>{text}</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>");

    private static string? Tag(string xml, string name)
    {
        var m = Regex.Match(xml, $@"<(?:\w+:)?{name}(?:\s[^>]*)?>(.*?)</(?:\w+:)?{name}>", RegexOptions.Singleline);
        return m.Success ? WebUtility.HtmlDecode(m.Groups[1].Value).Trim() : null;
    }

    private static string Escape(string s) => s.Replace("&", "&amp;").Replace("<", "&lt;").Replace(">", "&gt;").Replace("\"", "&quot;").Replace("'", "&apos;");

    private static long? ParseTime(string? t)
    {
        var m = Regex.Match(t ?? "", @"^(\d{1,3}):(\d{1,2}):(\d{1,2}(?:\.\d+)?)$");
        if (!m.Success) return null;
        return (long.Parse(m.Groups[1].Value) * 60 + long.Parse(m.Groups[2].Value)) * 60_000 +
            (long)Math.Round(double.Parse(m.Groups[3].Value, CultureInfo.InvariantCulture) * 1000);
    }

    /// <summary>Never a round second: the phone takes "0:42:07.000" for a TV that only knows whole seconds.</summary>
    private static string Time(long ms)
    {
        if (ms > 0 && ms % 1000 == 0) ms++;
        return $"{ms / 3_600_000}:{ms / 60_000 % 60:00}:{ms / 1000 % 60:00}.{ms % 1000:000}";
    }
}

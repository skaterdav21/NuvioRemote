using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace NuvioRemote;

/// <summary>
/// Answers the phone, and makes this PC findable two ways: Bonjour (Windows' own mDNS), and the search the phone does
/// for smart TVs. Both name the address on the network that leads out, not a virtual adapter's (Hyper-V, VPN, WSL).
/// </summary>
public sealed class Server : IDisposable
{
    private readonly Settings settings;
    private readonly Protocol protocol;
    private readonly CancellationTokenSource stop = new();
    private TcpListener? listener;
    private Socket? search;
    private IntPtr service;

    public int Port { get; private set; }
    public IPAddress? Address { get; }
    private readonly int interfaceIndex;

    public Server(Settings settings, Protocol protocol)
    {
        this.settings = settings;
        this.protocol = protocol;
        Address = LocalAddress();
        interfaceIndex = NetworkInterface.GetAllNetworkInterfaces()
            .Where(n => n.OperationalStatus == OperationalStatus.Up && n.Supports(NetworkInterfaceComponent.IPv4))
            .Where(n => n.GetIPProperties().UnicastAddresses.Any(a => a.Address.Equals(Address)))
            .Select(n => n.GetIPProperties().GetIPv4Properties().Index).FirstOrDefault();
    }

    /// <summary>The address Windows would use to reach the internet. Nothing is sent.</summary>
    public static IPAddress? LocalAddress()
    {
        try
        {
            using var s = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            s.Connect("8.8.8.8", 53);
            return (s.LocalEndPoint as IPEndPoint)?.Address;
        }
        catch (SocketException) { return null; }
    }

    public void Start()
    {
        for (var p = 7272; ; p++)
        {
            try
            {
                listener = new TcpListener(IPAddress.Any, p);
                listener.Start();
                Port = p;
                break;
            }
            catch (SocketException) when (p < 7280) { /* taken: the next one */ }
        }
        _ = Accept(listener);
        Announce();
        AnswerSearches();
        Log.Add($"ready at {Address}:{Port}");
    }

    private async Task Accept(TcpListener l)
    {
        while (!stop.IsCancellationRequested)
        {
            TcpClient c;
            try { c = await l.AcceptTcpClientAsync(stop.Token); }
            catch (OperationCanceledException) { return; }
            catch (ObjectDisposedException) { return; }
            catch (SocketException) { continue; }
            _ = Task.Run(() => Serve(c));
        }
    }

    private async Task Serve(TcpClient c)
    {
        using var _ = c;
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(stop.Token);
        limit.CancelAfter(15_000);
        try
        {
            var s = c.GetStream();
            var data = new MemoryStream();
            var buf = new byte[16_384];
            int end, need = 0;
            string[] lines = Array.Empty<string>();
            var action = "";
            while (true)
            {
                var n = await s.ReadAsync(buf, limit.Token);
                if (n == 0) return;
                data.Write(buf, 0, n);
                if (data.Length > 262_144) return;
                end = data.GetBuffer().AsSpan(0, (int)data.Length).IndexOf("\r\n\r\n"u8);
                if (end < 0) continue;
                lines = Encoding.UTF8.GetString(data.GetBuffer(), 0, end).Split("\r\n");
                foreach (var l in lines.Skip(1))
                {
                    var i = l.IndexOf(':');
                    if (i < 0) continue;
                    var k = l[..i].Trim().ToLowerInvariant();
                    if (k == "content-length" && !int.TryParse(l[(i + 1)..], out need)) return;
                    if (k == "soapaction") action = l[(i + 1)..].Trim();
                }
                if (need < 0) return;
                if (data.Length >= end + 4 + need) break;
            }
            var first = lines[0].Split(' ');
            if (first.Length < 2) return;
            var (code, body) = protocol.Answer(first[0], first[1], action, Encoding.UTF8.GetString(data.GetBuffer(), end + 4, need));
            var b = Encoding.UTF8.GetBytes(body);
            var status = code switch { 200 => "200 OK", 404 => "404 Not Found", _ => "500 Internal Server Error" };
            var head = Encoding.ASCII.GetBytes($"HTTP/1.1 {status}\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: {b.Length}\r\nConnection: close\r\n\r\n");
            await s.WriteAsync(head.Concat(b).ToArray(), limit.Token);
        }
        catch (Exception e) when (e is IOException or OperationCanceledException or SocketException or TimeoutException or ObjectDisposedException) { /* the phone asks again */ }
        catch (Exception e) { Log.Add("server: " + e); }
    }

    // The search phones do for smart TVs (SSDP)

    private void AnswerSearches()
    {
        try
        {
            var s = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            s.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);   // Windows has it open too
            s.Bind(new IPEndPoint(IPAddress.Any, 1900));
            s.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.AddMembership,
                new MulticastOption(IPAddress.Parse("239.255.255.250"), Address ?? IPAddress.Any));
            search = s;
            _ = Task.Run(async () =>
            {
                var buf = new byte[4096];
                while (!stop.IsCancellationRequested)
                {
                    try
                    {
                        var r = await s.ReceiveFromAsync(buf, SocketFlags.None, new IPEndPoint(IPAddress.Any, 0), stop.Token);
                        var text = Encoding.UTF8.GetString(buf, 0, r.ReceivedBytes);
                        if (!text.StartsWith("M-SEARCH", StringComparison.Ordinal)) continue;
                        var st = text.Split("\r\n").FirstOrDefault(l => l.StartsWith("ST:", StringComparison.OrdinalIgnoreCase))?[3..].Trim();
                        if (st == "ssdp:all") st = Protocol.Renderer;
                        if (st != Protocol.Renderer && st != Protocol.Transport && st != "upnp:rootdevice") continue;
                        var reply = $"HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: http://{Address}:{Port}/nuvio/{settings.Id}/description.xml\r\n" +
                            $"SERVER: Windows UPnP/1.0 NuvioRemote/1.0\r\nST: {st}\r\nUSN: uuid:{settings.Id}::{st}\r\n\r\n";
                        await s.SendToAsync(Encoding.ASCII.GetBytes(reply), SocketFlags.None, r.RemoteEndPoint);
                    }
                    catch (Exception e) when (e is OperationCanceledException or ObjectDisposedException) { return; }
                    catch (SocketException) { /* someone's port closed before the answer */ }
                }
            });
        }
        catch (SocketException e) { Log.Add("TV search not answered: " + e.Message); }
    }

    // Bonjour

    [StructLayout(LayoutKind.Sequential)]
    private struct RegisterRequest { public uint Version, InterfaceIndex; public IntPtr Instance, Callback, Context, Credentials; public int Unicast; }

    private delegate void RegisterDone(uint status, IntPtr context, IntPtr instance);
    private static readonly RegisterDone Done = (status, _, instance) =>
    {
        if (status != 0) Log.Add("Bonjour: error " + status);
        if (instance != IntPtr.Zero) DnsServiceFreeInstance(instance);
    };

    [DllImport("dnsapi.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr DnsServiceConstructInstance(string name, string host, IntPtr ip4, IntPtr ip6, ushort port, ushort priority, ushort weight,
        uint count, [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] keys, [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] values);
    [DllImport("dnsapi.dll")] private static extern void DnsServiceFreeInstance(IntPtr instance);
    [DllImport("dnsapi.dll")] private static extern uint DnsServiceRegister(ref RegisterRequest request, IntPtr cancel);
    [DllImport("dnsapi.dll")] private static extern uint DnsServiceDeRegister(ref RegisterRequest request, IntPtr cancel);
    private const uint Pending = 9506;

    private RegisterRequest Request() => new()
    {
        Version = 1, InterfaceIndex = (uint)interfaceIndex, Instance = service, Callback = Marshal.GetFunctionPointerForDelegate(Done),
    };

    private void Announce()
    {
        try
        {
            var name = settings.Name.Replace('.', ' ').Replace('\\', ' ');      // both mean something in a DNS name
            service = DnsServiceConstructInstance($"{name}._nuvioscreen._tcp.local", Environment.MachineName + ".local", IntPtr.Zero, IntPtr.Zero,
                (ushort)Port, 0, 0, 1, new[] { "id" }, new[] { settings.Id });
            var r = Request();
            var e = service == IntPtr.Zero ? 1u : DnsServiceRegister(ref r, IntPtr.Zero);
            if (e != Pending && e != 0) Log.Add("Bonjour: error " + e);
        }
        catch (EntryPointNotFoundException) { Log.Add("Bonjour needs a newer Windows; the phone's TV search still finds this PC"); }
    }

    public void Dispose()
    {
        stop.Cancel();
        listener?.Stop();
        search?.Dispose();
        if (service == IntPtr.Zero) return;
        var r = Request();
        DnsServiceDeRegister(ref r, IntPtr.Zero);
        // The instance is still being read while it signs off: a few bytes, left to the end of the app.
        service = IntPtr.Zero;
    }
}

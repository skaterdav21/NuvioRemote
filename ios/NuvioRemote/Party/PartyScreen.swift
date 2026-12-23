import Darwin
import Foundation
import Network
import SwiftUI
import UIKit

/// Makes this iPad a screen for the phone's watch party. It speaks what a smart TV's own player speaks (DLNA's
/// AVTransport over HTTP), so the phone treats it like one of the TVs: hands it the link, plays, pauses, seeks, and asks
/// where it is every second. On top of that it gives exact times, takes a speed (for lining up without a jump) and
/// request headers, which the phone uses when it sees [maker].
///
/// Found by Bonjour ("_nuvioscreen._tcp"). It also answers a DLNA search when iOS lets it have that port.
final class PartyScreen: ObservableObject {
    static let shared = PartyScreen()
    static let maker = "NuvioRemote"
    static let service = "_nuvioscreen._tcp"
    static let firstPort: UInt16 = 7272

    @Published private(set) var address: String?
    @Published private(set) var problem: String?
    /// When the phone last talked to this iPad.
    @Published private(set) var lastHeard: Date?
    /// The Watch Party page is open: keep the iPad awake for the phone.
    var waiting = false {
        didSet { Dimmer.shared.stayAwake() }
    }

    @Published var enabled: Bool = UserDefaults.standard.object(forKey: "party.enabled") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(enabled, forKey: "party.enabled")
            if enabled { start() } else { stop(); ScreenPlayer.shared.leave() }
        }
    }

    /// iOS only tells apps "iPad", so it starts as the model ("iPad Air 4") and can be renamed.
    @Published var name: String = UserDefaults.standard.string(forKey: "party.name") ?? PartyScreen.modelName

    func rename(_ s: String) {
        let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        name = t.isEmpty ? Self.modelName : String(t.prefix(40))
        UserDefaults.standard.set(name, forKey: "party.name")
        if enabled { start() }
    }

    /// Stays the same when the iPad gets another address, so the phone can follow it.
    let id: String = {
        if let s = UserDefaults.standard.string(forKey: "party.id") { return s }
        let s = UUID().uuidString.lowercased()
        UserDefaults.standard.set(s, forKey: "party.id")
        return s
    }()

    private let q = DispatchQueue(label: "party-screen")
    private var listener: NWListener?
    private var port = PartyScreen.firstPort
    private var tries = 0
    private var ssdp: DispatchSourceRead?
    private var shownName = ""

    // MARK: On and off

    private var stale = true

    /// The app came to the front. iOS closes an app's sockets while it sleeps, so after that they're opened again.
    func wake() {
        if stale { start() }
    }

    func slept() { stale = true }

    func start() {
        stale = false
        guard enabled else { return }
        let n = name
        q.async {
            self.shownName = n
            self.tries = 0
            self.port = Self.firstPort
            self.listen()
            self.answerSearches()
        }
    }

    func stop() {
        q.async {
            self.listener?.stateUpdateHandler = nil
            self.listener?.cancel()
            self.listener = nil
            self.ssdp?.cancel()
            self.ssdp = nil
            DispatchQueue.main.async { self.address = nil }
        }
    }

    private func listen() {
        listener?.stateUpdateHandler = nil
        listener?.cancel()
        let p = NWParameters.tcp
        p.allowLocalEndpointReuse = true
        guard let l = try? NWListener(using: p, on: NWEndpoint.Port(rawValue: port)!) else { return again("no port") }
        l.service = NWListener.Service(name: shownName, type: Self.service, txtRecord: NWTXTRecord(["id": id]))
        l.newConnectionHandler = { [weak self] c in self?.serve(c) }
        l.stateUpdateHandler = { [weak self, weak l] s in
            guard let self, let l, l === self.listener else { return }
            switch s {
            case .ready:
                let host = TvFinder.ownAddresses().first
                let port = self.port
                DispatchQueue.main.async {
                    self.address = host.map { "\($0):\(port)" }
                    self.problem = host == nil ? "Not on Wi-Fi" : nil
                }
            case .failed(let e): self.again(e.localizedDescription)
            default: break
            }
        }
        listener = l
        l.start(queue: q)
    }

    private func again(_ why: String) {
        listener?.stateUpdateHandler = nil
        listener?.cancel()
        listener = nil
        tries += 1
        guard tries < 8 else {
            DispatchQueue.main.async { self.address = nil; self.problem = why }
            return
        }
        if tries > 3 { port = Self.firstPort + UInt16(tries - 3) }
        q.asyncAfter(deadline: .now() + 0.7) { if self.listener == nil { self.listen() } }
    }

    // MARK: HTTP

    private func serve(_ c: NWConnection) {
        c.start(queue: q)
        q.asyncAfter(deadline: .now() + 15) { c.cancel() }
        receive(c, Data())
    }

    private func receive(_ c: NWConnection, _ sofar: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, done, error in
            guard let self else { return c.cancel() }
            var all = sofar
            if let data { all.append(data) }
            guard all.count < 262_144 else { return c.cancel() }
            if let r = Request(all) {
                let a = self.answer(r)
                c.send(content: a, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in c.cancel() })
            } else if done || error != nil {
                c.cancel()
            } else {
                self.receive(c, all)
            }
        }
    }

    /// A whole request, or nil while some of it is still on its way.
    struct Request {
        let method: String
        let path: String
        let headers: [String: String]
        let body: String

        init?(_ d: Data) {
            guard let end = d.range(of: Data("\r\n\r\n".utf8)) else { return nil }
            let lines = String(decoding: d[d.startIndex..<end.lowerBound], as: UTF8.self).components(separatedBy: "\r\n")
            let first = lines[0].split(separator: " ")
            guard first.count >= 2 else { return nil }
            var h: [String: String] = [:]
            for l in lines.dropFirst() {
                guard let i = l.firstIndex(of: ":") else { continue }
                h[l[..<i].lowercased()] = l[l.index(after: i)...].trimmingCharacters(in: .whitespaces)
            }
            let need = max(0, Int(h["content-length"] ?? "0") ?? 0)
            let rest = d[end.upperBound...]
            guard rest.count >= need else { return nil }
            method = String(first[0])
            path = String(first[1])
            headers = h
            body = String(decoding: rest.prefix(need), as: UTF8.self)
        }
    }

    private func answer(_ r: Request) -> Data {
        if r.method == "POST", r.path.hasSuffix("/control") {
            DispatchQueue.main.async { self.lastHeard = Date() }
            let action = (r.headers["soapaction"] ?? "").replacingOccurrences(of: "\"", with: "").components(separatedBy: "#").last ?? ""
            let service = r.path.contains("/rc/") ? Self.rendering : Self.transport
            guard let out = act(action, r.body) else {
                return http("500 Internal Server Error", Self.fault(401, "Invalid Action"))
            }
            if let e = out.error { return http("500 Internal Server Error", Self.fault(e.0, e.1)) }
            let args = out.values.map { "<\($0.0)>\(Self.escape($0.1))</\($0.0)>" }.joined()
            return http("200 OK", Self.head + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:\(action)Response xmlns:u=\"\(service)\">\(args)</u:\(action)Response></s:Body></s:Envelope>")
        }
        if r.method == "GET", r.path.hasSuffix("/description.xml") { return http("200 OK", description()) }
        if r.method == "GET", r.path.hasSuffix("/scpd.xml") {
            return http("200 OK", Self.head + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><actionList/><serviceStateTable/></scpd>")
        }
        return http("404 Not Found", "")
    }

    private func http(_ status: String, _ body: String) -> Data {
        let b = Data(body.utf8)
        return Data("HTTP/1.1 \(status)\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: \(b.count)\r\nServer: iOS UPnP/1.0 NuvioRemote/1.0\r\nConnection: close\r\n\r\n".utf8) + b
    }

    // MARK: AVTransport

    private struct Out {
        var values: [(String, String)] = []
        var error: (Int, String)?
    }

    private func act(_ action: String, _ body: String) -> Out? {
        let player = ScreenPlayer.shared
        switch action {
        case "SetAVTransportURI":
            let link = Self.tag(body, "CurrentURI") ?? ""
            guard let u = URL(string: link), u.scheme == "http" || u.scheme == "https" else { return Out(error: (716, "Resource not found")) }
            let meta = Self.tag(body, "CurrentURIMetaData") ?? ""
            var headers: [String: String] = [:]
            if let b64 = Self.tag(meta, "desc"), let d = Data(base64Encoded: b64),
               let o = try? JSONSerialization.jsonObject(with: d) as? [String: String] { headers = o }
            player.open(link, title: Self.tag(meta, "title") ?? "Watch party", headers: headers)
            return Out()
        case "Play": player.play(); return Out()
        case "Pause": player.pause(); return Out()
        case "Stop": player.stop(); return Out()
        case "Seek":
            guard let ms = Self.parseTime(Self.tag(body, "Target") ?? "") else { return Out(error: (711, "Illegal seek target")) }
            player.seek(partyMs: ms)
            return Out()
        case "X_SetSpeed":
            guard let s = Double(Self.tag(body, "Speed") ?? "") else { return Out(error: (717, "Play speed not supported")) }
            player.speed(s)
            return Out()
        case "X_Dim":
            let on = Self.tag(body, "On") == "1"
            DispatchQueue.main.async { on ? Dimmer.shared.dimNow() : Dimmer.shared.wake() }
            return Out()
        case "X_SetLevel":
            guard let l = Int(Self.tag(body, "Level") ?? "") else { return Out(error: (402, "Invalid Args")) }
            player.level(l)
            return Out()
        case "X_Volume":
            guard let v = Int(Self.tag(body, "Step") ?? "") else { return Out(error: (402, "Invalid Args")) }
            player.volume(step: min(100, max(-100, v)))
            return Out()
        case "GetTransportInfo":
            let s = player.snapshot()
            return Out(values: [("CurrentTransportState", s.state), ("CurrentTransportStatus", s.failed ? "ERROR_OCCURRED" : "OK"),
                                ("CurrentSpeed", s.speed == 1 ? "1" : String(format: "%.3f", s.speed)),
                                ("X_SoundHere", s.soundHere ? "1" : "0"),
                                ("X_Dimmed", DispatchQueue.main.sync { Dimmer.shared.dimmed } ? "1" : "0")])
        case "GetPositionInfo":
            let s = player.snapshotPosition()
            return Out(values: [("Track", "1"), ("TrackDuration", Self.formatTime(s.durationMs)), ("TrackMetaData", ""), ("TrackURI", s.url),
                                ("RelTime", Self.formatTime(s.positionMs)), ("AbsTime", Self.formatTime(s.positionMs)),
                                ("RelCount", "2147483647"), ("AbsCount", "2147483647")])
        case "GetMediaInfo":
            let s = player.snapshotPosition()
            return Out(values: [("NrTracks", s.url.isEmpty ? "0" : "1"), ("MediaDuration", Self.formatTime(s.durationMs)), ("CurrentURI", s.url),
                                ("CurrentURIMetaData", ""), ("NextURI", ""), ("NextURIMetaData", ""), ("PlayMedium", "NETWORK"),
                                ("RecordMedium", "NOT_IMPLEMENTED"), ("WriteStatus", "NOT_IMPLEMENTED")])
        case "SetVolume":
            if let v = Int(Self.tag(body, "DesiredVolume") ?? "") { player.volume(v) }
            return Out()
        default: return nil
        }
    }

    private func description() -> String {
        func service(_ type: String, _ path: String) -> String {
            let short = type.contains("AVTransport") ? "AVTransport" : "RenderingControl"
            return "<service><serviceType>\(type)</serviceType><serviceId>urn:upnp-org:serviceId:\(short)</serviceId>" +
                "<SCPDURL>/nuvio/\(id)/\(path)/scpd.xml</SCPDURL><controlURL>/nuvio/\(id)/\(path)/control</controlURL><eventSubURL></eventSubURL></service>"
        }
        return Self.head + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device>" +
            "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>\(Self.escape(shownName))</friendlyName>" +
            "<manufacturer>\(Self.maker)</manufacturer><modelName>\(Self.escape(Self.modelName))</modelName><UDN>uuid:\(id)</UDN>" +
            "<serviceList>\(service(Self.transport, "av"))\(service(Self.rendering, "rc"))</serviceList></device></root>"
    }

    // MARK: DLNA search

    /// Answers searches sent straight to this iPad (the phone tries every address). iOS keeps multicast for apps with
    /// a paid account's permission, and may keep the port too: then Bonjour does it alone.
    private func answerSearches() {
        ssdp?.cancel()
        ssdp = nil
        let fd = socket(AF_INET, SOCK_DGRAM, 0)
        guard fd >= 0 else { return }
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, &one, socklen_t(MemoryLayout<Int32>.size))
        var a = sockaddr_in()
        a.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        a.sin_family = sa_family_t(AF_INET)
        a.sin_port = UInt16(1900).bigEndian
        a.sin_addr.s_addr = INADDR_ANY
        let ok = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
        guard ok == 0 else { close(fd); return }
        _ = fcntl(fd, F_SETFL, O_NONBLOCK)
        let src = DispatchSource.makeReadSource(fileDescriptor: fd, queue: q)
        src.setCancelHandler { close(fd) }
        src.setEventHandler { [weak self] in
            var buf = [UInt8](repeating: 0, count: 2048)
            var from = sockaddr_storage()
            var len = socklen_t(MemoryLayout<sockaddr_storage>.size)
            let n = withUnsafeMutablePointer(to: &from) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(fd, &buf, buf.count, 0, $0, &len) } }
            guard let self, n > 0 else { return }
            let text = String(decoding: buf[0..<n], as: UTF8.self)
            guard text.hasPrefix("M-SEARCH"), let host = TvFinder.ownAddresses().first else { return }
            let wanted = text.components(separatedBy: "\r\n").first { $0.lowercased().hasPrefix("st:") }?.dropFirst(3).trimmingCharacters(in: .whitespaces) ?? ""
            let renderer = "urn:schemas-upnp-org:device:MediaRenderer:1"
            guard ["ssdp:all", "upnp:rootdevice", renderer, Self.transport].contains(wanted) else { return }
            let st = wanted == "ssdp:all" ? renderer : wanted
            let reply = [UInt8]("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: http://\(host):\(self.port)/nuvio/\(self.id)/description.xml\r\nSERVER: iOS UPnP/1.0 NuvioRemote/1.0\r\nST: \(st)\r\nUSN: uuid:\(self.id)::\(st)\r\n\r\n".utf8)
            _ = withUnsafePointer(to: &from) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { sendto(fd, reply, reply.count, 0, $0, len) } }
        }
        src.resume()
        ssdp = src
    }

    // MARK: Text

    static let transport = "urn:schemas-upnp-org:service:AVTransport:1"
    static let rendering = "urn:schemas-upnp-org:service:RenderingControl:1"
    private static let head = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"

    private static func fault(_ code: Int, _ text: String) -> String {
        head + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>\(code)</errorCode><errorDescription>\(text)</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"
    }

    static func tag(_ xml: String, _ name: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: "<(?:\\w+:)?\(name)(?:\\s[^>]*)?>(.*?)</(?:\\w+:)?\(name)>", options: .dotMatchesLineSeparators),
              let m = re.firstMatch(in: xml, range: NSRange(xml.startIndex..., in: xml)), let r = Range(m.range(at: 1), in: xml) else { return nil }
        return unescape(String(xml[r])).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;").replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;").replacingOccurrences(of: "'", with: "&apos;")
    }

    static func unescape(_ s: String) -> String {
        s.replacingOccurrences(of: "&lt;", with: "<").replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&apos;", with: "'").replacingOccurrences(of: "&amp;", with: "&")
    }

    /// "1:02:03" and "1:02:03.250" to milliseconds.
    static func parseTime(_ s: String) -> Int64? {
        let p = s.split(separator: ":")
        guard p.count == 3, let h = Int64(p[0]), let m = Int64(p[1]), let sec = Double(p[2]), h >= 0, h < 1000, m >= 0, sec >= 0, sec < 3600 else { return nil }
        return (h * 60 + m) * 60_000 + Int64((sec * 1000).rounded())
    }

    /// Always with milliseconds, and never a round second: the phone takes "0:42:07.000" for a TV that only knows seconds.
    static func formatTime(_ ms: Int64) -> String {
        let v = max(0, ms) % 1000 == 0 && ms > 0 ? ms + 1 : max(0, ms)
        return String(format: "%lld:%02lld:%02lld.%03lld", v / 3_600_000, v / 60_000 % 60, v / 1000 % 60, v % 1000)
    }

    static let modelName: String = {
        var u = utsname()
        uname(&u)
        let raw = withUnsafePointer(to: &u.machine) { $0.withMemoryRebound(to: CChar.self, capacity: 256) { String(cString: $0) } }
        let known: [String: String] = [
            "iPad5,3": "iPad Air 2", "iPad5,4": "iPad Air 2", "iPad5,1": "iPad mini 4", "iPad5,2": "iPad mini 4",
            "iPad6,11": "iPad 5", "iPad6,12": "iPad 5", "iPad7,5": "iPad 6", "iPad7,6": "iPad 6",
            "iPad7,11": "iPad 7", "iPad7,12": "iPad 7", "iPad11,3": "iPad Air 3", "iPad11,4": "iPad Air 3",
            "iPad13,1": "iPad Air 4", "iPad13,2": "iPad Air 4", "iPad11,6": "iPad 8", "iPad11,7": "iPad 8",
            "iPad12,1": "iPad 9", "iPad12,2": "iPad 9", "iPad13,18": "iPad 10", "iPad13,19": "iPad 10",
            "iPad13,16": "iPad Air 5", "iPad13,17": "iPad Air 5", "iPad11,1": "iPad mini 5", "iPad11,2": "iPad mini 5",
            "iPad14,1": "iPad mini 6", "iPad14,2": "iPad mini 6",
        ]
        return known[raw] ?? UIDevice.current.model
    }()
}

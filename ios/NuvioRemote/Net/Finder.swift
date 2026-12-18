import Foundation
import Darwin

/// Finds the TVs on the Wi-Fi by what they announce (Bonjour), so there's no address to type:
///  - "_androidtvremote2._tcp": every Google TV, with its name ("Living room TV").
///  - "_adb._tcp" on port 5555: ADB over the network, what the remote talks to.
/// Matched by IPv4 address. Callbacks on the main thread.
final class TvFinder: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    struct Found: Hashable {
        let host: String
        let name: String
        let ready: Bool
    }

    var onChange: ([Found]) -> Void = { _ in }

    private var browsers: [NetServiceBrowser] = []
    private var resolving: [NetService] = []
    private var names: [String: String] = [:]
    private var adb: Set<String> = []

    func start() {
        stop()
        names.removeAll()
        adb.removeAll()
        for type in ["_androidtvremote2._tcp.", "_adb._tcp."] {
            let b = NetServiceBrowser()
            b.delegate = self
            b.searchForServices(ofType: type, inDomain: "local.")
            browsers.append(b)
        }
    }

    func stop() {
        browsers.forEach { $0.stop() }
        browsers.removeAll()
        resolving.forEach { $0.stop() }
        resolving.removeAll()
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        service.delegate = self
        resolving.append(service)
        service.resolve(withTimeout: 5)
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard let host = sender.addresses?.compactMap(Self.ipv4).first, !Self.ownAddresses().contains(host) else { return }
        if sender.type.contains("androidtvremote") {
            names[host] = sender.name
        } else if sender.port == 5555 {
            adb.insert(host)
        }
        publish()
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {}

    private func publish() {
        var hosts = Array(names.keys)
        for h in adb where names[h] == nil { hosts.append(h) }
        let list = hosts.map { Found(host: $0, name: names[$0] ?? "Android TV", ready: adb.contains($0)) }
            .sorted { ($0.ready ? 0 : 1, $0.name) < ($1.ready ? 0 : 1, $1.name) }
        DispatchQueue.main.async { self.onChange(list) }
    }

    static func ipv4(_ data: Data) -> String? {
        data.withUnsafeBytes { raw -> String? in
            guard let sa = raw.baseAddress?.assumingMemoryBound(to: sockaddr.self), sa.pointee.sa_family == UInt8(AF_INET) else { return nil }
            var addr = raw.baseAddress!.assumingMemoryBound(to: sockaddr_in.self).pointee.sin_addr
            var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            inet_ntop(AF_INET, &addr, &buf, socklen_t(INET_ADDRSTRLEN))
            return String(cString: buf)
        }
    }

    /// This iPad's IPv4 addresses (Wi-Fi first).
    static func ownAddresses() -> [String] {
        var out: [(String, String)] = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return [] }
        defer { freeifaddrs(ifaddr) }
        var p: UnsafeMutablePointer<ifaddrs>? = first
        while let i = p {
            if let a = i.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET) {
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                getnameinfo(a, socklen_t(a.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST)
                let name = String(cString: i.pointee.ifa_name)
                let ip = String(cString: host)
                if !ip.hasPrefix("127.") { out.append((name, ip)) }
            }
            p = i.pointee.ifa_next
        }
        return out.sorted { ($0.0 == "en0" ? 0 : 1) < ($1.0 == "en0" ? 0 : 1) }.map { $0.1 }
    }

    /// The Wi-Fi's /24 ("192.168.1"), from this iPad's address.
    static func wifiBase() -> String? {
        guard let ip = ownAddresses().first else { return nil }
        let parts = ip.split(separator: ".")
        return parts.count == 4 ? parts.prefix(3).joined(separator: ".") : nil
    }
}

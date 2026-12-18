import Foundation

/// Computers running Nuvio Desktop with the remote's receiver (macOS and Windows builds from this repo): found by
/// asking every address on the Wi-Fi, then driven like a TV box.
enum Computers {
    static let port = 7171

    struct Computer: Hashable, Codable {
        let host: String
        let port: Int
        let name: String
        let os: String
        var build: Int = 0
        var update: Int = 0
    }

    struct State: Equatable {
        let screen: String
        let title: String
        let episode: String
        let playing: Bool
        let metaId: String
        let type: String
        let positionMs: Int64
        let durationMs: Int64
    }

    private static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 2
        c.timeoutIntervalForResource = 4
        c.httpMaximumConnectionsPerHost = 4
        return URLSession(configuration: c)
    }()

    static func probe(_ host: String) async -> Computer? {
        for p in [port, port + 1] {
            guard let url = URL(string: "http://\(host):\(p)/nuvio-remote") else { continue }
            var req = URLRequest(url: url)
            req.timeoutInterval = 1.2
            guard let r = try? await session.data(for: req), (r.1 as? HTTPURLResponse)?.statusCode == 200,
                  let o = try? JSONSerialization.jsonObject(with: r.0) as? [String: Any],
                  (o["receiver"] as? Int ?? 0) >= 1 else { continue }
            let name = (o["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? host
            return Computer(host: host, port: p, name: name, os: o["os"] as? String ?? "", build: o["build"] as? Int ?? 0, update: o["update"] as? Int ?? 0)
        }
        return nil
    }

    /// Sweeps the Wi-Fi's /24 (a few seconds), [progress] 0...1 as it goes.
    static func sweep(known: [Computer], progress: @escaping @MainActor (Double) -> Void) async -> [Computer] {
        var hits: [Computer] = []
        for c in known { if let h = await probe(c.host) { hits.append(h) } }
        guard let base = TvFinder.wifiBase() else { return hits }
        let own = Set(TvFinder.ownAddresses())
        let hosts = (1...254).map { "\(base).\($0)" }.filter { !own.contains($0) && !hits.map(\.host).contains($0) }
        var done = 0
        for batch in stride(from: 0, to: hosts.count, by: 32).map({ Array(hosts[$0..<min($0 + 32, hosts.count)]) }) {
            let found = await withTaskGroup(of: Computer?.self) { g -> [Computer] in
                for h in batch { g.addTask { await probe(h) } }
                var r: [Computer] = []
                for await c in g { if let c { r.append(c) } }
                return r
            }
            hits += found
            done += batch.count
            let fraction = Double(done) / Double(hosts.count)
            await progress(fraction)
        }
        return hits.sorted { $0.name.lowercased() < $1.name.lowercased() }
    }

    private static func post(_ c: Computer, _ path: String, _ body: String) async throws -> String {
        var req = URLRequest(url: URL(string: "http://\(c.host):\(c.port)\(path)")!)
        req.httpMethod = "POST"
        req.timeoutInterval = 8
        req.setValue("text/plain; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(body.utf8)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let text = String(decoding: data, as: UTF8.self)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw AdbError.refused(text.isEmpty ? "\(c.name) answered \(code)." : text) }
        return text
    }

    static func open(_ c: Computer, _ uri: String) async throws { _ = try await post(c, "/open", uri) }

    @discardableResult
    static func command(_ c: Computer, _ name: String) async throws -> Bool {
        try await post(c, "/command", name).trimmingCharacters(in: .whitespacesAndNewlines) == "ok"
    }

    @discardableResult
    static func update(_ c: Computer) async throws -> Bool {
        try await post(c, "/update", "").trimmingCharacters(in: .whitespacesAndNewlines) == "ok"
    }

    static func state(_ c: Computer) async -> State? {
        guard let url = URL(string: "http://\(c.host):\(c.port)/state"),
              let r = try? await session.data(from: url), (r.1 as? HTTPURLResponse)?.statusCode == 200,
              let o = try? JSONSerialization.jsonObject(with: r.0) as? [String: Any] else { return nil }
        func s(_ k: String) -> String { o[k] as? String ?? "" }
        func n(_ k: String) -> Int64 { (o[k] as? NSNumber)?.int64Value ?? 0 }
        return State(screen: s("screen"), title: s("title"), episode: s("episode"), playing: o["playing"] as? Bool ?? false,
                     metaId: s("metaId"), type: s("type"), positionMs: n("positionMs"), durationMs: n("durationMs"))
    }
}

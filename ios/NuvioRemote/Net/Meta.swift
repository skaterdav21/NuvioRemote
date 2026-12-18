import Foundation

/// Titles from Cinemeta, the free catalog Stremio and Nuvio use (no key).
enum Meta {
    struct Item: Identifiable, Hashable, Codable {
        let id: String
        let name: String
        let series: Bool
        var poster: String? = nil
        var background: String? = nil
        var logo: String? = nil
        var year: String? = nil
        var rating: String? = nil
        var genres: [String] = []
    }

    struct Episode: Identifiable, Hashable {
        var id: String { "\(season):\(episode)" }
        let season: Int
        let episode: Int
        let name: String
        let thumbnail: String?
        let overview: String?
        let released: Date?
        var aired: Bool { released == nil || released! < Date() }
    }

    struct Details {
        let item: Item
        let description: String?
        let runtime: String?
        let cast: [String]
        let episodes: [Episode]
        var seasons: [Int] { Array(Set(episodes.map(\.season))).sorted { ($0 == 0 ? 1 : 0, $0) < ($1 == 0 ? 1 : 0, $1) } }
    }

    static let base = "https://v3-cinemeta.strem.io"
    static let homeRows: [(String, String, String)] = [
        ("Popular movies", "movie", "top"),
        ("Popular shows", "series", "top"),
        ("Featured movies", "movie", "imdbRating"),
        ("Featured shows", "series", "imdbRating"),
        ("New movies", "movie", "year"),
    ]

    private static var pages: [String: Details] = [:]
    private static var rows: [String: [Item]] = [:]
    private static let lock = NSLock()

    static func search(_ query: String) async -> [Item] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return [] }
        let enc = q.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(CharacterSet(charactersIn: "/="))) ?? q
        async let movies = list("\(base)/catalog/movie/top/search=\(enc).json")
        async let shows = list("\(base)/catalog/series/top/search=\(enc).json")
        let lower = q.lowercased()
        func score(_ i: Item) -> Int {
            let n = i.name.lowercased()
            if n == lower { return 3 }
            if n.hasPrefix(lower) { return 2 }
            if n.contains(lower) { return 1 }
            return 0
        }
        let all = Array((await movies).enumerated()) + Array((await shows).enumerated())
        var seen = Set<String>()
        return all.sorted { (-score($0.element), $0.offset) < (-score($1.element), $1.offset) }
            .map(\.element).filter { seen.insert($0.id).inserted }
    }

    static func catalog(_ type: String, _ catalog: String) async -> [Item] {
        let key = "\(type)/\(catalog)"
        lock.lock(); let cached = rows[key]; lock.unlock()
        if let cached { return cached }
        let r = await list("\(base)/catalog/\(type)/\(catalog).json")
        if !r.isEmpty { lock.lock(); rows[key] = r; lock.unlock() }
        return r
    }

    static func details(_ id: String, series: Bool?) async -> Details? {
        lock.lock(); let cached = pages[id]; lock.unlock()
        if let cached { return cached }
        var found: Details?
        switch series {
        case .some(true): found = await page("series", id)
        case .some(false): found = await page("movie", id)
        case .none:
            async let m = page("movie", id)
            async let s = page("series", id)
            let mv = await m
            let sv = await s
            found = mv ?? sv
        }
        if let found { lock.lock(); pages[id] = found; lock.unlock() }
        return found
    }

    private static func page(_ type: String, _ id: String) async -> Details? {
        guard let o = await get("\(base)/meta/\(type)/\(id).json"), let m = o["meta"] as? [String: Any],
              let name = m["name"] as? String, !name.isEmpty else { return nil }
        // The wrong type redirects to the other one: only keep the answer for the type asked.
        if let t = m["type"] as? String, t != type { return nil }
        var it = item(m, series: type == "series")
        it = Item(id: id, name: it.name, series: it.series, poster: it.poster, background: it.background, logo: it.logo, year: it.year, rating: it.rating, genres: it.genres)
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var eps: [Episode] = []
        if type == "series", let videos = m["videos"] as? [[String: Any]] {
            var seen = Set<String>()
            for v in videos {
                let season = v["season"] as? Int ?? -1
                let episode = (v["episode"] as? Int) ?? (v["number"] as? Int) ?? -1
                guard season >= 0, episode >= 0, seen.insert("\(season):\(episode)").inserted else { continue }
                let rel = (v["released"] as? String).flatMap { iso.date(from: $0) ?? ISO8601DateFormatter().date(from: $0) }
                eps.append(Episode(season: season, episode: episode,
                                   name: text(v, "name") ?? text(v, "title") ?? "Episode \(episode)",
                                   thumbnail: text(v, "thumbnail").flatMap { $0.hasPrefix("http") ? $0 : nil },
                                   overview: text(v, "overview") ?? text(v, "description"), released: rel))
            }
            eps.sort { ($0.season, $0.episode) < ($1.season, $1.episode) }
        }
        return Details(item: it, description: text(m, "description"), runtime: text(m, "runtime"),
                       cast: Array(((m["cast"] as? [String]) ?? []).prefix(4)), episodes: eps)
    }

    private static func list(_ url: String) async -> [Item] {
        guard let o = await get(url), let metas = o["metas"] as? [[String: Any]] else { return [] }
        return metas.compactMap { m in
            let id = (m["imdb_id"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? (m["id"] as? String ?? "")
            guard id.hasPrefix("tt"), let n = m["name"] as? String, !n.isEmpty else { return nil }
            return item(m, series: (m["type"] as? String) == "series")
        }
    }

    private static func item(_ m: [String: Any], series: Bool) -> Item {
        let id = (m["imdb_id"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? (m["id"] as? String ?? "")
        func http(_ k: String) -> String? { text(m, k).flatMap { $0.hasPrefix("http") ? $0 : nil } }
        return Item(id: id, name: m["name"] as? String ?? "", series: series, poster: http("poster"), background: http("background"),
                    logo: http("logo"), year: text(m, "releaseInfo") ?? text(m, "year"), rating: text(m, "imdbRating"),
                    genres: Array(((m["genres"] as? [String]) ?? (m["genre"] as? [String]) ?? []).prefix(3)))
    }

    static func text(_ m: [String: Any], _ k: String) -> String? {
        if let s = m[k] as? String {
            let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
            return t.isEmpty || t == "null" ? nil : t
        }
        if let n = m[k] as? NSNumber { return n.stringValue }
        return nil
    }

    private static func get(_ url: String) async -> [String: Any]? {
        guard let u = URL(string: url) else { return nil }
        var req = URLRequest(url: u)
        req.timeoutInterval = 10
        guard let r = try? await URLSession.shared.data(for: req), (r.1 as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return try? JSONSerialization.jsonObject(with: r.0) as? [String: Any]
    }
}

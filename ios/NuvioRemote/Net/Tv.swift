import Foundation

/// Android key codes the remote sends (`input keyevent`).
enum Key: Int {
    case up = 19, down = 20, left = 21, right = 22, ok = 23
    case back = 4, home = 3, menu = 82
    case playPause = 85, fastForward = 90, rewind = 89
    case pause = 127, stop = 86
    case volumeUp = 24, volumeDown = 25, mute = 164
    case power = 26, settings = 176, search = 84

    /// The command a computer running Nuvio Desktop takes for this key (nil: it has none).
    var computerCommand: String? {
        switch self {
        case .playPause, .ok: return "play_pause"
        case .pause: return "pause"
        case .rewind, .left: return "seek_back"
        case .fastForward, .right: return "seek_forward"
        case .volumeUp, .up: return "volume_up"
        case .volumeDown, .down: return "volume_down"
        case .back: return "back"
        case .menu: return "chrome"
        default: return nil
        }
    }
}

/// A title to open on the TV.
struct TitleRef: Hashable {
    let imdbId: String
    let name: String
    let series: Bool
    var season: Int = 0
    var episode: Int = 0

    var videoId: String { series ? "\(imdbId):\(season):\(episode)" : imdbId }
}

/// What a TV's player is doing, from `dumpsys media_session`.
struct Reading: Equatable {
    enum Play { case none, stopped, paused, playing, buffering, error, other }
    let pkg: String
    let play: Play
    let positionMs: Int64
    let speed: Double
    let title: String
    let subtitle: String

    static func play(_ s: Int) -> Play {
        switch s {
        case 0: return .none
        case 1: return .stopped
        case 2: return .paused
        case 3: return .playing
        case 6, 8: return .buffering
        case 7: return .error
        default: return .other
        }
    }
}

/// The texts that go to and come from the TV, ported from the Android app's Wire.kt and TvLink.kt.
enum Wire {
    static let nuvioPackages = [
        "com.nuvio.tv.notflixlauncher", "com.nuvio.tv.notflixlauncher.test",
        "com.nuvio.tv.launcher", "com.nuvio.tv.launcher.test",
        "com.notflix.tv",
        "com.nuvio.tv", "com.nuvio.app", "com.nuviodebug.com", "com.nuvio.appdebug",
    ]
    static let main = "com.nuvio.tv.MainActivity"
    static let frontCommand = "dumpsys window | grep -m 1 -E 'mCurrentFocus=|mFocusedApp='"

    static func quote(_ s: String) -> String { "'" + s.replacingOccurrences(of: "'", with: "'\\''") + "'" }

    static func looksNuvio(_ pkg: String) -> Bool {
        let p = pkg.lowercased()
        return (p.contains("nuvio") || p.contains("notflix")) && !p.contains("remote") && !p.contains("updater") && !p.contains("setup")
    }

    static func isNuvio(_ pkg: String) -> Bool { nuvioPackages.contains(pkg) || looksNuvio(pkg) }

    static func parsePackages(_ out: String) -> Set<String> {
        Set(out.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { $0.hasPrefix("package:") }.map { String($0.dropFirst(8)) })
    }

    static func nuvioIn(_ installed: Set<String>) -> String? {
        nuvioPackages.first { installed.contains($0) } ?? installed.sorted().first(where: looksNuvio)
    }

    /// Opens a title in Nuvio's stream picker (the extras Nuvio writes to its own Continue Watching row).
    static func openCommand(_ t: TitleRef, pkg: String) -> String {
        var s = "am start -n \(pkg)/\(main) -f 0x14000000"
        s += " --es contentId \(quote(t.imdbId))"
        s += " --es contentType \(t.series ? "series" : "movie")"
        s += " --es videoId \(quote(t.videoId))"
        s += " --es launchMode stream"
        s += " --es name \(quote(t.name))"
        if t.series { s += " --ei season \(t.season) --ei episode \(t.episode)" }
        return s
    }

    static func linkCommand(pkg: String, uri: String) -> String {
        "am start -a android.intent.action.VIEW -d \(quote(uri)) -f 0x14000000 \(pkg)"
    }

    static func searchCommand(pkg: String, words: String) -> String {
        "am start -n \(pkg)/\(main) -f 0x14000000 -a android.intent.action.SEARCH --es query \(quote(words))"
    }

    static func pageLink(_ id: String, series: Bool) -> String {
        "nuvio://meta?type=\(series ? "series" : "movie")&id=\(id)"
    }

    /// `cat /proc/uptime; dumpsys media_session`: the playing session, else the one updated last.
    static func parseDumpsys(_ output: String, pkg: String = "*") -> Reading? {
        let lines = output.components(separatedBy: .newlines)
        let now: Int64? = lines.first.flatMap { Double($0.trimmingCharacters(in: .whitespaces).split(separator: " ").first ?? "") }.map { Int64($0 * 1000) }
        struct S { var pkg: String; var state = -1; var position: Int64 = -1; var speed = 0.0; var updated: Int64 = 0; var title = ""; var subtitle = "" }
        var found: [S] = []
        var current: Int? = nil
        for raw in lines {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("package=") {
                let name = String(line.dropFirst(8)).trimmingCharacters(in: .whitespaces)
                if pkg == "*" || name == pkg { found.append(S(pkg: name)); current = found.count - 1 } else { current = nil }
                continue
            }
            guard let c = current else { continue }
            if line.hasPrefix("state=PlaybackState") {
                found[c].state = Int(match(line, #"\{state=(?:\w+\()?(\d+)"#) ?? "") ?? -1
                found[c].position = Int64(match(line, #"(?<!buffered )position=(-?\d+)"#) ?? "") ?? -1
                found[c].speed = Double(match(line, #"speed=(-?[\d.]+)"#) ?? "") ?? 0
                found[c].updated = Int64(match(line, #"updated=(\d+)"#) ?? "") ?? 0
            } else if line.hasPrefix("metadata:"), let r = line.range(of: "description=") {
                let parts = line[r.upperBound...].components(separatedBy: ", ")
                let t = parts.first?.trimmingCharacters(in: .whitespaces) ?? ""
                let s = parts.count > 1 ? parts[1].trimmingCharacters(in: .whitespaces) : ""
                found[c].title = t == "null" ? "" : t
                found[c].subtitle = s == "null" ? "" : s
            }
        }
        guard let best = found.filter({ $0.state >= 0 }).max(by: { a, b in
            let ka = (a.state == 3 || a.state == 6 ? Int64(1) << 60 : 0) + a.updated
            let kb = (b.state == 3 || b.state == 6 ? Int64(1) << 60 : 0) + b.updated
            return ka < kb
        }) else { return nil }
        var position = best.position
        if best.state == 3, position >= 0, let now, best.updated > 0 {
            position += Int64(Double(now - best.updated) * (best.speed > 0 ? best.speed : 1))
        }
        return Reading(pkg: best.pkg, play: Reading.play(best.state), positionMs: position, speed: best.speed, title: best.title, subtitle: best.subtitle)
    }

    static func match(_ s: String, _ pattern: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern),
              let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)), m.numberOfRanges > 1,
              let r = Range(m.range(at: 1), in: s) else { return nil }
        return String(s[r])
    }

    /// A friendly name for an app package ("com.brouken.player" → "Just Player").
    static func appName(_ pkg: String) -> String {
        let known: [String: String] = [
            "com.nuvio.tv.notflixlauncher": "Notflix Launcher", "com.nuvio.tv.launcher": "Nuvio Launcher",
            "com.notflix.tv": "Notflix", "com.nuvio.tv": "Nuvio", "com.nuvio.app": "Nuvio",
            "com.brouken.player": "Just Player", "org.videolan.vlc": "VLC", "is.xyz.mpv": "mpv",
            "com.google.android.youtube.tv": "YouTube", "com.teamsmart.videomanager.tv": "SmartTube",
            "com.netflix.ninja": "Netflix", "com.plexapp.android": "Plex",
        ]
        if let k = known[pkg] { return k }
        if looksNuvio(pkg) { return "Nuvio" }
        return pkg.split(separator: ".").last.map { $0.prefix(1).uppercased() + $0.dropFirst() } ?? pkg
    }
}

/// Commands for one TV box, over its kept ADB connection.
enum TvBox {
    static func press(_ host: String, _ key: Key) async throws {
        _ = try await Adb.shared.shell(host, "input keyevent \(key.rawValue)")
    }

    static func longPress(_ host: String, _ key: Key) async throws {
        _ = try await Adb.shared.shell(host, "input keyevent --longpress \(key.rawValue)")
    }

    static func nuvio(_ host: String) async throws -> String {
        let pkgs = Wire.parsePackages(try await Adb.shared.shell(host, "pm list packages"))
        guard let p = Wire.nuvioIn(pkgs) else { throw AdbError.refused("Nuvio isn't installed on that TV.") }
        return p
    }

    static func open(_ host: String, _ t: TitleRef) async throws {
        let out = try await Adb.shared.shell(host, Wire.openCommand(t, pkg: try await nuvio(host)), timeout: 40)
        if out.contains("Error") { throw AdbError.refused(out.trimmingCharacters(in: .whitespacesAndNewlines)) }
    }

    static func openLink(_ host: String, _ uri: String) async throws {
        let out = try await Adb.shared.shell(host, Wire.linkCommand(pkg: try await nuvio(host), uri: uri))
        if out.contains("Error") { throw AdbError.refused(out.trimmingCharacters(in: .whitespacesAndNewlines)) }
    }

    static func search(_ host: String, _ words: String) async throws {
        let out = try await Adb.shared.shell(host, Wire.searchCommand(pkg: try await nuvio(host), words: words))
        if out.contains("Error") { throw AdbError.refused(out.trimmingCharacters(in: .whitespacesAndNewlines)) }
    }

    /// Types into what has focus on the TV, as its keyboard would.
    static func type(_ host: String, _ text: String) async throws {
        var rest = Substring(text)
        while !rest.isEmpty {
            let chunk = rest.prefix(40)
            rest = rest.dropFirst(chunk.count)
            let arg = chunk.replacingOccurrences(of: "%", with: "\\%").replacingOccurrences(of: " ", with: "%s")
            _ = try await Adb.shared.shell(host, "input text " + Wire.quote(arg))
        }
    }

    static func reading(_ host: String) async throws -> Reading? {
        Wire.parseDumpsys(try await Adb.shared.shell(host, "cat /proc/uptime; dumpsys media_session"))
    }

    /// The app in front ("com.nuvio.tv").
    static func front(_ host: String) async throws -> String? {
        let out = try await Adb.shared.shell(host, Wire.frontCommand)
        return Wire.match(out, #" u\d+ ([\w.]+)/"#) ?? Wire.match(out, #"([a-zA-Z][\w]*(?:\.[\w]+)+)/"#)
    }

    /// What's on the TV's screen now, as PNG data.
    static func screenshot(_ host: String) async throws -> Data? {
        let b64 = try await Adb.shared.shell(host, "screencap -p | base64 -w 0 2>/dev/null || screencap -p | base64", timeout: 30)
            .filter { !$0.isWhitespace }
        guard let d = Data(base64Encoded: b64), d.count > 1000 else { return nil }
        return d
    }

    /// Launchable apps on the TV (leanback launcher entries).
    static func apps(_ host: String) async throws -> [String] {
        let out = try await Adb.shared.shell(host, "cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER | grep packageName= | sort -u", timeout: 20)
        let pkgs = out.components(separatedBy: .newlines).compactMap { Wire.match($0, #"packageName=([\w.]+)"#) }
        return Array(Set(pkgs)).sorted { Wire.appName($0).lowercased() < Wire.appName($1).lowercased() }
    }

    static func launch(_ host: String, _ pkg: String) async throws {
        _ = try await Adb.shared.shell(host, "monkey -p \(pkg) -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || monkey -p \(pkg) 1")
    }

    static func sleep(_ host: String) async throws {
        _ = try await Adb.shared.shell(host, "input keyevent 223")
    }

    static func wake(_ host: String) async throws {
        _ = try await Adb.shared.shell(host, "input keyevent 224")
    }
}

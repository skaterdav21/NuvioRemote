import Foundation
import SwiftUI
import UIKit

/// A screen the remote drives: an Android TV box (ADB) or a computer running Nuvio Desktop.
struct Device: Identifiable, Hashable, Codable {
    enum Kind: String, Codable { case tv, computer }
    let kind: Kind
    let host: String
    var port: Int
    var name: String
    var ready: Bool = true
    var os: String = ""
    var build: Int = 0
    var update: Int = 0

    var id: String { kind == .computer ? "pc:\(host):\(port)" : host }
    var computer: Computers.Computer { Computers.Computer(host: host, port: port, name: name, os: os, build: build, update: update) }
    var symbol: String {
        if kind == .tv { return "tv" }
        return os.lowercased().contains("mac") ? "laptopcomputer" : "desktopcomputer"
    }
}

/// What's playing on the picked screen.
struct NowPlaying: Equatable {
    var title: String
    var subtitle: String
    var app: String
    var playing: Bool
    var positionMs: Int64
    var durationMs: Int64
}

/// A card in Continue Watching.
struct ContinueItem: Identifiable, Hashable {
    var id: String { item.id }
    let item: Meta.Item
    let season: Int
    let episode: Int
    let fraction: Double
    let lastWatched: Int64
}

@MainActor
final class AppModel: ObservableObject {
    // Screens
    @Published var tvs: [Device] = []
    @Published var manual: [Device] = []
    @Published var computers: [Device] = []
    @Published var selectedId: String? { didSet { UserDefaults.standard.set(selectedId, forKey: "selected"); nowPlaying = nil; pollSoon() } }
    @Published var sweeping: Double? = nil

    // Status
    @Published var nowPlaying: NowPlaying?
    @Published var toast: String?
    @Published var asking: String?
    @Published var busy = false

    // Account
    @Published var email: String?
    @Published var profiles: [NuvioAccount.Profile] = []
    @Published var profileIndex: Int = UserDefaults.standard.object(forKey: "profile") as? Int ?? 1
    @Published var continueRow: [ContinueItem] = []
    @Published var syncing = false

    // Look
    @Published var accent: Accent = Accent(rawValue: UserDefaults.standard.string(forKey: "accent") ?? "") ?? .red {
        didSet { UserDefaults.standard.set(accent.rawValue, forKey: "accent") }
    }

    let updater = Updater()
    let account = NuvioAccount()
    private let finder = TvFinder()
    private var pollTask: Task<Void, Never>?
    private var pending = 0

    var devices: [Device] {
        var seen = Set<String>()
        return (tvs + manual + computers).filter { seen.insert($0.id).inserted }
    }

    var selected: Device? { devices.first { $0.id == selectedId } ?? devices.first }

    init() {
        selectedId = UserDefaults.standard.string(forKey: "selected")
        if let d = UserDefaults.standard.data(forKey: "manual"), let m = try? JSONDecoder().decode([Device].self, from: d) { manual = m }
        if let d = UserDefaults.standard.data(forKey: "computers"), let c = try? JSONDecoder().decode([Device].self, from: d) { computers = c }
        if let d = UserDefaults.standard.data(forKey: "continue"), let items = try? JSONDecoder().decode([CachedContinue].self, from: d) {
            continueRow = items.map(\.value)
        }
        email = account.session?.email
        finder.onChange = { [weak self] found in
            guard let self else { return }
            self.tvs = found.map { Device(kind: .tv, host: $0.host, port: 5555, name: $0.name, ready: $0.ready) }
            if self.selectedId == nil, let first = self.tvs.first(where: \.ready) { self.selectedId = first.id }
        }
        Adb.shared.onAsk = { [weak self] host in
            Task { @MainActor in self?.asking = host }
        }
    }

    // MARK: Lifecycle

    func becameActive() {
        PartyScreen.shared.wake()
        finder.start()
        startPolling()
        updater.checkIfDue()
        refreshContinue()
        Task { await refreshComputers(full: false) }
    }

    func wentToBackground() {
        PartyScreen.shared.slept()
        finder.stop()
        pollTask?.cancel()
        pollTask = nil
        Adb.shared.dropAll()
    }

    func rescan() {
        finder.start()
        Task { await refreshComputers(full: true) }
    }

    // MARK: Screens

    func addManual(_ host: String, name: String) {
        let h = host.trimmingCharacters(in: .whitespaces)
        guard !h.isEmpty else { return }
        let d = Device(kind: .tv, host: h, port: 5555, name: name.isEmpty ? h : name)
        manual.removeAll { $0.host == h }
        manual.append(d)
        saveManual()
        selectedId = d.id
    }

    func remove(_ d: Device) {
        manual.removeAll { $0.id == d.id }
        computers.removeAll { $0.id == d.id }
        saveManual()
        saveComputers()
        Adb.shared.drop(d.host)
    }

    private func saveManual() { UserDefaults.standard.set(try? JSONEncoder().encode(manual), forKey: "manual") }
    private func saveComputers() { UserDefaults.standard.set(try? JSONEncoder().encode(computers), forKey: "computers") }

    private var lastSweep = Date.distantPast

    /// Known computers are checked every time; the whole Wi-Fi is swept by hand, or at most every 10 minutes.
    func refreshComputers(full: Bool) async {
        if sweeping != nil { return }
        if !full {
            var alive: [Device] = []
            for c in computers { if let h = await Computers.probe(c.host) { alive.append(Self.device(h)) } }
            if !alive.isEmpty { computers = alive; saveComputers(); return }
            if Date().timeIntervalSince(lastSweep) < 600 { return }
        }
        lastSweep = Date()
        sweeping = 0
        let found = await Computers.sweep(known: computers.map(\.computer)) { [weak self] p in self?.sweeping = p }
        computers = found.map(Self.device)
        saveComputers()
        sweeping = nil
    }

    private static func device(_ c: Computers.Computer) -> Device {
        Device(kind: .computer, host: c.host, port: c.port, name: c.name, os: c.os, build: c.build, update: c.update)
    }

    // MARK: Remote

    func press(_ key: Key) {
        guard let d = selected else { return say("Pick a TV first.") }
        if d.kind == .computer {
            guard let cmd = key.computerCommand else { return }
            Task { do { try await Computers.command(d.computer, cmd) } catch { say("Can't reach \(d.name).") } }
            return
        }
        // Held or fast presses: drop extras rather than letting them pile up behind a slow TV.
        guard pending < 3 else { return }
        pending += 1
        Task {
            defer { pending -= 1 }
            do {
                try await TvBox.press(d.host, key)
                asking = nil
            } catch { say(error.localizedDescription) }
        }
    }

    /// Ends what's playing on the picked screen: paused first, so Nuvio keeps the spot, then out of the player.
    func stopPlaying() {
        guard let d = selected else { return say("Pick a TV first.") }
        Task {
            do {
                if d.kind == .computer {
                    try await Computers.command(d.computer, "pause")
                    try await Computers.command(d.computer, "back")
                } else {
                    try await TvBox.press(d.host, .pause)
                    try await Task.sleep(nanoseconds: 700_000_000)
                    try await TvBox.press(d.host, .stop)
                    try await TvBox.press(d.host, .home)
                }
                say("Stopped on \(d.name).")
            } catch { say(error.localizedDescription) }
        }
    }

    func longPress(_ key: Key) {
        guard let d = selected, d.kind == .tv else { return }
        Task { do { try await TvBox.longPress(d.host, key) } catch { say(error.localizedDescription) } }
    }

    func type(_ text: String) {
        guard let d = selected, d.kind == .tv, !text.isEmpty else { return }
        Task { do { try await TvBox.type(d.host, text) } catch { say(error.localizedDescription) } }
    }

    func searchOnTv(_ words: String) {
        guard let d = selected, d.kind == .tv, !words.isEmpty else { return }
        Task { do { try await TvBox.search(d.host, words); say("Searching on \(d.name).") } catch { say(error.localizedDescription) } }
    }

    func openLink(_ uri: String, done: String? = nil) {
        guard let d = selected else { return say("Pick a TV first.") }
        Task {
            do {
                if d.kind == .computer { try await Computers.open(d.computer, uri) } else { try await TvBox.openLink(d.host, uri) }
                if let done { say(done) }
            } catch { say(error.localizedDescription) }
        }
    }

    /// Opens a title in Nuvio's stream picker on the picked screen (a computer opens its page).
    func play(_ t: TitleRef) {
        guard let d = selected else { return say("Pick a TV first.") }
        busy = true
        Task {
            defer { busy = false }
            do {
                if d.kind == .computer {
                    try await Computers.open(d.computer, Wire.pageLink(t.imdbId, series: t.series))
                } else {
                    try await TvBox.open(d.host, t)
                }
                asking = nil
                say("Sent \(t.name)\(t.series ? " S\(t.season):E\(t.episode)" : "") to \(d.name).")
                Task { try? await Task.sleep(nanoseconds: 90_000_000_000); refreshContinue(force: true) }
            } catch { say(error.localizedDescription) }
        }
    }

    func openPage(_ item: Meta.Item) {
        openLink(Wire.pageLink(item.id, series: item.series), done: "Opened \(item.name) on \(selected?.name ?? "the TV").")
    }

    func screenshot() async -> UIImage? {
        guard let d = selected, d.kind == .tv else { return nil }
        do { return try await TvBox.screenshot(d.host).flatMap(UIImage.init(data:)) } catch { say(error.localizedDescription); return nil }
    }

    func apps() async -> [String] {
        guard let d = selected, d.kind == .tv else { return [] }
        do { return try await TvBox.apps(d.host) } catch { say(error.localizedDescription); return [] }
    }

    func launch(_ pkg: String) {
        guard let d = selected, d.kind == .tv else { return }
        Task { do { try await TvBox.launch(d.host, pkg) } catch { say(error.localizedDescription) } }
    }

    func power(on: Bool) {
        guard let d = selected, d.kind == .tv else { return }
        Task { do { if on { try await TvBox.wake(d.host) } else { try await TvBox.sleep(d.host) } } catch { say(error.localizedDescription) } }
    }

    func updateComputer(_ d: Device) {
        Task {
            do { _ = try await Computers.update(d.computer); say("\(d.name) is updating Nuvio Desktop.") } catch { say(error.localizedDescription) }
        }
    }

    func say(_ s: String) {
        toast = s
        let shown = s
        Task {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            if toast == shown { toast = nil }
        }
    }

    // MARK: Now playing

    private func startPolling() {
        pollTask?.cancel()
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                await self?.pollOnce()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    private func pollSoon() { Task { await pollOnce() } }

    private func pollOnce() async {
        guard let d = selected else { nowPlaying = nil; return }
        if d.kind == .computer {
            guard let s = await Computers.state(d.computer), s.screen == "player" || !s.title.isEmpty else { nowPlaying = nil; return }
            nowPlaying = NowPlaying(title: s.title, subtitle: s.episode, app: "Nuvio Desktop", playing: s.playing, positionMs: s.positionMs, durationMs: s.durationMs)
            return
        }
        guard d.ready else { return }
        if let r = try? await TvBox.reading(d.host), !r.title.isEmpty || r.play == .playing {
            nowPlaying = NowPlaying(title: r.title.isEmpty ? Wire.appName(r.pkg) : r.title, subtitle: r.subtitle, app: Wire.appName(r.pkg),
                                    playing: r.play == .playing || r.play == .buffering, positionMs: r.positionMs, durationMs: 0)
        } else {
            nowPlaying = nil
        }
    }

    // MARK: Account

    func signIn(email: String, password: String) async -> String? {
        do {
            let s = try await account.signIn(email: email, password: password)
            self.email = s.email
            profiles = (try? await account.profiles()) ?? []
            if !profiles.contains(where: { $0.index == profileIndex }) { profileIndex = profiles.first?.index ?? 1 }
            UserDefaults.standard.set(profileIndex, forKey: "profile")
            refreshContinue(force: true)
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func signOut() {
        account.signOut()
        email = nil
        profiles = []
        continueRow = []
        UserDefaults.standard.removeObject(forKey: "continue")
    }

    func selectProfile(_ index: Int) {
        profileIndex = index
        UserDefaults.standard.set(index, forKey: "profile")
        continueRow = []
        refreshContinue(force: true)
    }

    private var lastSync = Date.distantPast

    func refreshContinue(force: Bool = false) {
        guard account.session != nil, !syncing else { return }
        if !force && Date().timeIntervalSince(lastSync) < 20 { return }
        lastSync = Date()
        syncing = true
        Task {
            defer { syncing = false }
            do {
                if profiles.isEmpty { profiles = (try? await account.profiles()) ?? [] }
                let rows = try await account.progress(profile: profileIndex)
                // Newest per title, skipping ones barely started.
                var latest: [String: NuvioAccount.Progress] = [:]
                for p in rows where p.contentId.hasPrefix("tt") {
                    if let o = latest[p.contentId], o.lastWatched >= p.lastWatched { continue }
                    latest[p.contentId] = p
                }
                let picks = latest.values.sorted { $0.lastWatched > $1.lastWatched }.prefix(20)
                var out: [ContinueItem] = []
                await withTaskGroup(of: ContinueItem?.self) { g in
                    for p in picks {
                        g.addTask {
                            let series = p.contentType == "series" || (p.season ?? 0) > 0
                            guard let d = await Meta.details(p.contentId, series: series) else { return nil }
                            var season = p.season ?? 0
                            var episode = p.episode ?? 0
                            var fraction = p.durationMs > 0 ? Double(p.positionMs) / Double(p.durationMs) : 0
                            if fraction > 0.92 {
                                if series, let i = d.episodes.firstIndex(where: { $0.season == season && $0.episode == episode }),
                                   i + 1 < d.episodes.count, d.episodes[i + 1].aired {
                                    season = d.episodes[i + 1].season
                                    episode = d.episodes[i + 1].episode
                                    fraction = 0
                                } else { return nil }
                            }
                            return ContinueItem(item: d.item, season: season, episode: episode, fraction: fraction, lastWatched: p.lastWatched)
                        }
                    }
                    for await c in g { if let c { out.append(c) } }
                }
                continueRow = out.sorted { $0.lastWatched > $1.lastWatched }
                UserDefaults.standard.set(try? JSONEncoder().encode(continueRow.map(CachedContinue.init)), forKey: "continue")
            } catch {
                if account.session == nil { email = nil }
                say(error.localizedDescription)
            }
        }
    }
}

/// Continue Watching kept on the iPad, so it shows at once (and offline).
struct CachedContinue: Codable {
    let item: Meta.Item
    let season: Int
    let episode: Int
    let fraction: Double
    let lastWatched: Int64

    init(_ c: ContinueItem) {
        item = c.item; season = c.season; episode = c.episode; fraction = c.fraction; lastWatched = c.lastWatched
    }

    var value: ContinueItem { ContinueItem(item: item, season: season, episode: episode, fraction: fraction, lastWatched: lastWatched) }
}

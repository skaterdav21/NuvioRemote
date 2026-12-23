import AVFoundation
import Libmpv
import SwiftUI
import UIKit

/// The iPad's own video player for watch parties: mpv, so MKV and whatever is inside it (HEVC, AC3, DTS, ASS subtitles)
/// plays without converting. The phone drives it through [PartyScreen], a finger through [PlayerView].
///
/// mpv is only ever called on `q`: a call that waits for mpv on the main thread can lock up with its video output,
/// which waits for the main thread. The published values are copies for the screen.
final class ScreenPlayer: ObservableObject {
    static let shared = ScreenPlayer()

    enum Phase: Equatable { case idle, opening, ready, ended, failed }

    struct Audio: Identifiable, Equatable {
        let id: Int
        let kind: String        // "audio" or "sub"
        let label: String
        let selected: Bool
    }

    /// What the phone asks about once a second.
    struct Snapshot {
        var state: String
        var failed: Bool
        var positionMs: Int64
        var durationMs: Int64
        var speed: Double
        var url: String
        /// "Sound here" was tapped: told once.
        var soundHere: Bool
    }

    // For the screen (main thread).
    @Published private(set) var showing = false
    /// A video is running here (not paused, not over): no dimming.
    var watching: Bool { showing && !paused && (phase == .ready || phase == .opening) }
    @Published private(set) var phase: Phase = .idle
    @Published private(set) var title = ""
    @Published private(set) var paused = false
    @Published private(set) var loading = false
    @Published private(set) var position: Double = 0
    @Published private(set) var duration: Double = 0
    @Published private(set) var tracks: [Audio] = []
    @Published private(set) var problem: String?
    /// This iPad's part of the party's sound: 0 when it's in another room.
    @Published private(set) var level = 100

    /// Plays this iPad later (positive) or earlier than the party, in ms: TVs with slow sound are the usual reason.
    @Published var offsetMs: Int = UserDefaults.standard.integer(forKey: "party.offset") {
        didSet {
            UserDefaults.standard.set(offsetMs, forKey: "party.offset")
            let old = oldValue, new = offsetMs
            q.async {
                self.offset = Int64(new)
                if self.state == .ready { self.command("seek", String(Double(old - new) / 1000), "relative+exact") }
            }
        }
    }

    /// Where the picture is drawn: Metal, or OpenGL on iPads that can't (see [fallBack]).
    @Published private(set) var layer: CALayer
    private let metal = PlayerLayer()
    private(set) var gl: GLOutput?

    private let q = DispatchQueue(label: "party-player", qos: .userInitiated)
    private var mpv: OpaquePointer?

    // Only on `q`.
    private var state: Phase = .idle
    private var url = ""
    private var name = ""
    private var headers: [String: String] = [:]
    private var isPaused = false
    private var stalled = false
    private var seeking = false
    private var length: Double = 0
    private var lastPosition: Double = 0
    private var pendingSeek: Double?
    private var retries = 0
    private var part = 100
    private var base = 100
    private var askSound = false
    private var offset = Int64(UserDefaults.standard.integer(forKey: "party.offset"))
    /// Left the party, or the app is in the background: told to the phone, so this iPad doesn't hold up or pause the
    /// others. Coming back, the phone is told once more before the real state, and then puts it at the party's spot.
    private var away = false
    private var tellAwayOnce = false
    private var inBackground = false
    private var ticker: DispatchSourceTimer?

    private init() {
        metal.framebufferOnly = true
        metal.backgroundColor = UIColor.black.cgColor
        layer = metal
        // OpenGL when it was needed before, or when the app ended while trying the usual way.
        let kept = UserDefaults.standard
        if kept.string(forKey: "mpv.path") == "gl" || kept.bool(forKey: "mpv.trying"), let g = GLOutput() {
            gl = g
            layer = g.layer
        }
        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: nil) { [weak self] _ in self?.background() }
        center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: nil) { [weak self] _ in self?.foreground() }
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { [weak self] n in
            guard let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  AVAudioSession.InterruptionType(rawValue: raw) == .ended else { return }
            self?.q.async {
                try? AVAudioSession.sharedInstance().setActive(true)
                self?.command("ao-reload")
            }
        }
    }

    // MARK: Commands (any thread)

    func open(_ link: String, title: String, headers: [String: String]) {
        DispatchQueue.main.async {
            if self.layer.bounds.width < 2 {
                self.layer.frame = UIScreen.main.bounds
                self.layer.contentsScale = UIScreen.main.nativeScale
            }
            self.showing = true
            self.problem = nil
            Dimmer.shared.stayAwake()
            Dimmer.shared.wake()
        }
        q.async {
            guard self.start() else {
                self.state = .failed
                self.publish(problem: "The video player didn't start.")
                return
            }
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
            try? AVAudioSession.sharedInstance().setActive(true)
            self.url = link
            self.name = title
            self.headers = headers
            self.retries = 0
            self.away = false
            self.tellAwayOnce = false
            self.part = 100         // a new video has sound until the phone says otherwise
            self.load(from: 0)
            self.loud()
        }
    }

    func play() { q.async { self.set("pause", "no") } }
    func pause() { q.async { self.set("pause", "yes") } }
    func toggle() { q.async { self.set("pause", self.isPaused ? "no" : "yes") } }

    /// The party's nudge (5% faster or slower), or back to normal.
    func speed(_ rate: Double) { q.async { self.set("speed", String(min(2, max(0.5, rate)))) } }

    /// To a spot on the party's clock (this iPad's own offset is added here).
    func seek(partyMs: Int64) {
        q.async { self.jump(Double(max(0, partyMs - self.offset)) / 1000) }
    }

    /// To a spot in the video, from the time line on this iPad.
    func seek(seconds: Double) { q.async { self.jump(max(0, seconds)) } }

    func skip(_ seconds: Double) {
        q.async { self.jump(max(0, self.now() + seconds)) }
    }

    func volume(_ percent: Int) { q.async { self.base = min(100, max(0, percent)); self.loud() } }
    func volume(step: Int) { q.async { self.base = min(100, max(0, self.base + step)); self.loud() } }
    /// Set by the phone as the sound moves between rooms, on top of the volume.
    func level(_ percent: Int) { q.async { self.part = min(100, max(0, percent)); self.loud() } }

    /// Brings the party's sound to this iPad: the phone does it when it next asks.
    func soundHere() {
        q.async {
            self.askSound = true
            self.part = 100
            self.loud()
        }
    }

    private func loud() {
        set("volume", String(base * part / 100))
        set("mute", part == 0 ? "yes" : "no")
        let p = part
        DispatchQueue.main.async { self.level = p }
    }

    func select(_ kind: String, _ id: Int?) {
        q.async { self.set(kind == "audio" ? "aid" : "sid", id.map(String.init) ?? "no") }
    }

    /// Stopped by the phone: often the next video follows right away, so the screen stays for a moment.
    func stop() {
        q.async {
            guard self.state != .idle else { return }
            self.command("stop")
            self.state = .idle
            self.publish()
            self.hideSoon(after: 2.5)
            DispatchQueue.main.async { Dimmer.shared.rest(soon: true) }
        }
    }

    /// Closed on this iPad: the others play on without it.
    func leave() {
        q.async {
            self.command("stop")
            self.state = .idle
            self.away = true
            self.publish()
            self.hideSoon(after: 0)
        }
    }

    private func background() {
        q.async {
            self.inBackground = true
            guard self.state == .ready || self.state == .opening else { return }
            // iOS stops the app's video output in the background: drop the picture and stand still.
            self.set("vid", "no")
            self.set("pause", "yes")
        }
    }

    private func foreground() {
        q.async {
            guard self.inBackground else { return }
            self.inBackground = false
            guard self.state == .ready || self.state == .opening else { return }
            self.tellAwayOnce = true
            try? AVAudioSession.sharedInstance().setActive(true)
            self.set("vid", "auto")
            self.set("pause", "no")
        }
    }

    // MARK: For the phone

    /// Where it is, without using up the one-time "away" answer (the phone asks for the state and the spot apart).
    func snapshotPosition() -> Snapshot { q.sync { read(tell: false) } }

    func snapshot() -> Snapshot { q.sync { read(tell: true) } }

    private func read(tell: Bool) -> Snapshot {
        var s = "PLAYING"
        switch state {
        case .idle: s = away ? Self.awayState : "NO_MEDIA_PRESENT"
        case .opening: s = "TRANSITIONING"
        case .ended, .failed: s = "STOPPED"
        case .ready:
            if inBackground { s = Self.awayState }
            else if tellAwayOnce { s = Self.awayState; if tell { tellAwayOnce = false } }
            else if isPaused { s = "PAUSED_PLAYBACK" }
            else if stalled || seeking { s = "TRANSITIONING" }
        }
        defer { if tell { askSound = false } }
        let at = Int64(now() * 1000) + (state == .ready ? offset : 0)
        return Snapshot(state: s, failed: state == .failed, positionMs: max(0, at), durationMs: Int64(length * 1000),
                        speed: double("speed") ?? 1, url: url, soundHere: tell && askSound)
    }

    static let awayState = "X_AWAY"

    // MARK: mpv (on q)

    private func start() -> Bool {
        if mpv != nil { return true }
        guard let h = mpv_create() else { return false }
        if gl == nil {
            var wid = Int64(Int(bitPattern: Unmanaged.passUnretained(metal).toOpaque()))
            mpv_set_option(h, "wid", MPV_FORMAT_INT64, &wid)
            // If the app ends before a picture shows, the next start takes the other way.
            UserDefaults.standard.set(true, forKey: "mpv.trying")
        }
        // An iPad Air 2: 2 GB of memory, and no HEVC decoder, so the processor does that. Every shortcut helps.
        let small = ProcessInfo.processInfo.physicalMemory < 2_300_000_000
        let options: [(String, String)] = [
            ("profile", "fast"),                        // 4K HDR has to keep up on a 7th gen iPad
            ("vo", gl == nil ? "gpu-next" : "libmpv"),
            ("gpu-api", gl == nil ? "vulkan" : "auto"), ("gpu-context", gl == nil ? "moltenvk" : "auto"),
            // OpenGL ES has no 10-bit textures here: such a video is brought to 8 bits first. Others pass as they are.
            ("vf", gl == nil ? "" : "format=fmt=yuv420p:convert=yes"),
            ("vd-lavc-fast", small ? "yes" : "no"), ("vd-lavc-skiploopfilter", small ? "nonref" : "default"),
            ("framedrop", small ? "decoder+vo" : "vo"),
            ("hwdec", "videotoolbox"), ("video-rotate", "no"),
            ("hr-seek", "yes"), ("idle", "yes"), ("keep-open", "no"),
            ("ytdl", "no"), ("config", "no"), ("input-default-bindings", "no"), ("osc", "no"),
            ("alang", "en,eng"), ("slang", "en,eng"),
            ("subs-with-matching-audio", "forced"),     // English subtitles for foreign sound, not for English
            ("cache", "yes"), ("demuxer-max-bytes", small ? "80MiB" : "160MiB"), ("demuxer-max-back-bytes", small ? "20MiB" : "48MiB"),
            ("network-timeout", "30"), ("user-agent", "Mozilla/5.0 (iPad) NuvioRemote"),
            ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5"),
        ]
        for (k, v) in options where mpv_set_option_string(h, k, v) < 0 { print("party-player: no option \(k)=\(v)") }
        mpv_request_log_messages(h, "warn")
        guard mpv_initialize(h) >= 0 else { mpv_terminate_destroy(h); return false }
        if let gl, !gl.attach(h) { mpv_terminate_destroy(h); return false }
        for p in ["pause", "paused-for-cache", "seeking"] { mpv_observe_property(h, 0, p, MPV_FORMAT_FLAG) }
        mpv_observe_property(h, 0, "duration", MPV_FORMAT_DOUBLE)
        for p in ["track-list/count", "aid", "sid"] { mpv_observe_property(h, 0, p, MPV_FORMAT_STRING) }
        mpv = h
        // The player lives as long as the app: no need to keep it alive for the callback.
        mpv_set_wakeup_callback(h, { ctx in
            guard let ctx else { return }
            let me = Unmanaged<ScreenPlayer>.fromOpaque(ctx).takeUnretainedValue()
            me.q.async { me.drain() }
        }, Unmanaged.passUnretained(self).toOpaque())
        let t = DispatchSource.makeTimerSource(queue: q)
        t.schedule(deadline: .now() + 0.5, repeating: 0.5)
        t.setEventHandler { [weak self] in
            guard let self, self.state == .ready else { return }
            self.lastPosition = self.now()
            self.publish()
        }
        t.resume()
        ticker?.cancel()
        ticker = t
        return true
    }

    private func load(from seconds: Double) {
        state = .opening
        length = 0
        lastPosition = seconds
        pendingSeek = nil
        stalled = false
        seeking = false
        set("start", seconds > 0 ? String(seconds) : "none")
        set("speed", "1")
        set("force-media-title", name)
        // A comma separates headers, so one inside a value is escaped.
        set("http-header-fields", headers.map { k, v in
            "\(k): \(v)".replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: ",", with: "\\,")
        }.joined(separator: ","))
        if !inBackground { set("vid", "auto") }
        set("aid", "auto")
        set("sid", "auto")
        set("pause", inBackground ? "yes" : "no")
        if command("loadfile", url, "replace") < 0 { state = .failed }
        publish()
    }

    private func jump(_ seconds: Double) {
        guard state == .ready else {
            if state == .opening { pendingSeek = seconds }
            return
        }
        seeking = true
        if command("seek", String(seconds), "absolute+exact") < 0 { seeking = false }
        lastPosition = seconds
        publish()
    }

    private func now() -> Double { state == .ready ? (double("time-pos") ?? lastPosition) : lastPosition }

    private func drain() {
        guard let mpv else { return }
        while let e = mpv_wait_event(mpv, 0)?.pointee, e.event_id != MPV_EVENT_NONE {
            switch e.event_id {
            case MPV_EVENT_PROPERTY_CHANGE:
                if let p = e.data?.assumingMemoryBound(to: mpv_event_property.self).pointee { changed(p) }
            case MPV_EVENT_PLAYBACK_RESTART:
                seeking = false
                if state == .opening {
                    state = .ready
                    if let s = pendingSeek { pendingSeek = nil; jump(s) }
                    checkPicture(after: 1.5)
                }
                publish()
            case MPV_EVENT_END_FILE:
                if let end = e.data?.assumingMemoryBound(to: mpv_event_end_file.self).pointee { ended(end) }
            case MPV_EVENT_LOG_MESSAGE:
                if let m = e.data?.assumingMemoryBound(to: mpv_event_log_message.self).pointee {
                    print("mpv \(String(cString: m.prefix)): \(String(cString: m.text))", terminator: "")
                }
            default: break
            }
        }
    }

    private func changed(_ p: mpv_event_property) {
        let flag = p.format == MPV_FORMAT_FLAG ? p.data?.assumingMemoryBound(to: Int32.self).pointee == 1 : false
        switch String(cString: p.name) {
        case "pause": isPaused = flag
        case "paused-for-cache": stalled = flag
        case "seeking": seeking = flag
        case "duration":
            if p.format == MPV_FORMAT_DOUBLE, let d = p.data?.assumingMemoryBound(to: Double.self).pointee { length = d }
        default: readTracks()
        }
        publish()
    }

    private func ended(_ end: mpv_event_end_file) {
        guard state == .ready || state == .opening else { return }
        let failed = end.reason == MPV_END_FILE_REASON_ERROR
        if failed, end.error == MPV_ERROR_VO_INIT_FAILED.rawValue, fallBack() { return }
        guard failed || end.reason == MPV_END_FILE_REASON_EOF else { return }     // replaced or stopped by us
        let early = state == .ready && length > 0 && lastPosition < length - 45
        if early, retries < 3 {
            // The link dropped halfway (it isn't the end): open it again where it was.
            retries += 1
            load(from: lastPosition)
            return
        }
        if failed || early {
            state = .failed
            publish(problem: failed ? "Couldn't play this source: " + String(cString: mpv_error_string(end.error)) : "The source stopped before the end.")
            hideSoon(after: 20)
        } else {
            state = .ended
            publish()
            hideSoon(after: 90)         // the phone may be about to start the next episode
        }
    }

    /// Sound without a picture means this iPad's graphics can't be used that way.
    private func checkPicture(after seconds: Double) {
        let was = url
        q.asyncAfter(deadline: .now() + seconds) {
            guard self.url == was, self.state == .ready, !self.inBackground, self.gl == nil else { return }
            if self.string("vo-configured") == "yes" {
                UserDefaults.standard.set(false, forKey: "mpv.trying")
            } else if self.trackCount("video") > 0 {
                _ = self.fallBack()
            }
        }
    }

    /// Over to OpenGL, for good, with the same video at the same spot.
    private func fallBack() -> Bool {
        guard gl == nil, let old = mpv, let g = GLOutput() else { return false }
        print("party-player: no picture this way, taking OpenGL")
        let at = now()
        UserDefaults.standard.set("gl", forKey: "mpv.path")
        UserDefaults.standard.set(false, forKey: "mpv.trying")
        mpv = nil
        mpv_set_wakeup_callback(old, nil, nil)
        mpv_terminate_destroy(old)
        gl = g
        DispatchQueue.main.async { self.layer = g.layer }
        guard start() else { return false }
        load(from: at)
        return true
    }

    private func trackCount(_ kind: String) -> Int {
        let n = Int(string("track-list/count") ?? "") ?? 0
        return (0..<n).filter { string("track-list/\($0)/type") == kind }.count
    }

    private func hideSoon(after seconds: Double) {
        let was = url
        q.asyncAfter(deadline: .now() + seconds) {
            guard self.url == was, self.state != .ready, self.state != .opening else { return }
            DispatchQueue.main.async {
                self.showing = false
                Dimmer.shared.stayAwake()
            }
        }
    }

    private var shownTracks: [Audio] = []

    private func readTracks() {
        let n = Int(string("track-list/count") ?? "") ?? 0
        shownTracks = (0..<n).compactMap { i in
            let k = "track-list/\(i)/"
            guard let kind = string(k + "type"), kind == "audio" || kind == "sub", let id = Int(string(k + "id") ?? "") else { return nil }
            let lang = string(k + "lang").flatMap { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }
            let codec = kind == "audio" ? string(k + "codec")?.uppercased() : nil
            let label = [lang, string(k + "title"), codec].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
            return Audio(id: id, kind: kind, label: label.isEmpty ? "Track \(id)" : label, selected: string(k + "selected") == "yes")
        }
    }

    private func publish(problem text: String? = nil) {
        let p = state, n = name, pa = isPaused, l = state == .opening || (state == .ready && (stalled || seeking))
        let at = now(), len = length, t = shownTracks
        DispatchQueue.main.async {
            if self.phase != p { self.phase = p }
            if self.title != n { self.title = n }
            if self.paused != pa {
                self.paused = pa
                if !pa, self.showing { Dimmer.shared.wake() }       // playing again
            }
            if self.loading != l { self.loading = l }
            if self.position != at { self.position = at }
            if self.duration != len { self.duration = len }
            if self.tracks != t { self.tracks = t }
            if let text { self.problem = text }
        }
    }

    @discardableResult
    private func command(_ args: String...) -> Int32 {
        guard let mpv else { return -1 }
        let c = args.map { strdup($0) }
        defer { c.forEach { free($0) } }
        var list: [UnsafePointer<CChar>?] = c.map { UnsafePointer($0) } + [nil]
        return mpv_command(mpv, &list)
    }

    private func set(_ name: String, _ value: String) {
        guard let mpv else { return }
        let r = mpv_set_property_string(mpv, name, value)
        if r < 0 { print("party-player: \(name)=\(value): \(String(cString: mpv_error_string(r)))") }
    }

    private func double(_ name: String) -> Double? {
        guard let mpv else { return nil }
        var d = 0.0
        return mpv_get_property(mpv, name, MPV_FORMAT_DOUBLE, &d) >= 0 ? d : nil
    }

    private func string(_ name: String) -> String? {
        guard let mpv, let c = mpv_get_property_string(mpv, name) else { return nil }
        defer { mpv_free(c) }
        return String(cString: c)
    }
}

/// MoltenVK briefly sets a 1x1 size to finish a frame, which can stick (mpv pull 13651): ignored.
final class PlayerLayer: CAMetalLayer {
    override var drawableSize: CGSize {
        get { super.drawableSize }
        set { if newValue.width > 1, newValue.height > 1 { super.drawableSize = newValue } }
    }
}

/// Where the player's picture goes. The one layer moves into whichever view is showing.
struct PlayerSurface: UIViewRepresentable {
    final class Host: UIView {
        override func layoutSubviews() {
            super.layoutSubviews()
            let l = ScreenPlayer.shared.layer
            if l.superlayer !== layer {
                layer.sublayers?.forEach { $0.removeFromSuperlayer() }
                layer.addSublayer(l)
            }
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            l.contentsScale = window?.screen.nativeScale ?? UIScreen.main.nativeScale
            l.frame = bounds
            CATransaction.commit()
            ScreenPlayer.shared.gl?.resized()
        }
    }

    func makeUIView(context: Context) -> Host {
        let v = Host()
        v.backgroundColor = .black
        v.isUserInteractionEnabled = false
        return v
    }

    func updateUIView(_ v: Host, context: Context) { v.setNeedsLayout() }
}

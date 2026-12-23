import SwiftUI
import UIKit

/// Keeps the app open with the screen turned down once the iPad is left alone: the remote is one touch away, and the
/// phone still reaches it for a watch party. (Letting the iPad lock would close the app's connections.)
final class Dimmer: NSObject, ObservableObject, UIGestureRecognizerDelegate {
    static let shared = Dimmer()

    /// Dims after this many seconds without a touch; 0: never.
    @Published var after: Int = UserDefaults.standard.object(forKey: "dim.after") == nil ? 60 : UserDefaults.standard.integer(forKey: "dim.after") {
        didSet { UserDefaults.standard.set(after, forKey: "dim.after"); rest() }
    }
    /// All black with a faint clock, instead of a dark version of the page.
    @Published var black: Bool = UserDefaults.standard.bool(forKey: "dim.black") {
        didSet { UserDefaults.standard.set(black, forKey: "dim.black") }
    }
    /// Doesn't let the iPad lock itself while the app is in front, on any page.
    @Published var keepOpen: Bool = UserDefaults.standard.object(forKey: "dim.keepOpen") as? Bool ?? true {
        didSet { UserDefaults.standard.set(keepOpen, forKey: "dim.keepOpen"); stayAwake() }
    }
    @Published private(set) var dimmed = false

    private var timer: Timer?
    private var inFront = false
    private static let saved = "dim.brightness"

    private override init() {
        super.init()
        inFront = UIApplication.shared.applicationState == .active
        // The app ended while dimmed: the iPad's brightness is still down.
        restore()
        let c = NotificationCenter.default
        c.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            guard let self else { return }
            self.inFront = true
            self.watchTouches()
            self.stayAwake()
            self.wake()
        }
        // Before Control Centre, another app or the lock screen: iOS keeps an app's brightness otherwise.
        c.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
            self?.inFront = false
            self?.timer?.invalidate()
            self?.set(false)
        }
    }

    /// Awake while it should stay open, waits for the party, or shows a video.
    func stayAwake() {
        UIApplication.shared.isIdleTimerDisabled = keepOpen || PartyScreen.shared.waiting || ScreenPlayer.shared.showing
    }

    /// Starts the wait again. `soon`: the phone stopped the video, so nobody is looking.
    func rest(soon: Bool = false) {
        timer?.invalidate()
        guard inFront, after > 0, !dimmed else { return }
        timer = Timer.scheduledTimer(withTimeInterval: TimeInterval(soon ? min(after, 10) : after), repeats: false) { [weak self] _ in
            guard let self else { return }
            if ScreenPlayer.shared.watching { self.rest() } else { self.set(true) }
        }
    }

    func wake() {
        set(false)
        rest()
    }

    /// Asked for by the phone.
    func dimNow() {
        timer?.invalidate()
        if inFront { set(true) }
    }

    private func set(_ on: Bool) {
        guard dimmed != on else { return }
        dimmed = on
        if on {
            UserDefaults.standard.set(Double(UIScreen.main.brightness), forKey: Self.saved)
            UIScreen.main.brightness = 0
        } else {
            restore()
        }
    }

    private func restore() {
        guard let b = UserDefaults.standard.object(forKey: Self.saved) as? Double else { return }
        UIScreen.main.brightness = CGFloat(b)
        UserDefaults.standard.removeObject(forKey: Self.saved)
    }

    // MARK: Touches, wherever they land

    private func watchTouches() {
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            for w in scene.windows where !(w.gestureRecognizers ?? []).contains(where: { $0 is TouchWatcher }) {
                let g = TouchWatcher(target: nil, action: nil)
                g.onTouch = { [weak self] in self?.touched() }
                g.cancelsTouchesInView = false
                g.delaysTouchesBegan = false
                g.delaysTouchesEnded = false
                g.delegate = self
                w.addGestureRecognizer(g)
            }
        }
    }

    /// A black screen's own tap wakes it (and presses nothing under it); a dark one works right away.
    private func touched() {
        if dimmed, black { return }
        wake()
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

    private final class TouchWatcher: UIGestureRecognizer {
        var onTouch: () -> Void = {}
        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
            onTouch()
            state = .failed         // only looks
        }
    }
}

/// Over everything while dimmed.
struct DimCover: View {
    @ObservedObject var dim = Dimmer.shared

    var body: some View {
        if dim.dimmed {
            if dim.black {
                TimelineView(.everyMinute) { t in
                    let m = Int(t.date.timeIntervalSince1970 / 60)
                    ZStack {
                        Color.black
                        Text(t.date, style: .time).font(Look.heading(72)).foregroundStyle(.white.opacity(0.35))
                            .offset(x: CGFloat(m * 37 % 240 - 120), y: CGFloat(m * 53 % 360 - 180))      // so nothing burns in
                    }
                }
                .ignoresSafeArea()
                .statusBarHidden()
                .contentShape(Rectangle())
                .onTapGesture { dim.wake() }
            } else {
                Color.black.opacity(0.45).ignoresSafeArea().allowsHitTesting(false)
            }
        }
    }
}

/// The dimmer's settings, on the Watch Party page and in Settings.
struct DimRows: View {
    @ObservedObject var dim = Dimmer.shared

    var body: some View {
        Toggle("Keep the app open and the iPad awake", isOn: $dim.keepOpen)
        HStack {
            Text("Dim the screen when left alone")
            Spacer(minLength: 12)
            Picker("Dim after", selection: $dim.after) {
                Text("Never").tag(0)
                Text("After 15 seconds").tag(15)
                Text("After 30 seconds").tag(30)
                Text("After 1 minute").tag(60)
                Text("After 5 minutes").tag(300)
            }
            .labelsHidden().pickerStyle(.menu)
        }
        HStack {
            Text("Dimmed, show")
            Spacer(minLength: 12)
            Picker("Dimmed", selection: $dim.black) {
                Text("A dark version of the page").tag(false)
                Text("Black with a clock").tag(true)
            }
            .labelsHidden().pickerStyle(.menu)
        }
        .disabled(dim.after == 0)
    }
}

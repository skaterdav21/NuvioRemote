import SwiftUI

/// The remote: what's playing, the D-pad (or a swipe pad), media and volume keys, typing, and a hardware-keyboard
/// mode (arrows, Return, Esc, Space) for an iPad with a keyboard attached.
struct RemotePanel: View {
    @EnvironmentObject var model: AppModel
    let full: Bool
    @AppStorage("remote.swipe") private var swipe = false
    @State private var typing = ""
    @FocusState private var keyboardMode: Bool

    var body: some View {
        ScrollView {
            VStack(spacing: full ? 28 : 20) {
                NowPlayingCard()
                if full {
                    HStack(alignment: .top, spacing: 48) {
                        VStack(spacing: 24) { navRow; pad }
                        VStack(spacing: 24) { mediaRow; volumeRow; typeBox; shortcuts }.frame(maxWidth: 360)
                    }
                } else {
                    navRow
                    pad
                    mediaRow
                    volumeRow
                    typeBox
                    shortcuts
                }
                keyboardHint
            }
            .padding(full ? 32 : 18)
            .frame(maxWidth: .infinity)
        }
        .background(Look.background)
        .navigationTitle(full ? "Remote" : "")
        .focusable()
        .focused($keyboardMode)
        .onKeyPress(phases: .down) { press in handle(press) }
    }

    private var navRow: some View {
        HStack(spacing: 18) {
            PadButton(symbol: "arrow.uturn.backward", size: 54, label: "Back") { model.press(.back) }
            PadButton(symbol: "house.fill", size: 54, label: "Home") { model.press(.home) }
            PadButton(symbol: "line.3.horizontal", size: 54, label: "Menu") { model.press(.menu) }
            PadButton(symbol: "power", size: 54, label: "Sleep") { model.power(on: false) }
        }
    }

    @ViewBuilder private var pad: some View {
        VStack(spacing: 10) {
            Picker("", selection: $swipe) {
                Text("Buttons").tag(false)
                Text("Swipe").tag(true)
            }
            .pickerStyle(.segmented)
            .frame(maxWidth: 240)
            if swipe { SwipePad() } else { DPad() }
        }
    }

    private var mediaRow: some View {
        HStack(spacing: 16) {
            PadButton(symbol: "backward.fill", size: 58) { model.press(.rewind) }
            PadButton(symbol: model.nowPlaying?.playing == true ? "pause.fill" : "playpause.fill", size: 74, tint: model.accent.color) { model.press(.playPause) }
            PadButton(symbol: "forward.fill", size: 58) { model.press(.fastForward) }
            PadButton(symbol: "stop.fill", size: 58) { model.stopPlaying() }
        }
    }

    private var volumeRow: some View {
        HStack(spacing: 22) {
            PadButton(symbol: "speaker.minus.fill", size: 54) { model.press(.volumeDown) }
            PadButton(symbol: "speaker.slash.fill", size: 54) { model.press(.mute) }
            PadButton(symbol: "speaker.plus.fill", size: 54) { model.press(.volumeUp) }
        }
    }

    private var typeBox: some View {
        HStack {
            Image(systemName: "keyboard").foregroundStyle(Look.muted)
            TextField("Type on the TV", text: $typing)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.send)
                .onSubmit { model.type(typing); typing = "" }
            Button("Search") { model.searchOnTv(typing); typing = "" }
                .disabled(typing.isEmpty)
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 12).fill(Look.surface))
        .disabled(model.selected?.kind == .computer)
    }

    private var shortcuts: some View {
        HStack(spacing: 10) {
            chip("Live TV", "dot.radiowaves.left.and.right") { model.openLink("nuvio://livetv", done: "Opened Live TV.") }
            chip("Wake", "sun.max") { model.power(on: true) }
            chip("Settings", "gearshape") { model.press(.settings) }
        }
    }

    private var keyboardHint: some View {
        Button {
            keyboardMode.toggle()
        } label: {
            Label(keyboardMode ? "Keyboard control on: arrows, Return, Esc, Space, H" : "Use the iPad keyboard as the remote",
                  systemImage: keyboardMode ? "keyboard.fill" : "keyboard")
                .font(Look.text(13, .medium))
        }
        .buttonStyle(.bordered)
    }

    private func chip(_ title: String, _ symbol: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: symbol).font(Look.text(13, .semibold))
                .padding(.horizontal, 12).padding(.vertical, 8)
                .background(Capsule().fill(Look.surface))
        }
        .buttonStyle(.plain)
    }

    private func handle(_ press: KeyPress) -> KeyPress.Result {
        switch press.key {
        case .upArrow: model.press(.up)
        case .downArrow: model.press(.down)
        case .leftArrow: model.press(.left)
        case .rightArrow: model.press(.right)
        case .return: model.press(.ok)
        case .escape, .delete: model.press(.back)
        case .space: model.press(.playPause)
        default:
            switch press.characters.lowercased() {
            case "h": model.press(.home)
            case "m": model.press(.mute)
            case "=", "+": model.press(.volumeUp)
            case "-": model.press(.volumeDown)
            case "[": model.press(.rewind)
            case "]": model.press(.fastForward)
            default: return .ignored
            }
        }
        return .handled
    }
}

/// The ring with OK in the middle; hold an arrow to repeat it.
struct DPad: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        ZStack {
            Circle().fill(Look.surface).frame(width: 250, height: 250)
            VStack(spacing: 0) {
                arrow("chevron.up", .up)
                HStack(spacing: 0) {
                    arrow("chevron.left", .left)
                    Button { tap(.ok) } label: {
                        Text("OK").font(Look.heading(30)).frame(width: 96, height: 96).background(Circle().fill(Look.surfaceHigh))
                    }
                    .buttonStyle(.plain)
                    .simultaneousGesture(LongPressGesture(minimumDuration: 0.6).onEnded { _ in model.longPress(.ok) })
                    arrow("chevron.right", .right)
                }
                arrow("chevron.down", .down)
            }
        }
        .foregroundStyle(.white)
    }

    private func tap(_ k: Key) {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        model.press(k)
    }

    private func arrow(_ symbol: String, _ k: Key) -> some View {
        RepeatButton(action: { tap(k) }) {
            Image(systemName: symbol).font(.system(size: 26, weight: .bold)).frame(width: 76, height: 76).contentShape(Rectangle())
        }
    }
}

/// Fires once on touch, then repeats while held.
struct RepeatButton<Content: View>: View {
    let action: () -> Void
    @ViewBuilder let content: () -> Content
    @State private var timer: Timer?

    var body: some View {
        content()
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        guard timer == nil else { return }
                        action()
                        let t = Timer(timeInterval: 0.18, repeats: true) { _ in DispatchQueue.main.async { action() } }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                            if timer === t { RunLoop.main.add(t, forMode: .common) }
                        }
                        timer = t
                    }
                    .onEnded { _ in
                        timer?.invalidate()
                        timer = nil
                    }
            )
    }
}

/// A trackpad: swipe for arrows (long swipes move further), tap for OK.
struct SwipePad: View {
    @EnvironmentObject var model: AppModel
    @State private var last: CGPoint?
    @State private var moved = false
    private let step: CGFloat = 46

    var body: some View {
        RoundedRectangle(cornerRadius: 22, style: .continuous)
            .fill(Look.surface)
            .overlay {
                VStack(spacing: 6) {
                    Image(systemName: "hand.draw").font(.largeTitle).foregroundStyle(Look.muted)
                    Text("Swipe to move · tap for OK").font(Look.text(12)).foregroundStyle(Look.muted)
                }
            }
            .frame(width: 280, height: 250)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { v in
                        guard let l = last else { last = v.location; return }
                        let dx = v.location.x - l.x, dy = v.location.y - l.y
                        if abs(dx) >= step || abs(dy) >= step {
                            moved = true
                            if abs(dx) > abs(dy) { model.press(dx > 0 ? .right : .left) } else { model.press(dy > 0 ? .down : .up) }
                            UIImpactFeedbackGenerator(style: .soft).impactOccurred()
                            last = v.location
                        }
                    }
                    .onEnded { _ in
                        if !moved { model.press(.ok) }
                        last = nil
                        moved = false
                    }
            )
    }
}

/// What's on the picked screen now.
struct NowPlayingCard: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: model.selected?.symbol ?? "tv")
                .font(.title2)
                .frame(width: 48, height: 48)
                .background(RoundedRectangle(cornerRadius: 12).fill(model.accent.color.opacity(0.25)))
            VStack(alignment: .leading, spacing: 3) {
                if let n = model.nowPlaying {
                    Text(n.title).font(Look.text(16, .semibold)).lineLimit(1)
                    Text([n.subtitle, n.app].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(Look.text(13)).foregroundStyle(Look.muted).lineLimit(1)
                    if n.durationMs > 0 {
                        ProgressView(value: Double(max(0, n.positionMs)), total: Double(n.durationMs)).tint(model.accent.color)
                    } else if n.positionMs > 0 {
                        Text(Self.time(n.positionMs) + (n.playing ? " · playing" : " · paused")).font(Look.text(12)).foregroundStyle(Look.muted)
                    }
                } else {
                    Text(model.selected?.name ?? "No TV picked").font(Look.text(16, .semibold))
                    Text(model.selected == nil ? "Turn on network debugging on the TV, or add it by address." : "Nothing playing")
                        .font(Look.text(13)).foregroundStyle(Look.muted)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: 16).fill(Look.surface))
    }

    static func time(_ ms: Int64) -> String {
        let s = Int(ms / 1000)
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }
}

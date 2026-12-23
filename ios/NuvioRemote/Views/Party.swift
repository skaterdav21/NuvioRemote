import SwiftUI

/// "Watch Party" in the sidebar: this iPad waiting to be one of the party's screens.
struct PartyView: View {
    /// The whole app (the one for older iPads), not a page of it.
    var alone = false
    @ObservedObject var screen = PartyScreen.shared
    @ObservedObject var player = ScreenPlayer.shared
    @State private var name = PartyScreen.shared.name
    static let pane = "Watch Party"
    @AppStorage("startPane") private var startPane = ""

    var body: some View {
        ScrollView {
            VStack(spacing: 28) {
                VStack(spacing: 14) {
                    Image(systemName: ready ? Self.symbol : "wifi.exclamationmark")
                        .font(.system(size: 72, weight: .light))
                        .foregroundStyle(ready ? Look.accent : Look.muted)
                    Text(headline).font(Look.heading(54)).multilineTextAlignment(.center)
                    Text(detail).font(Look.text(16)).foregroundStyle(Look.muted).multilineTextAlignment(.center).frame(maxWidth: 520)
                    if let a = screen.address, screen.enabled { Text(a).font(Look.text(13)).monospacedDigit().foregroundStyle(Look.muted) }
                }
                .padding(.top, 40)
                .frame(maxWidth: .infinity)

                VStack(spacing: 0) {
                    row("Play on this iPad when the phone says so") { Toggle("", isOn: $screen.enabled).labelsHidden() }
                    Divider()
                    row("Name in the phone's TV list") {
                        TextField("iPad", text: $name).multilineTextAlignment(.trailing).frame(maxWidth: 240)
                            .onSubmit { screen.rename(name); name = screen.name }
                    }
                    Divider()
                    if !alone {
                        row("Open the app on this page") {
                            Toggle("", isOn: Binding(get: { startPane == Self.pane }, set: { startPane = $0 ? Self.pane : "" })).labelsHidden()
                        }
                        Divider()
                    }
                    OffsetRow().padding(16)
                }
                .font(Look.text(15))
                .background(RoundedRectangle(cornerRadius: 14).fill(Look.surface))
                .frame(maxWidth: 620)

                VStack(spacing: 14) { DimRows() }
                    .font(Look.text(15))
                    .padding(16)
                    .background(RoundedRectangle(cornerRadius: 14).fill(Look.surface))
                    .frame(maxWidth: 620)
            }
            .padding(24)
        }
        .navigationTitle("Watch Party")
        .onAppear { screen.waiting = true }
        .onDisappear {
            screen.waiting = false
            if name != screen.name { screen.rename(name) }
        }
    }

    private static var symbol: String {
        if #available(iOS 17, *) { return "ipad.landscape.badge.play" }
        return "ipad.landscape"
    }

    private var ready: Bool { screen.enabled && screen.address != nil }

    private var headline: String {
        if !screen.enabled { return "OFF" }
        return ready ? "READY FOR THE PARTY" : "NOT CONNECTED"
    }

    private var detail: String {
        if !screen.enabled { return "Turn it on to let the phone play on this iPad." }
        if ready {
            return "On the phone, open Nuvio Remote's watch party, tap Search again and tick \(screen.name). Leave this page open: the iPad stays awake and the video starts here with the TVs."
        }
        return (screen.problem.map { $0 + ". " } ?? "") + "Join the same Wi-Fi as the phone and the TVs, and allow Local Network for Nuvio Remote in the iPad's Settings."
    }

    private func row<C: View>(_ label: String, @ViewBuilder _ control: () -> C) -> some View {
        HStack { Text(label); Spacer(minLength: 12); control() }.padding(16)
    }
}

/// Lines this iPad's sound up with the room: TVs often play their sound late.
struct OffsetRow: View {
    @ObservedObject var player = ScreenPlayer.shared

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("Sound timing")
                Text(player.offsetMs == 0 ? "With the TVs" : "\(abs(player.offsetMs)) ms \(player.offsetMs > 0 ? "later" : "earlier")")
                    .font(Look.text(12)).foregroundStyle(Look.muted).monospacedDigit()
            }
            Spacer()
            Stepper("Sound timing", value: $player.offsetMs, in: -1000...1000, step: 20).labelsHidden()
        }
    }
}

/// The party's video, over everything. Pausing or jumping here takes the TVs along: the phone sees it within a second.
struct PlayerView: View {
    @ObservedObject var player = ScreenPlayer.shared
    @State private var controls = true
    @State private var hide: Task<Void, Never>?
    @State private var drag: Double?
    @State private var timing = false

    var body: some View {
        ZStack {
            Color.black
            PlayerSurface()
            Color.clear.contentShape(Rectangle()).onTapGesture { controls ? (controls = false) : show() }

            if player.loading { ProgressView().controlSize(.large).tint(.white) }
            if player.phase == .failed || player.phase == .ended {
                Color.black.opacity(0.75).allowsHitTesting(false)
                VStack(spacing: 10) {
                    Text(player.phase == .ended ? "THE END" : "NOT PLAYING").font(Look.heading(44))
                    Text(player.problem ?? "Waiting for the phone.").font(Look.text(15)).foregroundStyle(Look.muted).multilineTextAlignment(.center)
                    Button("Close") { player.leave() }.buttonStyle(.borderedProminent).padding(.top, 8)
                }
                .padding(30)
            } else if controls {
                overlay
            }
        }
        .ignoresSafeArea()
        .statusBarHidden()
        .modifier(QuietEdges())
        .onAppear { show() }
        .onChange(of: player.paused) { _ in show() }
        .background {
            // Keyboard and trackpad cases, and iPads whose touch doesn't work.
            Group {
                Button("") { player.toggle(); show() }.keyboardShortcut(.space, modifiers: [])
                Button("") { player.skip(-10); show() }.keyboardShortcut(.leftArrow, modifiers: [])
                Button("") { player.skip(30); show() }.keyboardShortcut(.rightArrow, modifiers: [])
                Button("") { player.leave() }.keyboardShortcut(.escape, modifiers: [])
                Button("") { player.soundHere(); show() }.keyboardShortcut("s", modifiers: [])
            }
            .opacity(0)
        }
    }

    private var overlay: some View {
        VStack {
            HStack(spacing: 18) {
                Button { player.leave() } label: { Image(systemName: "xmark").font(.title2.weight(.semibold)).padding(8) }
                    .accessibilityLabel("Leave the party on this iPad")
                VStack(alignment: .leading, spacing: 2) {
                    Text(player.title).font(Look.text(18, .semibold)).lineLimit(1)
                    Text("Watch party").font(Look.text(12)).foregroundStyle(Look.muted)
                }
                Spacer()
                Button { player.soundHere(); show() } label: {
                    Label("Sound here", systemImage: player.level == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill").font(Look.text(14, .semibold)).padding(8)
                }
                Button { timing.toggle() } label: { Image(systemName: "metronome").font(.title3).padding(8) }
                    .accessibilityLabel("Sound timing")
                    .popover(isPresented: $timing) { OffsetRow().padding(20).frame(width: 320) }
                menu("audio", "waveform", "Sound track")
                menu("sub", "captions.bubble", "Subtitles")
            }
            Spacer()
            HStack(spacing: 56) {
                PadButton(symbol: "gobackward.10", size: 72, tint: .black.opacity(0.5)) { player.skip(-10); show() }
                PadButton(symbol: player.paused ? "play.fill" : "pause.fill", size: 96, tint: .black.opacity(0.5)) { player.toggle(); show() }
                PadButton(symbol: "goforward.30", size: 72, tint: .black.opacity(0.5)) { player.skip(30); show() }
            }
            .opacity(player.phase == .ready ? 1 : 0)
            Spacer()
            HStack(spacing: 14) {
                Text(Self.time(drag ?? player.position))
                Slider(value: Binding(get: { min(drag ?? player.position, max(player.duration, 1)) }, set: { drag = $0 }), in: 0...max(player.duration, 1)) { editing in
                    if editing { hide?.cancel() } else if let d = drag { player.seek(seconds: d); drag = nil; show() }
                }
                Text(Self.time(player.duration))
            }
            .font(Look.text(13, .medium)).monospacedDigit()
        }
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .padding(.horizontal, 32).padding(.vertical, 28)
        .background(LinearGradient(colors: [.black.opacity(0.7), .clear, .clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).allowsHitTesting(false))
    }

    private func menu(_ kind: String, _ symbol: String, _ label: String) -> some View {
        let list = player.tracks.filter { $0.kind == kind }
        return Menu {
            if kind == "sub" {
                Button { player.select(kind, nil) } label: { mark("Off", !list.contains(where: \.selected)) }
            }
            ForEach(list) { t in Button { player.select(kind, t.id) } label: { mark(t.label, t.selected) } }
        } label: { Image(systemName: symbol).font(.title3).padding(8) }
        .accessibilityLabel(label)
        .disabled(list.isEmpty)
        .opacity(list.isEmpty ? 0.35 : 1)
    }

    @ViewBuilder private func mark(_ text: String, _ on: Bool) -> some View {
        if on { Label(text, systemImage: "checkmark") } else { Text(text) }
    }

    private func show() {
        controls = true
        hide?.cancel()
        hide = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            if !Task.isCancelled, !player.paused, !timing { controls = false }
        }
    }

    static func time(_ s: Double) -> String {
        let v = Int(max(0, s))
        return v >= 3600 ? String(format: "%d:%02d:%02d", v / 3600, v / 60 % 60, v % 60) : String(format: "%d:%02d", v / 60, v % 60)
    }
}

/// Hides the home bar during a video, where iOS can.
private struct QuietEdges: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 16, *) { content.persistentSystemOverlays(.hidden) } else { content }
    }
}

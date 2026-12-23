import SwiftUI

@main
struct NuvioRemoteApp: App {
    @StateObject private var model = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .environmentObject(model.updater)
                .tint(model.accent.color)
                .preferredColorScheme(.dark)
        }
        .onChange(of: phase) { _, p in
            switch p {
            case .active: model.becameActive()
            case .background: model.wentToBackground()
            default: break
            }
        }
    }
}

enum Pane: String, CaseIterable, Identifiable {
    case home = "Home", search = "Search", continueWatching = "Continue Watching", remote = "Remote"
    case party = "Watch Party", screens = "TVs & Computers", tools = "TV Tools", settings = "Settings"
    var id: String { rawValue }
    var symbol: String {
        switch self {
        case .home: return "house.fill"
        case .search: return "magnifyingglass"
        case .continueWatching: return "play.circle.fill"
        case .remote: return "appletvremote.gen4.fill"
        case .party: return "person.2.wave.2.fill"
        case .screens: return "tv.and.mediabox.fill"
        case .tools: return "wrench.and.screwdriver.fill"
        case .settings: return "gearshape.fill"
        }
    }
}

struct RootView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var updater: Updater
    @ObservedObject private var player = ScreenPlayer.shared
    @State private var section: Pane? = Pane(rawValue: UserDefaults.standard.string(forKey: "startPane") ?? "") ?? .home
    @AppStorage("remote.shown") private var showRemote = true
    @Environment(\.horizontalSizeClass) private var size

    var body: some View {
        ZStack {
            browser
            if player.showing { PlayerView().transition(.opacity) }
            DimCover()
        }
        .animation(.easeInOut(duration: 0.25), value: player.showing)
        .onAppear { _ = Dimmer.shared }
    }

    private var browser: some View {
        NavigationSplitView {
            List(selection: $section) {
                ForEach(Pane.allCases) { s in
                    Label(s.rawValue, systemImage: s.symbol).tag(s)
                }
            }
            .navigationTitle("Nuvio Remote")
            .scrollContentBackground(.hidden)
            .background(Look.background)
        } detail: {
            NavigationStack {
                Group {
                    switch section ?? .home {
                    case .home: HomeView()
                    case .search: SearchView()
                    case .continueWatching: ContinueView()
                    case .remote: RemotePanel(full: true)
                    case .party: PartyView()
                    case .screens: ScreensView()
                    case .tools: ToolsView()
                    case .settings: SettingsView()
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Look.background)
                .toolbar {
                    ToolbarItem(placement: .principal) { ScreenPicker() }
                    if section != .remote, section != .party {
                        ToolbarItem(placement: .primaryAction) {
                            Button { showRemote.toggle() } label: {
                                Image(systemName: showRemote ? "sidebar.trailing" : "appletvremote.gen4")
                            }
                            .accessibilityLabel("Show or hide the remote")
                        }
                    }
                }
                .navigationDestination(for: Meta.Item.self) { TitleView(item: $0) }
            }
            .inspector(isPresented: Binding(get: { showRemote && section != .remote && section != .party }, set: { showRemote = $0 })) {
                RemotePanel(full: false)
                    .inspectorColumnWidth(min: 300, ideal: 340, max: 420)
            }
        }
        .overlay(alignment: .bottom) { Banners() }
        .background(Look.background)
    }
}

/// Toasts, the "Allow USB debugging?" hint and the update offer.
struct Banners: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var updater: Updater

    var body: some View {
        VStack(spacing: 10) {
            if let host = model.asking {
                banner("checkmark.shield", "On the TV (\(host)), accept \"Allow USB debugging?\" and tick Always allow.") { model.asking = nil }
            }
            if let u = updater.offer {
                HStack(spacing: 12) {
                    Image(systemName: "arrow.down.circle.fill").font(.title2).foregroundStyle(model.accent.color)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Update ready: build \(u.build)").font(Look.text(15, .semibold))
                        Text("You have build \(Updater.installedBuild).").font(Look.text(12)).foregroundStyle(Look.muted)
                    }
                    Spacer()
                    Menu("Install") {
                        Button("Open in SideStore", action: updater.openInSideStore)
                        Button("Open in AltStore", action: updater.openInAltStore)
                        Button("Download the .ipa", action: updater.download)
                    }
                    .buttonStyle(.borderedProminent)
                    Button { updater.offer = nil } label: { Image(systemName: "xmark") }.buttonStyle(.plain)
                }
                .padding(14)
                .background(RoundedRectangle(cornerRadius: 14).fill(Look.surface).shadow(radius: 12))
                .frame(maxWidth: 560)
            }
            if let t = model.toast {
                banner("info.circle", t) { model.toast = nil }
            }
        }
        .padding()
        .animation(.spring(duration: 0.3), value: model.toast)
        .animation(.spring(duration: 0.3), value: updater.offer)
    }

    private func banner(_ symbol: String, _ text: String, close: @escaping () -> Void) -> some View {
        HStack(spacing: 10) {
            Image(systemName: symbol)
            Text(text).font(Look.text(14, .medium))
            Spacer(minLength: 0)
            Button(action: close) { Image(systemName: "xmark") }.buttonStyle(.plain)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: 14).fill(Look.surfaceHigh).shadow(radius: 12))
        .frame(maxWidth: 560)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

/// Which TV or computer the remote drives.
struct ScreenPicker: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        Menu {
            if model.devices.isEmpty { Text("Looking for TVs…") }
            ForEach(model.devices) { d in
                Button { model.selectedId = d.id } label: {
                    Label(d.name + (d.ready ? "" : " (debugging off)"), systemImage: model.selected?.id == d.id ? "checkmark" : d.symbol)
                }
            }
            Divider()
            Button("Look again", systemImage: "arrow.clockwise") { model.rescan() }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: model.selected?.symbol ?? "tv")
                Text(model.selected?.name ?? "Pick a TV").font(Look.text(15, .semibold))
                Image(systemName: "chevron.down").font(.caption)
            }
            .padding(.horizontal, 12).padding(.vertical, 6)
            .background(Capsule().fill(Look.surfaceHigh))
        }
        .foregroundStyle(.white)
    }
}

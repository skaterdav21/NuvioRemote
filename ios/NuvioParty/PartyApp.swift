import SwiftUI

/// Nuvio Party: only the watch party screen, for iPads too old for Nuvio Remote (iPadOS 15 and 16, like an iPad Air 2).
@main
struct PartyApp: App {
    @StateObject private var updater = Updater()
    @ObservedObject private var player = ScreenPlayer.shared
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            ZStack {
                NavigationView {
                    PartyView(alone: true)
                        .background(Look.background.ignoresSafeArea())
                        .safeAreaInset(edge: .bottom) { UpdateBar(updater: updater) }
                }
                .navigationViewStyle(.stack)
                if player.showing { PlayerView().transition(.opacity) }
                DimCover()
            }
            .animation(.easeInOut(duration: 0.25), value: player.showing)
            .onAppear { _ = Dimmer.shared }
            .tint(Look.accent)
            .preferredColorScheme(.dark)
        }
        .onChange(of: phase) { p in
            if p == .active {
                PartyScreen.shared.wake()
                updater.checkIfDue()
            } else if p == .background {
                PartyScreen.shared.slept()
            }
        }
    }
}

/// The version, and the update when there is one.
private struct UpdateBar: View {
    @ObservedObject var updater: Updater

    var body: some View {
        HStack(spacing: 14) {
            if let u = updater.offer {
                Text("Update ready: build \(u.build)").font(Look.text(15, .semibold))
                Spacer()
                Menu("Install") {
                    Button("Open in SideStore", action: updater.openInSideStore)
                    Button("Open in AltStore", action: updater.openInAltStore)
                    Button("Download the .ipa", action: updater.download)
                }
            } else {
                Text(updater.lastResult ?? "Build \(Updater.installedBuild)").font(Look.text(13)).foregroundColor(Look.muted)
                Spacer()
                Button(updater.checking ? "Checking…" : "Check for updates") { Task { await updater.check(manual: true) } }.disabled(updater.checking)
            }
        }
        .padding(.horizontal, 24).padding(.vertical, 12)
        .background(Look.surface)
    }
}

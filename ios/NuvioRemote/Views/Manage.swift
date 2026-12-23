import SwiftUI

/// TVs found on the Wi-Fi, TVs added by address, and computers running Nuvio Desktop.
struct ScreensView: View {
    @EnvironmentObject var model: AppModel
    @State private var address = ""
    @State private var name = ""

    var body: some View {
        List {
            SwiftUI.Section("TVs on this Wi-Fi") {
                if model.tvs.isEmpty { Text("Looking… TVs show up here when network debugging is on.").foregroundStyle(Look.muted) }
                ForEach(model.tvs) { row($0) }
            }
            SwiftUI.Section("Added by address") {
                ForEach(model.manual) { d in row(d).swipeActions { Button("Remove", role: .destructive) { model.remove(d) } } }
                HStack {
                    TextField("192.168.1.50", text: $address).keyboardType(.decimalPad).frame(maxWidth: 180)
                    TextField("Name (optional)", text: $name)
                    Button("Add") { model.addManual(address, name: name); address = ""; name = "" }.disabled(address.isEmpty)
                }
            }
            SwiftUI.Section {
                ForEach(model.computers) { d in
                    HStack {
                        row(d)
                        if d.update > d.build && d.build > 0 {
                            Button("Update Nuvio Desktop") { model.updateComputer(d) }.buttonStyle(.bordered)
                        }
                    }
                }
                if let p = model.sweeping {
                    ProgressView(value: p) { Text("Checking every address on the Wi-Fi… \(Int(p * 100))%") }
                } else {
                    Button("Search the Wi-Fi for computers", systemImage: "magnifyingglass") { Task { await model.refreshComputers(full: true) } }
                }
            } header: {
                Text("Computers with Nuvio Desktop")
            } footer: {
                Text("The Mac and Windows builds of Nuvio Desktop with the remote receiver (port 7171).")
            }
            SwiftUI.Section("First time with a TV") {
                Label("On the TV: Settings → System → About, tap Build 7 times, then Developer options → USB debugging (and Network debugging where it's listed).", systemImage: "1.circle")
                Label("Pick the TV here and press any button. The TV asks \"Allow USB debugging?\" for this iPad: tick Always allow.", systemImage: "2.circle")
                Label("The iPad asks to find devices on your local network the first time: allow it, or no TVs can be found.", systemImage: "3.circle")
            }
            .font(Look.text(14))
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("TVs & Computers")
        .refreshable { model.rescan() }
        .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Look again", systemImage: "arrow.clockwise") { model.rescan() } } }
    }

    private func row(_ d: Device) -> some View {
        Button { model.selectedId = d.id } label: {
            HStack(spacing: 12) {
                Image(systemName: d.symbol).frame(width: 30)
                VStack(alignment: .leading) {
                    Text(d.name).font(Look.text(15, .semibold))
                    Text(d.kind == .computer ? "\(d.host) · \(d.os)" : d.host + (d.ready ? "" : " · debugging off")).font(Look.text(12)).foregroundStyle(Look.muted)
                }
                Spacer()
                if model.selected?.id == d.id { Image(systemName: "checkmark.circle.fill").foregroundStyle(model.accent.color) }
            }
        }
        .buttonStyle(.plain)
    }
}

/// What's on the TV's screen, its apps, and Nuvio shortcuts (Watch Together, addons, Live TV).
struct ToolsView: View {
    @EnvironmentObject var model: AppModel
    @State private var shot: UIImage?
    @State private var loadingShot = false
    @State private var apps: [String] = []
    @State private var party = ""
    @State private var addon = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                if model.selected?.kind == .computer {
                    Text("These tools are for Android TV boxes. Pick a TV at the top.").foregroundStyle(Look.muted)
                }
                group("Screen") {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            Button(loadingShot ? "Taking…" : "Show the TV's screen", systemImage: "camera.viewfinder") {
                                Task { loadingShot = true; shot = await model.screenshot(); loadingShot = false }
                            }
                            .buttonStyle(.borderedProminent).disabled(loadingShot)
                            if let shot {
                                ShareLink(item: Image(uiImage: shot), preview: SharePreview("TV screen", image: Image(uiImage: shot))) {
                                    Label("Share", systemImage: "square.and.arrow.up")
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                        if let shot {
                            Image(uiImage: shot).resizable().scaledToFit().clipShape(RoundedRectangle(cornerRadius: 12)).frame(maxWidth: 900)
                        }
                        Text("Video players protected by DRM show black.").font(Look.text(12)).foregroundStyle(Look.muted)
                    }
                }
                group("Nuvio") {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            TextField("Watch Together code", text: $party).textInputAutocapitalization(.characters).frame(maxWidth: 260)
                            Button("Join on TV") { model.openLink("nuvio://party/\(party.trimmingCharacters(in: .whitespaces))", done: "Joining \(party)."); party = "" }
                                .disabled(party.isEmpty)
                        }
                        HStack {
                            TextField("Addon link (…/manifest.json)", text: $addon).textInputAutocapitalization(.never).autocorrectionDisabled()
                            Button("Add on TV") {
                                let a = addon.trimmingCharacters(in: .whitespaces)
                                let link = a.hasPrefix("https://") ? "stremio://" + a.dropFirst(8) : (a.hasPrefix("http://") ? "stremio://" + a.dropFirst(7) : a)
                                model.openLink(link, done: "Sent the addon to Nuvio.")
                                addon = ""
                            }
                            .disabled(addon.isEmpty)
                        }
                        Button("Open Live TV", systemImage: "dot.radiowaves.left.and.right") { model.openLink("nuvio://livetv", done: "Opened Live TV.") }
                            .buttonStyle(.bordered)
                    }
                }
                group("Apps on the TV") {
                    VStack(alignment: .leading, spacing: 12) {
                        Button(apps.isEmpty ? "List the TV's apps" : "Refresh", systemImage: "square.grid.2x2") { Task { apps = await model.apps() } }
                            .buttonStyle(.bordered)
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 170), spacing: 10)], spacing: 10) {
                            ForEach(apps, id: \.self) { p in
                                Button { model.launch(p) } label: {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(Wire.appName(p)).font(Look.text(14, .semibold)).lineLimit(1)
                                        Text(p).font(Look.text(10)).foregroundStyle(Look.muted).lineLimit(1)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(12)
                                    .background(RoundedRectangle(cornerRadius: 10).fill(Look.surface))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
                group("Power") {
                    HStack {
                        Button("Wake", systemImage: "sun.max") { model.power(on: true) }.buttonStyle(.bordered)
                        Button("Sleep", systemImage: "moon") { model.power(on: false) }.buttonStyle(.bordered)
                    }
                }
            }
            .padding(24)
            .disabled(model.selected?.kind != .tv)
        }
        .navigationTitle("TV Tools")
    }

    private func group<C: View>(_ title: String, @ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title.uppercased()).font(Look.heading(24))
            content()
        }
    }
}

/// Nuvio account, look, updates, and about.
struct SettingsView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var updater: Updater
    @State private var email = ""
    @State private var password = ""
    @State private var error: String?
    @State private var signingIn = false

    var body: some View {
        Form {
            SwiftUI.Section("Nuvio account") {
                if let e = model.email {
                    LabeledContent("Signed in", value: e)
                    if !model.profiles.isEmpty {
                        Picker("Profile", selection: Binding(get: { model.profileIndex }, set: { model.selectProfile($0) })) {
                            ForEach(model.profiles) { Text($0.name).tag($0.index) }
                        }
                    }
                    Button("Refresh Continue Watching") { model.refreshContinue(force: true) }
                    Button("Sign out", role: .destructive) { model.signOut() }
                } else {
                    TextField("Email", text: $email).textContentType(.username).keyboardType(.emailAddress).textInputAutocapitalization(.never)
                    SecureField("Password", text: $password).textContentType(.password)
                    if let error { Text(error).foregroundStyle(.red) }
                    Button(signingIn ? "Signing in…" : "Sign in") {
                        signingIn = true
                        Task {
                            error = await model.signIn(email: email, password: password)
                            if error == nil { password = "" }
                            signingIn = false
                        }
                    }
                    .disabled(email.isEmpty || password.isEmpty || signingIn)
                    Text("Only the session is kept on the iPad, never the password.").font(.footnote).foregroundStyle(Look.muted)
                }
            }
            SwiftUI.Section("Look") {
                Picker("Accent", selection: $model.accent) {
                    ForEach(Accent.allCases) { a in
                        Label { Text(a.label) } icon: { Image(systemName: "circle.fill").foregroundStyle(a.color) }.tag(a)
                    }
                }
            }
            SwiftUI.Section("Screen") { DimRows() }
            SwiftUI.Section {
                LabeledContent("Installed", value: "\(Updater.installedVersion) (build \(Updater.installedBuild))")
                Toggle("Check for updates automatically", isOn: Binding(get: { updater.auto }, set: { updater.auto = $0 }))
                Button(updater.checking ? "Checking…" : "Check now") { Task { await updater.check(manual: true) } }
                if let r = updater.lastResult { Text(r).foregroundStyle(Look.muted) }
                if updater.offer != nil {
                    Button("Install in SideStore", action: updater.openInSideStore)
                    Button("Install in AltStore", action: updater.openInAltStore)
                    Button("Download the .ipa", action: updater.download)
                }
                Button("Add the update source to SideStore", action: updater.addSourceToSideStore)
                ShareLink("Share the AltStore / SideStore source link", item: URL(string: Updater.sourceUrl)!)
            } header: {
                Text("Updates")
            } footer: {
                Text("Every push to the iPad branch builds a new version on GitHub. The app checks for it on opening (at most every 4 hours). With the source added in SideStore or AltStore, they update it for you.")
            }
            SwiftUI.Section("About") {
                LabeledContent("This iPad's ADB key", value: String(AdbKey.shared.androidPublicKey.suffix(24)))
                Link("Nuvio Remote on GitHub", destination: URL(string: "https://github.com/\(Updater.repo)")!)
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("Settings")
    }
}

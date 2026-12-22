import Foundation
import UIKit

/// Checks the repo's "ipad-latest" release for a newer build (on opening and coming back to the front, at most every
/// few hours, or by hand). iOS doesn't let an app install itself, so an update opens in SideStore or AltStore (which
/// re-sign and install it) or downloads the .ipa for Sideloadly.
@MainActor
final class Updater: ObservableObject {
    struct Update: Equatable {
        let build: Int
        let version: String
        let ipaUrl: String
        let notes: String
    }

    static let repo = "skaterdav21/NuvioRemote"
    static let tag = "ipad-latest"
    /// Each app has its own file in the release (Info.plist), with one build number for both.
    static let ipaName = Bundle.main.infoDictionary?["UpdateFile"] as? String ?? "NuvioRemote-iPad.ipa"
    static var ipaUrl: String { "https://github.com/\(repo)/releases/download/\(tag)/\(ipaName)" }
    static var sourceUrl: String { "https://github.com/\(repo)/releases/download/\(tag)/altstore-source.json" }

    @Published var offer: Update?
    @Published var checking = false
    @Published var lastResult: String?

    private let everySeconds: TimeInterval = 4 * 3600
    private var lastCheck: Date? {
        get { UserDefaults.standard.object(forKey: "update.last") as? Date }
        set { UserDefaults.standard.set(newValue, forKey: "update.last") }
    }

    var auto: Bool {
        get { UserDefaults.standard.object(forKey: "update.auto") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "update.auto"); objectWillChange.send() }
    }

    static var installedBuild: Int { Int(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0") ?? 0 }
    static var installedVersion: String { Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?" }

    func checkIfDue() {
        guard auto else { return }
        if let l = lastCheck, Date().timeIntervalSince(l) < everySeconds { return }
        Task { await check(manual: false) }
    }

    func check(manual: Bool) async {
        guard !checking else { return }
        checking = true
        defer { checking = false }
        lastCheck = Date()
        var req = URLRequest(url: URL(string: "https://api.github.com/repos/\(Self.repo)/releases/tags/\(Self.tag)")!)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.timeoutInterval = 15
        guard let r = try? await URLSession.shared.data(for: req), (r.1 as? HTTPURLResponse)?.statusCode == 200,
              let o = try? JSONSerialization.jsonObject(with: r.0) as? [String: Any] else {
            if manual { lastResult = "Couldn't reach GitHub." }
            return
        }
        let name = o["name"] as? String ?? ""
        // Release name: "Nuvio Remote iPad 1.0 (build 12)".
        let build = Int(Self.first(name, #"build (\d+)"#) ?? "") ?? 0
        let version = Self.first(name, #"iPad ([\d.]+)"#) ?? ""
        let body = o["body"] as? String ?? ""
        if build > Self.installedBuild {
            offer = Update(build: build, version: version, ipaUrl: Self.ipaUrl, notes: body)
            lastResult = "Build \(build) is ready."
        } else {
            offer = nil
            lastResult = "You're on the newest build (\(Self.installedBuild))."
        }
    }

    private static func first(_ s: String, _ pattern: String) -> String? {
        guard let m = try? NSRegularExpression(pattern: pattern).firstMatch(in: s, range: NSRange(s.startIndex..., in: s)),
              let r = Range(m.range(at: 1), in: s) else { return nil }
        return String(s[r])
    }

    func openInSideStore() { open("sidestore://install?url=" + enc(Self.ipaUrl)) }
    func openInAltStore() { open("altstore://install?url=" + enc(Self.ipaUrl)) }
    func addSourceToSideStore() { open("sidestore://source?url=" + enc(Self.sourceUrl)) }
    func download() { open(Self.ipaUrl) }

    private func enc(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s }

    private func open(_ s: String) {
        guard let u = URL(string: s) else { return }
        UIApplication.shared.open(u) { ok in
            if !ok, let ipa = URL(string: Self.ipaUrl) { UIApplication.shared.open(ipa) }
        }
    }
}

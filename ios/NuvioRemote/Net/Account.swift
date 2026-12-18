import Foundation

/// Your Nuvio account (the Supabase backend at api.nuvio.tv that Nuvio on the TV uses). Keeps only the session
/// tokens, never the password; the access token is renewed with the refresh token before it runs out.
final class NuvioAccount {
    struct Session: Codable {
        var email: String
        var userId: String
        var accessToken: String
        var refreshToken: String
        var expiresAt: Double   // epoch seconds
    }

    struct Profile: Identifiable, Hashable {
        var id: Int { index }
        let index: Int
        let name: String
        let color: String?
        let avatarUrl: String?
    }

    struct Progress: Hashable {
        let contentId: String
        let contentType: String
        let videoId: String
        let season: Int?
        let episode: Int?
        let positionMs: Int64
        let durationMs: Int64
        let lastWatched: Int64
    }

    struct HttpError: LocalizedError {
        let code: Int
        let message: String
        var errorDescription: String? { message }
    }

    static let server = "https://api.nuvio.tv"
    static let anonKey =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJyb2xlIjoiYW5vbiIsImlzcyI6InN1cGFiYXNlIiwi" +
        "aWF0IjoxNzgxNTIxMzQ2LCJleHAiOjE5MzkyMDEzNDZ9.tmQaj682pwzehpqlgCDMnySOqiUvpgRbrE43T4VJpDI"

    private let defaultsKey = "nuvio.session"
    private let lock = AsyncLock()
    private(set) var session: Session?

    init() {
        if let d = UserDefaults.standard.data(forKey: defaultsKey) { session = try? JSONDecoder().decode(Session.self, from: d) }
    }

    func signIn(email: String, password: String) async throws -> Session {
        let r = try await call("\(Self.server)/auth/v1/token?grant_type=password",
                               ["email": email.trimmingCharacters(in: .whitespaces), "password": password], token: nil)
        let s = try sessionFrom(r, fallback: email)
        save(s)
        return s
    }

    func signOut() {
        session = nil
        UserDefaults.standard.removeObject(forKey: defaultsKey)
    }

    private func token(force: Bool = false) async throws -> String {
        await lock.lock()
        defer { Task { await lock.unlock() } }
        guard let s = session else { throw HttpError(code: 401, message: "Not signed in.") }
        if !force && s.expiresAt - Date().timeIntervalSince1970 > 90 { return s.accessToken }
        do {
            let r = try await call("\(Self.server)/auth/v1/token?grant_type=refresh_token", ["refresh_token": s.refreshToken], token: nil)
            let n = try sessionFrom(r, fallback: s.email)
            save(n)
            return n.accessToken
        } catch let e as HttpError where (400...401).contains(e.code) {
            signOut()
            throw HttpError(code: 401, message: "Your Nuvio sign-in ran out. Sign in again.")
        }
    }

    func profiles() async throws -> [Profile] {
        guard let a = try await rpc("sync_pull_profiles", [:]) as? [[String: Any]] else { return [] }
        return a.map { o in
            let idx = o["profile_index"] as? Int ?? 1
            let name = Meta.text(o, "name") ?? "Profile \(idx)"
            return Profile(index: idx, name: name, color: Meta.text(o, "avatar_color_hex"), avatarUrl: Meta.text(o, "avatar_url").flatMap { $0.hasPrefix("http") ? $0 : nil })
        }.sorted { $0.index < $1.index }
    }

    func progress(profile: Int, limit: Int = 300) async throws -> [Progress] {
        guard let a = try await rpc("sync_pull_watch_progress", ["p_profile_id": profile, "p_limit": limit]) as? [[String: Any]] else { return [] }
        return a.compactMap { o in
            guard let id = Meta.text(o, "content_id") else { return nil }
            func n(_ k: String) -> Int64 { (o[k] as? NSNumber)?.int64Value ?? 0 }
            return Progress(contentId: id, contentType: o["content_type"] as? String ?? "", videoId: o["video_id"] as? String ?? "",
                            season: o["season"] as? Int, episode: o["episode"] as? Int,
                            positionMs: n("position"), durationMs: n("duration"), lastWatched: n("last_watched"))
        }
    }

    private func rpc(_ name: String, _ params: [String: Any]) async throws -> Any? {
        let url = "\(Self.server)/rest/v1/rpc/\(name)"
        do {
            return try await call(url, params, token: try await token())
        } catch let e as HttpError where e.code == 401 {
            return try await call(url, params, token: try await token(force: true))
        }
    }

    private func save(_ s: Session) {
        session = s
        if let d = try? JSONEncoder().encode(s) { UserDefaults.standard.set(d, forKey: defaultsKey) }
    }

    private func sessionFrom(_ r: Any?, fallback: String) throws -> Session {
        guard let o = r as? [String: Any], let access = Meta.text(o, "access_token"), let refresh = Meta.text(o, "refresh_token") else {
            throw HttpError(code: 0, message: "The Nuvio server sent no session.")
        }
        let exp = (o["expires_at"] as? NSNumber)?.doubleValue ?? (Date().timeIntervalSince1970 + ((o["expires_in"] as? NSNumber)?.doubleValue ?? 3600))
        let user = o["user"] as? [String: Any]
        return Session(email: user.flatMap { Meta.text($0, "email") } ?? fallback.trimmingCharacters(in: .whitespaces),
                       userId: user.flatMap { Meta.text($0, "id") } ?? "", accessToken: access, refreshToken: refresh, expiresAt: exp)
    }

    private func call(_ url: String, _ body: [String: Any], token: String?) async throws -> Any? {
        var req = URLRequest(url: URL(string: url)!)
        req.httpMethod = "POST"
        req.timeoutInterval = 20
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue(Self.anonKey, forHTTPHeaderField: "apikey")
        req.setValue("Bearer " + (token ?? Self.anonKey), forHTTPHeaderField: "Authorization")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw HttpError(code: code, message: Self.errorText(code, data)) }
        if data.isEmpty { return nil }
        return try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
    }

    private static func errorText(_ code: Int, _ data: Data) -> String {
        let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        let raw = Meta.text(o, "error_description") ?? Meta.text(o, "msg") ?? Meta.text(o, "message") ?? Meta.text(o, "error")
        if let raw, raw.localizedCaseInsensitiveContains("Invalid login credentials") { return "Wrong email or password." }
        if let raw, raw.localizedCaseInsensitiveContains("Email not confirmed") { return "Confirm your email first (check your inbox)." }
        if code == 429 { return "Too many tries. Wait a minute and try again." }
        return raw ?? "The Nuvio server answered \(code)."
    }
}

import Foundation
import Network

enum AdbError: LocalizedError {
    case timeout(String)
    case closed
    case refused(String)

    var errorDescription: String? {
        switch self {
        case .timeout(let s): return s
        case .closed: return "The TV closed the connection."
        case .refused(let s): return s
        }
    }
}

/// A one-at-a-time async lock (an actor alone would let two shell calls interleave at their awaits).
actor AsyncLock {
    private var busy = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func lock() async {
        if !busy { busy = true; return }
        await withCheckedContinuation { waiters.append($0) }
    }

    func unlock() {
        if waiters.isEmpty { busy = false } else { waiters.removeFirst().resume() }
    }
}

/// ADB over Wi-Fi (the TV's port 5555), the classic protocol adb and dadb speak: CNXN, AUTH with the iPad's key,
/// then one shell stream at a time (OPEN "shell:…", WRTE, OKAY, CLSE). The connection stays open between commands,
/// so a key press costs one shell call, not a handshake.
final class AdbConnection {
    let host: String
    let port: UInt16
    private let conn: NWConnection
    private let queue = DispatchQueue(label: "adb.connection")
    private var nextLocalId: UInt32 = 1
    private(set) var alive = false

    private static let CNXN: UInt32 = 0x4e584e43
    private static let AUTH: UInt32 = 0x48545541
    private static let OPEN: UInt32 = 0x4e45504f
    private static let OKAY: UInt32 = 0x59414b4f
    private static let CLSE: UInt32 = 0x45534c43
    private static let WRTE: UInt32 = 0x45545257

    struct Message {
        let command: UInt32
        let arg0: UInt32
        let arg1: UInt32
        let payload: Data
    }

    init(host: String, port: UInt16 = 5555) {
        self.host = host
        self.port = port
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = 6
        conn = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port)!, using: NWParameters(tls: nil, tcp: tcp))
    }

    deinit { conn.cancel() }

    func close() {
        alive = false
        conn.cancel()
    }

    // MARK: Connect

    /// Opens the socket and authenticates. [onAsk] is called when the TV is showing "Allow USB debugging?".
    func connect(onAsk: @escaping () -> Void = {}) async throws {
        try await waitReady()
        try await send(Self.CNXN, 0x01000000, 256 * 1024, Data("host::nuvioremote\u{0}".utf8))
        var signed = false
        var offeredKey = false
        while true {
            let m = try await read(timeout: offeredKey ? 60 : 10)
            switch m.command {
            case Self.CNXN:
                alive = true
                return
            case Self.AUTH where m.arg0 == 1:
                if !signed, let sig = AdbKey.shared.sign(m.payload) {
                    signed = true
                    try await send(Self.AUTH, 2, 0, sig)
                } else if !offeredKey {
                    offeredKey = true
                    onAsk()
                    try await send(Self.AUTH, 3, 0, Data((AdbKey.shared.androidPublicKey + "\u{0}").utf8))
                } else {
                    throw AdbError.refused("The TV didn't allow this iPad. Accept \"Allow USB debugging?\" on the TV.")
                }
            default:
                continue
            }
        }
    }

    private func waitReady() async throws {
        let box = OnceBox()
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            conn.stateUpdateHandler = { state in
                switch state {
                case .ready: box.run { c.resume() }
                case .failed(let e): box.run { c.resume(throwing: e) }
                case .waiting(let e): box.run { c.resume(throwing: e) }
                case .cancelled: box.run { c.resume(throwing: AdbError.closed) }
                default: break
                }
            }
            conn.start(queue: queue)
            queue.asyncAfter(deadline: .now() + 7) {
                box.run { c.resume(throwing: AdbError.timeout("Can't reach the TV at \(self.host). Is it on, with network debugging?")) }
            }
        }
    }

    // MARK: Shell

    /// Runs [command] in the TV's shell and returns what it printed.
    func shell(_ command: String, timeout: TimeInterval = 15) async throws -> String {
        let local = nextLocalId
        nextLocalId &+= 1
        try await send(Self.OPEN, local, 0, Data("shell:\(command)\u{0}".utf8))
        var remote: UInt32 = 0
        var out = Data()
        while true {
            let m = try await read(timeout: timeout)
            guard m.arg1 == local || m.command == Self.CNXN else { continue }
            switch m.command {
            case Self.OKAY:
                remote = m.arg0
            case Self.WRTE:
                remote = m.arg0
                out.append(m.payload)
                try await send(Self.OKAY, local, remote, Data())
            case Self.CLSE:
                if remote != 0 { try? await send(Self.CLSE, local, remote, Data()) }
                return String(decoding: out, as: UTF8.self)
            default:
                continue
            }
        }
    }

    // MARK: Wire

    private func send(_ command: UInt32, _ arg0: UInt32, _ arg1: UInt32, _ payload: Data) async throws {
        var d = Data(capacity: 24 + payload.count)
        func put(_ v: UInt32) { var le = v.littleEndian; withUnsafeBytes(of: &le) { d.append(contentsOf: $0) } }
        put(command); put(arg0); put(arg1); put(UInt32(payload.count))
        put(payload.reduce(UInt32(0)) { $0 &+ UInt32($1) })
        put(command ^ 0xffffffff)
        d.append(payload)
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            conn.send(content: d, completion: .contentProcessed { e in
                if let e { c.resume(throwing: e) } else { c.resume() }
            })
        }
    }

    private func read(timeout: TimeInterval) async throws -> Message {
        let header = try await receive(24, timeout: timeout)
        func u32(_ o: Int) -> UInt32 {
            header.withUnsafeBytes { UInt32(littleEndian: $0.loadUnaligned(fromByteOffset: o, as: UInt32.self)) }
        }
        let len = Int(u32(12))
        let payload = len > 0 ? try await receive(len, timeout: timeout) : Data()
        return Message(command: u32(0), arg0: u32(4), arg1: u32(8), payload: payload)
    }

    private func receive(_ count: Int, timeout: TimeInterval) async throws -> Data {
        let box = OnceBox()
        return try await withCheckedThrowingContinuation { (c: CheckedContinuation<Data, Error>) in
            conn.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, done, error in
                if let error { box.run { c.resume(throwing: error) }; return }
                if let data, data.count == count { box.run { c.resume(returning: data) }; return }
                if done { box.run { c.resume(throwing: AdbError.closed) }; return }
                box.run { c.resume(throwing: AdbError.closed) }
            }
            queue.asyncAfter(deadline: .now() + timeout) { [weak self] in
                box.run {
                    self?.close()
                    c.resume(throwing: AdbError.timeout("The TV didn't answer. Is it on?"))
                }
            }
        }
    }
}

/// Runs its block once, from whichever callback gets there first.
final class OnceBox: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func run(_ block: () -> Void) {
        lock.lock()
        if done { lock.unlock(); return }
        done = true
        lock.unlock()
        block()
    }
}

/// One kept connection per TV, with commands queued in order; reconnects once when it went stale.
final class Adb {
    static let shared = Adb()
    private var conns: [String: AdbConnection] = [:]
    private let lock = AsyncLock()
    /// Set while a TV shows "Allow USB debugging?" for this iPad.
    var onAsk: (String) -> Void = { _ in }

    func shell(_ host: String, _ command: String, timeout: TimeInterval = 15) async throws -> String {
        await lock.lock()
        defer { Task { await lock.unlock() } }
        do {
            return try await connection(host).shell(command, timeout: timeout)
        } catch {
            drop(host)
            return try await connection(host).shell(command, timeout: timeout)
        }
    }

    private func connection(_ host: String) async throws -> AdbConnection {
        if let c = conns[host], c.alive { return c }
        let c = AdbConnection(host: host)
        try await c.connect(onAsk: { [weak self] in self?.onAsk(host) })
        conns[host] = c
        return c
    }

    func drop(_ host: String) {
        conns[host]?.close()
        conns[host] = nil
    }

    func dropAll() {
        for c in conns.values { c.close() }
        conns.removeAll()
    }
}

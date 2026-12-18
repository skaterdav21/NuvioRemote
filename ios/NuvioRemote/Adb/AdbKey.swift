import Foundation
import Security

/// The iPad's own ADB key (RSA 2048), made once and kept in the app's files. The first time, the TV asks
/// "Allow USB debugging?" for it; tick "Always allow from this computer" and it never asks again.
final class AdbKey {
    static let shared = AdbKey()

    let privateKey: SecKey
    /// The public key in Android's own format (base64 of mincrypt's RSAPublicKey) plus a name, as adbkey.pub holds it.
    let androidPublicKey: String

    private init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = dir.appendingPathComponent("adbkey.der")
        var key: SecKey?
        if let der = try? Data(contentsOf: file) {
            key = SecKeyCreateWithData(der as CFData, [
                kSecAttrKeyType: kSecAttrKeyTypeRSA,
                kSecAttrKeyClass: kSecAttrKeyClassPrivate,
                kSecAttrKeySizeInBits: 2048,
            ] as CFDictionary, nil)
        }
        if key == nil {
            var err: Unmanaged<CFError>?
            key = SecKeyCreateRandomKey([
                kSecAttrKeyType: kSecAttrKeyTypeRSA,
                kSecAttrKeySizeInBits: 2048,
            ] as CFDictionary, &err)
            if let k = key, let der = SecKeyCopyExternalRepresentation(k, nil) as Data? {
                try? der.write(to: file, options: .atomic)
            }
        }
        privateKey = key!
        let pub = SecKeyCopyPublicKey(privateKey)!
        let pubDer = (SecKeyCopyExternalRepresentation(pub, nil) as Data?) ?? Data()
        androidPublicKey = AdbKey.androidFormat(pkcs1: pubDer) + " nuvioremote@ipad"
    }

    /// Signs the TV's 20-byte token the way adb does: RSA PKCS#1 v1.5 with the token taken as a SHA-1 digest.
    func sign(_ token: Data) -> Data? {
        var err: Unmanaged<CFError>?
        return SecKeyCreateSignature(privateKey, .rsaSignatureDigestPKCS1v15SHA1, token as CFData, &err) as Data?
    }

    // MARK: Android's public key format

    /// PKCS#1 RSAPublicKey DER (SEQUENCE { INTEGER n, INTEGER e }) to Android's struct:
    /// len (words), n0inv, n[64] little-endian words, rr[64] (R^2 mod n), exponent. All little-endian.
    static func androidFormat(pkcs1 der: Data) -> String {
        let bytes = [UInt8](der)
        var i = 0
        func readLen() -> Int {
            let first = Int(bytes[i]); i += 1
            if first < 0x80 { return first }
            let count = first & 0x7f
            var len = 0
            for _ in 0..<count { len = (len << 8) | Int(bytes[i]); i += 1 }
            return len
        }
        func readInt() -> [UInt8] {
            guard bytes[i] == 0x02 else { return [] }
            i += 1
            let len = readLen()
            var v = Array(bytes[i..<(i + len)])
            i += len
            while v.first == 0 && v.count > 1 { v.removeFirst() }
            return v
        }
        guard bytes.count > 4, bytes[0] == 0x30 else { return "" }
        i = 1
        _ = readLen()
        let modulus = readInt()
        let exponentBytes = readInt()
        let words = 64
        // n as little-endian 32-bit words.
        var n = [UInt32](repeating: 0, count: words)
        for (k, b) in modulus.reversed().enumerated() where k < words * 4 {
            n[k / 4] |= UInt32(b) << (8 * UInt32(k % 4))
        }
        // n0inv = -1 / n[0] mod 2^32 (Newton's iteration).
        var x: UInt32 = n[0]
        for _ in 0..<5 { x = x &* (2 &- n[0] &* x) }
        let n0inv: UInt32 = 0 &- x
        // rr = 2^(2 * 2048) mod n, by doubling.
        var r = [UInt32](repeating: 0, count: words + 1)
        r[0] = 1
        let nn = n + [0]
        for _ in 0..<(2 * 2048) {
            var carry: UInt32 = 0
            for w in 0..<(words + 1) {
                let v = r[w]
                r[w] = (v << 1) | carry
                carry = v >> 31
            }
            if !less(r, nn) { r = sub(r, nn) }
        }
        var exponent: UInt32 = 0
        for b in exponentBytes { exponent = (exponent << 8) | UInt32(b) }

        var out = Data()
        func put(_ v: UInt32) { var le = v.littleEndian; out.append(Data(bytes: &le, count: 4)) }
        put(UInt32(words))
        put(n0inv)
        for w in 0..<words { put(n[w]) }
        for w in 0..<words { put(r[w]) }
        put(exponent)
        return out.base64EncodedString()
    }

    private static func less(_ a: [UInt32], _ b: [UInt32]) -> Bool {
        for k in stride(from: a.count - 1, through: 0, by: -1) where a[k] != b[k] { return a[k] < b[k] }
        return false
    }

    private static func sub(_ a: [UInt32], _ b: [UInt32]) -> [UInt32] {
        var out = a
        var borrow: UInt64 = 0
        for k in 0..<a.count {
            let d = UInt64(a[k]) &- UInt64(b[k]) &- borrow
            out[k] = UInt32(truncatingIfNeeded: d)
            borrow = (UInt64(a[k]) < UInt64(b[k]) + borrow) ? 1 : 0
        }
        return out
    }
}

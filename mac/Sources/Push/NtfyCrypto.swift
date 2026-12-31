import Foundation
import CryptoKit
import Security

/// ntfy 推送端到端加密与认证（零第三方依赖；与 Android NtfyCrypto.kt、
/// desktop-hook/hooks/task_notify.py 的 Python 实现逐位对齐）。
///
/// 威胁模型：公共 ntfy.sh 上 topic 是唯一路由标识，「知道 topic」即可订阅与投递。
/// 对策是引入与 topic 相互独立的每实例密钥（256-bit）：
///   - 保密：内容（主机/项目/摘要）加密后才出电脑，ntfy 服务器与知道 topic 的人只见密文；
///   - 认证：Encrypt-then-MAC，不知道密钥无法构造能通过校验的信封，App 收到无效信封
///     一律静默丢弃（钓鱼推送路径关闭）；配置了密钥的实例拒绝一切明文（防降级）。
///
/// 构造（全部基于 HMAC-SHA256，与 Python 端零依赖实现共用同一组测试向量）：
///   encKey = HMAC-SHA256(key, "zcode-ntfy-v1-enc")
///   macKey = HMAC-SHA256(key, "zcode-ntfy-v1-mac")
///   keystream 块 i = HMAC-SHA256(encKey, nonce ‖ u32be(i))
///   tag    = HMAC-SHA256(macKey, "zce1" ‖ topic ‖ 0x00 ‖ nonce ‖ ct)[:16]
///   信封   = "zce1:" + base64url(nonce ‖ ct ‖ tag)
enum NtfyCrypto {
    static let prefix = "zce1:"
    static let keyBytes = 32
    static let nonceBytes = 16
    static let tagBytes = 16
    static let maxPlaintext = 4096

    private static let version = Data("zce1".utf8)
    private static let labelEnc = Data("zcode-ntfy-v1-enc".utf8)
    private static let labelMac = Data("zcode-ntfy-v1-mac".utf8)

    /// 一次推送的已认证视图。authenticated=false = 旧版明文通道：内容不可信，只用固定文案。
    struct PushContent {
        var authenticated: Bool
        var title: String
        var message: String
        var failed: Bool
    }

    /// 端到端加密密钥：32 字节随机数 → base64url（43 字符，与 Python/Android 互通）。
    static func randomKey() -> String {
        var bytes = [UInt8](repeating: 0, count: keyBytes)
        let status = SecRandomCopyBytes(kSecRandomDefault, keyBytes, &bytes)
        precondition(status == errSecSuccess)
        return Data(bytes).base64UrlEncodedString()
    }

    /// 加密密钥格式校验：43 字符 base64url（32 字节）。
    static func isValidKey(_ s: String) -> Bool {
        s.count == 43 && s.allSatisfy { c in
            c == "-" || c == "_" || (c.isASCII && (c.isLetter || c.isNumber))
        }
    }

    /// 推送接收统一入口：配置了密钥的实例只接受合法信封——伪造、篡改、明文降级一律
    /// 返回 nil 由调用方静默丢弃；未配置密钥（旧版）返回 authenticated=false。
    static func receive(message: String, topic: String, keyBase64Url: String?) -> PushContent? {
        guard let key = keyBase64Url else {
            return PushContent(authenticated: false, title: "", message: "", failed: false)
        }
        guard message.hasPrefix(prefix) else { return nil }  // 防降级：有密钥就拒绝明文
        guard let plain = openEnvelope(key, topic: topic, envelope: message),
              let payload = decodePayload(plain)
        else { return nil }
        return PushContent(authenticated: true,
                           title: payload.title,
                           message: payload.message,
                           failed: payload.failed)
    }

    /// 校验并解密信封；签名不符/格式异常返回 nil。
    static func openEnvelope(_ keyBase64Url: String, topic: String, envelope: String) -> Data? {
        guard let key = Data(base64UrlEncoded: keyBase64Url), key.count == keyBytes,
              envelope.hasPrefix(prefix),
              let raw = Data(base64UrlEncoded: String(envelope.dropFirst(prefix.count))),
              raw.count > nonceBytes + tagBytes
        else { return nil }
        let nonce = raw.prefix(nonceBytes)
        let tag = raw.suffix(tagBytes)
        let ct = raw.dropFirst(nonceBytes).dropLast(tagBytes)
        guard ct.count <= maxPlaintext else { return nil }
        let macKey = hmac(key: key, data: labelMac)
        let expect = hmac(key: macKey, data: macInput(topic: topic, nonce: nonce, ct: ct))
            .prefix(tagBytes)
        guard constantTimeEquals(Array(expect), Array(tag)) else { return nil }
        let encKey = hmac(key: key, data: labelEnc)
        return xorKeystream(encKey, nonce: nonce, data: ct)
    }

    /// 明文 JSON 载荷 → 业务字段（{"v":1,"t":标题,"m":摘要,"f":0|1}，hook 端编码）。
    static func decodePayload(_ data: Data) -> Payload? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              (obj["v"] as? Int) == 1
        else { return nil }
        return Payload(title: obj["t"] as? String ?? "",
                       message: obj["m"] as? String ?? "",
                       failed: (obj["f"] as? Int) == 1)
    }

    struct Payload: Equatable {
        var title: String
        var message: String
        var failed: Bool
    }

    /// 收敛推送文案：控制字符折叠为空格、去首尾空白、限长（防钓鱼长文/排版攻击）。
    static func sanitizeCopy(_ s: String, maxLen: Int) -> String {
        let cleaned = s.components(separatedBy: CharacterSet.controlCharacters)
            .joined(separator: " ")
            .trimmingCharacters(in: .whitespaces)
        return String(cleaned.prefix(maxLen))
    }

    // MARK: - 内部

    private static func hmac(key: Data, data: Data) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: key)))
    }

    private static func macInput(topic: String, nonce: Data, ct: Data) -> Data {
        version + Data(topic.utf8) + Data([0x00]) + nonce + ct
    }

    /// CTR 式 HMAC-SHA256 密钥流异或（块 i = HMAC(encKey, nonce ‖ u32be(i))）。
    private static func xorKeystream(_ encKey: Data, nonce: Data, data: Data) -> Data {
        var out = [UInt8](data)
        var counter: UInt32 = 0
        var offset = 0
        while offset < out.count {
            var block = nonce
            withUnsafeBytes(of: counter.bigEndian) { block.append(contentsOf: $0) }
            let ks = [UInt8](hmac(key: encKey, data: block))
            let n = min(ks.count, out.count - offset)
            for i in 0..<n { out[offset + i] ^= ks[i] }
            offset += n
            counter += 1
        }
        return Data(out)
    }

    private static func constantTimeEquals(_ a: [UInt8], _ b: [UInt8]) -> Bool {
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count { diff |= a[i] ^ b[i] }
        return diff == 0
    }
}

extension Data {
    /// base64url（无填充）编码，与 Python/Android 端互通。
    func base64UrlEncodedString() -> String {
        base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    /// base64url 解码（容忍无填充）。
    init?(base64UrlEncoded: String) {
        var s = base64UrlEncoded
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        while s.count % 4 != 0 { s += "=" }
        self.init(base64Encoded: s)
    }
}

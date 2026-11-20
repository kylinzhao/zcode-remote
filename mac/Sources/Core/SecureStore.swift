import Foundation
import CryptoKit
import Security

/// 凭据文件静态加密：Application Support 下的 instances/accounts JSON 含凭据
/// （实例绑定 URL、ntfy 密钥、额度 API Key/JWT），明文落盘可被同用户任意进程直接读取。
/// 这里整文件 AES-256-GCM 加密后落盘；密钥 32 字节存 Keychain 通用密码项
/// （iOS 端 ThisDeviceOnly、不随备份迁移——备份里只有密文，恢复后不可解密，有意取舍）。
///
/// 迁移：各 Store 首次加载时若加密文件缺失而旧明文 JSON 存在，解码成功后经 persist()
/// 重写为加密文件并删除明文（见 InstanceStore/QuotaAccountStore）。
/// 失败即关闭：加密/Keychain 失败时放弃写入，绝不回退明文落盘。
enum SecureStore {
    static let fileMagic = Data("ZCR1".utf8)

    // MARK: - 文件读写

    /// 读加密文件并解密；文件不存在/损坏/密钥丢失返回 nil（调用方按空数据处理）。
    static func decryptFile(at url: URL) -> Data? {
        guard let raw = try? Data(contentsOf: url) else { return nil }
        return open(raw)
    }

    /// 加密并原子写入；收紧文件权限（0600），iOS 端加文件保护并排除系统备份。
    static func encryptAndWrite(_ data: Data, to url: URL) {
        guard let sealed = seal(data) else { return }  // 加密失败不落盘
        do {
            #if os(iOS)
            try sealed.write(to: url, options: [.atomic, .completeFileProtection])
            #else
            try sealed.write(to: url, options: .atomic)
            #endif
            try? FileManager.default.setAttributes([.posixPermissions: 0o600],
                                                   ofItemAtPath: url.path)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            var target = url
            try? target.setResourceValues(values)
        } catch {
            // 写失败保留旧文件
        }
    }

    // MARK: - 信封

    /// 信封：magic("ZCR1") ‖ AES-GCM combined（nonce12 ‖ ct ‖ tag16）。
    static func seal(_ data: Data) -> Data? {
        guard let key = fileKey() else { return nil }
        guard let sealed = try? AES.GCM.seal(data, using: key).combined else { return nil }
        return fileMagic + sealed
    }

    static func open(_ raw: Data) -> Data? {
        guard raw.count > fileMagic.count,
              raw.prefix(fileMagic.count) == fileMagic
        else { return nil }
        guard let key = fileKey(),
              let box = try? AES.GCM.SealedBox(combined: Data(raw.dropFirst(fileMagic.count)))
        else { return nil }
        return try? AES.GCM.open(box, using: key)
    }

    // MARK: - Keychain

    private static let service = "dev.zcode.remote.securestore"
    private static let account = "file-key-v1"

    /// 文件加密密钥：Keychain 里不存在则生成。任何一步失败返回 nil（调用方放弃写入）。
    private static func fileKey() -> SymmetricKey? {
        if let existing = keychainData() { return SymmetricKey(data: existing) }
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
            return nil
        }
        let data = Data(bytes)
        guard keychainAdd(data) else { return nil }
        return SymmetricKey(data: data)
    }

    private static func baseQuery() -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account]
    }

    private static func keychainData() -> Data? {
        var query = baseQuery()
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess else { return nil }
        return result as? Data
    }

    private static func keychainAdd(_ data: Data) -> Bool {
        var query = baseQuery()
        query[kSecValueData as String] = data
        #if os(iOS)
        // ThisDeviceOnly：密钥不随备份迁移到新设备，备份中的密文永远不可解密
        query[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        #endif
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }
}

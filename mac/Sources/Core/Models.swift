import Foundation
import WebKit

/// 电脑实例模型（与 Android/iOS 版数据结构对齐，JSON 互通）。
/// mac 端差异：恒以桌面形态加载（`desktopMode` 字段仅为兼容既有 JSON 保留，见 CONTRACT.md ⑤）；
/// 另有 `ntfyTopic`（通道二推送主题，iOS 版暂无此字段）。
struct Instance: Codable, Identifiable, Equatable, Hashable {
    var id: UUID
    var name: String
    var url: String
    var keepScreenOn: Bool
    /// iOS/iPadOS 的每实例桌面形态开关。mac 上不参与任何逻辑，仅为解码旧 JSON 时不丢字段。
    var desktopMode: Bool
    var createdAt: Date
    var lastOpenedAt: Date?
    /// 任务结束且用户不在场的未读提醒；nil = 无。Optional 保证旧 JSON 文件可解码。
    var unreadDone: Bool?
    /// 通道二（ntfy 推送）的私有主题；nil = 未启用。字段名与 Android 版一致（JSON 互通，
    /// iOS 版无此字段但解码忽略未知键）。Optional 保证旧 JSON 文件可解码。
    var ntfyTopic: String?
    /// 通道二端到端加密密钥（base64url 32 字节）；与 topic 相互独立——topic 只做路由。
    /// nil = 旧版明文通道（App 端不透传原文）。
    var ntfyKey: String?
}

/// 实例本地存储：Application Support 下加密 JSON（instances.enc；SecureStore 整文件
/// AES-256-GCM，密钥在 Keychain）。旧明文 instances.json 首次加载自动迁移后删除。
/// 仅在主线程读写（所有调用来自 UI 层）；@Published 驱动界面刷新。
/// 路径两平台一致（.applicationSupportDirectory 在 mac 上同样指向用户级 App Support），逻辑原样移植。
final class InstanceStore: ObservableObject {
    static let shared = InstanceStore()

    @Published private(set) var instances: [Instance] = []

    private let url: URL
    /// 旧版明文 JSON 路径（迁移后删除）。
    private let legacyURL: URL

    private init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("ZCodeRemote", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        url = dir.appendingPathComponent("instances.enc")
        legacyURL = dir.appendingPathComponent("instances.json")
        load()
    }

    private func load() {
        if let data = SecureStore.decryptFile(at: url) {
            instances = (try? JSONDecoder().decode([Instance].self, from: data)) ?? []
            return
        }
        // 旧版明文 JSON：解码成功才迁移（写加密文件并删除明文），失败不动原文件
        guard let raw = try? Data(contentsOf: legacyURL),
              let list = try? JSONDecoder().decode([Instance].self, from: raw)
        else { return }
        instances = list
        persist()
    }

    private func persist() {
        guard let data = try? JSONEncoder().encode(instances) else { return }
        // 加密失败不落盘（SecureStore 内部保证）；顺带确保明文旧文件不再存在
        SecureStore.encryptAndWrite(data, to: url)
        try? FileManager.default.removeItem(at: legacyURL)
    }

    func instance(_ id: UUID) -> Instance? {
        instances.first { $0.id == id }
    }

    func instance(withURL url: String) -> Instance? {
        instances.first { $0.url == url }
    }

    /// 新增或更新；返回是否为新增。
    @discardableResult
    func upsert(_ instance: Instance) -> Bool {
        if let idx = instances.firstIndex(where: { $0.id == instance.id }) {
            instances[idx] = instance
            persist()
            return false
        }
        instances.append(instance)
        persist()
        return true
    }

    func markOpened(_ id: UUID) {
        guard let idx = instances.firstIndex(where: { $0.id == id }) else { return }
        instances[idx].lastOpenedAt = Date()
        persist()
    }

    /// 页面侧检测到任务结束（用户不在场）→ 点亮该实例红点。
    func markDone(_ id: UUID) {
        guard let idx = instances.firstIndex(where: { $0.id == id }) else { return }
        if instances[idx].unreadDone != true {
            instances[idx].unreadDone = true
            persist()
        }
    }

    /// 用户打开该实例 → 清除红点。
    func clearDone(_ id: UUID) {
        guard let idx = instances.firstIndex(where: { $0.id == id }) else { return }
        if instances[idx].unreadDone != nil {
            instances[idx].unreadDone = nil
            persist()
        }
    }

    var unreadDoneCount: Int { instances.filter { $0.unreadDone == true }.count }

    func remove(_ id: UUID) {
        instances.removeAll { $0.id == id }
        persist()
        // 实例的隔离存储区（cookie/登录态）一并清掉；API 是 async 的，异发不阻塞调用方
        Task { try? await WKWebsiteDataStore.remove(forIdentifier: id) }
    }
}

enum Urls {
    /// 与 Android 版一致：去空白/控制字符与首尾杂字符，仅接受 https。
    static func sanitize(_ raw: String) -> String? {
        var s = raw.replacingOccurrences(of: "\\s", with: "", options: .regularExpression)
        let junk = Set(" \"'<>),.;。」』）】]")
        while let f = s.first, junk.contains(f) { s.removeFirst() }
        while let l = s.last, junk.contains(l) { s.removeLast() }
        guard s.lowercased().hasPrefix("https://"), let u = URL(string: s), u.host()?.isEmpty == false else {
            return nil
        }
        return s
    }

    /// 从远程链接 name 参数建议实例名（去 .local 后缀）。
    static func suggestName(_ urlString: String) -> String? {
        guard let u = URL(string: urlString),
              let comps = URLComponents(url: u, resolvingAgainstBaseURL: false),
              let name = comps.queryItems?.first(where: { $0.name == "name" })?.value
        else { return nil }
        let trimmed = name
            .replacingOccurrences(of: ".local", with: "")
            .trimmingCharacters(in: .whitespaces)
        return trimmed.isEmpty ? nil : String(trimmed.prefix(40))
    }

    /// 从二维码载荷提取远程链接（纯 URL 或文本内嵌 URL）。
    static func extractRemoteURL(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.lowercased().hasPrefix("https://") || t.lowercased().hasPrefix("http://") { return t }
        return t.range(of: "https://\\S+", options: .regularExpression).map { String(t[$0]) }
    }

    // —— 域名信任策略（与 Android TrustPolicy.kt 同构；iOS 版 Models.swift 同步）——
    //
    // 远程页承载 ZCode 登录态：任意 https 域都能成为「实例」，意味着仿冒站也能拿到
    // 注入脚本与 message handler，用户在仿冒「ZCode 登录页」输入凭据无从分辨。策略：
    //   - 官方域（zcode.z.ai，443，无 userinfo，/remote 路径）→ 直接信任；
    //   - 其他 https 域 → 不阻断，但保存需显式确认 + 编辑页/Web 页常驻警示；
    //   - WebView 主框架导航只放行 实例同 host 与同一可注册域，其余转系统浏览器。

    static let officialHost = "zcode.z.ai"

    /// 已知登录/资产域（可注册域）：仅用于主框架导航放行；注入与 handler 不在此域生效。
    private static let navBaseDomains = ["z.ai", "bigmodel.cn"]

    /// 小写化 + 去结尾点号的 host；解析失败或为空返回 nil。
    static func normalizeHost(_ urlString: String) -> String? {
        guard let u = URL(string: urlString), let h = u.host?.lowercased() else { return nil }
        let trimmed = h.hasSuffix(".") ? String(h.dropLast()) : h
        return trimmed.isEmpty ? nil : trimmed
    }

    /// 官方远程链接：host 精确等于 zcode.z.ai（防子域/同形字/端口/userinfo 绕过）。
    static func isOfficial(_ urlString: String) -> Bool {
        guard let u = URL(string: urlString),
              u.scheme?.lowercased() == "https",
              u.user == nil,
              u.port == nil || u.port == 443,
              u.path.hasPrefix("/remote")
        else { return false }
        return normalizeHost(urlString) == officialHost
    }

    /// 主框架导航是否可留在 WebView：实例同 host，或同属已知可注册域（登录跳转）。
    static func isAllowedNavigation(_ urlString: String, instanceURL: String) -> Bool {
        guard let u = URL(string: urlString), u.scheme?.lowercased() == "https",
              let host = normalizeHost(urlString) else { return false }
        if host == normalizeHost(instanceURL) { return true }
        return navBaseDomains.contains { d in host == d || host.hasSuffix(".\(d)") }
    }

    /// 检测脚本注入与 message handler 生效范围：仅实例自己的页面（host 精确相等）。
    static func isAllowedInjection(_ urlString: String, instanceURL: String) -> Bool {
        guard let host = normalizeHost(urlString) else { return false }
        return host == normalizeHost(instanceURL)
    }

    /// 桌面形态 UA（macOS Safari）。mac 恒定使用：本机就是桌面端，无需移动版布局。
    static let desktopUserAgent =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
}

extension Array where Element == Instance {
    /// 恰好一个元素时返回它，否则 nil（`single` 的非崩溃版）。
    var only: Element? { count == 1 ? first : nil }

    /// 最近打开过的实例（冷启动恢复用）；都没有打开记录时返回 nil。
    var lastOpened: Element? {
        compactMap { instance -> (Instance, Date)? in
            instance.lastOpenedAt.map { (instance, $0) }
        }
        .max { $0.1 < $1.1 }?.0
    }
}

extension Date {
    /// 中文相对时间："3分钟前"；nil → "未打开过"。
    static func relative(_ date: Date?) -> String {
        guard let date else { return "未打开过" }
        let formatter = RelativeDateTimeFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.unitsStyle = .short
        return formatter.localizedString(for: date, relativeTo: Date())
    }
}

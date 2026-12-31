package dev.zcode.remote

import java.net.URI
import java.util.Locale

/**
 * 实例 URL 的域名信任策略（三端同构；iOS/mac 见各自 Models.swift 的 Urls）。
 *
 * 远程页承载 ZCode 登录态：任意 https 域都能成为「实例」，意味着仿冒站也能拿到
 * 注入脚本与 native bridge，用户在仿冒「ZCode 登录页」输入凭据无从分辨。策略：
 *   - 官方域（zcode.z.ai，443，无 userinfo，/remote 路径）→ 直接信任；
 *   - 其他 https 域 → 功能不阻断，但必须经用户显式确认，编辑页/Web 页常驻警示；
 *   - WebView 主框架导航只放行「实例同 host」与同一可注册域（含已知登录/资产域），
 *     其余转系统浏览器；明文 http 一律拒绝。
 * Manifest 里的 VIEW intent-filter 只约束隐式 intent，显式 intent/ACTION_SEND/扫码
 * 都能绕过——域名校验必须做在代码里（本文件），不能依赖 intent-filter。
 *
 * 解析用 java.net.URI（纯 JDK）：Android 全支持，且 JVM 单测跑的是真实现
 * （android.net.Uri 在单测里是返回默认值的桩，不可测）。
 */
object TrustPolicy {
    const val OFFICIAL_HOST = "zcode.z.ai"

    /** 已知登录/资产域（可注册域）：仅用于主框架导航放行；注入与 bridge 不在此域生效。 */
    private val NAV_BASE_DOMAINS = listOf("z.ai", "bigmodel.cn")

    /**
     * 第三方登录授权域（官方门禁 Global 区的 Google / Github 等）。它们不在导航白名单内，
     * 转系统浏览器后登录态存不回本 WebView——转出去之前要向用户说明（WebActivity）。
     */
    private val THIRD_PARTY_LOGIN_HOSTS = listOf(
        "accounts.google.com", "github.com", "appleid.apple.com", "login.microsoftonline.com",
    )

    private fun parse(url: String): URI? =
        runCatching { URI(url.trim()) }.getOrNull()

    /** 小写化 + 去结尾点号的 host；解析失败或为空返回 null。 */
    fun normalizeHost(url: String): String? =
        parse(url)?.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf { it.isNotEmpty() }

    /** 官方远程链接：host 精确等于 zcode.z.ai（防子域/同形字/端口/userinfo 绕过）。 */
    fun isOfficial(url: String): Boolean {
        val u = parse(url) ?: return false
        if (!u.scheme.equals("https", ignoreCase = true)) return false
        if (!u.userInfo.isNullOrEmpty()) return false
        if (u.port != -1 && u.port != 443) return false
        val path = u.path ?: return false
        if (!path.startsWith("/remote")) return false
        val host = u.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return host == OFFICIAL_HOST
    }

    /** 主框架导航是否可留在 WebView：实例同 host，或同属已知可注册域（登录跳转）。 */
    fun isAllowedNavigation(url: String, instanceUrl: String): Boolean {
        val u = parse(url) ?: return false
        if (!u.scheme.equals("https", ignoreCase = true)) return false
        val host = normalizeHost(url) ?: return false
        if (host == normalizeHost(instanceUrl)) return true
        return NAV_BASE_DOMAINS.any { d -> host == d || host.endsWith(".$d") }
    }

    /** 检测脚本注入与 bridge 生效范围：仅实例自己的页面（host 精确相等）。 */
    fun isAllowedInjection(url: String, instanceUrl: String): Boolean {
        val host = normalizeHost(url) ?: return false
        return host == normalizeHost(instanceUrl)
    }

    /** 目标是否为第三方登录授权页（在浏览器里完成后登录态不会回到本 WebView）。 */
    fun isThirdPartyLogin(url: String): Boolean {
        val host = normalizeHost(url) ?: return false
        return THIRD_PARTY_LOGIN_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    /**
     * 页面触发的下载能否交给系统浏览器：只放行 https（与导航同一口径，明文 http 一律拒绝）。
     * blob:/data: 这类下载地址转出去没有意义，intent: 还会被外部应用当成可执行意图处理。
     */
    fun isDownloadAllowed(url: String): Boolean =
        parse(url)?.scheme?.lowercase(Locale.ROOT) == "https"
}

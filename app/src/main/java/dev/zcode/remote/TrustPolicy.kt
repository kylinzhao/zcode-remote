package dev.zcode.remote

import android.net.Uri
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
 */
object TrustPolicy {
    const val OFFICIAL_HOST = "zcode.z.ai"

    /** 已知登录/资产域（可注册域）：仅用于主框架导航放行；注入与 bridge 不在此域生效。 */
    private val NAV_BASE_DOMAINS = listOf("z.ai", "bigmodel.cn")

    /** 小写化 + 去结尾点号的 host；解析失败或为空返回 null。 */
    fun normalizeHost(url: String): String? =
        runCatching {
            Uri.parse(url).host?.lowercase(Locale.ROOT)?.trimEnd('.')
        }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** 官方远程链接：host 精确等于 zcode.z.ai（防子域/同形字/端口/userinfo 绕过）。 */
    fun isOfficial(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (host != OFFICIAL_HOST) return false
        if (uri.port != -1 && uri.port != 443) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val path = uri.path ?: return false
        return path.startsWith("/remote")
    }

    /** 主框架导航是否可留在 WebView：实例同 host，或同属已知可注册域（登录跳转）。 */
    fun isAllowedNavigation(url: String, instanceUrl: String): Boolean {
        val scheme = runCatching { Uri.parse(url).scheme }.getOrNull() ?: return false
        if (!scheme.equals("https", ignoreCase = true)) return false
        val host = normalizeHost(url) ?: return false
        if (host == normalizeHost(instanceUrl)) return true
        return NAV_BASE_DOMAINS.any { d -> host == d || host.endsWith(".$d") }
    }

    /** 检测脚本注入与 bridge 生效范围：仅实例自己的页面（host 精确相等）。 */
    fun isAllowedInjection(url: String, instanceUrl: String): Boolean {
        val host = normalizeHost(url) ?: return false
        return host == normalizeHost(instanceUrl)
    }
}

package dev.zcode.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** TrustPolicy 域名信任策略的对抗用例。 */
class TrustPolicyTest {

    private val official = "https://zcode.z.ai/remote/abc123"

    @Test
    fun official_url_accepted() {
        assertTrue(TrustPolicy.isOfficial(official))
        assertTrue(TrustPolicy.isOfficial("https://zcode.z.ai:443/remote/abc?name=MacBook.local"))
        assertTrue(TrustPolicy.isOfficial("HTTPS://ZCODE.Z.AI/remote/abc"))
    }

    @Test
    fun non_https_rejected() {
        assertFalse(TrustPolicy.isOfficial("http://zcode.z.ai/remote/abc"))
    }

    @Test
    fun wrong_port_rejected() {
        assertFalse(TrustPolicy.isOfficial("https://zcode.z.ai:8443/remote/abc"))
    }

    @Test
    fun wrong_host_rejected() {
        assertFalse(TrustPolicy.isOfficial("https://evil.com/remote/abc"))
        // 子域伪装：host 必须精确等于官方域
        assertFalse(TrustPolicy.isOfficial("https://zcode.z.ai.evil.com/remote/abc"))
        assertFalse(TrustPolicy.isOfficial("https://evil.zcode.z.ai/remote/abc"))
        // 同形字/IDN 不可能精确命中 ASCII 官方域
        assertFalse(TrustPolicy.isOfficial("https://ｚcode.z.ai/remote/abc"))
    }

    @Test
    fun userinfo_rejected() {
        // 凭据段混淆：zcode.z.ai@evil.com 的真实 host 是 evil.com
        assertFalse(TrustPolicy.isOfficial("https://zcode.z.ai@evil.com/remote/abc"))
        assertFalse(TrustPolicy.isOfficial("https://user:pass@zcode.z.ai/remote/abc"))
    }

    @Test
    fun wrong_path_rejected() {
        assertFalse(TrustPolicy.isOfficial("https://zcode.z.ai/other"))
        assertFalse(TrustPolicy.isOfficial("https://zcode.z.ai/"))
    }

    @Test
    fun navigation_allows_instance_host_and_known_domains() {
        assertTrue(TrustPolicy.isAllowedNavigation("https://zcode.z.ai/remote/x", official))
        // 登录/资产域（同一可注册域）
        assertTrue(TrustPolicy.isAllowedNavigation("https://auth.z.ai/login", official))
        assertTrue(TrustPolicy.isAllowedNavigation("https://open.bigmodel.cn/oauth", official))
        // 伪装域
        assertFalse(TrustPolicy.isAllowedNavigation("https://evil.com/steal", official))
        assertFalse(TrustPolicy.isAllowedNavigation("https://z.ai.evil.com/", official))
        assertFalse(TrustPolicy.isAllowedNavigation("https://notz.ai/", official))
        assertFalse(TrustPolicy.isAllowedNavigation("http://zcode.z.ai/", official))
    }

    @Test
    fun navigation_allows_other_instance_hosts() {
        // 用户显式确认过的自托管域：同 host 留在 WebView
        assertTrue(
            TrustPolicy.isAllowedNavigation("https://home.lan:8443/remote/x", "https://home.lan:8443/remote/y")
        )
    }

    @Test
    fun injection_only_on_instance_host() {
        assertTrue(TrustPolicy.isAllowedInjection("https://zcode.z.ai/remote/x", official))
        // 登录域可导航但不注入/不触发 bridge
        assertFalse(TrustPolicy.isAllowedInjection("https://auth.z.ai/login", official))
        assertFalse(TrustPolicy.isAllowedInjection("https://evil.com/", official))
    }

    @Test
    fun normalize_host_handles_trailing_dot_and_case() {
        assertEquals("zcode.z.ai", TrustPolicy.normalizeHost("https://ZCODE.Z.AI./remote"))
        assertNull(TrustPolicy.normalizeHost("not a url"))
    }
}

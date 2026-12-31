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

    // —— 官方 v4 二维码参数解析（对齐上游 buildWebRemoteControlExternalQrUrl）——

    @Test
    fun qr_params_v4_full() {
        val qr = Urls.parseQrParams(
            "https://zcode.z.ai/remote?sid=S123&mid=M456&name=HomeMac&app_version=4.2.0"
        )!!
        assertEquals("S123", qr.sid)
        assertEquals("M456", qr.mid)
        assertEquals("HomeMac", qr.name)
        assertEquals("4.2.0", qr.appVersion)
        assertFalse(qr.legacyCredential)
    }

    @Test
    fun qr_params_v4_path_variants_accepted() {
        // v4 入口可能是 /remote 或 /remote/v4（带尾参），路径不影响参数解析
        val qr = Urls.parseQrParams("https://zcode.z.ai/remote/v4?sid=S1")!!
        assertEquals("S1", qr.sid)
        assertNull(qr.name)
        assertFalse(qr.legacyCredential)
    }

    @Test
    fun qr_params_legacy_hash_or_t_flagged() {
        assertTrue(Urls.parseQrParams("https://zcode.z.ai/remote/abc?hash=deadbeef")!!.legacyCredential)
        assertTrue(Urls.parseQrParams("https://zcode.z.ai/remote/abc?t=1699999999")!!.legacyCredential)
        assertFalse(Urls.parseQrParams("https://zcode.z.ai/remote/abc")!!.legacyCredential)
    }

    @Test
    fun qr_params_non_https_or_invalid_return_null() {
        assertNull(Urls.parseQrParams("http://zcode.z.ai/remote?sid=S"))
        assertNull(Urls.parseQrParams("not a url"))
    }

    // —— 旧版路径形态：v4 入口只有 /remote/v4（桌面端按 <origin>/remote/v4 拼接），线上其余带子路径的均 404 ——

    @Test
    fun qr_params_path_form_is_legacy() {
        // v1~v3 时代的 /remote/<id>，以及旧桌面端的 /remote/v3
        assertTrue(Urls.parseQrParams("https://zcode.z.ai/remote/abc123")!!.legacyPath)
        assertTrue(Urls.parseQrParams("https://zcode.z.ai/remote/abc123?hash=deadbeef")!!.legacyPath)
        assertTrue(Urls.parseQrParams("https://zcode.z.ai/remote/v3?sid=S1")!!.legacyPath)
    }

    @Test
    fun qr_params_v4_entry_not_legacy() {
        for (url in listOf(
            "https://zcode.z.ai/remote/v4?sid=S1&mid=M1",
            "https://zcode.z.ai/remote/v4/",
            "https://zcode.z.ai/remote/v4?code=x&state=y",
            "https://zcode.z.ai/remote?sid=S1",
            "https://zcode.z.ai/remote",
            "https://zcode.z.ai/remote/",
        )) {
            assertFalse(url, Urls.parseQrParams(url)!!.legacyPath)
        }
    }

    @Test
    fun third_party_login_hosts_recognized() {
        // 官方门禁 Global 区的社交登录：转浏览器前要提示登录态存不回本 App
        assertTrue(TrustPolicy.isThirdPartyLogin("https://accounts.google.com/o/oauth2/v2/auth?client_id=x"))
        assertTrue(TrustPolicy.isThirdPartyLogin("https://github.com/login/oauth/authorize?client_id=x"))
        assertFalse(TrustPolicy.isThirdPartyLogin("https://zchat.z.ai/auth"))
        assertFalse(TrustPolicy.isThirdPartyLogin("https://accounts.google.com.evil.com/"))
        assertFalse(TrustPolicy.isThirdPartyLogin("not a url"))
    }

    @Test
    fun download_only_https_handed_to_browser() {
        assertTrue(TrustPolicy.isDownloadAllowed("https://zcode.z.ai/remote/export.zip"))
        assertTrue(TrustPolicy.isDownloadAllowed("HTTPS://example.com/file"))
        // 明文、页面内生成物、可执行意图一律不外送
        assertFalse(TrustPolicy.isDownloadAllowed("http://example.com/file.zip"))
        assertFalse(TrustPolicy.isDownloadAllowed("blob:https://zcode.z.ai/6f1c2a30-1111"))
        assertFalse(TrustPolicy.isDownloadAllowed("data:text/plain;charset=utf-8,hello"))
        assertFalse(TrustPolicy.isDownloadAllowed("intent://x/#Intent;scheme=https;end"))
        assertFalse(TrustPolicy.isDownloadAllowed("file:///sdcard/a.apk"))
        assertFalse(TrustPolicy.isDownloadAllowed(""))
        assertFalse(TrustPolicy.isDownloadAllowed("not a url"))
    }
}

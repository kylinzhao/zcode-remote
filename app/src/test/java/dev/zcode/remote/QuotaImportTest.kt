package dev.zcode.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 额度账号导入载荷（desktop-hook 之外唯一的手动导入路径：扫码与整段 JSON 粘贴共用）。 */
class QuotaImportTest {

    // 占位凭据：仅用于形状校验，不是任何真实账号的 key/jwt
    private val fakeJwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.c2lnbmF0dXJl"
    private val fakeKey = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.bbbbbbbbbbbbbbbb"

    @Test
    fun export_payload_object_parsed() {
        val text = """{"v":1,"type":"zcode-remote-accounts","accounts":[
            {"n":"alpha","k":"$fakeKey"},
            {"n":"beta","jwt":"$fakeJwt","team":{"org":"org-1","proj":"proj-1"}}]}"""
        val list = QuotaImport.parse(text)!!
        assertEquals(2, list.size)
        assertEquals("alpha", list[0].name)
        assertEquals(fakeKey, list[0].apiKey)
        assertNull(list[0].jwt)
        assertEquals("beta", list[1].name)
        assertEquals(fakeJwt, list[1].jwt)
        assertNull(list[1].apiKey)
        assertEquals("org-1", list[1].teamOrg)
        assertEquals("proj-1", list[1].teamProj)
    }

    @Test
    fun bare_array_and_single_object_accepted() {
        assertEquals(1, QuotaImport.parse("""[{"n":"gamma","k":"$fakeKey"}]""")!!.size)
        val single = QuotaImport.parse("""{"n":"delta","jwt":"$fakeJwt"}""")!!
        assertEquals(1, single.size)
        assertEquals("delta", single[0].name)
    }

    @Test
    fun account_without_credential_skipped_or_null() {
        assertNull(QuotaImport.parse("""{"v":1,"accounts":[{"n":"empty"}]}"""))
        assertNull(QuotaImport.parse("   "))
    }

    @Test
    fun plain_key_or_jwt_is_not_a_payload() {
        // 手填的单个 key / JWT 不能被误判成导入载荷
        assertNull(QuotaImport.parse(fakeKey))
        assertNull(QuotaImport.parse(fakeJwt))
        assertNull(QuotaImport.parse("not json at all"))
    }

    @Test
    fun oversized_input_rejected() {
        // 超过上限的输入直接拒绝，不进入 JSON 解析
        val huge = """{"v":1,"accounts":[{"n":"omega","jwt":"${"x".repeat(QuotaImport.MAX_INPUT_CHARS)}"}]}"""
        assertTrue(huge.length > QuotaImport.MAX_INPUT_CHARS)
        assertNull(QuotaImport.parse(huge))
        // 不超限的合法载荷照常解析（多出来的未知字段被忽略）
        val fits = """{"v":1,"accounts":[{"n":"delta","jwt":"$fakeJwt","pad":"${"x".repeat(1000)}"}]}"""
        assertEquals(1, QuotaImport.parse(fits)!!.size)
    }

    @Test
    fun merge_updates_same_name_and_adds_new() {
        val existing = mutableListOf(LlmAccount(id = "keep", name = "alpha", apiKey = "old-key"))
        val incoming = listOf(
            LlmAccount(id = "x1", name = "alpha", jwt = fakeJwt),
            LlmAccount(id = "x2", name = "zeta", apiKey = fakeKey),
        )
        val (added, updated) = QuotaImport.merge(existing, incoming)
        assertEquals(1, added)
        assertEquals(1, updated)
        assertEquals(2, existing.size)
        // 同名覆盖凭据但保留原 id 与旧字段
        assertNotNull(existing.first { it.name == "alpha" })
        assertEquals("keep", existing.first { it.name == "alpha" }.id)
        assertEquals(fakeJwt, existing.first { it.name == "alpha" }.jwt)
        assertEquals("old-key", existing.first { it.name == "alpha" }.apiKey)
    }
}

package dev.zcode.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * NtfyCrypto 单测：含与 Python 端（desktop-hook/tests/test_task_notify.py）共享的
 * 已知答案向量（KAT）——同一 key/nonce/topic/明文在两端必须产生逐字节相同的信封。
 */
class NtfyCryptoTest {

    companion object {
        // 合成测试向量（python desktop-hook 侧同一组常量生成），非真实凭据
        private const val KEY_B64 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
        private val KEY = Base64.getUrlDecoder().decode(KEY_B64)
        private const val TOPIC = "zcode-0f1e2d3c4b5a69780123fedcba9876543210abcdef123456"
        private val PLAINTEXT =
            """{"v":1,"t":"MacBook-Pro · demo","m":"完成:修复推送注册","f":0}""".toByteArray()
        private val NONCE = ByteArray(16) { it.toByte() }
        private const val PYTHON_ENVELOPE =
            "zce1:AAECAwQFBgcICQoLDA0OD9LYVP1bYpZZaDeWOq9HVDaq6FK1_nixBgXLH4gqiSNuOUtez_hYWfxC0a8cQOOVT9ncvDHmdLAN2a-cinUB2xEHyyFwT-haVrGiW_YCyAOoMhk5vijk2A"
    }

    @Test
    fun seal_matches_python_known_answer() {
        val sealed = NtfyCrypto.seal(KEY, TOPIC.toByteArray(), PLAINTEXT, NONCE)
        val envelope = "zce1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(sealed)
        assertEquals(PYTHON_ENVELOPE, envelope)
    }

    @Test
    fun open_python_envelope() {
        val plain = NtfyCrypto.openEnvelope(KEY_B64, TOPIC, PYTHON_ENVELOPE)
        assertArrayEquals(PLAINTEXT, plain)
        assertEquals("MacBook-Pro · demo", NtfyCrypto.decodePayload(plain!!)?.title)
    }

    @Test
    fun roundtrip_random_nonce() {
        val envelope = NtfyCrypto.sealEnvelope(KEY_B64, TOPIC, PLAINTEXT)!!
        assertTrue(envelope.startsWith("zce1:"))
        assertArrayEquals(PLAINTEXT, NtfyCrypto.openEnvelope(KEY_B64, TOPIC, envelope))
    }

    @Test
    fun wrong_topic_rejected() {
        assertNull(NtfyCrypto.openEnvelope(KEY_B64, "$TOPIC-x", PYTHON_ENVELOPE))
    }

    @Test
    fun wrong_key_rejected() {
        val other = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 7 })
        assertNull(NtfyCrypto.openEnvelope(other, TOPIC, PYTHON_ENVELOPE))
    }

    @Test
    fun tampered_envelope_rejected() {
        val sealed = NtfyCrypto.seal(KEY, TOPIC.toByteArray(), PLAINTEXT, NONCE).clone()
        sealed[sealed.size / 2] = (sealed[sealed.size / 2].toInt() xor 0x01).toByte()
        assertNull(NtfyCrypto.open(KEY, TOPIC.toByteArray(), sealed))
    }

    @Test
    fun plaintext_message_rejected_when_key_configured() {
        // 防降级：配置了密钥的实例收到明文 message → null（调用方静默丢弃）
        assertNull(NtfyCrypto.receive("任务执行完毕", TOPIC, KEY_B64))
    }

    @Test
    fun legacy_channel_reports_unauthenticated() {
        val content = NtfyCrypto.receive("任意文本", TOPIC, null)!!
        assertFalse(content.authenticated)
        assertEquals("", content.message)
    }

    @Test
    fun authenticated_payload_decoded() {
        val envelope = NtfyCrypto.sealEnvelope(KEY_B64, TOPIC, PLAINTEXT)!!
        val content = NtfyCrypto.receive(envelope, TOPIC, KEY_B64)!!
        assertTrue(content.authenticated)
        assertEquals("MacBook-Pro · demo", content.title)
        assertEquals("完成:修复推送注册", content.message)
        assertFalse(content.failed)
    }

    @Test
    fun forged_message_dropped_in_receive() {
        val other = NtfyCrypto.sealEnvelope(KEY_B64, "zcode-other", PLAINTEXT)!!
        assertNull(NtfyCrypto.receive(other, TOPIC, KEY_B64))
    }

    @Test
    fun sanitize_copy_folds_control_chars_and_truncates() {
        assertEquals("a b", NtfyCrypto.sanitizeCopy("a\nb", 10))
        assertEquals("12345", NtfyCrypto.sanitizeCopy("1234567890", 5))
        assertEquals("完成", NtfyCrypto.sanitizeCopy(" 完成 ", 10))
    }
}

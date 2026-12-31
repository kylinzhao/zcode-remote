package dev.zcode.remote

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * ntfy 推送端到端加密与认证（零第三方依赖，Python/Swift 端逐位对齐，见
 * desktop-hook/hooks/task_notify.py 与 mac/Sources/Push/NtfyCrypto.swift）。
 *
 * 威胁模型：公共 ntfy.sh 上 topic 是唯一路由标识，「知道 topic」即可订阅与投递——
 * 即 topic 泄露 = 可窃听 + 可伪造。对策是引入与 topic 相互独立的每实例密钥（256-bit）：
 *   - 保密：内容（主机/项目/摘要）加密后才出电脑，ntfy 服务器与知道 topic 的人只见密文；
 *   - 认证：Encrypt-then-MAC，不知道密钥无法构造能通过校验的信封，App 收到无效信封
 *     一律静默丢弃（钓鱼推送路径关闭）；配置了密钥的实例拒绝一切明文（防降级）。
 *
 * 构造（全部基于 HMAC-SHA256，无 AES 依赖——Python 端保持零第三方库）：
 *   encKey = HMAC-SHA256(key, "zcode-ntfy-v1-enc")
 *   macKey = HMAC-SHA256(key, "zcode-ntfy-v1-mac")
 *   keystream 块 i = HMAC-SHA256(encKey, nonce ‖ u32be(i))        （CTR 式流加密）
 *   tag    = HMAC-SHA256(macKey, "zce1" ‖ topic ‖ 0x00 ‖ nonce ‖ ct)[:16]
 *   信封   = "zce1:" + base64url(nonce ‖ ct ‖ tag)
 * topic 参与 MAC（无法包含 NUL，0x00 作域分隔），跨 topic 重放不可过验。
 */
object NtfyCrypto {
    const val PREFIX = "zce1:"
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 16
    const val TAG_BYTES = 16
    const val MAX_PLAINTEXT = 4096

    private val VERSION = "zce1".toByteArray(Charsets.UTF_8)
    private val LABEL_ENC = "zcode-ntfy-v1-enc".toByteArray(Charsets.UTF_8)
    private val LABEL_MAC = "zcode-ntfy-v1-mac".toByteArray(Charsets.UTF_8)
    private val HMAC_SHA256 = "HmacSHA256"

    /** 电脑端推送的业务载荷（已认证后才有内容）。 */
    data class Payload(val title: String, val message: String, val failed: Boolean)

    /** 明文 JSON（Python hook 与 Kotlin/Swift 解析端共享的形状）。 */
    fun encodePayload(payload: Payload): String =
        JSONObject()
            .put("v", 1)
            .put("t", payload.title.take(120))
            .put("m", payload.message.take(200))
            .put("f", if (payload.failed) 1 else 0)
            .toString()

    fun decodePayload(plaintext: ByteArray): Payload? = runCatching {
        val o = JSONObject(String(plaintext, Charsets.UTF_8))
        if (o.optInt("v") != 1) return null
        Payload(
            title = o.optString("t"),
            message = o.optString("m"),
            failed = o.optInt("f") == 1,
        )
    }.getOrNull()

    /** 加密并打包信封；key 长度不对或 payload 超限返回 null（失败即关闭，不降级明文）。 */
    fun sealEnvelope(keyBase64Url: String, topic: String, plaintext: ByteArray): String? {
        val key = decodeKey(keyBase64Url) ?: return null
        if (plaintext.isEmpty() || plaintext.size > MAX_PLAINTEXT) return null
        val nonce = ByteArray(NONCE_BYTES).also { java.security.SecureRandom().nextBytes(it) }
        return PREFIX + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(seal(key, topic.toByteArray(Charsets.UTF_8), plaintext, nonce))
    }

    /** 校验并解密信封；签名不符/格式异常/明文越界返回 null。 */
    fun openEnvelope(keyBase64Url: String, topic: String, envelope: String): ByteArray? {
        val key = decodeKey(keyBase64Url) ?: return null
        if (!envelope.startsWith(PREFIX)) return null
        val data = runCatching {
            Base64.getUrlDecoder().decode(envelope.removePrefix(PREFIX))
        }.getOrNull() ?: return null
        return open(key, topic.toByteArray(Charsets.UTF_8), data)
    }

    /** 信封 → 密文载体（nonce ‖ ct ‖ tag）。 */
    fun seal(key: ByteArray, topic: ByteArray, plaintext: ByteArray, nonce: ByteArray): ByteArray {
        val encKey = hmac(key, LABEL_ENC)
        val ct = xorKeystream(encKey, nonce, plaintext)
        val tag = hmac(macKey(key), macInput(topic, nonce, ct)).copyOf(TAG_BYTES)
        return nonce + ct + tag
    }

    /** 密文载体 → 明文；先验签（Encrypt-then-MAC）后解密，比较常数时间。 */
    fun open(key: ByteArray, topic: ByteArray, sealed: ByteArray): ByteArray? {
        if (sealed.size <= NONCE_BYTES + TAG_BYTES) return null
        val nonce = sealed.copyOfRange(0, NONCE_BYTES)
        val tag = sealed.copyOfRange(sealed.size - TAG_BYTES, sealed.size)
        val ct = sealed.copyOfRange(NONCE_BYTES, sealed.size - TAG_BYTES)
        if (ct.size > MAX_PLAINTEXT) return null
        val expect = hmac(macKey(key), macInput(topic, nonce, ct)).copyOf(TAG_BYTES)
        if (!MessageDigest.isEqual(expect, tag)) return null
        val encKey = hmac(key, LABEL_ENC)
        return xorKeystream(encKey, nonce, ct)
    }

    /** 一次推送的已认证视图。authenticated=false = 旧版明文通道：内容不可信，调用方只用本地固定文案。 */
    data class PushContent(
        val authenticated: Boolean,
        val title: String,
        val message: String,
        val failed: Boolean,
    )

    /**
     * 推送接收统一入口：配置了密钥的实例只接受合法信封——伪造、篡改、明文降级一律返回
     * null 由调用方静默丢弃；未配置密钥（旧版）返回 authenticated=false，不透传任何原文。
     * [eventMessage] 即 ntfy message 字段。
     */
    fun receive(eventMessage: String, topic: String, keyBase64Url: String?): PushContent? {
        if (keyBase64Url != null) {
            if (!eventMessage.startsWith(PREFIX)) return null  // 防降级：有密钥就拒绝明文
            val plain = openEnvelope(keyBase64Url, topic, eventMessage) ?: return null
            val payload = decodePayload(plain) ?: return null
            return PushContent(true, payload.title, payload.message, payload.failed)
        }
        return PushContent(false, "", "", false)
    }

    /** 收敛推送文案：控制字符折叠为空格、去首尾空白、限长（防钓鱼长文/排版攻击）。 */
    fun sanitizeCopy(s: String, maxLen: Int): String =
        s.replace(Regex("[\\p{Cntrl}]"), " ").trim().take(maxLen)

    // ---------- 内部 ----------

    private fun decodeKey(keyBase64Url: String): ByteArray? = runCatching {
        val key = Base64.getUrlDecoder().decode(keyBase64Url)
        if (key.size != KEY_BYTES) null else key
    }.getOrNull()

    private fun macKey(key: ByteArray) = hmac(key, LABEL_MAC)

    private fun macInput(topic: ByteArray, nonce: ByteArray, ct: ByteArray): ByteArray =
        VERSION + topic + byteArrayOf(0) + nonce + ct

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(key, HMAC_SHA256))
        return mac.doFinal(data)
    }

    /** CTR 式 HMAC-SHA256 密钥流异或（块 i = HMAC(encKey, nonce ‖ u32be(i))）。 */
    private fun xorKeystream(encKey: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = data.copyOf()
        val block = ByteArray(NONCE_BYTES + 4)
        System.arraycopy(nonce, 0, block, 0, NONCE_BYTES)
        var offset = 0
        var counter = 0L
        // 长度先取到局部变量：静态分析器（semgrep）的 Kotlin 语法不认 `x < arr.size` 这种写法
        val total = out.size
        while (offset < total) {
            block[NONCE_BYTES] = (counter ushr 24).toByte()
            block[NONCE_BYTES + 1] = (counter ushr 16).toByte()
            block[NONCE_BYTES + 2] = (counter ushr 8).toByte()
            block[NONCE_BYTES + 3] = counter.toByte()
            val ks = hmac(encKey, block)
            val n = minOf(ks.size, out.size - offset)
            for (i in 0 until n) out[offset + i] = (out[offset + i].toInt() xor ks[i].toInt()).toByte()
            offset += n
            counter++
        }
        return out
    }
}

package dev.zcode.remote

import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/** ntfy /json 流事件解析与 topic/key 工具（纯函数，便于单测）。 */
object Ntfy {
    data class Event(val event: String, val topic: String, val title: String = "", val message: String = "")

    /** 单行 /json 流事件 → Event；格式异常返回 null（keepalive 等同样走这里）。 */
    fun parse(line: String): Event? = runCatching {
        val o = JSONObject(line)
        val event = o.optString("event")
        val topic = o.optString("topic")
        if (event.isEmpty() || topic.isEmpty()) null
        else Event(event, topic, o.optString("title"), o.optString("message"))
    }.getOrNull()

    fun isValidTopic(s: String): Boolean = Regex("^[A-Za-z0-9_-]{1,64}$").matches(s)

    /**
     * 随机私有 topic：ntfy 的安全模型是「不知道 topic 名就收不到」，但公共服上 topic 只此
     * 一道防线，历史 12 hex（48 bit）对定向枚举偏弱——现在 24 hex = 96 bit。旧 topic 仍合法。
     */
    fun randomTopic(): String = "zcode-" + randomHex(12)

    /** 端到端加密密钥：32 字节 SecureRandom → base64url（43 字符，与 Python/Swift 实现互通）。 */
    fun randomKey(): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32).also { secureRandom.nextBytes(it) })

    /** 加密密钥格式校验：43 字符 base64url（32 字节）。 */
    fun isValidKey(s: String): Boolean =
        s.length == 43 && Regex("^[A-Za-z0-9_-]+$").matches(s)

    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount).also { secureRandom.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private val secureRandom = SecureRandom()
}

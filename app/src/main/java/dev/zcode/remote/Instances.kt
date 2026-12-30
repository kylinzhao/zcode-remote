package dev.zcode.remote

import android.content.Context
import android.net.Uri
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Instance(
    val id: String,
    var name: String,
    var url: String,
    var keepScreenOn: Boolean,
    var createdAt: Long,
    var lastOpenedAt: Long,
    var unreadDone: Boolean = false,
    var ntfyTopic: String? = null,
    /** 通道二端到端加密密钥（base64url 32 字节）；与 topic 相互独立——topic 只做路由。 */
    var ntfyKey: String? = null,
)

object InstanceStore {
    private const val PREFS = "instances"
    /** 当前格式：SecurePrefs 加密信封。 */
    private const val KEY_ENC = "list_enc"
    /** 旧版明文 JSON（迁移后删除）。 */
    private const val KEY_LEGACY = "list"

    fun load(context: Context): MutableList<Instance> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_ENC, null)?.let { envelope ->
            // 信封解密失败（换机恢复后 Keystore 无此密钥等）：按空表处理，等待 save 重写
            val raw = SecurePrefs.decrypt(envelope) ?: return mutableListOf()
            return parse(raw)
        }
        // 旧版明文一次性迁移：解析 → 加密重写 → 删除明文。加密失败（Keystore 异常）时
        // 保留原状不删——那是升级前的现状，不因加固而丢数据；save 路径是彻底的失败即关闭。
        val legacy = prefs.getString(KEY_LEGACY, null) ?: return mutableListOf()
        val list = parse(legacy)
        if (list.isNotEmpty()) {
            SecurePrefs.encrypt(serialize(list))?.let { enc ->
                prefs.edit().putString(KEY_ENC, enc).remove(KEY_LEGACY).apply()
            }
        } else {
            prefs.edit().remove(KEY_LEGACY).apply()
        }
        return list
    }

    fun save(context: Context, list: List<Instance>) {
        // 加密失败不落盘：绝不回退明文写入
        val enc = SecurePrefs.encrypt(serialize(list)) ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ENC, enc).remove(KEY_LEGACY).apply()
    }

    private fun parse(raw: String): MutableList<Instance> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Instance(
                id = o.getString("id"),
                name = o.getString("name"),
                url = o.getString("url"),
                keepScreenOn = o.optBoolean("keepScreenOn", false),
                createdAt = o.optLong("createdAt", 0L),
                lastOpenedAt = o.optLong("lastOpenedAt", 0L),
                unreadDone = o.optBoolean("unreadDone", false),
                ntfyTopic = o.optString("ntfyTopic").takeIf { it.isNotEmpty() },
                ntfyKey = o.optString("ntfyKey").takeIf { it.isNotEmpty() },
            )
        }
    }.getOrDefault(emptyList()).toMutableList()

    private fun serialize(list: List<Instance>): String {
        val arr = JSONArray()
        list.forEach { i ->
            arr.put(
                JSONObject()
                    .put("id", i.id)
                    .put("name", i.name)
                    .put("url", i.url)
                    .put("keepScreenOn", i.keepScreenOn)
                    .put("createdAt", i.createdAt)
                    .put("lastOpenedAt", i.lastOpenedAt)
                    .put("unreadDone", i.unreadDone)
                    .also { if (i.ntfyTopic != null) it.put("ntfyTopic", i.ntfyTopic) }
                    .also { if (i.ntfyKey != null) it.put("ntfyKey", i.ntfyKey) }
            )
        }
        return arr.toString()
    }

    fun upsert(context: Context, instance: Instance) {
        val list = load(context)
        val idx = list.indexOfFirst { it.id == instance.id }
        if (idx >= 0) list[idx] = instance else list.add(instance)
        save(context, list)
    }

    fun remove(context: Context, id: String) {
        save(context, load(context).filterNot { it.id == id })
        // 实例的隔离 Profile（cookie/登录态）一并清掉；不支持多 Profile 的老内核无此物
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().deleteProfile(webViewProfileName(id))
        }
    }

    /** 页面侧检测到任务结束（用户不在场）→ 点亮该实例红点。 */
    fun markDone(context: Context, id: String) {
        val list = load(context)
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0 && !list[idx].unreadDone) {
            list[idx].unreadDone = true
            save(context, list)
        }
    }

    /** 用户打开该实例 → 清除红点。 */
    fun clearDone(context: Context, id: String) {
        val list = load(context)
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0 && list[idx].unreadDone) {
            list[idx].unreadDone = false
            save(context, list)
        }
    }

    fun unreadDoneCount(context: Context): Int =
        load(context).count { it.unreadDone }
}

/** 实例隔离 Profile 名（WebView MULTI_PROFILE）：仅字母数字，规避内核对名字字符集的校验。 */
fun webViewProfileName(instanceId: String) = "inst" + instanceId.replace("-", "")

/** 官方桌面端 v4 二维码参数（web-remote-control v2）：sid=设备会话，mid=设备 id，name=设备名。 */
data class QrParams(
    val sid: String?,
    val mid: String?,
    val name: String?,
    val appVersion: String?,
    /** 旧版凭据格式（带 hash/t 参数）：官方 v4 会判定过期拒绝，仅提示不阻断。 */
    val legacyCredential: Boolean,
    /**
     * 旧版路径形态：v4 入口只有 /remote/v4（桌面端按 <origin>/remote/v4 拼接），其余带子路径的
     * /remote/<段>（如 /remote/<id>、/remote/v3）线上已 404（2026-12 实测）。仅提示不阻断。
     */
    val legacyPath: Boolean,
)

object Urls {
    private val trailingJunk = Regex("[\\s\"'<>),.;。」』）】]+")
    /** 清洗粘贴内容：去空白/控制字符/首尾杂字符，仅接受 https，返回规范化的完整 URL 或 null。 */
    fun sanitize(raw: String): String? {
        val s = raw.replace(Regex("[\\s\\u0000-\\u001F\\u007F]+"), "")
            .trim(' ', '"', '\'', '<', '>', ')', ',', '.', ';', '。', '』', '）', '】', ']')
        if (!s.startsWith("https://", ignoreCase = true)) return null
        val host = Uri.parse(s).host ?: return null
        if (host.isBlank()) return null
        return s
    }

    /**
     * 解析官方桌面端二维码/链接参数（与上游 buildWebRemoteControlExternalQrUrl 对齐）：
     * v4 链接 = https://zcode.z.ai/remote/v4?sid/mid/name/app_version（路径来自桌面端的
     * baseUrl）；带 hash 或 t 参数属旧版凭据格式，v4 手机页会判定过期拒绝；带子路径的
     * /remote/<段> 属旧版入口，线上已 404——App 都只提示，不阻断（留给官方页面自己处理）。
     * 解析用 java.net.URI（纯 JDK）：Android 全支持，且 JVM 单测跑的是真实现。
     */
    fun parseQrParams(url: String): QrParams? = runCatching {
        val u = URI(url.trim())
        if (!u.scheme.equals("https", true)) return null
        // 路径判定要在「无 query」的提前返回之前算：最常见的旧链接 /remote/<id> 根本没有 query
        val path = u.rawPath.orEmpty().trimEnd('/')
        val legacyPath = path.startsWith("/remote/") && path != "/remote/v4"
        val pairs = u.rawQuery?.split("&")
            ?.mapNotNull { part ->
                val kv = part.split("=", limit = 2)
                when (kv.size) {
                    2 -> kv[0] to URLDecoder.decode(kv[1], "UTF-8")
                    else -> null
                }
            }
            ?: return QrParams(null, null, null, null, legacyCredential = false, legacyPath = legacyPath)
        fun param(key: String): String? =
            pairs.firstOrNull { it.first == key }?.second?.trim()?.takeIf { it.isNotEmpty() }
        QrParams(
            sid = param("sid"),
            mid = param("mid"),
            name = param("name"),
            appVersion = param("app_version"),
            legacyCredential = pairs.any { it.first == "hash" || it.first == "t" },
            legacyPath = legacyPath,
        )
    }.getOrNull()

    /** 从远程链接的 name 参数建议实例名（去掉 .local 后缀）。 */
    fun suggestName(url: String): String? {
        val name = runCatching { Uri.parse(url).getQueryParameter("name") }.getOrNull() ?: return null
        return name.removeSuffix(".local").trim().takeIf { it.isNotBlank() }?.take(40)
    }
}

fun relativeTime(context: Context, ts: Long): String {
    if (ts <= 0L) return context.getString(R.string.not_opened_yet)
    val minutes = (System.currentTimeMillis() - ts) / 60000L
    return when {
        minutes < 1L -> context.getString(R.string.just_now)
        minutes < 60L -> context.getString(R.string.minutes_ago, minutes)
        minutes < 1440L -> context.getString(R.string.hours_ago, minutes / 60)
        minutes < 43200L -> context.getString(R.string.days_ago, minutes / 1440)
        else -> SimpleDateFormat("yyyy-M-d", Locale.getDefault()).format(Date(ts))
    }
}

/**
 * 记录退后台时停在哪个页面（"list" 或 "page:<instanceId>"）。
 * 部分 ROM 启动器以启动 Intent 再次唤起 singleTask 根 Activity 时会清掉上方页面，
 * onNewIntent 据此恢复到退出前所在页面，而不是落回列表。
 */
object LastPage {
    private const val PREFS = "settings"
    private const val KEY = "last_page"

    fun markList(context: Context) = mark(context, "list")

    fun markPage(context: Context, instanceId: String) = mark(context, "page:$instanceId")

    private fun mark(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, value).apply()
    }

    /** 上次停在的实例页面 id；停在列表或无记录返回 null。 */
    fun pageInstance(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)?.takeIf { it.startsWith("page:") }?.removePrefix("page:")
}

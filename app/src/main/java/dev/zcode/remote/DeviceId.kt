package dev.zcode.remote

import android.content.Context
import java.util.UUID

/**
 * 本机安装的稳定随机 ID（非敏感，不与任何账号绑定）。
 * v4 的 billing 接口把 X-Device-Mid 当必填参数：缺了直接 HTTP 400（code 3001「请求参数错误」），
 * 桌面端每次请求都带（buildZCodeSourceHeadersFromContext）。首次取用时生成并保存。
 */
object DeviceId {
    private const val PREFS = "settings"
    private const val KEY = "device_mid"

    fun get(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY, null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(KEY, id).apply()
        return id
    }
}

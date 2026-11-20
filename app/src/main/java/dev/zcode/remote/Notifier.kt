package dev.zcode.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 任务结束提醒：一条通知 = 桌面图标红点（系统按通知渲染角标）+ 通知中心条目。
 * 每个实例一条，用实例 id 的 hash 作通知 id，用户打开该实例时撤下。
 * 已认证推送（端到端加密通道验签通过）透传 hook 文案；注入检测通道与旧版明文 ntfy
 * 通道一律用本地固定文案——明文通道内容不可信（知道 topic 就能伪造任意文案钓鱼），
 * 不透传原文，并以「未加密」提示引导用户重新生成主题升级加密通道。
 * interrupted=注入检测判定「执行中连接断开」，本地默认文案换成中断样式。
 */
object Notifier {
    private const val CHANNEL_ID = "task_done"

    fun post(
        context: Context,
        instanceId: String,
        instanceName: String,
        push: NtfyCrypto.PushContent? = null,
        interrupted: Boolean = false
    ) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = context.getString(R.string.notif_channel_desc) }
        )
        // 点击通知回到该实例的远程页面
        val pi = PendingIntent.getActivity(
            context,
            instanceId.hashCode(),
            WebActivity.intent(context, instanceId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val trusted = push != null && push.authenticated
        val title: String
        val text: String
        if (trusted) {
            val pushTitle = NtfyCrypto.sanitizeCopy(push!!.title, 120)
            val pushText = NtfyCrypto.sanitizeCopy(push.message, 200)
            title = pushTitle.ifBlank { instanceName }
            text = buildString {
                if (push.failed) append("❌ ")
                append(pushText.ifBlank {
                    context.getString(
                        R.string.notif_text, instanceName
                    )
                })
            }
        } else {
            title = context.getString(
                if (interrupted) R.string.notif_title_interrupted else R.string.notif_title
            )
            text = context.getString(
                if (interrupted) R.string.notif_text_interrupted else R.string.notif_text_unencrypted,
                instanceName
            )
        }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_computer)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setNumber(InstanceStore.unreadDoneCount(context))
            .build()
        manager.notify(instanceId.hashCode(), notification)
    }

    fun cancel(context: Context, instanceId: String) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .cancel(instanceId.hashCode())
    }
}

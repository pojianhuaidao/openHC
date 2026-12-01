package io.github.gcbond.openhc.update

import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.gcbond.openhc.AppIntents
import io.github.gcbond.openhc.R

/**
 * 自动检查发现新版本时提醒一声：一条静音的低优先级通知，点了打开应用（用来点「关于」里的下载安装）。
 * 车主关掉通知权限就不发，不额外打扰。
 */
internal object UpdateNotify {

    private const val CHANNEL_ID = "update"
    private const val NOTIFICATION_ID = 2

    fun notifyFound(context: Context, release: UpdateChecker.Release) {
        val manager = NotificationManagerCompat.from(context)
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.about_notify_channel))
            .setShowBadge(false)
            .build()
        manager.createNotificationChannel(channel)
        if (!manager.areNotificationsEnabled()) return

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.about_notify_title, release.versionName))
            .setContentText(context.getString(R.string.about_notify_text))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(AppIntents.openApp(context))
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }
}

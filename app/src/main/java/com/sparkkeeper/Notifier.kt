package com.sparkkeeper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build

/** 到点提醒：高优先级通知 + 全屏弹出 + 响铃震动 */
object Notifier {

    private const val CH_REMIND = "spark_remind"

    private fun pendingIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, ReminderActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= 23) flags = flags or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(ctx, 3001, i, flags)
    }

    fun remind(ctx: Context, cfg: Cfg) {
        val nm = ctx.getSystemService(NotificationManager::class.java)

        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CH_REMIND, "续火花提醒", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "到点提醒你续火花"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 600)
                enableLights(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                // 响铃：用闹钟音量，客户不会漏
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                if (sound != null) {
                    setSound(
                        sound,
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                }
            }
            nm.createNotificationChannel(ch)
        }

        val pi = pendingIntent(ctx)
        val names = if (cfg.friends.isEmpty()) "好友" else cfg.friends.joinToString("、")
        val whenText = cfg.times.joinToString(" / ")

        val builder: Notification.Builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(ctx, CH_REMIND)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
                .setPriority(Notification.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
        }

        val n = builder
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("今天的火花还没续")
            .setContentText("给 $names 说句话（$whenText）")
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(pi)
            // 全屏意图：Android 13 及以下可盖锁屏弹出；14+ 需系统放行
            .setFullScreenIntent(pi, true)
            .addAction(0, "一键续火花", pi)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()

        nm.notify(3001, n)
    }
}

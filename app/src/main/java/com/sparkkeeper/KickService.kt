package com.sparkkeeper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log

/**
 * 到点后被 AlarmReceiver 拉起：
 * 1) 点亮屏幕并持 WakeLock
 * 2) 等无障碍服务就绪（最多 15 秒）
 * 3) 交给 SparkAccessibilityService 跑一轮
 */
class KickService : Service() {

    private val h = Handler(Looper.getMainLooper())
    private var wl: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "定时提醒", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n: Notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CH)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("正在执行每日提醒")
            .setOngoing(true)
            .build()
        startForeground(1001, n)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pm = getSystemService(PowerManager::class.java)
        wl = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "spark:kick"
        ).also {
            it.acquire(5 * 60 * 1000L)
        }
        waitA11y(30)
        return START_NOT_STICKY
    }

    private fun waitA11y(retry: Int) {
        val svc = SparkAccessibilityService.instance
        if (svc != null) {
            start(svc)
            return
        }
        if (retry <= 0) {
            Log.w(TAG, "无障碍服务未就绪，放弃本轮")
            finish()
            return
        }
        h.postDelayed({ waitA11y(retry - 1) }, 500)
    }

    private fun start(svc: SparkAccessibilityService) {
        val cfg = Config.load(this)
        if (cfg.friends.isEmpty()) {
            finish()
            return
        }
        svc.runRound(cfg.friends, cfg.texts) { sent ->
            Config.markDone(this, sent)
            Log.i(TAG, "完成 $sent 人")
            finish()
        }
    }

    private fun finish() {
        try {
            wl?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            Log.w(TAG, "release wakelock: $e")
        }
        wl = null
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        try {
            wl?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SparkKick"
        private const val CH = "spark_kick"
    }
}

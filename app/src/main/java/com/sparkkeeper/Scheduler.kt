package com.sparkkeeper

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar
import java.util.Random

/**
 * 主闹钟和兜底闹钟可能在 45 秒内各触发一次，60 秒内只处理一次。
 * 时间戳落盘到 SharedPreferences，避免进程被杀后兜底闹钟重复弹出。
 */
object FireGate {
    private const val KEY = "last_fire_ts"

    fun pass(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences("spark", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = sp.getLong(KEY, 0L)
        if (now - last < 60_000) return false
        sp.edit().putLong(KEY, now).apply()
        return true
    }
}

/**
 * 闹钟式定时：主用 AlarmManager.setAlarmClock（系统级闹钟待遇，
 * 状态栏显示闹钟图标、Doze 下也必触发），外加 45 秒后的兜底闹钟，
 * 防止某些国产 ROM 吞掉 setAlarmClock。
 */
object Scheduler {
    private const val BASE = 1000
    private const val FALLBACK = 2000
    private const val MAX_SLOTS = 8

    private fun flags(): Int {
        var f = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= 23) f = f or PendingIntent.FLAG_IMMUTABLE
        return f
    }

    fun pending(ctx: Context, slot: Int): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).putExtra("slot", slot).putExtra("fb", false)
        return PendingIntent.getBroadcast(ctx, BASE + slot, i, flags())
    }

    private fun fallbackPending(ctx: Context, slot: Int): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).putExtra("slot", slot).putExtra("fb", true)
        return PendingIntent.getBroadcast(ctx, FALLBACK + slot, i, flags())
    }

    /** 点状态栏闹钟图标时跳回 App */
    private fun showPending(ctx: Context, slot: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, 5000 + slot, i, flags())
    }

    fun schedule(ctx: Context, cfg: Cfg) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        cancelAll(ctx)

        val pairs = cfg.timePairs().take(MAX_SLOTS)
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()

        pairs.forEachIndexed { idx, hm ->
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hm.first)
                set(Calendar.MINUTE, hm.second)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            val at = cal.timeInMillis + Random().nextInt(60_000)
            val pi = pending(ctx, idx)
            val fb = fallbackPending(ctx, idx)

            if (Build.VERSION.SDK_INT >= 21) {
                try {
                    am.setAlarmClock(AlarmManager.AlarmClockInfo(at, showPending(ctx, idx)), pi)
                } catch (e: SecurityException) {
                    // 没给精确闹钟权限，退化成普通精确闹钟
                    if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
            }

            // 兜底：45 秒后如果主闹钟被 ROM 吞了，再顶一次
            if (exact) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 45_000, fb)
                } catch (_: SecurityException) {
                }
            }
        }
    }

    fun cancelAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        for (i in 0 until MAX_SLOTS) {
            try {
                am.cancel(pending(ctx, i))
                am.cancel(fallbackPending(ctx, i))
            } catch (_: Exception) {
            }
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!FireGate.pass(ctx)) return

        val cfg = Config.load(ctx)
        Scheduler.schedule(ctx, cfg)   // 先排下一次，避免中途失败丢链路

        if (cfg.mode == "auto") {
            val svc = Intent(ctx, KickService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
            return
        }

        // 弹窗模式：先尝试直接拉全屏页（系统闹钟同款体验）
        val ok = launchReminder(ctx)
        if (!ok) {
            // 后台启动 Activity 被拦时退化为高优先级通知
            Notifier.remind(ctx, cfg)
        }
    }

    /**
     * 后台启动 Activity 在 Android 10+ 受限，但两类豁免我们都有：
     * 1) 持有无障碍服务（本 App 必然开启）
     * 2) 持有悬浮窗权限 SYSTEM_ALERT_WINDOW
     * 所以这里大概率能直接盖上锁屏。
     */
    private fun launchReminder(ctx: Context): Boolean {
        return try {
            val i = Intent(ctx, ReminderActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
                .putExtra("alarm", true)
            ctx.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val cfg = Config.load(ctx)
        if (cfg.friends.isNotEmpty()) Scheduler.schedule(ctx, cfg)
    }
}

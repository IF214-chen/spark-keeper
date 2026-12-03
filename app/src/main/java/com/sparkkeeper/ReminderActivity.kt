package com.sparkkeeper

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 闹钟式「一键续火花」页。
 *
 * 体验：
 *   熄屏 → 到点 → 全屏盖在锁屏上 + 循环响铃 + 震动
 *   → 用户解锁（输密码/图案/直接上滑）
 *   → 检测到解锁，1.2 秒后自动开始 → 拉起抖音逐人发送
 *   → 显示结果 → 自动关闭
 *
 * 用户全程只需要「解锁手机」这一个动作。
 */
class ReminderActivity : Activity() {

    private lateinit var clock: TextView
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var bigBtn: Button
    private lateinit var progress: TextView
    private lateinit var muteBtn: TextView

    private val h = Handler(Looper.getMainLooper())
    private var running = false
    private var autoStarted = false
    private var silent = false
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var cfg: Cfg? = null

    private val km by lazy { getSystemService(KeyguardManager::class.java) }

    // ---------- 解锁监听 ----------
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_USER_PRESENT) onUnlocked()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config.load(this)

        // 锁屏上显示 + 点亮屏幕（闹钟同款）
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        buildUi()
        val silent = intent?.getBooleanExtra("silent", false) == true
        if (!silent) startAlarmSound()
        else {
            sub.text = "正在续火花，请勿操作手机"
            progress.text = "试跑中（不响铃）"
        }

        // 监听解锁广播
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(unlockReceiver, f, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(unlockReceiver, f)
        }

        // 无密码锁屏时主动请求解除，解掉就自动开始
        if (Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    h.post { onUnlocked() }
                }
            })
        }

        // 轮询兜底：广播未必到，直接查锁屏状态最可靠
        h.postDelayed(pollLock, 600)

        // 大时钟每秒走
        h.post(clockTick)
    }

    // ---------- UI ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B0B0F.toInt())
            setPadding(dp(28), dp(40), dp(28), dp(32))
        }

        clock = TextView(this).apply {
            text = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
            textSize = 64f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.05f
        }
        root.addView(clock)

        title = TextView(this).apply {
            text = "火花还没续"
            textSize = 18f
            setTextColor(0xFFFF9FB2.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        }
        root.addView(title)

        sub = TextView(this).apply {
            text = buildSub()
            textSize = 13f
            setTextColor(0xFF9A9AA6.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(28))
        }
        root.addView(sub)

        bigBtn = Button(this).apply {
            text = "一键续火花"
            textSize = 20f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(60).toFloat()
                setColor(0xFFFF2D55.toInt())
            }
            setOnClickListener { oneClick() }
            layoutParams = LinearLayout.LayoutParams(dp(220), dp(220))
        }
        root.addView(bigBtn)

        progress = TextView(this).apply {
            text = ""
            textSize = 14f
            setTextColor(0xFF7BD88F.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
        }
        root.addView(progress)

        muteBtn = TextView(this).apply {
            text = "🔔 关掉声音"
            textSize = 13f
            setTextColor(0xFF8A8B94.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(8))
            setOnClickListener { toggleSilent() }
        }
        root.addView(muteBtn)

        val close = TextView(this).apply {
            text = "今天不续，关掉"
            textSize = 13f
            setTextColor(0xFF6B6C75.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
            setOnClickListener {
                stopAlarmSound()
                finish()
            }
        }
        root.addView(close)

        setContentView(root)

        if (!isA11yOn()) {
            progress.text = "无障碍未开启，点按钮会先跳去开启"
            progress.setTextColor(0xFFFFB020.toInt())
        }
    }

    private fun buildSub(): String {
        val c = cfg ?: return ""
        val names = c.friends.joinToString("、")
        val t = c.times.joinToString(" / ")
        return "给 $names 说句话就续上了\n每天 $t 提醒"
    }

    private val clockTick = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
            h.postDelayed(this, 10_000)
        }
    }

    // ---------- 解锁检测 ----------

    private val pollLock = object : Runnable {
        override fun run() {
            if (autoStarted || running) return
            if (!isLocked()) {
                onUnlocked()
            } else {
                h.postDelayed(this, 700)
            }
        }
    }

    private fun isLocked(): Boolean {
        return try {
            km.isDeviceLocked
        } catch (e: Exception) {
            false
        }
    }

    /** 用户已解锁（或本来就没锁屏）→ 自动开跑 */
    private fun onUnlocked() {
        if (autoStarted || running) return
        autoStarted = true
        h.removeCallbacks(pollLock)
        sub.text = "解锁成功，正在开始…"
        progress.text = "1 秒后自动开始"
        h.postDelayed({ oneClick() }, 1200)
    }

    // ---------- 响铃 / 震动 ----------

    private fun startAlarmSound() {
        if (!silent) playLoop()
        vibrate()
        // 10 分钟还在响就自动闭嘴（用户不在手机边）
        h.postDelayed({ stopAlarmSound() }, 10 * 60 * 1000L)
    }

    private fun playLoop() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: return
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@ReminderActivity, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            // 部分机型静音模式拿不到铃声，忽略
        }
    }

    private fun stopAlarmSound() {
        stopVibrate()
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
    }

    /** loop=true 会一直震，直到 stopVibrate()；loop=false 只震一轮 */
    private fun vibrate(loop: Boolean = true) {
        try {
            val v = getSystemService(Vibrator::class.java)
            vibrator = v
            val pattern = longArrayOf(0, 500, 300, 500, 300, 800)
            val repeat = if (loop) 0 else -1
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createWaveform(pattern, repeat))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, repeat)
            }
        } catch (_: Exception) {
        }
    }

    private fun stopVibrate() {
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        vibrator = null
    }

    private fun toggleSilent() {
        silent = !silent
        if (silent) {
            stopAlarmSound()
            muteBtn.text = "🔕 已静音"
        } else {
            muteBtn.text = "🔔 关掉声音"
            playLoop()
        }
    }

    // ---------- 一键续火花 ----------

    private fun oneClick() {
        if (running) return
        if (!isA11yOn()) {
            sub.text = "无障碍服务没开"
            progress.text = "点这里去开启 →"
            progress.setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            return
        }
        val svc = SparkAccessibilityService.instance
        if (svc == null) {
            progress.text = "无障碍未就绪，2 秒后重试"
            h.postDelayed({ oneClick() }, 2000)
            return
        }
        val c = cfg ?: return
        if (c.friends.isEmpty()) {
            progress.text = "先去 App 里填好友昵称"
            return
        }

        stopAlarmSound()
        running = true
        bigBtn.text = "正在续…"
        bigBtn.isEnabled = false
        progress.setTextColor(0xFF7BD88F.toInt())
        progress.text = "请勿操作手机"
        muteBtn.visibility = View.GONE

        svc.runRound(c.friends, c.texts) { sent ->
            Config.markDone(this, sent)
            h.post { onDone(sent) }
        }
        h.postDelayed(poller, 700)
    }

    private val poller = object : Runnable {
        override fun run() {
            if (!running) return
            val svc = SparkAccessibilityService.instance
            if (svc != null) progress.text = svc.progressText.ifBlank { "处理中…" }
            h.postDelayed(this, 700)
        }
    }

    private fun onDone(sent: Int) {
        running = false
        val total = cfg?.friends?.size ?: 0
        bigBtn.text = "已完成"
        progress.setTextColor(0xFF7BD88F.toInt())
        progress.text = if (sent == total) {
            "✅ 已续 $sent/$total，明天见"
        } else {
            "已续 $sent/$total，有 ${total - sent} 个没找到"
        }
        h.removeCallbacks(poller)
        showResultNotification(sent, total)
        vibrate(loop = false)
        h.postDelayed({ if (!isFinishing) finish() }, 2500)
    }

    private fun showResultNotification(sent: Int, total: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = "spark_result"
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(ch, "续火花结果", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        val b: Notification.Builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, ch)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val n = b.setSmallIcon(android.R.drawable.checkbox_on_background)
            .setContentTitle(if (sent == total) "火花已续 ✅" else "部分完成")
            .setContentText("成功 $sent/$total")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(2002, n)
    }

    private fun isA11yOn(): Boolean {
        val s = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return s.contains("$packageName/${SparkAccessibilityService::class.java.name}")
    }

    override fun onDestroy() {
        stopAlarmSound()
        h.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(unlockReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()
}

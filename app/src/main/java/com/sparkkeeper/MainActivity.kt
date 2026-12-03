package com.sparkkeeper

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private lateinit var friendsEt: EditText
    private lateinit var textsEt: EditText
    private lateinit var timeEt: EditText
    private lateinit var statusTv: TextView
    private lateinit var modeRg: RadioGroup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cfg = Config.load(this)

        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        ll.addView(title("每日提醒"))
        statusTv = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(6), 0, dp(14))
        }
        ll.addView(statusTv)

        ll.addView(hint("① 打开无障碍服务（必须）"))
        ll.addView(btn("打开无障碍设置") { openA11y() })

        ll.addView(hint("② 允许后台运行 / 关闭电池优化"))
        ll.addView(btn("关闭电池优化") { askBattery() })

        ll.addView(hint("②-b 允许悬浮窗（保证熄屏也能亮屏弹出）"))
        ll.addView(btn("允许悬浮窗") {
            if (Settings.canDrawOverlays(this)) {
                toast("已允许")
            } else {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        })

        ll.addView(hint("③ 好友昵称（一行一个，须与聊天列表一致）"))
        friendsEt = EditText(this).apply {
            setText(cfg.friends.joinToString("\n"))
            minLines = 3
            gravity = Gravity.TOP
        }
        ll.addView(friendsEt)

        ll.addView(hint("④ 文案池（一行一条，随机抽）"))
        textsEt = EditText(this).apply {
            setText(cfg.texts.joinToString("\n"))
            minLines = 4
            gravity = Gravity.TOP
        }
        ll.addView(textsEt)

        ll.addView(hint("⑤ 每天执行时间（可填多个，逗号分隔，如 09:30, 20:00）"))
        timeEt = EditText(this).apply {
            setText(cfg.times.joinToString(", "))
            inputType = android.text.InputType.TYPE_CLASS_DATETIME
        }
        ll.addView(timeEt)

        ll.addView(hint("⑥ 到点后"))
        modeRg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbPopup = RadioButton(this).apply { text = "弹窗让我点"; id = 1; isChecked = cfg.mode != "auto" }
        val rbAuto = RadioButton(this).apply { text = "全自动"; id = 2; isChecked = cfg.mode == "auto" }
        modeRg.addView(rbPopup)
        modeRg.addView(rbAuto)
        ll.addView(modeRg)

        ll.addView(btn("保存并启用定时") { saveAndSchedule() })
        ll.addView(btn("立即试跑一次") { runNow() })

        ll.addView(hint("⑦ 抓取抖音当前界面（排查用）"))
        ll.addView(btn("抓取：先打开抖音消息列表，再回这点我") {
            toast("8 秒后抓取，快切到抖音的消息列表页并停住")
            handler.postDelayed({
                val svc = SparkAccessibilityService.instance
                if (svc == null) {
                    toast("无障碍没开")
                    return@postDelayed
                }
                val where = svc.dumpToFile("douyin_list.txt")
                toast("已保存：$where")
            }, 8000)
        })

        ll.addView(hint("⑦ 出问题时用：抓取抖音界面结构"))
        ll.addView(btn("抓取界面（5 秒内切到抖音消息页）") {
            toast("5 秒内切到抖音的消息页，停住别动")
            handler.postDelayed({
                val svc = SparkAccessibilityService.instance
                if (svc == null) {
                    toast("无障碍没开")
                    return@postDelayed
                }
                val dump = svc.dumpScreen()
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("dump", dump))
                toast("已复制 ${dump.length} 字到剪贴板，去微信粘贴发出来")
            }, 5000)
        })

        val scroll = ScrollView(this).apply { addView(ll) }
        setContentView(scroll)

        // Android 13+ 需要通知权限，否则到点弹不出来
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val a11y = if (isA11yOn()) "已开启 ✅" else "未开启 ❌"
        statusTv.text = "无障碍：$a11y\n${Config.statusText(this)}"
    }

    private fun saveAndSchedule() {
        val friends = friendsEt.text.toString()
        val texts = textsEt.text.toString()
        val time = timeEt.text.toString().trim()
        if (friends.isBlank()) {
            toast("先填好友昵称")
            return
        }
        val slots = time.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
        if (slots.isEmpty() || slots.any { Cfg.parse(it) == null }) {
            toast("时间格式应为 09:30，多个用逗号隔开")
            return
        }
        val mode = if (modeRg.checkedRadioButtonId == 2) "auto" else "popup"
        Config.save(this, friends, texts, time, mode)
        Scheduler.schedule(this, Config.load(this))
        val c = Config.load(this)
        toast("已保存，每天 ${c.times.joinToString(" / ")} 提醒")
        refreshStatus()
    }

    private fun runNow() {
        if (!isA11yOn()) {
            toast("先开启无障碍服务")
            openA11y()
            return
        }
        val mode = if (modeRg.checkedRadioButtonId == 2) "auto" else "popup"
        Config.save(this, friendsEt.text.toString(), textsEt.text.toString(),
            timeEt.text.toString().trim().ifBlank { "09:30" }, mode)
        if (modeRg.checkedRadioButtonId != 2) {
            startActivity(
                Intent(this, ReminderActivity::class.java).putExtra("silent", true)
            )
            return
        }
        val svc = Intent(this, KickService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        toast("开始试跑，请保持屏幕亮着")
    }

    private fun isA11yOn(): Boolean {
        val s = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return s.contains("$packageName/${SparkAccessibilityService::class.java.name}")
    }

    private fun openA11y() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        toast("找到「每日提醒」并打开开关")
    }

    private fun askBattery() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                i.data = Uri.parse("package:$packageName")
                startActivity(i)
            } else {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    // ---------- UI 小工具 ----------

    private fun title(t: String) = TextView(this).apply {
        text = t
        textSize = 22f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun hint(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setPadding(0, dp(18), 0, dp(6))
        setTextColor(0xFF555555.toInt())
    }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()
}

package com.sparkkeeper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Random

/**
 * 核心：用无障碍节点操作抖音，完成「进消息页 → 打开好友 → 发一条 → 返回」。
 * 全部状态机写在成员函数里，避免 Kotlin 局部函数前向引用编译错误。
 */
class SparkAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "SparkA11y"
        private const val DY = "com.ss.android.ugc.aweme"

        @Volatile
        var instance: SparkAccessibilityService? = null
            private set
    }

    private val h = Handler(Looper.getMainLooper())
    private val rnd = Random()

    private var friends: List<String> = emptyList()
    private var texts: List<String> = emptyList()
    private var idx = 0
    private var sent = 0
    private var doneCb: ((Int) -> Unit)? = null

    @Volatile
    private var busy = false

    /** 本轮是否已经抓过界面（只抓一次，避免反复覆盖剪贴板） */
    private var dumped = false

    /** 给弹窗页轮询用的进度 */
    @Volatile
    var progressText: String = ""
        private set

    @Volatile
    var roundFinished: Boolean = true
        private set

    @Volatile
    var lastSent: Int = 0
        private set

    override fun onServiceConnected() {
        instance = this
        Log.i(TAG, "connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 全流程靠主动轮询 + postDelayed，不用事件驱动，稳定性更高
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun isBusy(): Boolean = busy

    /** 由 KickService 调用，跑一轮 */
    fun runRound(friendList: List<String>, textPool: List<String>, cb: (Int) -> Unit) {
        if (busy) {
            cb(0)
            return
        }
        if (friendList.isEmpty()) {
            cb(0)
            return
        }
        friends = friendList
        texts = if (textPool.isEmpty()) listOf("打卡") else textPool
        idx = 0
        sent = 0
        lastSent = 0
        doneCb = cb
        busy = true
        roundFinished = false
        dumped = false
        progressText = "正在打开抖音…"
        launchDouyin()
    }

    // ---------------- 流程 ----------------

    /** 优先正版抖音，没装就用极速版 */
    fun targetPackage(): String {
        val candidates = listOf(
            "com.ss.android.ugc.aweme",        // 抖音
            "com.ss.android.ugc.aweme.lite"    // 抖音极速版
        )
        for (p in candidates) {
            try {
                packageManager.getPackageInfo(p, 0)
                return p
            } catch (_: Exception) {
            }
        }
        return candidates[0]
    }

    private fun launchDouyin() {
        val it = packageManager.getLaunchIntentForPackage(targetPackage())
        if (it == null) {
            Log.w(TAG, "抖音未安装")
            progressText = "未安装抖音"
            finishRound()
            return
        }
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(it)
        // 冷启动慢，给足 6~9 秒
        h.postDelayed({ openMessageTab() }, 6000L + rnd.nextInt(3000))
    }

    private fun openMessageTab() {
        // 有密码锁屏时先试着上滑一次
        swipeUp()
        h.postDelayed({
            val tab = bottomTab("消息")
            if (tab != null && clickTree(tab)) {
                h.postDelayed({ openFriend() }, 2600L + rnd.nextInt(1200))
            } else {
                // 底部 tab 没读到，再滑一次底部栏
                swipeUp()
                h.postDelayed({
                    val t2 = bottomTab("消息")
                    if (t2 != null) clickTree(t2)
                    h.postDelayed({ openFriend() }, 3000L)
                }, 1500L)
            }
        }, 1200L)
    }

    private fun openFriend() {
        if (idx >= friends.size) {
            finishRound()
            return
        }
        val name = friends[idx]
        progressText = "第 ${idx + 1}/${friends.size} 位：$name"
        var n = textNode(name)
        if (n != null) {
            clickTree(n)
            h.postDelayed({ typeAndSend() }, 2800L + rnd.nextInt(1200))
            return
        }
        // 列表里没有 → 下滑找一屏
        swipeListUp()
        h.postDelayed({
            n = textNode(name)
            if (n != null) {
                clickTree(n)
                h.postDelayed({ typeAndSend() }, 2800L + rnd.nextInt(1000))
            } else {
                Log.w(TAG, "跳过（找不到好友）：$name")
                // 自动取证：第一次找不到时把当前界面结构复制到剪贴板，方便排查
                if (!dumped) {
                    dumped = true
                    try {
                        val dump = dumpScreen()
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm.setPrimaryClip(
                            android.content.ClipData.newPlainText("spark_dump", dump)
                        )
                        Log.w(TAG, "界面结构已复制到剪贴板，${dump.length} 字")
                    } catch (e: Exception) {
                        Log.w(TAG, "dump 失败：$e")
                    }
                }
                idx++
                h.postDelayed({ openFriend() }, 1500L)
            }
        }, 1600L)
    }

    private fun typeAndSend() {
        val edit = findEditText()
        if (edit == null) {
            Log.w(TAG, "无输入框，返回会话列表")
            back()
            idx++
            h.postDelayed({ openFriend() }, 2200L)
            return
        }
        val msg = texts[rnd.nextInt(texts.size)]
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, msg)
        edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        h.postDelayed({
            val send = textNode("发送")
            val ok = if (send != null) clickTree(send) else false
            if (!ok) {
                // 兜底：点输入框右侧区域（Send 是 ImageView 时无障碍读不到）
                val r = Rect()
                edit.getBoundsInScreen(r)
                tap((r.right + dp(56f)), r.exactCenterY().toFloat())
            }
            sent++
            idx++
            lastSent = sent
            progressText = "已发 ${idx}/${friends.size} 条"
            Log.i(TAG, "已发送给 ${friends[idx - 1]}：$msg")
            h.postDelayed({
                back()
                h.postDelayed({ openFriend() }, 1600L + rnd.nextInt(1200))
            }, 1800L + rnd.nextInt(900))
        }, 500L + rnd.nextInt(800))
    }

    private fun finishRound() {
        busy = false
        roundFinished = true
        lastSent = sent
        progressText = "完成：$sent/${friends.size}"
        val cb = doneCb
        doneCb = null
        Log.i(TAG, "本轮完成 $sent/${friends.size}")
        cb?.invoke(sent)
    }

    // ---------------- 节点工具 ----------------

    private fun root(): AccessibilityNodeInfo? = rootInActiveWindow ?: windows.firstOrNull()?.root

    private fun textNode(txt: String): AccessibilityNodeInfo? {
        val r = root() ?: return null
        // ① 标准 text 匹配
        r.findAccessibilityNodeInfosByText(txt)?.firstOrNull { it.isVisibleToUser }?.let { return it }
        // ② 抖音很多控件把文字塞在 contentDescription 里，遍历比对一遍
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(r)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 3000) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser) {
                val t = n.text?.toString()
                val d = n.contentDescription?.toString()
                if ((t != null && t.contains(txt)) || (d != null && d.contains(txt))) return n
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    /** 只在屏幕底部 25% 区域找底部 tab，避开视频页里的「消息」二字 */
    private fun bottomTab(txt: String): AccessibilityNodeInfo? {
        val r = root() ?: return null
        val limit = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val list = r.findAccessibilityNodeInfosByText(txt) ?: return null
        for (n in list) {
            if (!n.isVisibleToUser) continue
            val b = Rect()
            n.getBoundsInScreen(b)
            if (b.top >= limit) return n
        }
        return null
    }

    private fun findEditText(): AccessibilityNodeInfo? {
        val r = root() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(r)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 2000) {
            val n = queue.removeFirst()
            if (n.className == "android.widget.EditText" && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    /**
     * 点击节点：先找可点击祖先走标准 ACTION_CLICK，
     * 失败就坐标点节点中心（抖音很多列表项是自绘的，clickable=false）。
     */
    private fun clickTree(n: AccessibilityNodeInfo?): Boolean {
        val node = n ?: return false
        var cur: AccessibilityNodeInfo? = node
        var guard = 0
        while (cur != null && guard++ < 20) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) {
            tap(r.exactCenterX(), r.exactCenterY())
            return true
        }
        return false
    }

    /** 调试用：把当前屏幕的节点树导出成文本，方便定位抖音的控件结构 */
    fun dumpScreen(): String {
        val r = rootInActiveWindow ?: return "拿不到当前窗口（抖音不在前台？）"
        val sb = StringBuilder()
        var count = 0

        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || count > 4000 || sb.length > 30000) return
            count++
            val cls = n.className?.toString()?.substringAfterLast('.') ?: ""
            val txt = n.text?.toString()?.replace("\n", " ") ?: ""
            val desc = n.contentDescription?.toString()?.replace("\n", " ") ?: ""
            val id = n.viewIdResourceName?.toString()?.substringAfterLast('/') ?: ""
            if (txt.isNotEmpty() || desc.isNotEmpty() || n.isClickable || id.isNotEmpty()) {
                val b = Rect()
                n.getBoundsInScreen(b)
                sb.append("  ".repeat(minOf(d, 12)))
                sb.append(cls)
                if (n.isClickable) sb.append("[可点]")
                if (txt.isNotEmpty()) sb.append(" text=\"").append(txt).append("\"")
                if (desc.isNotEmpty()) sb.append(" desc=\"").append(desc).append("\"")
                if (id.isNotEmpty()) sb.append(" id=").append(id)
                sb.append(" @").append(b.left).append(",").append(b.top)
                    .append("-").append(b.right).append(",").append(b.bottom)
                sb.append("\n")
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }

        walk(r, 0)
        return if (sb.isEmpty()) "屏幕里没有可读节点（抖音可能屏蔽了无障碍）" else sb.toString()
    }

    /** 系统返回（无障碍服务没有现成的 back()） */
    private fun back() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    private fun tap(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 50))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun swipeUp() {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val hh = resources.displayMetrics.heightPixels.toFloat()
        val p = Path().apply {
            moveTo(w / 2f, hh * 0.72f)
            lineTo(w / 2f, hh * 0.35f)
        }
        dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, 260))
                .build(), null, null
        )
    }

    private fun swipeListUp() {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val hh = resources.displayMetrics.heightPixels.toFloat()
        val p = Path().apply {
            moveTo(w / 2f, hh * 0.75f)
            lineTo(w / 2f, hh * 0.40f)
        }
        dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, 320))
                .build(), null, null
        )
    }
}

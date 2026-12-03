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
        progressText = "正在打开抖音…"
        launchDouyin()
    }

    // ---------------- 流程 ----------------

    private fun launchDouyin() {
        val it = packageManager.getLaunchIntentForPackage(DY)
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
        val list = r.findAccessibilityNodeInfosByText(txt) ?: return null
        return list.firstOrNull { it.isVisibleToUser }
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

    /** 从节点向上找第一个可点击祖先并点它 */
    private fun clickTree(n: AccessibilityNodeInfo?): Boolean {
        var cur = n ?: return false
        var guard = 0
        while (guard++ < 20) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent ?: return false
        }
        return false
    }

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

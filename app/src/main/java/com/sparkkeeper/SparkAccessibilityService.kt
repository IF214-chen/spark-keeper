package com.sparkkeeper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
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

    /** 流程卡死时的兜底：5 分钟后强制复位，避免下次点不动 */
    private val watchdog = Runnable {
        if (busy) {
            Log.w(TAG, "流程超时，强制复位")
            val cb = doneCb
            doneCb = null
            busy = false
            roundFinished = true
            progressText = "超时结束：$sent/${friends.size}"
            cb?.invoke(sent)
        }
    }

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
        h.removeCallbacks(watchdog)
        h.postDelayed(watchdog, 5 * 60 * 1000L)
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
                h.postDelayed({
                    try {
                        saveDumpToDownload(dumpScreen(), "spark_list.txt")
                        Log.i(TAG, "消息列表结构已保存")
                    } catch (e: Exception) {
                        Log.w(TAG, "列表 dump 失败：$e")
                    }
                }, 1800L)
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
        var n = findFriendNode(name)
        if (n != null) {
            clickTree(n)
            h.postDelayed({ typeAndSend() }, 2800L + rnd.nextInt(1200))
            return
        }
        // 列表里没有 → 先滚回顶部，再逐屏向下翻找（最多 5 屏）
        swipeListDown()
        h.postDelayed({
            swipeListDown()
            h.postDelayed({
                swipeListDown()
                h.postDelayed({ searchDown(name, 1) }, 500L)
            }, 450L)
        }, 450L)
    }

    /** 逐屏往下翻找好友，最多 5 次 */
    private fun searchDown(name: String, attempt: Int) {
        val found = findFriendNode(name)
        if (found != null) {
            clickTree(found)
            h.postDelayed({ typeAndSend() }, 2800L + rnd.nextInt(1000))
            return
        }
        if (attempt < 5) {
            progressText = "翻找 $name（第 ${attempt + 1} 屏）"
            swipeListUp()
            h.postDelayed({ searchDown(name, attempt + 1) }, 1400L)
            return
        }
        // 5 屏都没有，放弃这个人
        Log.w(TAG, "跳过（找不到好友）：$name")
        if (!dumped) {
            dumped = true
            try {
                val dump = dumpScreen()
                val where = saveDumpToDownload(dump)
                progressText = "没找到 $name｜诊断已存 $where"
                Log.w(TAG, "dump 已写入 $where（${dump.length} 字）")
            } catch (e: Exception) {
                progressText = "dump 失败：$e"
                Log.w(TAG, "dump 失败：$e")
            }
        }
        idx++
        h.postDelayed({ openFriend() }, 1500L)
    }

    private fun typeAndSend() {
        // 先确认进的是不是目标好友，不是就退出去，绝不发错人
        val want = friends.getOrNull(idx) ?: ""
        val title = chatTitle()
        if (title != null && want.isNotEmpty()) {
            val same = title.contains(want) || want.contains(title)
            if (!same) {
                Log.w(TAG, "进错会话：想要「$want」，实际「$title」，退出")
                progressText = "跳过「$title」（不是 $want）"
                back()
                idx++
                h.postDelayed({ openFriend() }, 1800L)
                return
            }
            Log.i(TAG, "确认会话：$title")
        }

        val edit = findEditText()
        if (edit == null) {
            Log.w(TAG, "无输入框，返回会话列表")
            back()
            idx++
            h.postDelayed({ openFriend() }, 2200L)
            return
        }
        val msg = texts[rnd.nextInt(texts.size)]
        // 先点一下输入框拿焦点，再写文字
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        h.postDelayed({
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, msg)
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            h.postDelayed({ doSend(edit, msg) }, 700L + rnd.nextInt(600))
        }, 600L)
    }

    private fun doSend(edit: AccessibilityNodeInfo, msg: String) {
        // 先看输入框到底有没有内容，没有说明 SET_TEXT 没生效
        val typed = try {
            edit.text?.toString() ?: ""
        } catch (e: Exception) {
            ""
        }
        Log.i(TAG, "输入框内容=「$typed」")

        var done = false
        val send = findSendButton()
        if (send != null) done = clickTree(send)

        if (!done) {
            // 抖音：输入文字后输入框右边的第一个按钮会变成「发送」
            val btn = rightSideButton(edit)
            if (btn != null) {
                val b = Rect()
                btn.getBoundsInScreen(b)
                Log.i(TAG, "点右侧按钮 ${btn.className} desc=${btn.contentDescription} @${b.toShortString()}")
                done = clickTree(btn) || tapTrue(b.exactCenterX(), b.exactCenterY())
            }
        }

        if (!done) {
            val r = Rect()
            edit.getBoundsInScreen(r)
            done = tapTrue(r.exactCenterX(), r.exactCenterY())
        }

        // 900ms 后检查输入框里是不是还有刚才那段文字，还在说明没发出去
        h.postDelayed({
            val still = try {
                findEditText()?.text?.toString() ?: ""
            } catch (e: Exception) {
                ""
            }
            if (still.contains(msg)) {
                Log.w(TAG, "发送按钮无效，改用输入法发送键")
                imeEnter(findEditText())
            }
            finishOne(msg)
        }, 900L)
    }

    /** 触发输入法的「发送/回车」键（ACTION_IME_ENTER 是 API 30 才有的常量，用反射兼容） */
    private fun imeEnter(n: AccessibilityNodeInfo?) {
        if (n == null) return
        try {
            val v = AccessibilityNodeInfo::class.java
                .getField("ACTION_IME_ENTER")
                .getInt(null)
            n.performAction(v)
        } catch (e: Exception) {
            Log.w(TAG, "IME_ENTER 不可用：$e")
        }
    }

    /**
     * 抖音聊天页输入框右边依次是「语音/发送」「表情」「更多」，
     * 输入文字后第一个按钮会变成「发送」。这里取同一行、紧挨输入框右侧的第一个按钮。
     */
    private fun rightSideButton(edit: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val r = Rect()
        edit.getBoundsInScreen(r)
        val root = root() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var best: AccessibilityNodeInfo? = null
        var bestLeft = Int.MAX_VALUE
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 4000) {
            val n = queue.removeFirst()
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
            if (!n.isVisibleToUser) continue
            if (n.className != "android.widget.Button") continue
            val b = Rect()
            n.getBoundsInScreen(b)
            val sameRow = b.top < r.bottom && b.bottom > r.top
            if (!sameRow) continue
            if (b.left < r.right - 20) continue
            if (b.left < bestLeft) {
                bestLeft = b.left
                best = n
            }
        }
        return best
    }

    private fun finishOne(msg: String) {
        sent++
        idx++
        lastSent = sent
        progressText = "已发 ${idx}/${friends.size} 条"
        Log.i(TAG, "已发送给 ${friends[idx - 1]}：$msg")
        h.postDelayed({
            back()                                  // ① 关掉键盘/表情面板
            h.postDelayed({
                back()                              // ② 退出会话回到列表
                h.postDelayed({ openFriend() }, 1200L + rnd.nextInt(800))
            }, 900L + rnd.nextInt(400))
        }, 1800L + rnd.nextInt(900))
    }

    private fun finishRound() {
        h.removeCallbacks(watchdog)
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

    /**
     * 在会话列表区域里精确找好友。
     * 先要求文字完全相等，再退让到包含；并且排除顶部导航栏和底部 tab 区域，
     * 避免命中「消息预览」里出现的同名字符。
     */
    private fun findFriendNode(name: String): AccessibilityNodeInfo? {
        val r = root() ?: return null
        val hPx = resources.displayMetrics.heightPixels
        val top = (hPx * 0.12f).toInt()
        val bottom = (hPx * 0.86f).toInt()

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(r)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 4000) {
            val n = queue.removeFirst()
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
            if (!n.isVisibleToUser) continue
            val b = Rect()
            n.getBoundsInScreen(b)
            if (b.centerY() < top || b.centerY() > bottom) continue
            if (b.height() < 1) continue

            val t = n.text?.toString()?.trim()
            val d = n.contentDescription?.toString()?.trim()
            // 抖音会话列表：昵称挂在头像的 contentDescription 上（纯名字）
            // 在线好友条：昵称在 text 上
            if (t == name || d == name || d == name + "的头像" || t == name + "的头像") {
                return n
            }
        }
        return null
    }

    /** 找「发送」按钮，text 和 contentDescription 都找，读不到返回 null */
    /** 给设置页按钮用：把当前界面存到 Download，返回路径 */
    fun dumpToFile(fileName: String): String {
        return try {
            saveDumpToDownload(dumpScreen(), fileName)
        } catch (e: Exception) {
            "失败：$e"
        }
    }

    /** 读聊天页顶部的对方名字，读不到返回 null */
    private fun chatTitle(): String? {
        val r = root() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(r)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 4000) {
            val n = queue.removeFirst()
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
            if (!n.isVisibleToUser) continue
            if (n.className != "android.widget.TextView") continue
            val b = Rect()
            n.getBoundsInScreen(b)
            // 顶部标题区：y 在 120~320，横向避开左侧未读按钮
            if (b.top < 120 || b.bottom > 330 || b.left < 200) continue
            val t = n.text?.toString()?.trim() ?: ""
            if (t.isEmpty() || t.length > 30) continue
            if (t in listOf("消息", "搜索", "更多", "返回", "取消", "发送", "朋友", "首页", "我")) continue
            return t
        }
        return null
    }

    private fun findSendButton(): AccessibilityNodeInfo? {
        val r = root() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(r)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 4000) {
            val n = queue.removeFirst()
            val t = n.text?.toString() ?: ""
            val d = n.contentDescription?.toString() ?: ""
            if (n.isVisibleToUser && (t.contains("发送") || d.contains("发送"))) return n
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

    /** 把诊断内容写到手机的 Download 目录，用户用文件管理就能打开 */
    private fun saveDumpToDownload(content: String, fileName: String = "spark_dump.txt"): String {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
                }
                val uri = contentResolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                )
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use {
                        it.write(content.toByteArray(Charsets.UTF_8))
                    }
                    "Download/spark_dump.txt"
                } else {
                    "插入失败"
                }
            } else {
                val dir = getExternalFilesDir(null)
                val f = java.io.File(dir, fileName)
                f.writeText(content, Charsets.UTF_8)
                f.absolutePath
            }
        } catch (e: Exception) {
            "写文件失败：$e"
        }
    }

    /** 调试用：把当前所有窗口的节点树导出成文本，方便定位抖音的控件结构 */
    fun dumpScreen(): String {
        val sb = StringBuilder()
        sb.append("SDK=").append(android.os.Build.VERSION.SDK_INT).append("\n")
        sb.append("rootInActiveWindow pkg=").append(rootInActiveWindow?.packageName ?: "null")
            .append("\n")

        val ws = windows
        sb.append("窗口数=").append(ws.size).append("\n")

        fun walk(n: AccessibilityNodeInfo?, d: Int, out: StringBuilder, counter: IntArray) {
            if (n == null || counter[0] > 4000 || out.length > 60000) return
            counter[0]++
            val cls = n.className?.toString()?.substringAfterLast('.') ?: ""
            val txt = n.text?.toString()?.replace("\n", " ") ?: ""
            val desc = n.contentDescription?.toString()?.replace("\n", " ") ?: ""
            val id = n.viewIdResourceName?.toString()?.substringAfterLast('/') ?: ""
            if (txt.isNotEmpty() || desc.isNotEmpty() || n.isClickable || id.isNotEmpty()) {
                val b = Rect()
                n.getBoundsInScreen(b)
                out.append("  ".repeat(minOf(d, 10)))
                out.append(cls)
                if (n.isClickable) out.append("[可点]")
                if (txt.isNotEmpty()) out.append(" text=\"").append(txt).append("\"")
                if (desc.isNotEmpty()) out.append(" desc=\"").append(desc).append("\"")
                if (id.isNotEmpty()) out.append(" id=").append(id)
                out.append(" @").append(b.left).append(",").append(b.top)
                    .append("-").append(b.right).append(",").append(b.bottom)
                out.append("\n")
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1, out, counter)
        }

        for (w in ws) {
            val r = w.root
            val wb = Rect()
            try {
                w.getBoundsInScreen(wb)
            } catch (_: Exception) {
            }
            sb.append("\n===== 窗口 ").append(w.id)
                .append(" type=").append(w.type)
                .append(" pkg=").append(r?.packageName ?: "null")
                .append(" bounds=").append(wb.toShortString())
                .append(" =====\n")
            if (r == null) {
                sb.append("（root 为空，读不到这个窗口）\n")
            } else {
                walk(r, 0, sb, intArrayOf(0))
            }
        }
        return sb.toString()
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

    /** 坐标点击，返回是否派发成功 */
    private fun tapTrue(x: Float, y: Float): Boolean {
        return try {
            val p = Path().apply { moveTo(x, y) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, 50))
                .build()
            dispatchGesture(g, null, null)
        } catch (e: Exception) {
            false
        }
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

    private fun swipeListDown() {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val hh = resources.displayMetrics.heightPixels.toFloat()
        val p = Path().apply {
            moveTo(w / 2f, hh * 0.40f)
            lineTo(w / 2f, hh * 0.75f)
        }
        dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, 320))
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

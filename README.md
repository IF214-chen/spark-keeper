# 每日提醒 · 一键续火花（客户侧 APK）

## 产品流程（v2：用户点一下）

```
到点 09:30
   ↓ 高优先级通知 + 全屏弹出
┌──────────────────────┐
│      火花还没续        │
│  给 张三、李四 说句话   │
│                      │
│     ⭕ 一键续火花      │  ← 用户点这里
│                      │
│  今天不续，关掉         │
└──────────────────────┘
   ↓ 点下去
拉起抖音 → 进消息 → 逐个好友发一条 → 返回
   ↓
✅ 已续 2/2，明天见 + 结果通知
```

**为什么必须让用户点这一下**：用户点了 = 手机已解锁 + 屏幕已亮 + 抖音可被前台拉起。
这三个是静默全自动最容易死的地方（锁屏点不动、后台被国产 ROM 杀、Android 10+ 禁止后台起 Activity）。
一个点击换来 90% 的成功率，非常值。

## 工程结构

```
android/
├── app/src/main/java/com/sparkkeeper/
│   ├── ReminderActivity.kt            ★ 到点弹出的一键页（大圆按钮 + 实时进度）
│   ├── Notifier.kt                    ★ 高优先级通知 + setFullScreenIntent
│   ├── SparkAccessibilityService.kt   核心：进消息页→找好友→发消息→下一个
│   ├── Scheduler.kt                   AlarmManager 精确定时（0~90s 抖动）+ 开机重排
│   ├── KickService.kt                 全自动模式用：点亮屏幕 + 持 WakeLock
│   ├── Config.kt                      好友/文案/时间/模式/执行记录
│   └── MainActivity.kt                客户配置界面
├── app/src/main/res/xml/accessibility_config.xml
└── .github/workflows/build-apk.yml    ★ 推 GitHub 自动出 APK
```

## 两种模式（App 里可选）

| 模式 | 到点行为 | 适合谁 |
|---|---|---|
| **弹窗让我点**（默认） | 通知 + 全屏弹窗，用户点一下开始 | 99% 的客户，成功率高 |
| 全自动 | 静默点亮屏幕自己跑 | 备用机 / 无锁屏密码的机器 |

## 怎么出 APK

**路 A：GitHub Actions（推荐，手机也能做）**
1. 把 `android/` 目录推到一个 GitHub 仓库
2. 仓库 Actions 里跑 `build-apk`，2~3 分钟出结果
3. 下载 Artifacts 里的 `spark-apk`，里面就是 debug apk

**路 B：Android Studio**
打开 `android/` 目录 → Build → Build APK(s)。
工程零第三方依赖，包体 < 200KB。

> 手机 arm64 上直接编（termux 那套）非常折腾：aapt2 官方没有 aarch64 版。别在手机上硬编。

## 客户装机 5 步（做成图文/录屏）

1. 装 APK（微信传过去把 `.apk.1` 改回 `.apk`）
2. App →「打开无障碍设置」→ 找「每日提醒」→ 开开关 → 确定
3. App →「关闭电池优化」→ 允许
4. 厂商白名单（不做就会到点不弹）：
   - 小米：应用设置 → 每日提醒 → 省电策略 → **无限制**，并开自启动
   - 华为：应用启动管理 → **手动管理**，三个开关全开
   - OPPO / vivo：允许后台运行 + 允许自启动 + 多任务里给图标加锁
5. 填好友昵称、时间 → 保存并启用 → 点「立即试跑」验证弹窗和发送

## 三个技术要点

**1. 全屏弹窗的权限**
- 通知渠道必须是 `IMPORTANCE_HIGH` + `CATEGORY_ALARM`，才能触发 `setFullScreenIntent`
- Android 13 及以下基本能直接全屏弹出；**Android 14+** 系统默认禁止非通话类的全屏意图，用户需在「设置 → 应用 → 特殊权限 → 全屏通知」里放行 → 装机引导里加这一步
- 兜底：用户没放行就退化成普通高优先级通知，点通知一样能进一键页（流程不断）

**2. 通知权限**
Android 13+ 必须申请 `POST_NOTIFICATIONS`，被拒了就彻底不会弹（工程里已在首次打开时申请）。

**3. 实时进度**
`SparkAccessibilityService` 暴露 `progressText / roundFinished / lastSent`，一键页每 700ms 轮询更新「第 2/3 位：李四」，用户看得见在动，不会以为卡死。

## 抖音改版怎么办

选择器不写死，服务端下发：

```json
{
  "version": 3,
  "tab_text": "消息",
  "send_text": "发送",
  "edit_class": "android.widget.EditText",
  "tab_bottom_ratio": 0.78,
  "delay_ms": [5000, 9000]
}
```

App 启动拉一次，字段变了不用发新版。某个客户失败时上报 `找不到消息tab / 找不到发送按钮`，你就知道抖音改了哪。

## 收费

- 卡密绑定设备（`ANDROID_ID`），一码一机
- 9.9 试 7 天 / 19.9 月 / 128 年
- 加固（360 / 乐固）防白嫖

## 上线前自检

- [ ] 息屏状态下到点能弹出（锁屏可见）
- [ ] Android 14 机器上放行全屏通知后能弹
- [ ] 点一键后抖音被拉起、发完自动回到结果页
- [ ] 好友昵称带 emoji / 空格也能找到
- [ ] 找不到好友时跳过，不卡死整轮
- [ ] 飞行模式/断网恢复后下次定时仍正常
- [ ] 重启手机后定时仍生效

---

# v3 体验优化

## 1. 响铃 + 震动（不会漏）

- 通知渠道改用 **闹钟音轨**（`USAGE_ALARM`），不是普通提示音，锁屏静音也更容易穿透
- 进页面后 `Ringtone` 直接循环播放闹钟铃声，**5 分钟后自动闭嘴**，不做扰民神器
- 震动波形 `0,400,200,400,200,600`，两短一长
- 页面里有「🔔 关掉声音」按钮，用户嫌吵一键静音；点「一键续火花」后自动停

## 2. 桌面小部件（转化关键）

桌面上一个红色胶囊「⚡ 一键续火花」，点一下：

```
点 widget → ReminderActivity(auto=true) → 400ms 后自动开始 → 发完显示结果
```

为什么用 `PendingIntent.getActivity` 而不是从广播里启前台服务：Android 12+ 对
「广播接收器启动前台服务」和「后台启动 Activity」都有硬限制，但**用户点 PendingIntent
属于用户交互，不受限**。这条路最稳，也最不容易被 ROM 拦。

放置方式：长按桌面 → 小部件 → 找到「每日提醒」→ 拖出来。

## 3. 多时间点

配置界面一次填多个，逗号分隔：

```
09:30, 20:00, 22:30
```

实现上每个时间点一个独立 `PendingIntent`（`requestCode = 1000 + 槽位`，最多 8 个），
互不干扰。改时间时会先全部 `cancel` 再重排，避免残留下昨天的旧闹钟。

每个时间点独立抖 0~90 秒。

## 4. 改了什么文件

| 文件 | 变更 |
|---|---|
| `ReminderActivity.kt` | 响铃/震动/静音按钮/`auto` 参数自动开始 |
| `Notifier.kt` | 闹钟音轨 + 震动波形 + 多时间点文案 |
| `Scheduler.kt` | 多槽位定时（1000+i）+ 重排前清理 |
| `Config.kt` | `times: List<String>` 替代单个 hour/minute |
| `SparkWidgetProvider.kt` | 新增，桌面小部件 |
| `res/layout/widget_spark.xml` | 新增，小部件布局 |
| `res/xml/widget_info.xml` | 新增，小部件声明 |
| `MainActivity.kt` | 时间输入支持逗号分隔多个 |

## 5. 下一步还能加（按性价比排）

1. **今日已续提示**：进主界面显示「今天 09:31 已续 2/3」，避免客户重复点
2. **失败重试一次**：某个好友没找到时，30 秒后重试一轮（抖音可能还在加载）
3. **多时间点智能跳过**：当天已成功就不再弹后面的时间点
4. **微信/QQ 通道**：失败后发消息提醒客户「今天没续上」

---

# v4 闹钟式：熄屏响铃 + 解锁自动开始

## 用户视角

```
22:30 手机熄屏放在桌上
   ↓ 突然全屏亮起，大时钟 + 循环响铃 + 震动
┌──────────────────────┐
│       22:30          │
│     火花还没续        │
│  给 张三、李四 说句话  │
│                      │
│    ⭕ 一键续火花      │
│                      │
│   🔔 关掉声音         │
└──────────────────────┘
   ↓ 用户输密码/图案解锁（或直接上滑）
   ↓ 检测到解锁 → 1.2 秒后自动开始
拉起抖音 → 逐人发一条 → 显示 ✅ 已续 2/2 → 自动关闭
```

**用户全程只需要一个动作：解锁手机。**

## 怎么做到「熄屏也能弹」

三层保险，缺一层就可能弹不出来：

### 1. `setAlarmClock()` —— 系统闹钟待遇
```kotlin
am.setAlarmClock(AlarmManager.AlarmClockInfo(at, showIntent), pi)
```
- 和系统闹钟同一个通道，Doze / 省电模式下**必然触发**
- 状态栏会显示闹钟图标（顺带提高可信度）
- `showIntent` 让用户点闹钟图标能跳回 App

### 2. 兜底闹钟
主闹钟之外再挂一个 `at + 45 秒` 的 `setExactAndAllowWhileIdle`。
部分国产 ROM 会吞 `setAlarmClock`，这个兜底能顶一次。
去重靠 `FireGate`（时间戳落盘，60 秒内只处理一次），不会弹两遍。

### 3. 后台直接拉 Activity
Android 10+ 禁止后台启动 Activity，但**两类豁免我们都有**：
- 本 App 必然持有无障碍服务（系统豁免项）
- 引导用户给悬浮窗权限 `SYSTEM_ALERT_WINDOW`（系统豁免项）

所以 `AlarmReceiver` 里直接 `startActivity(ReminderActivity)`，
盖在锁屏上。失败才退化成高优先级通知。

## 怎么做到「解锁就自动跑」

三条路同时监听，谁先到算谁：

```kotlin
// ① 解锁广播
registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT))
// ② 无密码锁屏直接请求解除
km.requestDismissKeyguard(this, callback)
// ③ 轮询兜底（广播在部分 ROM 上会丢）
if (!km.isDeviceLocked) onUnlocked()
```

`onUnlocked()` 里 `autoStarted` 标志防重复，1.2 秒后调 `oneClick()`。

## 响铃细节

- 用 `MediaPlayer` + `isLooping = true` 循环播闹钟铃声，比 `Ringtone` 可控
- 音轨 `USAGE_ALARM`，静音模式下也更容易穿透
- 震动无限循环 `createWaveform(pattern, 0)`
- **10 分钟**还没人理就自动闭嘴（用户不在手机边）
- 解锁并开始执行时立即停铃

## 权限清单（客户装机必须全给）

| 权限 | 用途 | 不给的后果 |
|---|---|---|
| 无障碍服务 | 点击抖音 | 完全不能用 |
| 悬浮窗 | 熄屏后台拉全屏页 | 可能只弹通知不亮屏 |
| 通知（13+） | 兜底提醒 | 不弹任何东西 |
| 精确闹钟（12+） | setAlarmClock | 定时不准 |
| 电池优化白名单 | 防杀后台 | 到点不触发 |
| 厂商自启动 | 同上 | 同上 |

## 自检（真机必做）

- [ ] 手机锁屏放桌上，等到点 → 自动亮屏 + 响铃
- [ ] 有密码：输密码后 1.2 秒内自动开始
- [ ] 无密码：上滑后立即自动开始
- [ ] 正在响铃时点「🔔 关掉声音」→ 静音，但流程继续
- [ ] 响铃 10 分钟不管 → 自动停
- [ ] 解锁后没自动开始（无障碍没开）→ 页面提示去开启

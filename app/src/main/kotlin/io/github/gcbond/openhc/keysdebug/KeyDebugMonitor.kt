package io.github.gcbond.openhc.keysdebug

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import io.github.gcbond.openhc.keysdebug.KeyDebugRecord.Kind
import io.github.gcbond.openhc.platform.log.Log
import java.util.Locale

/**
 * 方控调试的采集端。
 *
 * 收三样东西：
 * - 方向盘按键的 [KeyEvent]：由 `MainActivity.dispatchKeyEvent` 交给 [onKey]（看到就记，不改原有处理）；
 * - syu（宏普达 / FYT 平台）应用发的按键广播：启动时扫一遍已装机应用声明的广播动作，凡是包名带
 *   syu / fyt / mcu / lsec 的应用的都订阅上，再加上几个常见候选动作；收到就原样记 action、组件和全部 extras；
 * - 当前前台包名：每 1.5 秒问一次 [UsageStatsManager]（要「使用情况访问权限」），变了就记一条，
 *   按键记录里也顺带写上按下那一刻的前台包名。
 *
 * 只读、只记，不动任何系统设置。
 */
internal object KeyDebugMonitor {
    private const val TAG = "HiCar-KeyDebug"

    /** 扫不到平台应用时至少试这几个常见的 syu / FYT 按键广播动作。 */
    private val FALLBACK_ACTIONS = listOf(
        "com.syu.key",
        "com.syu.KEY",
        "com.syu.keyevent",
        "com.syu.action.key",
        "com.syu.ms.key",
        "com.syu.car.key",
        "com.syu.hardware.key",
        "com.fyt.key",
        "com.fyt.action.key",
        "com.fyt.ms.key",
        "android.intent.action.SYU_KEY",
    )

    /** 包名带这些字样的应用算平台自己的应用。 */
    private val PLATFORM_HINTS = listOf("syu", "fyt", "mcu", "lsec")

    /**
     * 平台应用的按键广播动作没有公开文档，这里按平台包名套常见写法生成候选（%s 是包名），
     * 再用 [PackageManager.queryBroadcastReceivers] 逐个问系统「有没有人收这个」，只订阅真有人收的。
     */
    private val ACTION_TEMPLATES = listOf(
        "%s.key",
        "%s.KEY",
        "%s.action.key",
        "%s.action.KEY",
        "%s.keyevent",
        "%s.KEYEVENT",
        "%s.ms.key",
        "%s.car.key",
        "%s.hardware.key",
        "%s.panel.key",
    )

    /** 这类满街都是的广播不收，收了只会把记录刷满。 */
    private val NOISE_ACTIONS = setOf(
        "android.intent.action.SCREEN_ON",
        "android.intent.action.SCREEN_OFF",
        "android.intent.action.USER_PRESENT",
        "android.intent.action.BATTERY_CHANGED",
        "android.intent.action.TIME_TICK",
        "android.intent.action.TIME_SET",
        "android.intent.action.TIMEZONE_CHANGED",
        "android.intent.action.CONFIGURATION_CHANGED",
        "android.intent.action.LOCALE_CHANGED",
        "android.intent.action.PACKAGE_ADDED",
        "android.intent.action.PACKAGE_REMOVED",
        "android.intent.action.MEDIA_BUTTON",
    )

    private val main = Handler(Looper.getMainLooper())
    private var receiver: BroadcastReceiver? = null
    private var actions: List<String> = emptyList()
    private var appContext: Context? = null

    /** 最近一次读到的前台包名，未授权或读不到时为 null。 */
    var foreground: String? = null
        private set

    val running: Boolean get() = receiver != null

    /** 这次实际订阅的广播动作数，界面上显示给用户看。 */
    val watchedCount: Int get() = actions.size

    /** 有没有「使用情况访问权限」，没有就只记得到本应用自己的按键，前台包名是未知。 */
    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
        } catch (e: Exception) {
            return false
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private val poll = object : Runnable {
        override fun run() {
            val context = appContext ?: return
            val now = topPackage(context)
            if (now != null && now != foreground) {
                foreground = now
                KeyDebugLog.record(Kind.FOREGROUND, "切到 $now")
            }
            main.postDelayed(this, 1500L)
        }
    }

    fun start(context: Context) {
        val app = context.applicationContext
        if (receiver != null) return
        appContext = app
        val wanted = (discoverActions(app) + FALLBACK_ACTIONS).distinct()
        val filter = IntentFilter()
        wanted.forEach { filter.addAction(it) }
        val created = object : BroadcastReceiver() {
            override fun onReceive(from: Context, intent: Intent) {
                val line = describe(intent)
                KeyDebugLog.record(Kind.BROADCAST, line)
                Log.i(TAG, "广播 $line")
            }
        }
        try {
            ContextCompat.registerReceiver(app, created, filter, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) {
            KeyDebugLog.record(Kind.INFO, "订阅广播失败：${e.message}")
            Log.w(TAG, "订阅广播失败", e)
            return
        }
        receiver = created
        actions = wanted
        foreground = topPackage(app)
        KeyDebugLog.setRecording(true)
        KeyDebugLog.record(
            Kind.INFO,
            "开始记录，订阅 ${wanted.size} 个广播动作" +
                if (hasUsageAccess(app)) "" else "（没有前台应用权限，前台包名记不到，需在系统设置里允许「使用情况访问权限」）",
        )
        foreground?.let { KeyDebugLog.record(Kind.FOREGROUND, "当前是 $it") }
        main.removeCallbacks(poll)
        main.postDelayed(poll, 1500L)
    }

    fun stop() {
        main.removeCallbacks(poll)
        receiver?.let { old ->
            try {
                appContext?.unregisterReceiver(old)
            } catch (e: Exception) {
                Log.w(TAG, "取消订阅广播出错", e)
            }
        }
        receiver = null
        KeyDebugLog.setRecording(false)
        KeyDebugLog.record(Kind.INFO, "停止记录")
    }

    /** 记一个按键。开着记录才记；返回不改变任何行为，只看。 */
    fun onKey(event: KeyEvent) {
        if (receiver == null) return
        val action = when (event.action) {
            KeyEvent.ACTION_DOWN -> "按下"
            KeyEvent.ACTION_UP -> "抬起"
            KeyEvent.ACTION_MULTIPLE -> "连发"
            else -> "动作${event.action}"
        }
        val line = buildString {
            append(action)
            append(" keyCode=").append(event.keyCode)
            append("（").append(KeyEvent.keyCodeToString(event.keyCode)).append("）")
            append(" scanCode=").append(event.scanCode)
            append(" repeat=").append(event.repeatCount)
            append(" source=0x").append(Integer.toHexString(event.source))
            append(" deviceId=").append(event.deviceId)
            append(" flags=0x").append(Integer.toHexString(event.flags))
            append(" 前台=").append(foreground ?: "未知")
        }
        KeyDebugLog.record(Kind.KEY, line)
    }

    /** 读当前前台包名：只问最近 30 秒的用量事件，取最后一个在前台的活动。 */
    private fun topPackage(context: Context): String? {
        val usage = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        return try {
            val end = System.currentTimeMillis()
            val events = usage.queryEvents(end - 30_000L, end) ?: return null
            val event = UsageEvents.Event()
            var last: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val type = event.eventType
                val foregroundType =
                    type == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && type == UsageEvents.Event.ACTIVITY_RESUMED)
                if (foregroundType) last = event.packageName
            }
            last
        } catch (e: Exception) {
            Log.w(TAG, "读前台应用出错", e)
            null
        }
    }

    /** 按平台应用的包名生成候选按键广播动作，只保留系统里真有人收的。 */
    private fun discoverActions(context: Context): List<String> {
        val manager = context.packageManager
        val found = LinkedHashSet<String>()
        try {
            @Suppress("DEPRECATION")
            val packages = manager.getInstalledPackages(0)
            val platform = packages.asSequence()
                .map { it.packageName }
                .filter { pkg -> PLATFORM_HINTS.any { hint -> pkg.lowercase(Locale.US).contains(hint) } }
                .distinct()
                .toList()
            for (pkg in platform) {
                for (template in ACTION_TEMPLATES) {
                    val action = template.replace("%s", pkg)
                    if (action in NOISE_ACTIONS) continue
                    if (hasReceiver(manager, action)) found.add(action)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "扫平台应用广播动作出错", e)
        }
        return found.toList()
    }

    /** 系统里有没有应用注册了这个广播动作。 */
    private fun hasReceiver(manager: PackageManager, action: String): Boolean = try {
        @Suppress("DEPRECATION")
        manager.queryBroadcastReceivers(Intent(action), PackageManager.MATCH_ALL).isNotEmpty()
    } catch (e: Exception) {
        false
    }

    /** 把收到的广播展开成一行：action、组件、全部 extras。 */
    private fun describe(intent: Intent): String = buildString {
        append(intent.action ?: "(没有 action)")
        intent.component?.let { append(" 组件=").append(it.flattenToShortString()) }
        val extras = try {
            intent.extras
        } catch (e: Exception) {
            null
        }
        if (extras != null) {
            for (key in extras.keySet()) {
                val value = try {
                    extras.get(key)?.toString()
                } catch (e: Exception) {
                    "<读不出>"
                }
                append(" | ").append(key).append('=').append(value ?: "null")
            }
        }
    }
}

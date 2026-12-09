package io.github.gcbond.openhc.wireless

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.github.gcbond.openhc.platform.log.Log

/**
 * 车机「睡着」的信号（宏普达这类车机熄火不是关机，是灭屏 + 断外部供电、系统继续跑）：
 * 监听屏幕亮灭、外部供电来去，再加上电池状态兜底，读到变化就回调 [onChanged]，由
 * [WirelessController.onSleepSignals] 决定停播还是恢复。
 */
internal class SleepSignals(
    private val context: Context,
    private val onChanged: (SleepState) -> Unit,
) {
    private var receiver: BroadcastReceiver? = null

    fun start() {
        if (receiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val registered = object : BroadcastReceiver() {
            override fun onReceive(receivingContext: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val host = receivingContext ?: context
                when (action) {
                    // 电池状态里带着插没插电：和屏幕信号合起来算一次新的车机状态。
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                        onChanged(current(host).copy(powered = plugged))
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF,
                    Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED,
                    -> onChanged(current(host))
                    else -> Unit
                }
            }
        }
        try {
            ContextCompat.registerReceiver(context, registered, filter, ContextCompat.RECEIVER_EXPORTED)
            receiver = registered
            Log.i(TAG, "开始监听屏幕与外部供电：${current(context)}")
        } catch (e: RuntimeException) {
            // 注册不上不致命：只是少一层「熄火自己收手」，连接本身的逻辑照走。
            Log.w(TAG, "注册屏幕/供电监听失败：${e.message}")
        }
    }

    fun stop() {
        val registered = receiver ?: return
        receiver = null
        try {
            context.unregisterReceiver(registered)
            Log.i(TAG, "已注销屏幕/供电监听")
        } catch (e: IllegalArgumentException) {
            // 已经不在注册表里（进程换过、系统清过）：无所谓。
            Log.w(TAG, "注销屏幕/供电监听时已不存在：${e.message}")
        }
    }

    companion object {
        private const val TAG = "HiCar-Sleep"

        /** 当前车机状态：屏幕亮不亮、外部有没有供电。读不到时按「屏幕亮、插着电」算，宁可继续等也不误停。 */
        fun current(context: Context): SleepState = SleepState(
            screenOn = screenOn(context),
            powered = powered(context),
        )

        private fun screenOn(context: Context): Boolean = try {
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            power?.isInteractive ?: true
        } catch (e: RuntimeException) {
            Log.w(TAG, "读屏幕状态失败：${e.message}")
            true
        }

        private fun powered(context: Context): Boolean? = try {
            val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            battery?.isCharging
        } catch (e: RuntimeException) {
            Log.w(TAG, "读外部供电状态失败：${e.message}")
            null
        }
    }
}

/**
 * 一次车机状态：屏幕亮没亮、外部有没有供电（读不到时为 null，按「有电」处理）。
 */
internal data class SleepState(
    val screenOn: Boolean,
    val powered: Boolean?,
) {
    /**
     * 算不算「车机不在用」。
     *
     * 只看屏幕：车机是整车供电、没有电池，`BatteryManager.isCharging` 在宏普达这类机器上常年报 false，
     * 拿它当判据会让应用一启动就自认「熄火锁车」、把广播停掉（12-09 07:00 那份日志就是开机瞬间被打成休眠）。
     * 供电位只用来记日志，不参与判定。
     */
    val asleep: Boolean get() = !screenOn

    /** 日志用：这一拍读到的原始信号。 */
    val detail: String get() = "屏幕${if (screenOn) "亮" else "灭"}，外部供电${powered?.let { if (it) "有" else "无" } ?: "读不到"}"
}

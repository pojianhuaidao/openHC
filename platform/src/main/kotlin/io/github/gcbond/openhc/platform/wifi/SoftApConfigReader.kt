package io.github.gcbond.openhc.platform.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import java.lang.reflect.InvocationTargetException

/**
 * 读车机自带热点（系统热点）现在的名称、密码和频段——车主在车机设置里开热点时填的那一套。
 *
 * 为什么不用 `LocalOnlyHotspot`：车机自带的热点由系统（车机设置）管，OpenHC 只跟着用，不自己开一个，
 * 手机上看到的网络、密码、频段都跟车机设置里一致，车主不用在 OpenHC 里再抄一遍。
 *
 * 接入方式按系统版本分：
 * - 安卓 11（30）起：`WifiManager.getSoftApConfiguration()`，公开接口。
 * - 安卓 10（29）及以下：`WifiManager.getWifiApConfiguration()`，隐藏接口，只能反射。
 *
 * 两个接口都要系统的「网络设置」（`NETWORK_SETTINGS`）签名权限，普通应用调用直接抛 [SecurityException]；
 * 这时返回 null，由调用方决定怎么兜底（见 app 里的 `WirelessPreferences.carHotspotSettings`）。
 * 名称和密码不打日志。
 */
object SoftApConfigReader {
    private const val ANDROID_11 = 30

    /** 配置是从哪个接口读到的（诊断日志用）。 */
    enum class Source(val label: String) {
        SOFT_AP_CONFIGURATION("系统热点配置（安卓 11 起）"),
        LEGACY_CONFIGURATION("系统热点配置（安卓 10 及以下）"),
    }

    /** 读到的车机热点配置。[band] 读不到时为 null，由调用方按自己的默认值推测报给手机的频率。 */
    data class Result(
        val networkName: String,
        val passphrase: String,
        val band: WifiBand?,
        val source: Source,
    ) {
        override fun toString() = "Result(${source.label}，${band?.label ?: "频段未知"}，名称与密码不显示)"
    }

    /** 读车机自带热点配置；读不到（没有权限、系统没开热点、接口被拦）返回 null。 */
    fun read(context: Context, log: (String) -> Unit = {}): Result? {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (manager == null) {
            log("读不到车机热点配置：没有 WiFi 服务")
            return null
        }
        if (Build.VERSION.SDK_INT >= ANDROID_11) {
            modern(manager, log)?.let { return it }
        }
        return legacy(manager, log)
    }

    /** 安卓 11 起：`getSoftApConfiguration()`（反射调用，与旧接口保持同一风格）。 */
    @SuppressLint("MissingPermission")
    private fun modern(manager: WifiManager, log: (String) -> Unit): Result? = try {
        val configuration = invoke(manager, "getSoftApConfiguration")
        val name = configuration?.let { invokeString(it, "getSsid") }
        if (name.isNullOrEmpty()) {
            log("车机热点配置里没有名称：车机设置里还没开过热点")
            null
        } else {
            val band = configuration?.let { invokeInt(it, "getBand") }
            Result(
                networkName = name,
                passphrase = configuration?.let { invokeString(it, "getPassphrase") }.orEmpty(),
                band = band?.let { bandOf(it) },
                source = Source.SOFT_AP_CONFIGURATION,
            )
        }
    } catch (e: SecurityException) {
        log("读不到车机热点配置：缺系统的「网络设置」（NETWORK_SETTINGS）权限")
        null
    } catch (e: NoSuchMethodException) {
        log("读不到车机热点配置：这台车机没有 getSoftApConfiguration")
        null
    } catch (e: ReflectiveOperationException) {
        if (e is InvocationTargetException && e.targetException is SecurityException) {
            log("读不到车机热点配置：缺系统的「网络设置」（NETWORK_SETTINGS）权限")
        } else {
            log("读不到车机热点配置：${e.javaClass.simpleName}")
        }
        null
    } catch (e: RuntimeException) {
        log("读不到车机热点配置：${e.javaClass.simpleName}")
        null
    }

    private fun invoke(target: Any, method: String): Any? =
        target.javaClass.getMethod(method).invoke(target)

    private fun invokeString(target: Any, method: String): String? = invoke(target, method) as? String

    private fun invokeInt(target: Any, method: String): Int? = invoke(target, method) as? Int

    /** 安卓 10 及以下：`getWifiApConfiguration()`（隐藏接口，反射）。 */
    @Suppress("DEPRECATION")
    private fun legacy(manager: WifiManager, log: (String) -> Unit): Result? = try {
        val method = WifiManager::class.java.getMethod("getWifiApConfiguration")
        val configuration = method.invoke(manager) as? WifiConfiguration
        val name = configuration?.SSID?.trim('"')
        if (name.isNullOrEmpty()) {
            log("车机热点配置里没有名称：车机设置里还没开过热点")
            null
        } else {
            Result(
                networkName = name,
                passphrase = configuration.preSharedKey?.trim('"').orEmpty(),
                band = legacyBand(configuration),
                source = Source.LEGACY_CONFIGURATION,
            )
        }
    } catch (e: NoSuchMethodException) {
        log("读不到车机热点配置：这台车机没有 getWifiApConfiguration")
        null
    } catch (e: SecurityException) {
        log("读不到车机热点配置：缺系统的「网络设置」（NETWORK_SETTINGS）权限")
        null
    } catch (e: ReflectiveOperationException) {
        log("读不到车机热点配置：${e.javaClass.simpleName}")
        null
    } catch (e: RuntimeException) {
        log("读不到车机热点配置：${e.javaClass.simpleName}")
        null
    }

    /** 旧接口把频段放在隐藏字段 `apBand` 里（0 = 2.4 GHz，1 = 5 GHz）；读不到就是 null。 */
    private fun legacyBand(configuration: WifiConfiguration): WifiBand? = try {
        val field = configuration.javaClass.getField("apBand")
        if (field.getInt(configuration) == 1) WifiBand.GHZ_5 else WifiBand.GHZ_2
    } catch (e: ReflectiveOperationException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    /** `SoftApConfiguration` 的频段常量：1 = 2.4 GHz，2 = 5 GHz，3 = 6 GHz，4 = 60 GHz。 */
    private fun bandOf(band: Int): WifiBand? = when (band) {
        1 -> WifiBand.GHZ_2
        2 -> WifiBand.GHZ_5
        // 6 GHz、60 GHz 手机连不上，按 5 GHz 报（只是给手机看一个大概频率，不影响连接）。
        3, 4 -> WifiBand.GHZ_5
        else -> null
    }
}

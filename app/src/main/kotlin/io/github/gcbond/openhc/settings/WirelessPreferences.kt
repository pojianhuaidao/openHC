package io.github.gcbond.openhc.settings

import android.content.Context
import androidx.core.content.edit
import io.github.gcbond.openhc.platform.wifi.CarHotspotSettings
import io.github.gcbond.openhc.platform.wifi.SoftApConfigReader
import io.github.gcbond.openhc.platform.wifi.WifiBand

/**
 * 无线连接方式与自动连接手机的设置（单独一个 SharedPreferences 文件）。开关切换立即生效。
 * 任意线程可读写。
 */
class WirelessPreferences(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * 只用数据线连接（默认关）：开着时完全不做无线——不发 BLE 广播、不等手机回连、不理会手机蓝牙连上，
     * 「开始无线连接」也开始不了。只影响无线，有线照常。
     */
    var wiredOnly: Boolean
        get() = prefs.getBoolean(KEY_WIRED_ONLY, false)
        set(value) = prefs.edit { putBoolean(KEY_WIRED_ONLY, value) }

    /**
     * 自动连接手机（默认开；存储的键沿用旧名「蓝牙连上自动连接」）：手机和车机的经典蓝牙一连上（打电话、听歌用的那种连接），
     * 或者打开本应用时（含开机自动打开），车机主动去拨用无线连成功过的手机（[knownPhones]）。本应用没在运行时由系统拉起来。
     */
    var connectOnBluetooth: Boolean
        get() = prefs.getBoolean(KEY_CONNECT_ON_BLUETOOTH, true)
        set(value) = prefs.edit { putBoolean(KEY_CONNECT_ON_BLUETOOTH, value) }

    /**
     * 无线连接固定使用车机自带热点（[carHotspotSettings]）：不再有「车机开热点 / 5 GHz 直连 / 车机自带热点」三选一，
     * 车主在车机设置里开好热点就行，名称、密码、频段都从系统热点配置里读，不在 OpenHC 里再填一遍。
     */
    val carHotspot: Boolean get() = true

    /**
     * 这次无线连接用的车机自带热点：只认车机自己的热点配置（[SoftApConfigReader]），也就是车主在车机设置里开热点时填的那一套。
     * 读取顺序是「系统属性 → 热点配置文件 → 系统设置条目 → 系统热点接口 → 刷机包内置出厂默认值」，
     * 前四条都读不到才会走到出厂默认值，不需要系统签名权限。全都读不到才是 null。
     */
    fun carHotspotSettings(): CarHotspotSettings? {
        val system = carHotspotReading() ?: return null
        val name = system.networkName.orEmpty()
        if (name.isEmpty()) return null
        return CarHotspotSettings(name, system.passphrase.orEmpty(), system.band ?: WifiBand.GHZ_2)
    }

    /** 读系统热点配置（诊断日志也用它显示配置从哪来）。 */
    fun carHotspotReading(): SoftApConfigReader.Result? = SoftApConfigReader.read(app)

    /** 用无线连成功过（投屏开始过）的手机的蓝牙地址（大写），最近连成功的在最后。「自动连接手机」只拨这些手机。 */
    val knownPhoneList: List<String>
        get() = prefs.getString(KEY_KNOWN_PHONES, null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    val knownPhones: Set<String> get() = knownPhoneList.toSet()

    /** 最近一次用无线连成功的手机（大写的蓝牙地址）：打开本应用时拨它。 */
    val lastPhone: String? get() = knownPhoneList.lastOrNull()

    /** 记下一台连成功的手机，当作最近那台；最多记 [MAX_KNOWN_PHONES] 台，多了丢掉最早的。返回这台手机是不是第一次记下。 */
    @Synchronized
    fun rememberPhone(address: String): Boolean {
        val key = address.trim().uppercase()
        val known = knownPhoneList
        val next = (known - key + key).takeLast(MAX_KNOWN_PHONES)
        prefs.edit { putString(KEY_KNOWN_PHONES, next.joinToString(",")) }
        return key !in known
    }

    /**
     * 调试：每隔多少秒换一个序列号重新发布广播，0 表示不重发。默认 120 秒：手机把序列号变了的广播当成新的发现，
     * 第一次没连上时会再处理一次；代价是旁边没配对过的手机每次都会再弹一次「发现车机」。
     */
    var republishSeconds: Int
        get() = prefs.getInt(KEY_REPUBLISH_SECONDS, DEFAULT_REPUBLISH_SECONDS).coerceIn(0, MAX_REPUBLISH_SECONDS)
        set(value) = prefs.edit { putInt(KEY_REPUBLISH_SECONDS, value.coerceIn(0, MAX_REPUBLISH_SECONDS)) }

    /**
     * 调试：广播里声明「车机用随机地址广播」（默认关）。只在确认车机的广播发送地址不是真实蓝牙地址时试，
     * 手机看到它以后怎么找车机没有验证。
     */
    var declareRandomAddress: Boolean
        get() = prefs.getBoolean(KEY_RANDOM_ADDRESS, false)
        set(value) = prefs.edit { putBoolean(KEY_RANDOM_ADDRESS, value) }

    /** 调试：和广播一起挂 GATT 服务（默认开）。实测的手机回连不用它；关掉用来对照。 */
    var gattServer: Boolean
        get() = prefs.getBoolean(KEY_GATT, true)
        set(value) = prefs.edit { putBoolean(KEY_GATT, value) }

    companion object {
        const val DEFAULT_REPUBLISH_SECONDS = 120
        const val MAX_REPUBLISH_SECONDS = 3600

        /** 设置页给的几个重新发布间隔（秒）。 */
        val REPUBLISH_CHOICES = intArrayOf(0, 30, 120, 600)

        private const val FILE = "openhc-wireless"
        private const val KEY_WIRED_ONLY = "wired_only"
        private const val KEY_CONNECT_ON_BLUETOOTH = "connect_on_bluetooth"
        private const val KEY_KNOWN_PHONES = "known_phones"

        /** 「连成功过的手机」最多记几台。 */
        const val MAX_KNOWN_PHONES = 5

        private const val KEY_REPUBLISH_SECONDS = "debug_beacon_republish_seconds"
        private const val KEY_RANDOM_ADDRESS = "debug_beacon_random_address"
        private const val KEY_GATT = "debug_beacon_gatt"
    }
}

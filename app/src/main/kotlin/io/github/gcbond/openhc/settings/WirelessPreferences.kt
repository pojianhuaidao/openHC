package io.github.gcbond.openhc.settings

import android.content.Context
import androidx.core.content.edit
import io.github.gcbond.openhc.platform.wifi.CarHotspotSettings
import io.github.gcbond.openhc.platform.wifi.LocalHotspotRules
import io.github.gcbond.openhc.platform.wifi.WifiBand

/**
 * 无线连接方式与自动连接手机的设置（单独一个 SharedPreferences 文件）。开关切换立即生效。
 * 任意线程可读写。
 */
class WirelessPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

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
     * 无线方式：`true` 走 WiFi 直连组（车机建组做组主，试验路），`false` 走车机自带热点（默认，原来的唯一一条路）。
     *
     * 直连组把「手机加入哪个网络」这一段换成官方 HiCar 的直连组方式：车机建组，把组名、组主 MAC、口令、频率写进
     * 「直连：」格式的连接串发给手机，手机按直连组加入后再连车机的 TCP 端口。热点名密码、蓝牙认证、端口监听、
     * 连接串下发的时机都不变，只是换了一个网络。
     *
     * 用新键 [KEY_DIRECT_GROUP]，不读旧版本存下的 [KEY_WIFI_DIRECT]：老用户身上残留的直连设置会让第一次连接直接走去直连组。
     * 改完下次无线连接生效（和其他「下次生效」的设置一样，开始时读定）。
     */
    var directGroupMode: Boolean
        get() = prefs.getBoolean(KEY_DIRECT_GROUP, false)
        set(value) = prefs.edit { putBoolean(KEY_DIRECT_GROUP, value) }

    /** 走直连组时为 true。旧版本存下的 [KEY_WIFI_DIRECT] 不再读取。 */
    val wifiDirect: Boolean get() = directGroupMode

    /** 走直连组时为 true：这时 [carHotspotSettings] 一律返回 null，连接改建直连组。 */
    val usesWifiDirect: Boolean get() = directGroupMode

    /**
     * 无线方式是不是「车机自带热点」：默认 true；切到直连组时为 false。
     *
     * 为 true 时车主先在车机设置里打开车机自带的热点，HiCar 不开本地热点，用 [carHotspotSettings] 给出的热点名、密码和频段。
     * 旧版本存下的 [KEY_CAR_HOTSPOT] 值不再读取（见 [carHotspotSettings]）。
     */
    val carHotspot: Boolean get() = !directGroupMode

    /** 车机自带热点的名称（车主填的，原样）。 */
    var carHotspotName: String
        get() = prefs.getString(KEY_CAR_HOTSPOT_NAME, null).orEmpty()
        set(value) = prefs.edit { putString(KEY_CAR_HOTSPOT_NAME, value) }

    /** 车机自带热点的密码（车主填的，原样；不写日志）。 */
    var carHotspotPassword: String
        get() = prefs.getString(KEY_CAR_HOTSPOT_PASSWORD, null).orEmpty()
        set(value) = prefs.edit { putString(KEY_CAR_HOTSPOT_PASSWORD, value) }

    /** 车机自带热点开在 5 GHz（默认）还是 2.4 GHz：报给手机的频率按它推测。 */
    var carHotspotFiveGhz: Boolean
        get() = prefs.getBoolean(KEY_CAR_HOTSPOT_5G, true)
        set(value) = prefs.edit { putBoolean(KEY_CAR_HOTSPOT_5G, value) }

    /**
     * 车机自带热点的 BSSID（车主手填，原样存；不写日志）。保底用：系统回报得到真 BSSID 时以系统的为准，
     * 系统报不出来才用它。留空表示不填。
     */
    var carHotspotBssid: String
        get() = prefs.getString(KEY_CAR_HOTSPOT_BSSID, null).orEmpty()
        set(value) = prefs.edit { putString(KEY_CAR_HOTSPOT_BSSID, value) }

    /**
     * 车机自带热点的信道（车主手填，原样存）。保底用：系统回报得到真实频率时以系统的为准。
     * 留空表示不填。
     */
    var carHotspotChannel: String
        get() = prefs.getString(KEY_CAR_HOTSPOT_CHANNEL, null).orEmpty()
        set(value) = prefs.edit { putString(KEY_CAR_HOTSPOT_CHANNEL, value) }

    /**
     * 允许经车机本机的网络 ADB（shell 身份）去读热点名称、密码、BSSID。默认开：新系统里普通应用读不到这些，不开就永远是空的。
     * 关掉后只用已经授权过的钥匙，不弹「允许调试吗」。
     */
    var carHotspotShell: Boolean
        get() = prefs.getBoolean(KEY_CAR_HOTSPOT_SHELL, true)
        set(value) = prefs.edit { putBoolean(KEY_CAR_HOTSPOT_SHELL, value) }

    /**
     * 连接前让车机自带热点按原配置重开一次（默认关）：手机认证过了、连接串还没发时，经车机本机 ADB 把热点关一次再按同一份
     * 配置开一次，不改名称、不改口令、不改加密方式，只为保证下发的名称和口令就是系统此刻真正广播的。
     *
     * 和「自动打开车机热点」（[io.github.gcbond.openhc.wifi.CarHotspotAuto]）是两件事：那个管「热点没开着时替车主打开」，
     * 这个管「热点已经开着时重开一次」，各自独立开关。重开失败只记日志，照样按现在开着的热点连。
     */
    var carHotspotRebuild: Boolean
        get() = prefs.getBoolean(KEY_CAR_HOTSPOT_REBUILD, false)
        set(value) = prefs.edit { putBoolean(KEY_CAR_HOTSPOT_REBUILD, value) }

    /**
     * 下一次无线连接用的车机自带热点；没选这种方式、又读不到车机热点时为 null。
     *
     * 设置里填了名称和密码就用填的；没填就直接读车机系统里保存的热点配置（[CarHotspotAutoReader]，只读不改车机设置），
     * 车主不用手填。第一次还没读到时后台读一次，这次连接按没填处理，再点一次开始就生效。
     *
     * 读到的结果**必须是真从车机系统里读的**（读取结果的 confident）：只读到刷机包内置出厂默认值时
     * 按「没读到」处理，返回 null 让连接前的提示引导车主去设置页手填。拿猜的名和密码去连，手机连的是一张
     * 不存在的网络，只会白等一轮。
     *
     * BSSID 和信道一起带上（车主在设置页手填的）：系统回报得到真值时连接时以系统的为准，报不出来才用手填的。
     */
    fun carHotspotSettings(): CarHotspotSettings? {
        if (!carHotspot) return null
        val (manualBssid, manualChannel) = manualHotspotExtras()
        manualCarHotspotSettings()?.let {
            return CarHotspotSettings(it.networkName, it.passphrase, it.band, manualBssid, manualChannel)
        }
        val auto = CarHotspotAutoReader.cached()
        if (auto == null || !auto.confident || auto.networkName.isEmpty()) {
            CarHotspotAutoReader.warmUp(appContext)
            return null
        }
        return CarHotspotSettings(
            auto.networkName,
            auto.passphrase,
            auto.band ?: defaultHotspotBand(),
            manualBssid,
            manualChannel,
            auto.channel,
        )
    }

    /** 设置里手工填的车机热点；名称或密码没填都算没填（手填的按有密码的热点处理）。 */
    private fun manualCarHotspotSettings(): CarHotspotSettings? {
        val name = carHotspotName
        val password = carHotspotPassword
        if (name.isEmpty() || password.isEmpty()) return null
        return CarHotspotSettings(name, password, defaultHotspotBand())
    }

    /**
     * 设置页手填的热点 BSSID 和信道：格式合法才算填了（[LocalHotspotRules.manualBssid]、
     * [LocalHotspotRules.manualChannel]）；填错的不进连接串，只当没填。
     */
    private fun manualHotspotExtras(): Pair<String?, Int> =
        LocalHotspotRules.manualBssid(carHotspotBssid) to LocalHotspotRules.manualChannel(carHotspotChannel)

    private fun defaultHotspotBand(): WifiBand = if (carHotspotFiveGhz) WifiBand.GHZ_5 else WifiBand.GHZ_2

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
     * 旧设置「无线自动回连」：车机空闲时发 BLE 广播、开蓝牙监听，等手机自己连上来。已不再自动进入，设置页去掉了这一项，
     * 相关代码待删。
     */
    var autoReconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        set(value) = prefs.edit { putBoolean(KEY_AUTO_RECONNECT, value) }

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

        private const val FILE = "hicar-wireless"
        private const val KEY_WIRED_ONLY = "wired_only"
        private const val KEY_WIFI_DIRECT = "wifi_direct"

        /** 无线方式：车机自带热点（默认）还是 WiFi 直连组（[directGroupMode]）。 */
        private const val KEY_DIRECT_GROUP = "direct_group_mode"
        private const val KEY_CAR_HOTSPOT = "car_hotspot"
        private const val KEY_CAR_HOTSPOT_NAME = "car_hotspot_name"
        private const val KEY_CAR_HOTSPOT_PASSWORD = "car_hotspot_password"
        private const val KEY_CAR_HOTSPOT_5G = "car_hotspot_5g"
        private const val KEY_CAR_HOTSPOT_BSSID = "car_hotspot_bssid"
        private const val KEY_CAR_HOTSPOT_CHANNEL = "car_hotspot_channel"
        private const val KEY_CAR_HOTSPOT_SHELL = "car_hotspot_shell"
        private const val KEY_CAR_HOTSPOT_REBUILD = "car_hotspot_rebuild"
        private const val KEY_CONNECT_ON_BLUETOOTH = "connect_on_bluetooth"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_KNOWN_PHONES = "known_phones"

        /** 「连成功过的手机」最多记几台。 */
        const val MAX_KNOWN_PHONES = 5

        /**
         * 系统支持「WiFi 直连」这种无线方式：要按指定频率建组。安卓 10 起有公开接口；安卓 6～9 靠系统内部的设信道接口，
         * 有的车机不认，建组时会明说（见 WifiDirectGroupOwner）。所以 HiCar 支持的系统（安卓 6 起）都算支持。
         */
        val wifiDirectSupported: Boolean get() = true
        private const val KEY_REPUBLISH_SECONDS = "debug_beacon_republish_seconds"
        private const val KEY_RANDOM_ADDRESS = "debug_beacon_random_address"
        private const val KEY_GATT = "debug_beacon_gatt"
    }
}

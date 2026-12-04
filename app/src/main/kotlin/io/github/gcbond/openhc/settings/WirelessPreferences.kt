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
     * 只用数据线连接：**已写死为关**（「连接方式」设置项已移除，见 [wiredOff]）。旧版存下的开关值不再读取，
     * 写进来也不生效，所以无线始终可走。留着这个属性只为兼容原有判定（[wiredOff] 是它反过来的一面）。
     */
    var wiredOnly: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") value) = Unit

    /**
     * 关闭有线（默认关，即有线照常检测）：开着时整个应用不再检测、不再开始有线——插线不移交、不判断是否真插线、
     * 不要求 VPN，只用无线（[wiredOnly] 是反过来的旧开关，设置在界面上已移除）。
     */
    var wiredOff: Boolean
        get() = prefs.getBoolean(KEY_WIRED_OFF, false)
        set(value) = prefs.edit { putBoolean(KEY_WIRED_OFF, value) }

    /**
     * 自动连接手机（默认开；存储的键沿用旧名「蓝牙连上自动连接」）：手机和车机的经典蓝牙一连上（打电话、听歌用的那种连接），
     * 或者打开本应用时（含开机自动打开），车机主动去拨用无线连成功过的手机（[knownPhones]）。本应用没在运行时由系统拉起来。
     */
    var connectOnBluetooth: Boolean
        get() = prefs.getBoolean(KEY_CONNECT_ON_BLUETOOTH, true)
        set(value) = prefs.edit { putBoolean(KEY_CONNECT_ON_BLUETOOTH, value) }

    /**
     * 无线方式：现在只有 WiFi 直连组一条路，读恒为 `true`。
     *
     * 直连组把「手机加入哪个网络」这一段换成官方 HiCar 的直连组方式：车机建组做组主，把组名、组主 MAC、口令、频率写进
     * 「直连：」格式的连接串发给手机，手机按直连组加入后再连车机的 TCP 端口。蓝牙认证、端口监听、连接串下发的时机都不变。
     *
     * 车机自带热点那条备选路已删：实车日志显示手机只认 P2P 组主（`AddPeerRoleGoAbility`、`LegacyConnectGroup`），
     * 备选走不通，留在设置里只会让车主选错。写入口保留（设置页不再提供切换），写进去也是 `true`。
     */
    var directGroupMode: Boolean
        get() = true
        set(value) = prefs.edit { putBoolean(KEY_DIRECT_GROUP, true) }

    /** 走直连组时为 true。旧版本存下的 [KEY_WIFI_DIRECT] 不再读取。 */
    val wifiDirect: Boolean get() = true

    /** 走直连组时为 true：连接一律改建直连组。 */
    val usesWifiDirect: Boolean get() = true

    /** 「车机自带热点」这条备选路已删，恒为 false。 */
    val carHotspot: Boolean get() = false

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
     * 下一次无线连接用的车机自带热点：备选路已删，恒返回 null，连接改建直连组。
     *
     * 车主填过的热点名称、口令、频段、BSSID、信道都留在设置里不动（退出应用时重开车机热点用的是车机系统里那套配置，
     * 与这里存的值无关），只是不再参与连接。
     */
    fun carHotspotSettings(): CarHotspotSettings? = null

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
        private const val KEY_WIRED_OFF = "wired_off"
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

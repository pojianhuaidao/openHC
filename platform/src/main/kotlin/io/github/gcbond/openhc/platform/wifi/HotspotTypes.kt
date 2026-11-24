package io.github.gcbond.openhc.platform.wifi

// 无线连接用的 WiFi 类型：热点开好后交出的信息、回调、句柄，以及各字段的来源标记。
// 车机自带热点（CarHotspot）和以后可能接的别的热点实现共用这些类型；本文件不引用安卓类。

/** 2.4 GHz 或 5 GHz。 */
enum class WifiBand(val label: String) {
    GHZ_2("2.4 GHz"),
    GHZ_5("5 GHz"),
}

/** 热点的 BSSID（写进连接串）取自哪里。 */
enum class HotspotMacSource(val label: String) {
    CONFIG("系统给的热点配置"),
    REPORTED("系统回报的热点信息"),
    INTERFACE("热点网卡的硬件地址"),
    LINK_LOCAL("由热点网卡的 IPv6 链路本地地址反推"),
    PLACEHOLDER("读不到真实地址，用占位值"),
}

/** 热点的频率（协商和连接串里报给手机）取自哪里。只有 [CONFIGURED] 和 [REPORTED] 不是推测。 */
enum class HotspotFrequencySource(val label: String, val verified: Boolean) {
    REPORTED("系统回报的热点实际频率", true),
    CONFIGURED("系统的热点配置里写明了信道", true),
    ASSUMED_BAND("推测：只知道频段、没说信道，按这个频段的常用信道", false),
    ASSUMED_DEFAULT("推测：读不到频段和信道，按 2.4 GHz 第 6 信道", false),
}

/** 已知的频段和信道（信道 0 表示没指定、由系统自己挑）。 */
class HotspotBandHint(val band: WifiBand?, val channel: Int) {
    override fun toString() = "HotspotBandHint(${band?.label ?: "频段未知"}, 信道 ${if (channel > 0) channel else "未指定"})"
}

/** 热点的加密方式对这套协议能不能用。连接串只带一个 WPA2 口令。 */
enum class HotspotSecurity(val label: String) {
    /** WPA2，或 WPA2/WPA3 混合（只会 WPA2 的手机照样能连）。 */
    OK("WPA2"),

    /** 只开了 WPA3：手机要按 WPA3 连，按 WPA2 口令可能连不上。 */
    WPA3_ONLY("只开了 WPA3"),

    /** 开放热点、或没有口令的加密方式：连接串里给不出口令。 */
    NO_PASSPHRASE("没有口令"),

    /** 系统没说（老系统读不到）。 */
    UNKNOWN("未知"),
}

/** 热点就绪后交出的实际信息，原样写进给手机的连接串。toString 不含网络名和密码。 */
class LocalHotspot(
    val localIp: String,
    val networkName: String,
    val bssid: String,
    val passphrase: String,
    val frequencyMhz: Int,
    val interfaceName: String,
    val bssidSource: HotspotMacSource,
    val frequencySource: HotspotFrequencySource,
    val security: HotspotSecurity
) {
    override fun toString() = "LocalHotspot($localIp，$frequencyMhz MHz，网卡 $interfaceName，BSSID ${MacText.mask(bssid)}，" +
        "加密 ${security.label}，网络名与密码不显示)"
}

/** 找热点的结果，在热点自己的工作线程上回调，不要阻塞。[LocalHotspotHandle.stop] 之后不再回调。 */
interface LocalHotspotEvents {
    fun onReady(hotspot: LocalHotspot)
    fun onFailed(message: String)
    fun onLost(message: String)
}

/** 一次找（或开）热点。[start] 开始，[stop] 结束；两者都不阻塞，可以在任意线程调用。 */
interface LocalHotspotHandle {
    fun start()
    fun stop()
}

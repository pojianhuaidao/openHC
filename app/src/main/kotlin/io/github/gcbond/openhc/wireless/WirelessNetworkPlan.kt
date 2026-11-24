package io.github.gcbond.openhc.wireless

import io.github.gcbond.openhc.core.session.WirelessTimeouts

/**
 * 无线连接里 WiFi 那一段：连车主在车机设置里已经开好的车机自带热点，手机像连普通 WiFi 一样连上来。
 * 本应用不再开本地热点、不建 WiFi 直连组。纯逻辑，不引用安卓类，由 JVM 单元测试覆盖；接线见 WirelessController。
 *
 * - 系统要求：[hotspotSupported] 是历史遗留的版本门槛（原先用来自开本地热点）。
 * - 开始前不要求车机 WiFi 开着：等手机认证通过后再去连车机热点。
 * - 手机认证通过以后才连：等扫码、等回连、没通过认证的连接都不动车机的 WiFi。
 * - 连热点的时限 15 秒：含重试间隔、系统扫描并连上热点。
 */
object WirelessNetworkPlan {
    /** 本地热点的系统接口从安卓 8.0（API 26）起才有。 */
    const val HOTSPOT_MIN_SDK = 26

    /** 连热点的时限：重试间隔 + 系统扫描并连上热点 + 等网卡拿到地址，留余量。 */
    const val HOTSPOT_NETWORK_START_MILLIS = 15_000L

    /** 历史门槛（原为「系统能否开本地热点」）；现在只连车机自带热点，仍沿用这个版本下限。 */
    fun hotspotSupported(sdkInt: Int): Boolean = sdkInt >= HOTSPOT_MIN_SDK

    /** 各步时限：热点那一步放宽到 [HOTSPOT_NETWORK_START_MILLIS]，其余用会话的默认值。 */
    fun timeouts(): WirelessTimeouts = WirelessTimeouts(networkStartMillis = HOTSPOT_NETWORK_START_MILLIS)
}

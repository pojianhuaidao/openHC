package io.github.gcbond.openhc.platform.wifi

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/** 车机自带热点：名称、密码、频段（设置里填的，或从车机系统里读到的）。toString 不含名称和密码。 */
class CarHotspotSettings(val networkName: String, val passphrase: String, val band: WifiBand) {
    override fun toString() = "CarHotspotSettings(${band.label}，网络名与密码不显示)"
}

/**
 * 替车主打开、关掉车机自带热点（可选，应用层经车机本机的 ADB 实现）。在 [CarHotspot] 的工作线程上调用。
 */
interface CarHotspotSwitch {
    /** 热点没开着就打开，等它开好（阻塞几秒）。开好了或本来就开着返回 null，否则返回没打开的原因（一句话，给车主看）。 */
    fun open(): String?

    /** 关掉 [open] 打开的热点；不是这次打开的什么都不做。不阻塞。 */
    fun close()
}

/**
 * 用车机自带的热点（车主在车机设置里打开；名称和密码没在 OpenHC 里填时，直接从车机系统里读）给手机加入，不开本地热点。
 * 用法同 [LocalHotspotHandle]。
 *
 * 普通应用开不了、也读不到系统的热点配置，所以：
 * - 热点要车主自己先开着，或者给了 [switch]（设置里打开了「自动打开车机热点」）由它先打开。[start] 后在 [FIND_WAIT_MS]
 *   内找开着的热点网卡（[LocalHotspotRules.pickInterface]，优先认打开前后新出现的地址），找不到就明说；
 * - 名称、密码用 [CarHotspotSettings] 里的（设置里填的，或从车机系统读到的）；BSSID 读热点网卡的硬件地址，读不到（安卓 11 起）由它的 IPv6 链路本地地址反推
 *   （[LocalHotspotRules.pickBssid]）；手机按 BSSID 找网，地址不对不加入；
 * - 频率按车主选的频段报常用信道（[LocalHotspotRules.estimateFrequency]）：同一频段内信道报错了手机还能自己找到（2026-11 实车）。
 * - 车主自己开的热点 [stop] 不关；[switch] 打开的由它在 [stop] 时关掉。开着期间每 [WATCH_MS] 看一次网卡上的地址还在不在，
 *   没了报 [LocalHotspotEvents.onLost]。
 *
 * 车机自带热点能开在 5 GHz（本地热点在不少车机上只能 2.4 GHz），开着时系统不扫描 WiFi，投屏不容易被打断。
 * 线程：自己的工作线程；[LocalHotspotEvents] 在这条线程上回调。
 */
class CarHotspot(
    context: Context,
    private val settings: CarHotspotSettings,
    private val events: LocalHotspotEvents,
    private val switch: CarHotspotSwitch? = null,
    private val log: (String) -> Unit,
) : LocalHotspotHandle {
    private val app: Context = context.applicationContext ?: context
    private val thread = HandlerThread("OpenHC-CarHotspot").also { it.start() }
    private val handler = Handler(thread.looper)

    // 以下只在工作线程上访问。
    private var stopped = false
    private var deadline = 0L
    private var ready: LocalHotspot? = null

    /** [watch] 调了几次：每 [WATCH_PROBE_EVERY] 次打一次热点复盘。 */
    private var watchTicks = 0

    /** 自动打开前的网卡快照：打开后新出现的地址最像热点。 */
    private var before: Map<String, Set<String>> = emptyMap()

    /** 自动打开没成功的原因（车主也可能自己开着，所以先照样找）。 */
    private var switchFailure: String? = null
    private val find = Runnable { find() }
    private val watch = Runnable { watch() }

    override fun start() {
        handler.post {
            log("用车机自带热点（$settings）：${if (switch != null) "没开着就自动打开，再" else ""}找开着的热点网卡")
            switch?.let { open(it) }
            if (stopped) return@post
            deadline = now() + FIND_WAIT_MS
            find()
        }
    }

    /** 停止并退出工作线程；自动打开的热点关掉。没找到热点、热点丢了时自己已经置了 [stopped]，这里照样要退线程。 */
    override fun stop() {
        handler.post {
            stopped = true
            handler.removeCallbacksAndMessages(null)
            HotspotProbe.forgetPhoneMac()
            switch?.close()
            thread.quitSafely()
        }
    }

    private fun open(switch: CarHotspotSwitch) {
        before = InterfaceAddresses.ipv4Snapshot()
        switchFailure = switch.open()
        switchFailure?.let { log("没能自动打开车机热点：$it；车主也可能自己开着，照样找") }
    }

    private fun find() {
        if (stopped || ready != null) return
        val picked = LocalHotspotRules.pickInterface(before, InterfaceAddresses.ipv4Snapshot(), stationIpv4())
        if (picked == null) {
            if (now() < deadline) {
                handler.postDelayed(find, POLL_MS)
                return
            }
            stopped = true
            val why = switchFailure?.let { "自动打开没成功（$it），" } ?: ""
            events.onFailed("没找到车机自带热点：${why}请先在车机设置里打开热点，再连接（等了 ${FIND_WAIT_MS / 1000} 秒）")
            return
        }
        val (iface, ip) = picked
        val hardware = InterfaceAddresses.hardwareAddress(iface)
        val hardwareText = MacText.of(hardware) ?: InterfaceAddresses.hardwareAddressText(iface)
        val linkLocal = InterfaceAddresses.linkLocalMac(iface)
        val (bssid, macSource) =
            if (hardwareText != null) hardwareText to HotspotMacSource.INTERFACE
            else LocalHotspotRules.pickBssid(null, hardware, null, linkLocal)
        log(
            "热点网卡 $iface（$ip）：硬件地址 ${MacText.mask(hardwareText ?: "读不到")}，" +
                "由 IPv6 链路本地地址反推 ${MacText.mask(linkLocal ?: "推不出")}；BSSID 用 ${macSource.label}",
        )
        InterfaceAddresses.crossCheck(hardwareText, linkLocal)?.let(log)
        if (macSource == HotspotMacSource.LINK_LOCAL) {
            log("热点 BSSID 是 IPv6 反推的：安卓默认按隐私规则生成链路本地地址，反推出来的可能不是真 BSSID，手机照它找不到热点")
        }
        if (macSource == HotspotMacSource.PLACEHOLDER) log("读不到热点的真实地址，连接串里用占位值：手机认不出这个热点，多半连不上")
        val (estimated, estimatedSource) = LocalHotspotRules.estimateFrequency(HotspotBandHint(settings.band, 0))
        // 频率是推测值时，用系统扫描里的同名热点校正一次（只认地址对得上、或唯一同名的那条）；扫不到就保持推测值。
        val measured = if (estimatedSource.verified) null else HotspotProbe.measuredAp(app, settings.networkName, bssid)
        val frequency = measured?.frequencyMhz ?: estimated
        val frequencySource = if (frequency == estimated) estimatedSource else HotspotFrequencySource.REPORTED
        if (measured != null && measured.frequencyMhz != estimated) {
            log("热点频率按扫描到的同名热点改成 ${measured.frequencyMhz} MHz（原推测 $estimated MHz）")
        }
        val hotspot = LocalHotspot(
            ip, settings.networkName, bssid, settings.passphrase, frequency, iface, macSource, frequencySource, HotspotSecurity.OK,
        )
        ready = hotspot
        log("车机自带热点就绪：$hotspot；频率：${frequencySource.label}")
        probe(hotspot)
        events.onReady(hotspot)
        handler.postDelayed(watch, WATCH_MS)
    }

    private fun watch() {
        val current = ready ?: return
        if (stopped) return
        val addresses = InterfaceAddresses.ipv4Snapshot()[current.interfaceName].orEmpty()
        if (current.localIp !in addresses) {
            stopped = true
            events.onLost("车机自带热点关了（网卡 ${current.interfaceName} 上没有地址了）")
            return
        }
        // 等手机加入、连端口这段时间里复查一次：手机有没有出现在热点上，日志进诊断包。
        // 手机加入的头半分钟每 2 秒看一次（要看它到底有没有出现、第几秒出现），之后每 10 秒一次，别刷满日志。
        watchTicks++
        if (watchTicks <= FAST_PROBE_TICKS || watchTicks % WATCH_PROBE_EVERY == 0) {
            val line = try {
                HotspotProbe.joinFact(current.interfaceName)
            } catch (e: Throwable) {
                "热点复盘没能做完（${e.message ?: e.javaClass.simpleName}）"
            }
            log(line)
        }
        handler.postDelayed(watch, WATCH_MS)
    }

    /** 就绪时做一次只读自检：每一行都进 logcat，随诊断包导出。 */
    private fun probe(hotspot: LocalHotspot) {
        val lines = try {
            HotspotProbe.report(
                app,
                hotspot.interfaceName,
                hotspot.networkName,
                hotspot.bssid,
                hotspot.frequencyMhz,
                hotspot.frequencySource.verified,
            )
        } catch (e: Throwable) {
            listOf("热点自检没能做完（${e.message ?: e.javaClass.simpleName}）")
        }
        lines.forEach(log)
    }

    /** 车机作为终端连着别的 WiFi 时的 IPv4：选热点网卡时排除它。 */
    @Suppress("DEPRECATION")
    private fun stationIpv4(): String? = try {
        val ip = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo?.ipAddress ?: 0
        if (ip == 0) null else "${ip and 0xFF}.${ip ushr 8 and 0xFF}.${ip ushr 16 and 0xFF}.${ip ushr 24 and 0xFF}"
    } catch (e: RuntimeException) {
        null
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        /** 车主刚打开热点时网卡可能还没地址，最多等这么久。 */
        const val FIND_WAIT_MS = 5_000L
        const val POLL_MS = 500L
        const val WATCH_MS = 2_000L

        /** 每复查这么多次（[WATCH_MS] × N）打一次热点复盘，别把日志刷满。 */
        private const val WATCH_PROBE_EVERY = 5

        /** 刚就绪的头半分钟（[WATCH_MS] × N ≈ 30 秒）每次都打复盘：要看手机第几秒出现、还是根本没出现。 */
        private const val FAST_PROBE_TICKS = 15
    }
}

package io.github.gcbond.openhc.wifi

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import io.github.gcbond.openhc.platform.wifi.LocalHotspotRules
import io.github.gcbond.openhc.platform.wifi.MacText
import io.github.gcbond.openhc.platform.wifi.ShellHotspot
import io.github.gcbond.openhc.platform.wifi.ShellHotspotSource
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * 车机热点名称、密码、BSSID 的「本机 ADB（shell 身份）」来源：跑 [HotspotInfoMain] 那个小程序，把系统自己保存的
 * 热点配置读回来。
 *
 * 为什么非它不可：安卓 11 起，普通应用读系统热点配置直接被 `NETWORK_SETTINGS` 权限拦住，读网卡 MAC 又一律给
 * `02:00:00:00:00:00`，所以自动读热点名、自动填 BSSID 这两件事在新车机上「永远读不到」。shell 身份两样都能读，
 * 而车机本机的网络 ADB 默认开着，不需要 root。
 *
 * 结果缓存 [TTL_MS]：一次 ADB 往返要一两秒，连接流程等不起，所以热点的名称/密码/BSSID 都从缓存里取（[cached]），
 * 真正的读取放在后台（[prefetch] 或 [read]）。
 *
 * [allowAsk] 为真时（车主在设置页打开了自动读取）才会请求车机授权、在车机上弹「允许调试吗」；关掉就只用已经授权过的钥匙，
 * 不弹框、读不到就算了。
 */
internal class ShellHotspotProbe(
    context: Context,
    private val allowAsk: () -> Boolean,
) : ShellHotspotSource {
    private val app = context.applicationContext
    private val shell by lazy { LocalAdbShell(app, TAG) }
    private val helper by lazy {
        AdbHelper(HotspotInfoMain::class.java.name, HotspotInfoMain.HEADER, setOf(HotspotInfoMain.READ))
    }
    private val executor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "hicar-shell-hotspot").apply { isDaemon = true }
        }
    }

    private val lock = Any()
    private var latest: ShellHotspot? = null
    private var latestAt = 0L
    private var reading = false

    override fun cached(): ShellHotspot? = synchronized(lock) {
        val value = latest ?: return null
        if (SystemClock.elapsedRealtime() - latestAt > TTL_MS) return null
        value
    }

    override fun prefetch() {
        synchronized(lock) {
            if (reading) return
            reading = true
        }
        executor.execute {
            try {
                read()
            } finally {
                synchronized(lock) { reading = false }
            }
        }
    }

    override fun read(): ShellHotspot? {
        val command = helper.line(app.applicationInfo.sourceDir, HotspotInfoMain.READ)
        val output = shell.output(command, allowAsk()) ?: return cached()
        val line = output.lineSequence().map { it.trim() }.firstOrNull { it.startsWith(HotspotInfoMain.HEADER + "|") }
        if (line == null) {
            Log.i(TAG, "小程序没给出热点信息（输出 ${output.length} 字节）")
            return cached()
        }
        val parts = line.split('|')
        if (parts.getOrNull(1) != "OK") {
            Log.i(TAG, "小程序没读到热点信息：${parts.getOrNull(1) ?: "?"}")
            return cached()
        }
        val fields = HashMap<String, String>(parts.size)
        for (index in 2 until parts.size) {
            val field = parts[index]
            val at = field.indexOf('=')
            if (at > 0) fields[field.substring(0, at)] = field.substring(at + 1)
        }
        val channel = fields["ch"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
        val hotspot = ShellHotspot(
            networkName = decode(fields["ssid64"]),
            passphrase = decode(fields["pwd64"]),
            bssid = MacText.normalize(fields["bssid"]),
            interfaceName = fields["iface"]?.takeIf { it.isNotEmpty() && it != "-" },
            band = LocalHotspotRules.bandOfReported(channel, fields["band"]),
            channel = channel,
            source = fields["src"]?.takeIf { it.isNotEmpty() && it != "-" } ?: "未知通道",
            securityType = fields["sec"]?.trim()?.toIntOrNull(),
            stations = stationsOf(fields["sta"]),
            stationSource = fields["staSrc"]?.takeIf { it.isNotEmpty() && it != "-" } ?: "-",
            liveFrequencyMhz = fields["liveFreq"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0,
            liveBssid = fields["liveBssid"]?.takeIf { it.isNotEmpty() && it != "-" }?.let { MacText.normalize(it) },
            liveClients = fields["liveClients"]?.trim()?.toIntOrNull() ?: -1,
            liveSource = fields["liveSrc"]?.takeIf { it.isNotEmpty() && it != "-" } ?: "-",
            neighbors = neighborsOf(fields["neigh"]),
        )
        Log.i(TAG, "本机 ADB 读到热点信息：$hotspot")
        if (!hotspot.isEmpty) remember(hotspot)
        return if (hotspot.isEmpty) cached() else hotspot
    }

    /** 清掉缓存（车机热点改了名、或者要重新读一次时）。 */
    fun invalidate() {
        synchronized(lock) {
            latest = null
            latestAt = 0L
        }
    }

    private fun remember(hotspot: ShellHotspot) {
        synchronized(lock) {
            latest = hotspot
            latestAt = SystemClock.elapsedRealtime()
        }
    }

    /** 小程序给出的关联站点（逗号分隔的 MAC）；"-" 或空 → 空列表，表示没读到，不推断。 */
    private fun stationsOf(value: String?): List<String> =
        value?.split(',')?.mapNotNull { MacText.normalize(it) }?.filter { it.isNotEmpty() } ?: emptyList()

    /** 内核邻居表：`ip neigh` 的每条已经由 shell 侧写成 `IP(打码 MAC,状态)`，这里只按逗号拆开。 */
    private fun neighborsOf(value: String?): List<String> =
        value?.takeIf { it.isNotEmpty() && it != "-" }?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: emptyList()

    private fun decode(value: String?): String? {
        val text = value?.takeIf { it.isNotEmpty() } ?: return null
        val bytes = runCatching { Base64.decode(text, Base64.NO_WRAP) }.getOrNull() ?: return null
        return String(bytes, StandardCharsets.UTF_8).takeIf { it.isNotEmpty() }
    }

    private companion object {
        const val TAG = "HiCar-HotspotShell"

        /** 缓存多久算过期：够覆盖一次上车连接，车主改完车机热点名也能在几分钟内生效。 */
        const val TTL_MS = 5 * 60_000L
    }
}

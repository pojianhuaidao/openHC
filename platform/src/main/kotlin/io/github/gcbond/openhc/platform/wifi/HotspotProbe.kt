package io.github.gcbond.openhc.platform.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * 车机自带热点的只读自检：不改任何设置、不开不关热点，只为回答一个问题的不同分支——
 * 「手机没在时限内连上热点上的端口」到底是手机根本没加入这个 WiFi，还是加入后卡在地址或端口上。
 *
 * 查三件事，全部读不到就当没有（一律不抛异常）：
 * 1. 连接串里报给手机的名称和口令是不是"猜的"：只打长度、首末字符和 SHA-256 前 4 字节，
 *    车主可以拿它跟车机设置里显示的热点名对照，日志里不出现明文名称与口令。
 * 2. 热点网卡的内核状态（`/sys/class/net` 里的 flags / operstate / carrier）：内核不暴露 AP 模式位，
 *    只能看 UP、RUNNING 和有没有地址，用来排除"网卡没起来"这一类。
 * 3. `/proc/net/arp` 里这张网卡上的邻居：手机加入热点并拿到地址后才会出现条目，
 *    表里一直空空说明手机大概率没连上来；有条目则问题在 BSSID、端口或路由上。
 * 4. 系统缓存里的扫描结果：同名热点有几个、地址对不对得上、真实频率是多少。自己开着热点时
 *    系统常常不扫描，这时只能报"扫不到"，不做任何猜测。
 */
object HotspotProbe {

    /** 扫描到的一条 AP 里只留判断需要的字段。 */
    class MeasuredAp(val bssid: String, val frequencyMhz: Int, val level: Int)

    /** 名称/口令的指纹：长度、首末字符、SHA-256 前 4 字节（8 位十六进制）。空串返回「空」。 */
    fun nameFact(text: String): String {
        if (text.isEmpty()) return "空"
        return "长度 ${text.length}，首字「${text.first()}」，末字「${text.last()}」，指纹 ${digest(text)}"
    }

    /** SHA-256 前 4 字节的十六进制，日志里代替明文。 */
    fun digest(text: String): String = try {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        (0 until 4).joinToString("") { "%02x".format(bytes[it].toInt() and 0xFF) }
    } catch (e: Exception) {
        "算不出"
    }

    /** 就绪时打一次的完整自检；返回的每一行直接进 log。 */
    fun report(
        context: Context,
        iface: String,
        ssid: String,
        bssid: String,
        frequencyMhz: Int,
        frequencyVerified: Boolean,
    ): List<String> {
        val lines = ArrayList<String>(6)
        lines += "热点自检｜连接串名称：${nameFact(ssid)}"
        val frequency = if (frequencyVerified) "系统报的" else "推测的（手机得自己扫信道，报错了它仍可能连上）"
        lines += "热点自检｜连接串地址 $bssid，频率 $frequencyMhz MHz（$frequency）"
        lines += "热点自检｜${ifaceFact(iface)}"
        lines += "热点自检｜${arpFact(iface)}"
        val (results, error) = readScans(context)
        lines += "热点自检｜${scanFact(results, error, ssid, bssid)}"
        return lines
    }

    /** 等手机加入期间每 10 秒复查一次：只读网卡状态与 ARP，看手机有没有出现在热点上。 */
    fun joinFact(iface: String): String = "热点复盘｜${ifaceFact(iface)}；${arpFact(iface)}"

    /**
     * 扫描结果里能不能读到这台车机自己的热点：地址对得上的那条最可信；只有一个同名热点时也认它。
     * 一个都对不上（或系统没给扫描结果）返回 null，调用方保持原来的推测值。
     */
    fun measuredAp(context: Context, ssid: String, bssid: String): MeasuredAp? {
        val (results, _) = readScans(context)
        val list = results ?: return null
        val same = list.filter { it.SSID == ssid }
        val hit = same.firstOrNull { bssidOf(it) == bssid.lowercase() } ?: same.singleOrNull() ?: return null
        val mac = bssidOf(hit)
        if (mac.isEmpty()) return null
        return MeasuredAp(mac, hit.frequency, hit.level)
    }

    // ------------------------------------------------------------ 网卡状态

    private fun ifaceFact(iface: String): String {
        val dir = File("/sys/class/net/$iface")
        if (!dir.isDirectory) return "网卡 $iface 不在 /sys/class/net 里（热点可能开在别的网卡上）"
        val operstate = readText(dir, "operstate").ifEmpty { "读不到" }
        val carrier = readText(dir, "carrier").ifEmpty { "读不到" }
        val flags = readText(dir, "flags").toIntOrNull(16)
        val tags = ArrayList<String>(3)
        if (flags != null) {
            if (flags and 0x1 != 0) tags += "UP"
            if (flags and 0x40 != 0) tags += "RUNNING"
            if (flags and 0x1000 != 0) tags += "MULTICAST"
        }
        val flagText = if (flags == null) "flags 读不到" else "flags 0x${flags.toString(16)}（${tags.joinToString("|").ifEmpty { "没起来" }}）"
        // 内核的 netdev flags 没有"AP 模式"这一位，所以这里只能看网卡起没起来，判不了是不是 AP。
        return "网卡 $iface：operstate $operstate，carrier $carrier，$flagText"
    }

    private fun readText(dir: File, name: String): String = try {
        File(dir, name).readText().trim()
    } catch (e: Exception) {
        ""
    }

    // ------------------------------------------------------------ ARP 表

    private fun arpFact(iface: String): String {
        val rows = try {
            File("/proc/net/arp").readLines()
        } catch (e: Exception) {
            return "ARP 表读不到（${describe(e)}）"
        }
        if (rows.size <= 1) return "ARP 表是空的：到现在没有任何设备在这张网卡上有过 ARP 往来"
        val matched = rows.drop(1)
            .map { row -> row.trim().split(WHITESPACE).filter { it.isNotEmpty() } }
            .filter { it.size >= 6 && it[5] == iface }
        if (matched.isEmpty()) return "ARP 表里没有 $iface 上的邻居：手机加入热点并拿到地址之前不会出现条目，为空说明它大概没连上来"
        val complete = matched.count { it[2] == "0x2" }
        val brief = matched.take(3).joinToString("；") { "${it[0]}（${it[3]}，flags ${it[2]}）" }
        return when {
            complete == 0 -> "ARP 表里 $iface 上 ${matched.size} 条都不完整（$brief）：手机可能连上了但没拿到地址"
            else -> "ARP 表里 $iface 上 $complete 条已完成（$brief）：至少有一台设备在这张网卡上通信过，手机确实连上了这个热点"
        }
    }

    // ------------------------------------------------------------ 扫描核对

    @SuppressLint("MissingPermission") // 调前已自查权限，缺权限时直接给结论，不扫
    private fun readScans(context: Context): Pair<List<ScanResult>?, String?> {
        val manager = try {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        } catch (e: Exception) {
            null
        } ?: return null to "拿不到 WifiManager，跳过扫描核对"
        if (!scanAllowed(context)) return null to "缺附近设备/定位权限，系统不给扫描结果"
        return try {
            // 自己开着热点时系统多半不让扫，这里只是尽量刷一下，拿到的多半是缓存。
            try {
                manager.startScan()
            } catch (e: Exception) {
                // 扫不动就用缓存
            }
            val raw: List<ScanResult>? = manager.scanResults
            (raw ?: emptyList()) to null
        } catch (e: SecurityException) {
            null to "系统不给扫描结果（${describe(e)}）"
        } catch (e: Exception) {
            null to "读扫描结果失败（${describe(e)}）"
        }
    }

    private fun scanAllowed(context: Context): Boolean = try {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    private fun scanFact(results: List<ScanResult>?, error: String?, ssid: String, bssid: String): String {
        if (results == null) return "扫描核对：$error"
        if (results.isEmpty()) return "扫描核对：系统一个热点都没给（自己开着热点时系统通常不扫描），只能拿车机设置里显示的名称跟上面的指纹对"
        val wantBssid = bssid.lowercase()
        val same = results.filter { it.SSID == ssid }
        if (same.isEmpty()) {
            val byAddress = results.firstOrNull { bssidOf(it) == wantBssid }
            return if (byAddress != null) {
                "扫描核对：扫到 ${results.size} 个热点，地址 $wantBssid 上的名字是「${byAddress.SSID}」，跟连接串里的名称不一样：手机按名字找不到"
            } else {
                "扫描核对：扫到 ${results.size} 个热点，没有一个的名字跟连接串一致：手机大概搜不到这台车机的热点"
            }
        }
        val exact = same.any { bssidOf(it) == wantBssid }
        val brief = same.take(3).joinToString("；") { "地址 ${bssidOf(it).ifEmpty { "读不到" }}，${it.frequency} MHz，信号 ${it.level} dBm" }
        val addressFact = if (exact) "连接串里的地址就是其中之一" else "连接串里的地址不在其中（手机按地址过滤会找不到）"
        return "扫描核对：扫到 ${results.size} 个热点，同名的 ${same.size} 个（$brief）；$addressFact"
    }

    // ------------------------------------------------------------ B 路线（车机自己开热点）

    /**
     * B 路线（不走车机自带热点，让本应用自己开一张本地热点给手机连）现在能不能走：**只读判定，不真开热点**。
     *
     * 为什么不直接调一次 `startLocalOnlyHotspot` 记返回码：那会真把热点开起来——单射频车机上会把车机正连着的 WiFi 顶掉，
     * 原厂 HiCar 正占着 AP 模式时还会在系统里留一条申请记录（本应用下一次开热点得等上一笔了结），
     * 等于用一次真实连接去换一个返回码。所以这里只报三件能静态判断的事，真要试由车主切到「车机开热点」方式点一次开始，
     * 日志里自然会打出系统的返回码。
     */
    fun planBFact(context: Context): String {
        val tags = ArrayList<String>(4)
        tags += if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hasLocalOnlyHotspot()) {
            "系统有本地热点接口（安卓 8.0 起）"
        } else {
            "系统没有本地热点接口（安卓 8.0 以下），B 路线走不通"
        }
        tags += if (scanAllowed(context)) "热点权限在" else "缺定位/附近设备权限，这时申请开热点会被系统拒"
        apOwnerFact()?.let { tags += it }
        stationFact(context)?.let { tags += it }
        return "B 路线（车机自己开热点）静态判定：${tags.joinToString("；")}，" +
            "真要试就切到「车机开热点」方式点一次开始，日志里会有系统的返回码"
    }

    private fun hasLocalOnlyHotspot(): Boolean = try {
        WifiManager::class.java.methods.any { it.name == "startLocalOnlyHotspot" }
    } catch (e: Exception) {
        false
    }

    /**
     * 网卡上已经有形如 x.x.x.1 的地址：车机自己多半正开着热点（AP 模式被占，再开一个会回 ERROR_INCOMPATIBLE_MODE）。
     * 只读 [InterfaceAddresses]，不改任何网络状态。
     */
    private fun apOwnerFact(): String? = try {
        val gateway = InterfaceAddresses.ipv4Snapshot()
            .flatMap { (iface, ips) -> ips.map { iface to it } }
            .firstOrNull { it.second.endsWith(".1") && (it.first.startsWith("wlan") || it.first.startsWith("ap")) }
        if (gateway == null) {
            "网卡上没有热点网关地址，AP 模式大概空着"
        } else {
            "网卡 ${gateway.first} 上已有地址 ${gateway.second}，车机自己多半正开着热点（这时再开一个会被系统拒）"
        }
    } catch (e: Exception) {
        null
    }

    /** 车机自己连不连着 WiFi：单射频车机开热点时会把这条连接断掉。 */
    @Suppress("DEPRECATION")
    private fun stationFact(context: Context): String? = try {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val info = manager?.connectionInfo
        if (info != null && info.networkId != -1) "车机自己连着 WiFi（单射频车机开热点时会断）" else null
    } catch (e: Exception) {
        null
    }

    private fun bssidOf(result: ScanResult): String = (result.BSSID ?: "").lowercase()

    private fun describe(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    private val WHITESPACE = Regex("\\s+")
}

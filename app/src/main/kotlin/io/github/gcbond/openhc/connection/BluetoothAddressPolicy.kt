package io.github.gcbond.openhc.connection

import io.github.gcbond.openhc.core.common.identity.BluetoothAddress

/** 车机蓝牙地址是从哪儿读到的。 */
enum class BluetoothSource {
    /** 车机把出厂地址写在文件里：`bt.bdaddr_path` 属性指向的 `/mnt/vendor/btmac.txt`，读不到再读 `/data/btmac.txt`。 */
    BTMAC_FILE,

    /** 车机系统属性（`persist.sys.bt_addr`、`ro.boot.btmacaddr` 等）。 */
    SYSTEM_PROPERTY,

    /** 蓝牙适配器：公开的 `getAddress()`、Secure 设置、内部服务、网卡地址。 */
    ADAPTER,

    /** 这次都读不到，用的是上次读到的值。 */
    CACHE,

    /** 都没有：按取不到处理（线上发 `02:00:00:00:00:00`，设备 ID 按退化规则算），有线照样能连。 */
    UNAVAILABLE,
}

/**
 * 选定的车机蓝牙地址。[address] 是大写、冒号分隔的文本；取不到时为 null。
 *
 * 地址一律自动读，界面不给车主填：地址参与 carInfo、控制通道握手、认证身份和设备信息里的本机标识，
 * 填错了手机就把车机当成另一台车，扫码、回连、认证全对不上。
 */
data class BluetoothChoice(val address: String?, val source: BluetoothSource)

/**
 * 车机蓝牙地址怎么定。纯逻辑。
 *
 * 安卓 6.0 起普通应用读不到本机蓝牙地址（系统只给 `02:00:00:00:00:00`），所以按可靠性从高到低逐级试：
 * 车机自己写在文件里的出厂地址 → 系统属性 → 蓝牙适配器（公开接口、Secure 设置、内部服务、网卡）→ 上次读到的值。
 * 详见 [DeviceInfo]。
 */
object BluetoothAddressPolicy {
    const val SYSTEM_PROPERTY_KEY = "persist.sys.bt_addr"

    /**
     * 车机把「蓝牙地址文件」的路径写在哪个属性里。宏普达 7870（安卓 13）上是 `bt.bdaddr_path`：
     * vendor 的蓝牙 HAL 开机时读它指向的文件，把里面的地址当成车机蓝牙地址。
     */
    val BTMAC_FILE_PROPERTY_KEYS = listOf(
        "bt.bdaddr_path",
        "persist.vendor.bt.bdaddr_path",
        "ro.vendor.bt.bdaddr_path",
    )

    /** 拿不到属性（或被系统拦了）时按顺序试的默认位置，和 vendor 里那份配置的目的地一致。 */
    val BTMAC_FILES = listOf("/mnt/vendor/btmac.txt", "/data/btmac.txt")

    /** 全 0、全 F：属性没初始化或读错了。 */
    private val INVALID = setOf("00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF", BluetoothAddress.UNAVAILABLE)

    /** 按优先级从候选中挑第一个能用的；都不行时返回 [BluetoothSource.UNAVAILABLE]。 */
    fun firstUsable(vararg candidates: BluetoothChoice?): BluetoothChoice {
        for (candidate in candidates) {
            val raw = candidate?.address ?: continue
            val address = normalize(raw) ?: continue
            return BluetoothChoice(address, candidate.source)
        }
        return BluetoothChoice(null, BluetoothSource.UNAVAILABLE)
    }

    /**
     * 蓝牙地址文件的内容 → 地址。文件里一般就一行 `AA:BB:CC:DD:EE:FF`；也兼容 `0x` 前缀、不带分隔的 12 位十六进制、
     * 行尾注释、`\r\n` 和 UTF-8 BOM。认不出来返回 null。
     */
    fun parseAddressFile(text: String?): String? {
        val body = text?.removePrefix("\uFEFF")?.trim().orEmpty()
        if (body.isEmpty()) return null
        val line = body.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val token = line.substringBefore('#').trim()
        if (token.isEmpty()) return null
        return normalize(token) ?: normalize(token.removePrefix("0x").removePrefix("0X"))
    }

    /** 第一个字节的「本地管理」位为 1：这类地址是软件编出来的，不会是蓝牙芯片的出厂地址。 */
    fun isLocallyAdministered(address: String): Boolean =
        BluetoothAddress.parse(address)[0].toInt() and 0x02 != 0

    /**
     * 整理成 `AA:BB:CC:DD:EE:FF`：接受冒号或 `-` 分隔、大小写，也接受不带分隔的 12 位十六进制；
     * 前后空白去掉。格式不对，或是全 0、全 F、`02:00:00:00:00:00` 这类占位值，返回 null。
     */
    fun normalize(text: String?): String? {
        val trimmed = text?.trim() ?: return null
        val withSeparators = if (trimmed.length == 12 && trimmed.all { it.isAsciiHex() }) {
            trimmed.chunked(2).joinToString(":")
        } else {
            trimmed
        }
        val bytes = try {
            BluetoothAddress.parse(withSeparators)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val formatted = BluetoothAddress.format(bytes)
        return formatted.takeIf { it !in INVALID }
    }

    private fun Char.isAsciiHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

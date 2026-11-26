package io.github.gcbond.openhc.connection

import io.github.gcbond.openhc.core.common.identity.HostIdentity
import io.github.gcbond.openhc.core.nearby.NearbySession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** 车机蓝牙地址的读取顺序与格式整理。地址一律自动读，没有手填。地址都是合成值。 */
class BluetoothAddressPolicyTest {

    private val property = "0A:1B:2C:3D:4E:5F"
    private val fromFile = "A8:1B:2C:3D:4E:5F"
    private val fromAdapter = "3C:5D:7E:8F:90:A1"

    @Test
    fun fileWinsThenPropertyThenAdapter() {
        assertEquals(
            BluetoothChoice(fromFile, BluetoothSource.BTMAC_FILE),
            BluetoothAddressPolicy.firstUsable(
                BluetoothChoice(fromFile, BluetoothSource.BTMAC_FILE),
                BluetoothChoice(property, BluetoothSource.SYSTEM_PROPERTY),
            ),
        )
        assertEquals(
            BluetoothChoice(property, BluetoothSource.SYSTEM_PROPERTY),
            BluetoothAddressPolicy.firstUsable(
                BluetoothChoice("02:00:00:00:00:00", BluetoothSource.BTMAC_FILE),
                BluetoothChoice(property, BluetoothSource.SYSTEM_PROPERTY),
                BluetoothChoice(fromAdapter, BluetoothSource.ADAPTER),
            ),
            "文件里是占位值时退到系统属性",
        )
        assertEquals(
            BluetoothChoice(fromAdapter, BluetoothSource.ADAPTER),
            BluetoothAddressPolicy.firstUsable(
                null,
                BluetoothChoice("", BluetoothSource.SYSTEM_PROPERTY),
                BluetoothChoice("garbage", BluetoothSource.ADAPTER),
                BluetoothChoice(fromAdapter, BluetoothSource.ADAPTER),
            ),
            "前面的候选是空值或格式不对时继续往下找",
        )
        assertEquals(BluetoothChoice(null, BluetoothSource.UNAVAILABLE), BluetoothAddressPolicy.firstUsable(null, null))
    }

    @Test
    fun parsesTheBtmacFileContent() {
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("$fromFile\n"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("\uFEFF$fromFile\r\n"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("  a8-1b-2c-3d-4e-5f  "))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("a81b2c3d4e5f"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("0xA81B2C3D4E5F"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("$fromFile # factory"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("\n\n$fromFile\n"))
        for (bad in listOf(null, "", "   ", "garbage", "00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF", "02:00:00:00:00:00")) {
            assertNull(BluetoothAddressPolicy.parseAddressFile(bad), "文件内容：$bad")
        }
    }

    @Test
    fun parsesAddressInMessyFileContent() {
        // 厂商常见的几种写法：带 BTMAC= 前缀、地址不在第一行、前面有二进制头、键值混排。
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("BTMAC=$fromFile"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("btmac = $fromFile\r\n"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("# factory mac\n$fromFile\n"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("name=abc\nmac=$fromFile\nversion=3"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("\u0000\u0001\u0002$fromFile\u0003"))
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("0x${fromFile.replace(":", "")}"))
        // 占位值在前、真地址在后：跳过占位值取后面的。
        assertEquals(fromFile, BluetoothAddressPolicy.parseAddressFile("ff:ff:ff:ff:ff:ff\n$fromFile\n"))
    }

    @Test
    fun scansTheExtraBtmacFileLocations() {
        for (path in listOf(
            "/mnt/vendor/btmac.txt", "/data/btmac.txt", "/vendor/btmac.txt",
            "/odm/etc/btmac.txt", "/data/vendor/bt/btmac.txt", "/mnt/vendor/persist/btmac.txt",
        )) {
            assertEquals(true, path in BluetoothAddressPolicy.BTMAC_FILES, path)
        }
        for (key in listOf("ro.bt.bdaddr_path", "vendor.bt.bdaddr_path", "persist.vendor.bt.bdaddr")) {
            assertEquals(true, key in BluetoothAddressPolicy.BTMAC_FILE_PROPERTY_KEYS, key)
        }
    }

    @Test
    fun ranksAddressPropertyNames() {
        // 全量枚举时按 key 像不像本机地址排序：带 mac / bdaddr 的最先，厂商命名空间其次。
        val names = listOf(
            "persist.sys.bluetooth_name",
            "persist.syu.bt_name",
            "sys.lsecbt.mac",
            "bt.bdaddr_path",
        )
        assertEquals(true, BluetoothAddressPolicy.looksLikeAddressProperty("sys.lsecbt.mac"))
        assertEquals(true, BluetoothAddressPolicy.looksLikeAddressProperty("persist.fyt.bt_mac"))
        assertEquals(false, BluetoothAddressPolicy.looksLikeAddressProperty("ro.build.date"))
        assertEquals(
            listOf("bt.bdaddr_path", "sys.lsecbt.mac", "persist.syu.bt_name", "persist.sys.bluetooth_name"),
            names.sortedBy { BluetoothAddressPolicy.propertyKeyRank(it) },
        )
    }

    @Test
    fun locallyAdministeredBitIsDetected() {
        assertEquals(true, BluetoothAddressPolicy.isLocallyAdministered("02:12:34:56:78:9A"))
        assertEquals(true, BluetoothAddressPolicy.isLocallyAdministered("06:11:22:33:44:55"))
        assertEquals(true, BluetoothAddressPolicy.isLocallyAdministered("0A:1B:2C:3D:4E:5F"), "0x0A 的本地管理位为 1")
        assertEquals(false, BluetoothAddressPolicy.isLocallyAdministered("00:1B:2C:3D:4E:5F"))
        assertEquals(false, BluetoothAddressPolicy.isLocallyAdministered("A8:1B:2C:3D:4E:5F"))
    }

    @Test
    fun normalizesCommonSpellings() {
        assertEquals(property, BluetoothAddressPolicy.normalize("0a:1b:2c:3d:4e:5f"))
        assertEquals(property, BluetoothAddressPolicy.normalize("0A-1B-2C-3D-4E-5F"))
        assertEquals(property, BluetoothAddressPolicy.normalize("0a1b2c3d4e5f"))
        assertEquals(property, BluetoothAddressPolicy.normalize("  0A:1B:2C:3D:4E:5F\n"))
    }

    @Test
    fun rejectsMalformedAndPlaceholderAddresses() {
        for (bad in listOf(
            "0A:1B:2C:3D:4E", "0A:1B:2C:3D:4E:5G", "0A:1B-2C:3D:4E:5F", "0A1B2C3D4E5", "0A:1B:2C:3D:4E:5F:60",
            "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "02:00:00:00:00:00",
        )) {
            assertNull(BluetoothAddressPolicy.normalize(bad), bad)
        }
    }

    @Test
    fun unavailableAddressDerivesTheSameDeviceIdAsThePlaceholder() {
        // 取不到地址时传 null：设备 ID 按退化规则算，与显式写 02:00:00:00:00:00 相同；换了地址就是另一台车。
        val host = HostIdentity("000000", "00", "合成品牌", "合成车机")
        assertEquals(NearbySession.deviceId(host, "02:00:00:00:00:00"), NearbySession.deviceId(host, null))
        assertNotEquals(NearbySession.deviceId(host, null), NearbySession.deviceId(host, property))
    }
}

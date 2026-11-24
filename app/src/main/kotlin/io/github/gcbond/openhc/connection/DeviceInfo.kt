package io.github.gcbond.openhc.connection

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import io.github.gcbond.openhc.platform.media.DisplayRefreshRate
import java.net.NetworkInterface
import java.util.Locale

/** 从系统读车机的蓝牙地址和屏幕参数。 */
internal object DeviceInfo {
    private const val TAG = "OpenHC-Bluetooth"

    /** 读到过一次就记下来：这次所有办法都读不到时接着用上次的，免得身份地址变来变去。 */
    private const val CACHE_FILE = "openhc-bluetooth-address"
    private const val CACHE_KEY = "address"

    private const val ANDROID_12 = 31
    private const val ANDROID_13 = 33

    /**
     * 各车机放蓝牙地址的系统属性，按顺序试。第一个是原来就支持的 `persist.sys.bt_addr`；
     * 后面几个是常见车机把出厂地址写在 boot / vendor 属性里的情况。
     */
    private val ADDRESS_PROPERTIES = listOf(
        BluetoothAddressPolicy.SYSTEM_PROPERTY_KEY,
        "ro.boot.btmacaddr",
        "persist.service.bdroid.bdaddr",
        "ro.vendor.bt.bdaddr",
        "ro.bt.bdaddr",
    )

    /**
     * 读本机（车机）蓝牙地址，读不到返回 null；所有办法都读不到时退回上次读到的值。
     *
     * 安卓 11（30）及以下：`BluetoothAdapter.getAddress()` 还能给出真的地址（安卓 6.0 起系统改成只给
     * `02:00:00:00:00:00` 的机型，读到占位值会被下面的校验挡掉，继续往下试）。
     * 安卓 12（31）起：公开接口一律给占位值，只能用系统内部接口（要系统签名权限）。
     * 安卓 13（33）起：原来的 `IBluetooth.getAddress()` 在 13 上被移走，改试 `getIdentityAddress()`。
     *
     * 每个候选地址都要过 [BluetoothAddressPolicy.normalize]（挡掉占位、格式不对），并挡掉「本地管理」位为 1
     * 的地址——那是软件编出来的（网卡的随机地址），不是车的真实蓝牙地址。
     */
    fun localBluetoothAddress(context: Context): String? {
        val sdk = Build.VERSION.SDK_INT
        if (sdk < ANDROID_12) {
            probe("蓝牙适配器（公开接口）") { publicAdapterAddress() }?.let { return remember(context, it) }
        }
        probe("系统属性") { propertyAddress() }?.let { return remember(context, it) }
        probe("Secure 设置") { secureAddress(context) }?.let { return remember(context, it) }
        probe("蓝牙服务（内部接口）") { serviceAddress(sdk) }?.let { return remember(context, it) }
        probe("网卡地址") { interfaceAddress() }?.let { return remember(context, it) }
        return cached(context)
    }

    /** 跑一个候选来源：读、校验、记日志；不合格返回 null，让调用方试下一个。 */
    private inline fun probe(label: String, read: () -> String?): String? {
        val raw = try {
            read()
        } catch (e: SecurityException) {
            Log.i(TAG, "取车机蓝牙地址：$label 没有权限")
            null
        } catch (e: Exception) {
            Log.i(TAG, "取车机蓝牙地址：$label 失败（${e.javaClass.simpleName}）")
            null
        } ?: return null
        val address = BluetoothAddressPolicy.normalize(raw)
        if (address == null) {
            Log.i(TAG, "取车机蓝牙地址：$label 读到占位值或格式不对（$raw）")
            return null
        }
        if (BluetoothAddressPolicy.isLocallyAdministered(address)) {
            Log.i(TAG, "取车机蓝牙地址：$label 读到的是本地管理地址（$address），不当真")
            return null
        }
        Log.i(TAG, "取车机蓝牙地址：$label 读到 $address")
        return address
    }

    private fun remember(context: Context, address: String): String {
        val prefs = context.applicationContext.getSharedPreferences(CACHE_FILE, Context.MODE_PRIVATE)
        if (prefs.getString(CACHE_KEY, null) != address) prefs.edit().putString(CACHE_KEY, address).apply()
        return address
    }

    private fun cached(context: Context): String? {
        val stored = context.applicationContext.getSharedPreferences(CACHE_FILE, Context.MODE_PRIVATE)
            .getString(CACHE_KEY, null) ?: return null
        val address = BluetoothAddressPolicy.normalize(stored) ?: return null
        Log.i(TAG, "取车机蓝牙地址：这次都读不到，用上次读到的 $address")
        return address
    }

    /**
     * 安卓 12 以下可用：`getAddress()` 直接给本机地址（没有蓝牙权限时抛 [SecurityException]，由 [probe] 接住）。
     */
    @SuppressLint("HardwareIds", "MissingPermission")
    private fun publicAdapterAddress(): String? = BluetoothAdapter.getDefaultAdapter()?.address

    /**
     * 读系统属性（[ADDRESS_PROPERTIES]），返回第一个有效的。安卓 9 起非公开接口受限，SystemProperties 属于
     * 允许调用、系统只记一行警告的那一类；将来的系统要是拦了，这里抛出的异常由 [probe] 接住，继续试下面的办法。
     */
    @SuppressLint("PrivateApi")
    private fun propertyAddress(): String? {
        val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        for (key in ADDRESS_PROPERTIES) {
            val value = (get.invoke(null, key) as? String)?.takeIf { it.isNotBlank() } ?: continue
            if (BluetoothAddressPolicy.normalize(value) == null) {
                Log.i(TAG, "取车机蓝牙地址：系统属性 $key 是占位值或格式不对，跳过")
                continue
            }
            return value
        }
        return null
    }

    /** 部分车机把地址写进 `Settings.Secure.bluetooth_address`（安卓 13 起这个键基本读不到了）。 */
    @Suppress("DEPRECATION")
    private fun secureAddress(context: Context): String? =
        Settings.Secure.getString(context.contentResolver, "bluetooth_address")

    /**
     * 系统内部接口：`BluetoothAdapter.getService()` 拿到 `IBluetooth`，再回调一个取地址的方法。
     * 安卓 13（33）起 `getAddress()` 已经不在 `IBluetooth` 里，先试新的 `getIdentityAddress()`；都要求系统签名权限。
     */
    @SuppressLint("PrivateApi")
    private fun serviceAddress(sdk: Int): String? {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return null
        val getService = BluetoothAdapter::class.java.getDeclaredMethod("getService")
        getService.isAccessible = true
        val service = getService.invoke(adapter) ?: return null
        val names = if (sdk >= ANDROID_13) listOf("getIdentityAddress", "getAddress") else listOf("getAddress")
        for (name in names) {
            val value = try {
                service.javaClass.getMethod(name).invoke(service) as? String
            } catch (e: NoSuchMethodException) {
                null
            }
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    /**
     * 蓝牙网卡的硬件地址（`NetworkInterface.hardwareAddress`）：蓝牙网络接口的 MAC 一般就是适配器地址。
     * 只认名字以 `bt` 开头的接口；随机地址会被 [probe] 的「本地管理位」检查挡掉。
     */
    private fun interfaceAddress(): String? {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        for (nic in interfaces) {
            val name = nic.name ?: continue
            if (!name.startsWith("bt")) continue
            val bytes = try {
                nic.hardwareAddress
            } catch (e: Exception) {
                null
            } ?: continue
            if (bytes.isEmpty()) continue
            val text = bytes.joinToString(":") { String.format(Locale.US, "%02X", it) }
            if (BluetoothAddressPolicy.normalize(text) != null) return text
        }
        return null
    }

    /** 默认屏幕（车机主屏）的实际像素、DPI 和按刷新率算出的帧率。 */
    fun screen(context: Context): ScreenSpec {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        val size = Point()
        if (display != null) {
            // getRealSize/getRealMetrics 在安卓 12 被标为过时（新接口要界面 Context），但仍然返回整块屏幕的实际像素，
            // 应用 Context 上也能用。
            @Suppress("DEPRECATION")
            display.getRealSize(size)
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        }
        if (size.x <= 0 || size.y <= 0) {
            val fallback = context.resources.displayMetrics
            size.set(fallback.widthPixels, fallback.heightPixels)
            metrics.densityDpi = fallback.densityDpi
        }
        val dpi = if (metrics.densityDpi > 0) metrics.densityDpi else DisplayMetrics.DENSITY_DEFAULT
        return ScreenSpec(size.x, size.y, dpi, DisplayRefreshRate.declaredFps(context))
    }
}

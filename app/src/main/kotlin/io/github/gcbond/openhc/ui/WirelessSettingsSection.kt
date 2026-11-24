package io.github.gcbond.openhc.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gcbond.openhc.OpenHcApp
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.settings.WirelessPreferences

/**
 * 无线连接的两项设置在设置页里分在两组：「连接方式」里是只用数据线连接，「启动」里是自动连接手机。切换立即生效。
 *
 * 这两行分在不同的组里、又互相影响（只用数据线连接开着时提示别的不起作用，自动连接手机开着时「启动」组要列出悬浮窗权限），
 * 所以状态放在这里，由设置页创建一份（[rememberWirelessSettingsState]）传给各行。BLE 广播的调试项随被动等待一起不再显示。
 */
@Stable
internal class WirelessSettingsState(context: Context) {
    private val prefs = WirelessPreferences(context)
    private val controller = (context.applicationContext as? OpenHcApp)?.wireless

    var wiredOnly by mutableStateOf(prefs.wiredOnly)
        private set
    var connectOnBluetooth by mutableStateOf(prefs.connectOnBluetooth)
        private set

    fun changeWiredOnly(value: Boolean) {
        wiredOnly = value
        prefs.wiredOnly = value
        controller?.onWiredOnlyChanged()
    }

    fun changeConnectOnBluetooth(value: Boolean) {
        connectOnBluetooth = value
        prefs.connectOnBluetooth = value
        controller?.onConnectOnBluetoothChanged()
    }

}

@Composable
internal fun rememberWirelessSettingsState(): WirelessSettingsState {
    val context = LocalContext.current
    return remember(context) { WirelessSettingsState(context) }
}

/** 只用数据线连接（默认关）：开着时无线关掉，提示自动连接手机不起作用。 */
@Composable
internal fun WiredOnlySetting(state: WirelessSettingsState) {
    SwitchRow(
        title = stringResource(R.string.settings_wireless_wired_only),
        checked = state.wiredOnly,
        description = stringResource(R.string.settings_wireless_wired_only_hint),
        note = if (state.wiredOnly) stringResource(R.string.settings_wireless_wired_only_note) else null,
        onCheckedChange = state::changeWiredOnly,
    )
}

/** 自动连接手机（默认开；存储的键沿用旧名「蓝牙连上自动连接」）。 */
@Composable
internal fun ConnectOnBluetoothSetting(state: WirelessSettingsState) {
    SwitchRow(
        title = stringResource(R.string.settings_wireless_connect_on_bt),
        checked = state.connectOnBluetooth,
        description = stringResource(R.string.settings_wireless_connect_on_bt_hint),
        onCheckedChange = state::changeConnectOnBluetooth,
    )
}

/**
 * 车机自带热点：无线连接固定只走这一种，页面不再给「车机开热点 / 5 GHz 直连 / 车机自带热点」的切换，
 * 也不用再填热点名、密码、频段——直接读车机系统里已经配好的热点。读不到时只说明原因，不再让人手填。
 */
@Composable
internal fun CarHotspotSetting() {
    val context = LocalContext.current
    val reading = remember(context) { WirelessPreferences(context.applicationContext).carHotspotReading() }
    // 这几个值来自 platform 模块的 Result，跨模块的属性不能交给编译器智能转换，先取成局部量。
    val sourceLabel = reading?.source?.label
    val bandLabel = reading?.band?.label
    val note = when {
        sourceLabel == null || reading?.networkName.isNullOrEmpty() ->
            stringResource(R.string.settings_car_hotspot_not_found)
        bandLabel == null -> stringResource(R.string.settings_car_hotspot_found_noband, sourceLabel.orEmpty())
        else -> stringResource(R.string.settings_car_hotspot_found, sourceLabel.orEmpty(), bandLabel.orEmpty())
    }
    GroupRow(spacing = 2.dp) {
        RowTitle(stringResource(R.string.settings_car_hotspot_title))
        RowDescription(text = note)
    }
}

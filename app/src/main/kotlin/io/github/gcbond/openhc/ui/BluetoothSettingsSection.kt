package io.github.gcbond.openhc.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.connection.BluetoothChoice
import io.github.gcbond.openhc.connection.BluetoothSource

/**
 * 「连接方式」组里的车机蓝牙地址：只读一行，只显示读到的地址和它来自哪儿。
 *
 * 地址一律自动读（车机自己写在 `btmac.txt` / 系统属性里的，读不到再走蓝牙接口），不给车主填：
 * 地址填错了，手机会把车机当成另一台车，扫码、回连、认证全都对不上，比读不到更难查。
 */
@Composable
internal fun BluetoothAddressSection(bluetooth: BluetoothChoice) {
    val address = bluetooth.address
    ValueRow(
        title = stringResource(R.string.settings_bt),
        value = address ?: stringResource(R.string.settings_bt_value_missing),
        description = stringResource(sourceText(bluetooth.source), address ?: ""),
        monospace = address != null,
        onClick = {},
    )
}

/** 地址来源对应的说明文案：让车主一眼看出这是自动读的，读不到时退到了哪一步。 */
private fun sourceText(source: BluetoothSource): Int = when (source) {
    BluetoothSource.BTMAC_FILE -> R.string.settings_bt_source_file
    BluetoothSource.SYSTEM_PROPERTY -> R.string.settings_bt_source_property
    BluetoothSource.ADAPTER -> R.string.settings_bt_source_adapter
    BluetoothSource.CACHE -> R.string.settings_bt_source_cache
    BluetoothSource.UNAVAILABLE -> R.string.settings_bt_current_unavailable
}

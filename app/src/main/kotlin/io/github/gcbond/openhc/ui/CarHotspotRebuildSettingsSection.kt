package io.github.gcbond.openhc.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.settings.WirelessPreferences

/**
 * 连接前重开一次车机热点（默认关，见 [WirelessPreferences.carHotspotRebuild]），无线方式选「车机自带热点」时显示。
 *
 * 和「自动打开车机热点」是两个独立设置项：那个管「热点没开着时替车主打开」，这个只管「连接前把已经开着的热点按原配置
 * 重开一次」。打开前先弹框写清用途和代价，车主点「打开」才生效；从下一次连接起生效。
 */
@Composable
internal fun CarHotspotRebuildSetting() {
    val context = LocalContext.current
    val prefs = remember(context) { WirelessPreferences(context) }
    var enabled by remember { mutableStateOf(prefs.carHotspotRebuild) }
    var confirming by remember { mutableStateOf(false) }
    SwitchRow(
        title = stringResource(R.string.settings_car_hotspot_rebuild),
        summary = stringResource(R.string.settings_car_hotspot_rebuild_summary),
        checked = enabled,
        description = stringResource(R.string.settings_car_hotspot_rebuild_hint),
        note = if (enabled) stringResource(R.string.settings_car_hotspot_rebuild_on) else null,
        noteWarn = false,
        onCheckedChange = {
            if (it) {
                confirming = true
            } else {
                enabled = false
                prefs.carHotspotRebuild = false
            }
        },
    )
    if (confirming) {
        AdbConfirmDialog(
            title = stringResource(R.string.settings_car_hotspot_rebuild),
            text = stringResource(R.string.settings_car_hotspot_rebuild_confirm_text),
            onCancel = { confirming = false },
            onConfirm = {
                confirming = false
                enabled = true
                prefs.carHotspotRebuild = true
            },
        )
    }
}

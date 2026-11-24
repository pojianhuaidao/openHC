package io.github.gcbond.openhc.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.wireless.WirelessUiState

// 无线连接里 WiFi 那一句说明：固定用车机自带热点（本应用不开热点、不建直连组、也不动车主的热点）。

/**
 * 无线连接怎么给手机准备 WiFi 的一句说明：固定用车机自带热点（以前还有「车机开热点 / WiFi 直连」两种，已经去掉）。
 */
@Composable
internal fun wirelessNetworkText(state: WirelessUiState): String {
    // 参数留着，调用点不用改；现在只有一种无线方式，不再看连接进行中用的是哪一种。
    return stringResource(R.string.wireless_network_line)
}

package io.github.gcbond.openhc.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.keysdebug.KeyDebugLog
import io.github.gcbond.openhc.keysdebug.KeyDebugMonitor
import io.github.gcbond.openhc.keysdebug.KeyDebugRecord

/** 设置 → 诊断里的入口卡：进去就是方控调试页。 */
@Composable
internal fun KeyDebugEntry(onOpen: () -> Unit) {
    CardBox(Modifier.fillMaxWidth()) {
        RowTitle(stringResource(R.string.key_debug_entry))
        RowDescription(stringResource(R.string.key_debug_entry_summary), Modifier.padding(top = 6.dp))
        PillButton(
            stringResource(R.string.key_debug_entry_open),
            onOpen,
            Modifier.padding(top = 14.dp),
            primary = false,
        )
    }
}

/**
 * 方控调试页：一边按方向盘一边看记录。
 *
 * 记录都在 [KeyDebugLog] 里，采集靠 [KeyDebugMonitor]；本页只管显示、开关、导出。
 */
@Composable
internal fun KeyDebugScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val entries by KeyDebugLog.entries.collectAsState()
    val recording by KeyDebugLog.recording.collectAsState()
    val lastExport by KeyDebugLog.lastExport.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    var usageGranted by remember { mutableStateOf(KeyDebugMonitor.hasUsageAccess(context)) }
    val foreground = entries.lastOrNull { it.kind == KeyDebugRecord.Kind.FOREGROUND }?.text

    LaunchedEffect(recording) {
        usageGranted = KeyDebugMonitor.hasUsageAccess(context)
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Palette.Background)
            .systemBarsPadding(),
    ) {
        val side = if (maxWidth >= Dimens.WIDE_PAGE_MIN) Dimens.PageSide else Dimens.PageSideNarrow
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = side),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TopBarButton(stringResource(R.string.action_back), onBack)
                Text(
                    stringResource(R.string.key_debug_title),
                    modifier = Modifier.padding(start = 16.dp),
                    style = UiType.title(LocalCompact.current),
                    color = Palette.Text,
                )
            }

            CardBox(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                RowDescription(stringResource(R.string.key_debug_hint))
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PillButton(
                        stringResource(if (recording) R.string.key_debug_stop else R.string.key_debug_start),
                        {
                            if (recording) {
                                KeyDebugMonitor.stop()
                            } else {
                                note = null
                                KeyDebugMonitor.start(context)
                                usageGranted = KeyDebugMonitor.hasUsageAccess(context)
                            }
                        },
                        primary = !recording,
                    )
                    PillButton(
                        stringResource(R.string.key_debug_export),
                        {
                            note = try {
                                val path = KeyDebugLog.export(context)
                                context.getString(R.string.key_debug_exported, path)
                            } catch (e: Exception) {
                                context.getString(R.string.key_debug_export_failed, e.message ?: "未知原因")
                            }
                        },
                        primary = false,
                    )
                    PillButton(
                        stringResource(R.string.key_debug_clear),
                        {
                            KeyDebugLog.clear()
                            note = null
                        },
                        primary = false,
                    )
                }
                RowDescription(
                    stringResource(R.string.key_debug_status, entries.size, KeyDebugMonitor.watchedCount),
                    Modifier.padding(top = 12.dp),
                )
                RowDescription(
                    if (foreground == null) {
                        stringResource(R.string.key_debug_foreground_unknown)
                    } else {
                        stringResource(R.string.key_debug_foreground, foreground)
                    },
                )
                if (!usageGranted) {
                    PillButton(
                        stringResource(R.string.key_debug_grant),
                        {
                            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            try {
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                note = e.message ?: "打不开系统设置"
                            }
                        },
                        Modifier.padding(top = 10.dp),
                        primary = false,
                    )
                }
                if (note != null) {
                    RowDescription(note!!, Modifier.padding(top = 10.dp))
                }
                if (lastExport != null) {
                    RowDescription(
                        stringResource(R.string.key_debug_pull_hint, lastExport!!),
                        Modifier.padding(top = 8.dp),
                    )
                }
            }

            CardBox(Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp, bottom = 12.dp)) {
                if (entries.isEmpty()) {
                    RowDescription(stringResource(R.string.key_debug_empty))
                } else {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        items(entries.asReversed()) { entry ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 22.dp)
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    KeyDebugLog.clock(entry.time),
                                    modifier = Modifier.width(88.dp),
                                    color = Palette.Muted,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    entry.kind.label,
                                    modifier = Modifier.width(52.dp),
                                    color = kindColor(entry.kind),
                                    fontSize = 12.sp,
                                )
                                Text(
                                    entry.text,
                                    modifier = Modifier.weight(1f),
                                    color = Palette.Text2,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun kindColor(kind: KeyDebugRecord.Kind): Color = when (kind) {
    KeyDebugRecord.Kind.KEY -> Palette.Accent
    KeyDebugRecord.Kind.BROADCAST -> Palette.Warn
    KeyDebugRecord.Kind.FOREGROUND -> Palette.Positive
    KeyDebugRecord.Kind.INFO -> Palette.Muted
}

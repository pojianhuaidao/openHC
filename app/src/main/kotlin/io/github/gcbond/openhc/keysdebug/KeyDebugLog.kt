package io.github.gcbond.openhc.keysdebug

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import io.github.gcbond.openhc.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 方控调试的一条记录。
 *
 * 方向盘按键的 [Kind.KEY]、syu（FYT 平台）应用发的按键广播 [Kind.BROADCAST]、当时的当前前台包名
 * [Kind.FOREGROUND]、以及记录本身的开关说明 [Kind.INFO]，都带同一套时间戳，按发生时顺序排。
 */
internal data class KeyDebugRecord(
    val time: Long,
    val kind: Kind,
    val text: String,
) {
    enum class Kind(val label: String) {
        KEY("按键"),
        BROADCAST("广播"),
        FOREGROUND("前台"),
        INFO("说明"),
    }
}

/**
 * 方控调试的记账本：内存里留最近若干条（不写数据库，装一次跑一次就够），导出时写成文本文件。
 *
 * 导出主路径是车机公共的「下载」目录 `Download/OpenHC-keydebug/`，电脑上 `adb pull` 直接可以取，
 * 不申请存储权限；同时往应用私有目录 `Android/data/<包名>/files/keydebug/` 备份一份。
 */
internal object KeyDebugLog {
    /** 导出文件放的目录名（下载目录和私有目录都用它）。 */
    private const val DIR_NAME = "OpenHC-keydebug"

    /** 最多留这么多条，防止方向盘被按住连发把内存撑爆。 */
    private const val KEEP = 800

    private val _entries = MutableStateFlow<List<KeyDebugRecord>>(emptyList())
    val entries: StateFlow<List<KeyDebugRecord>> = _entries.asStateFlow()

    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    private val _lastExport = MutableStateFlow<String?>(null)
    val lastExport: StateFlow<String?> = _lastExport.asStateFlow()

    fun record(kind: KeyDebugRecord.Kind, text: String) {
        val entry = KeyDebugRecord(System.currentTimeMillis(), kind, text)
        _entries.value = (_entries.value + entry).takeLast(KEEP)
    }

    fun setRecording(on: Boolean) {
        _recording.value = on
    }

    fun clear() {
        _entries.value = emptyList()
    }

    fun clock(time: Long): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(time))

    /**
     * 把所有记录写成文本文件，返回电脑上 `adb pull` 用的路径。
     *
     * 主路径写车机公共的「下载」目录：`/sdcard/Download/OpenHC-keydebug/fangkong-时间.txt`，
     * 安卓 11 起 adb 抓 Android/data 下的文件常被权限挡住，下载目录最省事；
     * 同时再往应用私有目录 `Android/data/<包名>/files/keydebug/` 备份一份，下载目录写不进去时至少还有它。
     */
    fun export(context: Context): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "fangkong-$stamp.txt"
        val head = buildString {
            appendLine("# openHC 方控调试记录")
            appendLine("# 版本：${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
            appendLine("# 车机：${Build.MANUFACTURER} ${Build.MODEL}，安卓 ${Build.VERSION.RELEASE}（SDK ${Build.VERSION.SDK_INT}）")
            appendLine("# 导出时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine("# 条数：${_entries.value.size}")
            appendLine("# 列：时间 类型 内容；按键里的「前台」是按下那一刻车机的前台包名")
            appendLine()
        }
        val body = _entries.value.joinToString("\n") { "${clock(it.time)} [${it.kind.label}] ${it.text}" }
        val text = head + body + "\n"

        val public = try {
            writeToDownloads(context, name, text)
        } catch (e: Exception) {
            null
        }
        val private = try {
            writeToPrivate(context, name, text)
        } catch (e: Exception) {
            null
        }
        val shown = public ?: private?.let { "$it（应用私有目录，电脑上要 adb root 才读得到）" }
        ?: throw IllegalStateException("下载目录和私有目录都写不进去")
        _lastExport.value = shown
        return shown
    }

    /** 写车机公共「下载」目录（安卓 10 起走 MediaStore，不用申请存储权限）。 */
    private fun writeToDownloads(context: Context, name: String, text: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IllegalStateException("系统版本太低")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIR_NAME)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("建不了下载目录里的文件")
        resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            ?: throw IllegalStateException("下载目录里的文件打不开")
        return "/sdcard/${Environment.DIRECTORY_DOWNLOADS}/$DIR_NAME/$name"
    }

    /** 再往应用私有目录备一份。 */
    private fun writeToPrivate(context: Context, name: String, text: String): String {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("建不了目录 ${dir.absolutePath}")
        val file = File(dir, name)
        file.writeText(text, Charsets.UTF_8)
        return file.absolutePath
    }
}

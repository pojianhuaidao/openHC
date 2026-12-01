package io.github.gcbond.openhc.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/**
 * 下载新版本的 APK 并交给系统安装器。走应用私有缓存 + FileProvider，不需要存储权限；
 * Android 8 起还得先让车主允许本应用安装应用（未知来源开关）。
 */
internal object UpdateInstaller {

    private const val TAG = "HiCar-Update"

    /** 下载下来的安装包放在缓存里，装完系统自己清。 */
    private const val DIR = "update"
    private const val FILE_NAME = "OpenHC-update.apk"

    sealed class Result {
        /** 还没允许安装未知来源的应用，得先去设置里打开。 */
        object NeedPermission : Result()

        /** 安装器已经调起来了。 */
        object Started : Result()

        data class Failed(val reason: String) : Result()
    }

    /** 未知来源安装的开关开没开。 */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** 打开本应用的「安装未知应用」授权页。 */
    fun openPermissionSettings(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "打不开安装未知应用的设置页", it) }
    }

    /** 后台下载并调起安装，结果回主线程。 */
    fun downloadAndInstall(context: Context, release: UpdateChecker.Release, onDone: (Result) -> Unit) {
        val app = context.applicationContext
        if (!canInstall(app)) {
            onDone(Result.NeedPermission)
            return
        }
        Thread(
            {
                val result = try {
                    install(app, download(app, release))
                    Result.Started
                } catch (e: IOException) {
                    Log.w(TAG, "下载新版本失败", e)
                    Result.Failed(e.message ?: "下载安装包失败")
                } catch (e: Exception) {
                    Log.w(TAG, "安装新版本失败", e)
                    Result.Failed(e.message ?: "调不起系统安装器")
                }
                Handler(Looper.getMainLooper()).post { onDone(result) }
            },
            "HiCar-UpdateDownload",
        ).start()
    }

    private fun download(app: Context, release: UpdateChecker.Release): File {
        val dir = File(app.cacheDir, DIR)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("建不了下载目录")
        val file = File(dir, FILE_NAME)
        if (file.exists()) file.delete()
        UpdateChecker.openStream(release.apkUrl).use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
        // 下到的文件比一个正常的 APK 还小，肯定是出错了（网络断了、被拦截了）。
        if (file.length() < 1024 * 1024) throw IOException("下载到的安装包不完整（" + file.length() + " 字节）")
        return file
    }

    private fun install(app: Context, file: File) {
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
    }
}

package io.github.gcbond.openhc.wifi

import android.content.Context
import android.util.Log
import io.github.gcbond.openhc.core.common.adb.AdbClient
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyPair

/**
 * 经车机本机的网络 ADB（127.0.0.1:5555，只连本机）以 shell 身份跑一条命令，把冒出来的原始输出整段给回去。
 *
 * 和 [LocalAdbRunner] 走同一套东西（同一把钥匙、同样的授权流程），区别是那里只认「头|结果|说明」，这里要读回
 * 小程序打印的整行内容（热点名称、密码、BSSID 都在里面）。[ask] 为真时车机不认这把钥匙会弹「允许调试吗」等车主点。
 */
internal class LocalAdbShell(private val context: Context, private val tag: String) {
    private val app = context.applicationContext

    fun output(command: String, ask: Boolean): String? {
        val keys = try {
            localAdbKeys(app)
        } catch (e: GeneralSecurityException) {
            Log.w(tag, "ADB 钥匙读不了：${e.javaClass.simpleName}")
            return null
        } catch (e: IOException) {
            Log.w(tag, "ADB 钥匙读不了：${e.javaClass.simpleName}")
            return null
        }
        if (!ask) {
            val socket = open()
            if (socket == null) {
                Log.i(tag, "车机本机的网络 ADB 没开（127.0.0.1:$PORT 连不上）")
                return null
            }
            return socket.use { runOn(it, keys, command, mayAsk = false, handshakeMillis = HANDSHAKE_TIMEOUT_MS) }
        }
        // 请求授权：这条连接只用来让车机弹框，留到最后再关。
        val prompt = open() ?: return null
        try {
            val first = runOn(prompt, keys, command, mayAsk = true, handshakeMillis = OFFER_WAIT_MS)
            if (first != null) return first
            Log.i(tag, "已请求车机授权，等车主点「允许」")
            val deadline = System.currentTimeMillis() + APPROVAL_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(APPROVAL_POLL_MS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
                val result = once(keys, command)
                if (result != null) return result
            }
            return null
        } finally {
            prompt.close()
        }
    }

    private fun once(keys: KeyPair, command: String): String? {
        val socket = open() ?: return null
        return socket.use { runOn(it, keys, command, mayAsk = false, handshakeMillis = HANDSHAKE_TIMEOUT_MS) }
    }

    private fun open(): Socket? {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(InetAddress.getByName(LOCALHOST), PORT), CONNECT_TIMEOUT_MS)
            socket
        } catch (e: IOException) {
            socket.close()
            null
        }
    }

    /** 在连好的 [socket] 上握手认证、跑命令。不关 [socket]。 */
    private fun runOn(socket: Socket, keys: KeyPair, command: String, mayAsk: Boolean, handshakeMillis: Int): String? =
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = handshakeMillis
            val client = AdbClient(BufferedInputStream(socket.getInputStream()), socket.getOutputStream(), keys, ADB_KEY_COMMENT)
            when (client.connect(mayAsk)) {
                AdbClient.Access.READY -> {
                    socket.soTimeout = COMMAND_TIMEOUT_MS
                    client.shell(command)
                }
                AdbClient.Access.NOT_APPROVED -> {
                    Log.i(tag, "车机还没授权这个应用调试")
                    null
                }
                AdbClient.Access.TLS_ONLY -> {
                    Log.i(tag, "车机只接受无线调试（TLS），这条路走不通")
                    null
                }
                AdbClient.Access.FAILED -> null
            }
        } catch (e: IOException) {
            Log.w(tag, "车机 ADB 跑命令出错：${e.javaClass.simpleName}")
            null
        }

    private companion object {
        const val LOCALHOST = "127.0.0.1"
        const val PORT = 5555
        const val CONNECT_TIMEOUT_MS = 2_000
        const val HANDSHAKE_TIMEOUT_MS = 8_000

        /** 请求授权时，发出公钥后在原连接上等这么久（车机已经认这把钥匙时直接就在这条连接上跑）。 */
        const val OFFER_WAIT_MS = 3_000
        const val APPROVAL_TIMEOUT_MS = 60_000
        const val APPROVAL_POLL_MS = 2_000L

        /** 小程序 12 秒内自己退出，这里多留一些启动时间。 */
        const val COMMAND_TIMEOUT_MS = 20_000
    }
}

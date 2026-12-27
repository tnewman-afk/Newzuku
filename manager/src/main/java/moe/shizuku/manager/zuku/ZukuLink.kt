package moe.shizuku.manager.zuku

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.createChannelCompat

/**
 * The door an AI comes in by: MCP over HTTP on this phone's own loopback address.
 *
 * Every app on a phone can reach that address, so the address protects nothing and the token does:
 * without it there is no answer beyond a refusal, whoever asks. A web page can reach it as well,
 * through the browser, which is what the checks on Host and Origin are for.
 *
 * The same port passes connections on for the AI programs this app runs itself. They are built for
 * Linux and look for names in a file Android does not have; asked to go through here, Android does
 * the looking up. With full access to anywhere, as the shell can go there too, and otherwise only to
 * [HOSTS], so that it is a way to those services and not a way out.
 */
class ZukuLinkServer(
    private val port: Int,
    private val accepts: (String) -> Boolean,
    private val answer: suspend (String) -> String?,
    private val anywhere: () -> Boolean = { false }
) {
    private var socket: ServerSocket? = null
    private val slots = Semaphore(MAX_CONNECTIONS)

    val boundPort: Int get() = socket?.localPort ?: 0

    fun start() {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 16)
        socket = server
        thread(name = "zuku-link", isDaemon = true) {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                if (!slots.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                thread(name = "zuku-link-client", isDaemon = true) {
                    try {
                        client.use(::serve)
                    } catch (e: Exception) {
                        Diag.debug(TAG, "connection ended: ${e.message}")
                    } finally {
                        slots.release()
                    }
                }
            }
        }
    }

    fun stop() {
        runCatching { socket?.close() }
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>)

    private fun serve(client: Socket) {
        client.soTimeout = IDLE_MS
        client.tcpNoDelay = true
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()
        while (true) {
            val request = read(input) ?: return
            if (request.method == "CONNECT") return pass(client, input, output, request)

            val host = request.headers["host"].orEmpty().substringBeforeLast(':')
            val given = request.headers["authorization"].orEmpty().removePrefix("Bearer ").trim()
            when {
                host != "127.0.0.1" && host != "localhost" -> return reply(output, 403, "Forbidden")
                "origin" in request.headers -> return reply(output, 403, "Forbidden")
                !accepts(given) -> return reply(output, 401, "Unauthorized")
                request.path.substringBefore('?') != "/mcp" -> return reply(output, 404, "Not Found")
                // There is nothing to listen to and no session to end, and both are allowed to say so.
                request.method != "POST" -> reply(output, 405, "Method Not Allowed", keep = true)
                else -> {
                    val body = body(input, request) ?: return reply(output, 413, "Content Too Large")
                    val text = runBlocking { answer(body) }
                    if (text == null) reply(output, 202, "Accepted", keep = true)
                    else reply(output, 200, "OK", text, keep = true)
                }
            }
            if (request.headers["connection"].equals("close", ignoreCase = true)) return
        }
    }

    private fun read(input: InputStream): Request? {
        val first = line(input)?.takeIf { it.isNotEmpty() } ?: return null
        val parts = first.split(' ')
        if (parts.size != 3) return null
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = line(input) ?: return null
            if (line.isEmpty()) break
            if (headers.size >= 100) return null
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
        }
        return Request(parts[0], parts[1], headers)
    }

    private fun line(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) return null
            if (next == '\n'.code) return bytes.toString("ISO-8859-1").trimEnd('\r')
            if (bytes.size() >= MAX_LINE) throw IOException("line too long")
            bytes.write(next)
        }
    }

    private fun body(input: InputStream, request: Request): String? {
        val bytes = ByteArrayOutputStream()
        fun take(count: Int) {
            val buffer = ByteArray(8192)
            var left = count
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(left, buffer.size))
                if (read < 0) throw IOException("ended early")
                bytes.write(buffer, 0, read)
                left -= read
            }
        }
        if (request.headers["transfer-encoding"].equals("chunked", ignoreCase = true)) {
            while (true) {
                val size = line(input)?.substringBefore(';')?.trim()?.toIntOrNull(16) ?: throw IOException("bad chunk")
                if (size < 0 || bytes.size() + size > MAX_BODY) return null
                take(size)
                line(input)
                if (size == 0) break
            }
        } else {
            val size = request.headers["content-length"]?.toIntOrNull() ?: 0
            if (size < 0 || size > MAX_BODY) return null
            take(size)
        }
        return bytes.toString("UTF-8")
    }

    private fun reply(output: OutputStream, code: Int, reason: String, body: String = "", keep: Boolean = false) {
        val bytes = body.toByteArray()
        val head = "HTTP/1.1 $code $reason\r\n" +
            (if (bytes.isNotEmpty()) "Content-Type: application/json\r\n" else "") +
            "Content-Length: ${bytes.size}\r\nConnection: ${if (keep) "keep-alive" else "close"}\r\n\r\n"
        output.write(head.toByteArray() + bytes)
        output.flush()
    }

    // ---- passing on

    private fun pass(client: Socket, input: InputStream, output: OutputStream, request: Request) {
        val given = runCatching {
            String(Base64.decode(request.headers["proxy-authorization"].orEmpty().removePrefix("Basic ").trim(), Base64.DEFAULT))
        }.getOrDefault("").substringAfter(':')
        if (!accepts(given)) return reply(output, 407, "Proxy Authentication Required")
        val (host, port) = target(request.path, anywhere()) ?: run {
            Diag.info(TAG, "did not pass on a connection to ${request.path}")
            return reply(output, 403, "Forbidden")
        }
        val remote = Socket()
        remote.use {
            try {
                remote.connect(InetSocketAddress(host, port), 20_000)
            } catch (e: IOException) {
                return reply(output, 502, "Bad Gateway")
            }
            output.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
            output.flush()
            client.soTimeout = 0
            val up = thread(name = "zuku-pass", isDaemon = true) {
                runCatching { input.copyTo(remote.getOutputStream()) }
                runCatching { remote.shutdownOutput() }
            }
            runCatching { remote.getInputStream().copyTo(output) }
            runCatching { client.close() }
            up.join(1000)
        }
    }

    companion object {
        private const val TAG = "ZukuLink"
        private const val MAX_CONNECTIONS = 48
        private const val MAX_LINE = 16 * 1024
        private const val MAX_BODY = 1024 * 1024
        private const val IDLE_MS = 5 * 60 * 1000

        private val HOSTS = listOf(
            "anthropic.com", "claude.ai", "claude.com",
            "openai.com", "chatgpt.com",
            "google.com", "googleapis.com", "antigravity.google"
        )

        /** Where a connection asked for as `host:port` goes, or null when it goes nowhere. */
        internal fun target(asked: String, anywhere: Boolean): Pair<String, Int>? {
            val host = asked.substringBeforeLast(':').lowercase().removeSurrounding("[", "]")
            val port = asked.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return (host to port).takeIf { host.isNotEmpty() && (anywhere || port == 443 && allowed(host)) }
        }

        internal fun allowed(host: String): Boolean = HOSTS.any { host == it || host.endsWith(".$it") }

        /** The same time for a wrong token whatever is wrong with it. */
        internal fun same(a: String, b: String): Boolean =
            b.isNotEmpty() && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    }
}

/** The one server there is, open while something needs it. */
object ZukuLink {

    const val PORT = 8765

    /** Known only to the AI programs this app starts, and new with every process. */
    val ownToken: String = ZukuAccess.randomToken()

    private val mcp by lazy { ZukuMcp(ZukuTools.all, ZukuGuide.SHORT) }
    private var server: ZukuLinkServer? = null
    private val users = mutableSetOf<String>()

    val port: Int get() = synchronized(users) { server?.boundPort ?: 0 }
    val url: String get() = "http://127.0.0.1:${port.takeIf { it > 0 } ?: PORT}/mcp"

    /** Opens the door for [who], and says whether it is open. */
    fun open(context: Context, who: String): Boolean = synchronized(users) {
        users += who
        if (server == null) {
            val accepts: (String) -> Boolean = { given ->
                ZukuLinkServer.same(given, ownToken) || (ZukuAccess.linkOn && ZukuLinkServer.same(given, ZukuAccess.token))
            }
            // The usual port, so that a program on a computer keeps working. Any other if it is taken.
            server = listOf(PORT, 0).firstNotNullOfOrNull { port ->
                runCatching { ZukuLinkServer(port, accepts, mcp::handle) { ZukuAccess.full }.also { it.start() } }
                    .onFailure { Diag.warn("ZukuLink", "could not open port $port", it) }.getOrNull()
            }
        }
        ZukuLinkService.refresh(context, server != null)
        server != null
    }

    fun close(context: Context, who: String) = synchronized(users) {
        users -= who
        if (users.isEmpty()) {
            server?.stop()
            server = null
            ZukuLinkService.refresh(context, false)
        }
    }

    fun setLink(context: Context, on: Boolean) {
        ZukuAccess.linkOn = on
        if (on) open(context, "link") else close(context, "link")
    }
}

/** Keeps the process alive while an AI is connected, and says so where it can be seen and stopped. */
class ZukuLinkService : Service() {

    companion object {
        private const val CHANNEL = "zuku_link"
        private const val NOTIFICATION_ID = 1463
        private const val ACTION_STOP = "stop"

        @Volatile
        private var running: ZukuLinkService? = null

        @Volatile
        private var wanted = false

        fun refresh(context: Context, needed: Boolean) {
            val intent = Intent(context, ZukuLinkService::class.java)
            wanted = needed
            if (needed) {
                runCatching { ContextCompat.startForegroundService(context, intent) }
                    .onFailure { Diag.warn("ZukuLink", "could not start the service", it) }
            } else {
                // One that was asked for and has not shown its notification yet may not be stopped:
                // Android ends the whole app for that. It looks at [wanted] once it has.
                running?.stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ZukuAccess.stopAll()
            ZukuChat.stop()
            ZukuLink.setLink(this, false)
        }
        getSystemService(NotificationManager::class.java)
            .createChannelCompat(CHANNEL, getString(R.string.zuku_link_channel), NotificationManager.IMPORTANCE_LOW, showBadge = false)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_zuku)
            .setContentTitle(getString(R.string.zuku_link_running))
            .setContentText(getString(if (ZukuAccess.full) R.string.zuku_link_running_full else R.string.zuku_link_running_ask))
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .addAction(
                0, getString(R.string.zuku_stop),
                PendingIntent.getService(
                    this, 1, Intent(this, ZukuLinkService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .setSilent(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        running = this
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = null
        super.onDestroy()
    }
}

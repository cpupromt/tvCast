package ru.tvcast

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Фото или видео, выбранное на телефоне. */
data class MediaItem(
    val id: Int,
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long,
) {
    val isVideo get() = mime.startsWith("video")
    val extension: String
        get() = name.substringAfterLast('.', "").lowercase().ifEmpty {
            when {
                mime.contains("jpeg") -> "jpg"
                mime.contains("png") -> "png"
                mime.contains("mp4") -> "mp4"
                else -> "bin"
            }
        }
}

/**
 * Маленький HTTP‑сервер на телефоне: телевизор сам скачивает с него файл.
 * Поддерживает Range‑запросы, чтобы на ТВ работала перемотка видео.
 */
class MediaServer(context: Context) {

    private val resolver = context.applicationContext.contentResolver
    private val items = ConcurrentHashMap<Int, MediaItem>()
    private val pool = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null

    val port: Int get() = server?.localPort ?: 0

    @Synchronized
    fun start() {
        if (server != null) return
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(PREFERRED_PORT).takeIf { isFree(PREFERRED_PORT) } ?: InetSocketAddress(0))
        server = s
        pool.execute {
            while (!s.isClosed) {
                try {
                    val client = s.accept()
                    pool.execute { handle(client) }
                } catch (_: SocketException) {
                    break
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    fun register(item: MediaItem) { items[item.id] = item }

    /** Адрес файла, по которому его заберёт телевизор. */
    fun urlFor(item: MediaItem, tvHost: String): String {
        val ip = localIpTowards(tvHost)
        return "http://$ip:$port/m/${item.id}.${item.extension}"
    }

    private fun handle(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            val input = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            val requestLine = readLine(input) ?: return
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1]
            val id = Regex("^/m/(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull()
            val item = id?.let { items[it] }
            if (item == null || (method != "GET" && method != "HEAD")) {
                writeHead(out, "404 Not Found", mapOf("Content-Length" to "0"))
                return
            }
            try {
                serve(item, method, headers["range"], out)
            } catch (_: SocketException) {
                // ТВ закрыл соединение (перемотка, стоп) — это нормально
            }
        }
    }

    private fun serve(item: MediaItem, method: String, range: String?, out: OutputStream) {
        val total = item.size
        var start = 0L
        var end = total - 1
        var partial = false
        if (range != null && total > 0) {
            val m = Regex("bytes=(\\d*)-(\\d*)").find(range)
            if (m != null) {
                val a = m.groupValues[1]
                val b = m.groupValues[2]
                if (a.isNotEmpty()) {
                    start = a.toLong()
                    if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1)
                } else if (b.isNotEmpty()) {
                    start = maxOf(0, total - b.toLong())
                }
                partial = true
            }
        }
        if (total > 0 && start >= total) {
            writeHead(out, "416 Range Not Satisfiable", mapOf("Content-Range" to "bytes */$total", "Content-Length" to "0"))
            return
        }

        val headers = linkedMapOf(
            "Content-Type" to item.mime,
            "Accept-Ranges" to "bytes",
            "Connection" to "close",
            "transferMode.dlna.org" to if (item.isVideo) "Streaming" else "Interactive",
            "contentFeatures.dlna.org" to if (item.isVideo)
                "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
            else "DLNA.ORG_FLAGS=00900000000000000000000000000000",
        )
        val length = if (total > 0) end - start + 1 else -1
        if (length >= 0) headers["Content-Length"] = length.toString()
        if (partial && total > 0) headers["Content-Range"] = "bytes $start-$end/$total"
        writeHead(out, if (partial && total > 0) "206 Partial Content" else "200 OK", headers)
        if (method == "HEAD") return

        openAt(item.uri, start).use { stream ->
            val buf = ByteArray(64 * 1024)
            var left = if (length >= 0) length else Long.MAX_VALUE
            while (left > 0) {
                val n = stream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n
            }
            out.flush()
        }
    }

    private fun openAt(uri: Uri, offset: Long): InputStream {
        val pfd = resolver.openFileDescriptor(uri, "r")
        if (pfd != null) {
            val fis = FileInputStream(pfd.fileDescriptor)
            val ok = runCatching { fis.channel.position(offset) }.isSuccess
            if (ok) return object : InputStream() {
                override fun read() = fis.read()
                override fun read(b: ByteArray, off: Int, len: Int) = fis.read(b, off, len)
                override fun close() { fis.close(); pfd.close() }
            }
            fis.close(); pfd.close()
        }
        val s = resolver.openInputStream(uri) ?: error("Не удалось открыть файл")
        var skipped = 0L
        while (skipped < offset) {
            val k = s.skip(offset - skipped)
            if (k <= 0) break
            skipped += k
        }
        return s
    }

    private fun writeHead(out: OutputStream, status: String, headers: Map<String, String>) {
        val sb = StringBuilder("HTTP/1.1 $status\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Server: TvCast/1.0 UPnP/1.0 DLNADOC/1.50\r\n\r\n")
        out.write(sb.toString().toByteArray())
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return sb.toString()
        }
    }

    companion object {
        private const val PREFERRED_PORT = 8765

        private fun isFree(port: Int) = runCatching { ServerSocket(port).close() }.isSuccess

        /** IP телефона в той же сети, что и телевизор. */
        fun localIpTowards(host: String): String =
            DatagramSocket().use { s ->
                s.connect(InetSocketAddress(host, 1900))
                s.localAddress.hostAddress ?: "0.0.0.0"
            }
    }
}

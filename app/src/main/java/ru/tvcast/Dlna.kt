package ru.tvcast

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL

/** Телевизор (DLNA MediaRenderer), найденный в сети. */
data class TvDevice(
    val name: String,
    val host: String,
    val avTransportUrl: String,
    val renderingControlUrl: String?,
) {
    override fun toString() = name
}

/** Поиск телевизоров (SSDP) и управление воспроизведением (UPnP AVTransport). */
object Dlna {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private val SEARCH_TARGETS = listOf(
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        "urn:schemas-upnp-org:service:AVTransport:1",
    )

    /** Ищет телевизоры в текущей Wi‑Fi сети. Блокирующий вызов (~4 с). */
    fun discover(context: Context, timeoutMs: Int = 4000): List<TvDevice> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("tvcast-ssdp").apply { setReferenceCounted(false); acquire() }
        val locations = linkedSetOf<String>()
        try {
            DatagramSocket(null as java.net.SocketAddress?).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(0))
                socket.soTimeout = 500
                val group = InetAddress.getByName(SSDP_ADDR)
                repeat(2) {
                    for (st in SEARCH_TARGETS) {
                        val msg = "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: $SSDP_ADDR:$SSDP_PORT\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\n" +
                            "ST: $st\r\n\r\n"
                        val bytes = msg.toByteArray()
                        socket.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT))
                    }
                }
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length)
                        text.lineSequence()
                            .firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()
                            ?.let { locations += it }
                    } catch (_: SocketTimeoutException) {
                    }
                }
            }
        } finally {
            lock.release()
        }

        val devices = mutableListOf<TvDevice>()
        for (loc in locations) {
            runCatching { parseDescription(loc) }.getOrNull()?.let { d ->
                if (devices.none { it.avTransportUrl == d.avTransportUrl }) devices += d
            }
        }
        return devices
    }

    private fun parseDescription(location: String): TvDevice? {
        val conn = (URL(location).openConnection() as HttpURLConnection).apply {
            connectTimeout = 3000; readTimeout = 3000
        }
        val xml = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        conn.disconnect()

        val parser = Xml.newPullParser()
        parser.setInput(xml.reader())
        var friendlyName: String? = null
        var urlBase: String? = null
        var avt: String? = null
        var rc: String? = null
        var curServiceType: String? = null
        var curControl: String? = null
        var tag: String? = null

        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name
                    if (tag == "service") { curServiceType = null; curControl = null }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text.trim()
                    if (t.isNotEmpty()) when (tag) {
                        "friendlyName" -> if (friendlyName == null) friendlyName = t
                        "URLBase" -> urlBase = t
                        "serviceType" -> curServiceType = t
                        "controlURL" -> curControl = t
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "service") {
                        val st = curServiceType ?: ""
                        if (st.contains("AVTransport") && avt == null) avt = curControl
                        if (st.contains("RenderingControl") && rc == null) rc = curControl
                    }
                    tag = null
                }
            }
            ev = parser.next()
        }
        val control = avt ?: return null
        val base = URL(urlBase ?: location)
        return TvDevice(
            name = friendlyName ?: base.host,
            host = base.host,
            avTransportUrl = URL(base, control).toString(),
            renderingControlUrl = rc?.let { URL(base, it).toString() },
        )
    }

    // ---------- Управление воспроизведением ----------

    fun play(device: TvDevice, mediaUrl: String, title: String, mime: String, size: Long) {
        // Некоторые ТВ не принимают новый файл, пока играет старый
        runCatching { avTransport(device, "Stop", "") }
        val meta = didl(mediaUrl, title, mime, size)
        avTransport(
            device, "SetAVTransportURI",
            "<CurrentURI>${esc(mediaUrl)}</CurrentURI>" +
                "<CurrentURIMetaData>${esc(meta)}</CurrentURIMetaData>"
        )
        // Для фото часть ТВ показывает картинку сразу и отвечает на Play ошибкой — это нормально
        val playResult = runCatching { avTransport(device, "Play", "<Speed>1</Speed>") }
        if (playResult.isFailure && mime.startsWith("video")) {
            Thread.sleep(700)
            avTransport(device, "Play", "<Speed>1</Speed>")
        }
    }

    fun pause(device: TvDevice) = avTransport(device, "Pause", "")
    fun resume(device: TvDevice) = avTransport(device, "Play", "<Speed>1</Speed>")
    fun stop(device: TvDevice) = avTransport(device, "Stop", "")

    fun setVolume(device: TvDevice, volume: Int) {
        val url = device.renderingControlUrl ?: return
        soap(
            url, "urn:schemas-upnp-org:service:RenderingControl:1", "SetVolume",
            "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$volume</DesiredVolume>"
        )
    }

    fun getVolume(device: TvDevice): Int? {
        val url = device.renderingControlUrl ?: return null
        val resp = soap(
            url, "urn:schemas-upnp-org:service:RenderingControl:1", "GetVolume",
            "<InstanceID>0</InstanceID><Channel>Master</Channel>"
        )
        return Regex("<CurrentVolume>(\\d+)</CurrentVolume>").find(resp)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun avTransport(device: TvDevice, action: String, args: String) =
        soap(
            device.avTransportUrl, "urn:schemas-upnp-org:service:AVTransport:1", action,
            "<InstanceID>0</InstanceID>$args"
        )

    private fun soap(url: String, service: String, action: String, args: String): String {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$service">$args</u:$action></s:Body></s:Envelope>"""
        val bytes = body.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 4000
            readTimeout = 8000
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"$service#$action\"")
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299) {
                val err = Regex("<errorDescription>(.*?)</errorDescription>").find(resp)?.groupValues?.get(1)
                throw IllegalStateException("$action: HTTP $code ${err ?: ""}".trim())
            }
            return resp
        } finally {
            conn.disconnect()
        }
    }

    private fun didl(url: String, title: String, mime: String, size: Long): String {
        val cls = when {
            mime.startsWith("video") -> "object.item.videoItem"
            mime.startsWith("audio") -> "object.item.audioItem.musicTrack"
            else -> "object.item.imageItem.photo"
        }
        val flags = if (mime.startsWith("image"))
            "DLNA.ORG_FLAGS=00900000000000000000000000000000"
        else
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        val sizeAttr = if (size > 0) " size=\"$size\"" else ""
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"1\" parentID=\"0\" restricted=\"1\">" +
            "<dc:title>${esc(title)}</dc:title>" +
            "<upnp:class>$cls</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:$flags\"$sizeAttr>${esc(url)}</res>" +
            "</item></DIDL-Lite>"
    }

    private fun esc(s: String) = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}

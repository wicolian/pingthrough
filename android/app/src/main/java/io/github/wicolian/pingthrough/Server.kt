package io.github.wicolian.pingthrough

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The only code in this app that uses the network, and it only talks to the paired link. See docs/protocol.md. */
object Server {
    class Answer(val status: Int, val body: JSONObject)

    class Message(val app: String, val appId: String, val sender: String, val subtitle: String, val text: String)

    @Throws(IOException::class)
    fun check(link: Link): Answer = call(link, null)

    @Throws(IOException::class)
    fun send(link: Link, message: Message): Answer = call(
        link,
        JSONObject()
            .put("app", message.app)
            .put("app_id", message.appId)
            .put("sender", message.sender.take(200))
            .put("subtitle", message.subtitle.take(200))
            .put("text", message.text.take(8000)),
    )

    /** Authenticator accounts, as the links from their QR codes. The answer names each account and what happened to it. */
    @Throws(IOException::class)
    fun addAccounts(link: Link, uris: List<String>): Answer =
        call(link, JSONObject().put("uris", JSONArray(uris)), "/accounts", 64 * 1024)

    /** What the server has for this phone, see docs/phone-api.md. An older server answers 404. */
    @Throws(IOException::class)
    fun get(link: Link, path: String): Answer = call(link, null, path, 8 * 1024 * 1024)

    @Throws(IOException::class)
    fun post(link: Link, path: String, body: JSONObject): Answer = call(link, body, path)

    /** Stays open and gives each line as it comes, until [take] says no or the server is silent for too long. */
    @Throws(IOException::class)
    fun listen(link: Link, path: String, take: (JSONObject?) -> Boolean) {
        val connection = open(link, path)
        connection.readTimeout = 50_000 // the server says something every 15 seconds
        try {
            if (connection.responseCode != 200) throw IOException("status")
            val input = connection.inputStream.buffered()
            val line = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) return
                if (next != '\n'.code) {
                    if (line.size() > 512 * 1024) throw IOException("line")
                    line.write(next)
                    continue
                }
                val event = runCatching { JSONObject(line.toString("UTF-8")) }.getOrNull()
                line.reset()
                if (!take(event)) return
            }
        } finally {
            connection.disconnect()
        }
    }

    /** A file that came with a message. */
    @Throws(IOException::class)
    fun download(link: Link, id: String, to: OutputStream) {
        val connection = open(link, "/file/" + URLEncoder.encode(id, "UTF-8"))
        try {
            if (connection.responseCode != 200) throw IOException("status")
            connection.inputStream.use { it.copyTo(to) }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(link: Link, path: String) = (URL(link.url + path).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false // a redirect would leave the paired host
        connectTimeout = 10_000
        readTimeout = 10_000
        useCaches = false
        setRequestProperty("User-Agent", "pingthrough-android/${BuildConfig.VERSION_NAME}")
    }

    private fun call(link: Link, body: JSONObject?, path: String = "", limit: Int = 4096): Answer {
        val connection = open(link, path)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val text = stream?.use { input ->
                val all = ByteArrayOutputStream()
                val buffer = ByteArray(minOf(limit, 16 * 1024))
                while (all.size() < limit) {
                    val read = input.read(buffer, 0, minOf(buffer.size, limit - all.size()))
                    if (read < 0) break
                    all.write(buffer, 0, read)
                }
                all.toString("UTF-8")
            }.orEmpty()
            return Answer(status, runCatching { JSONObject(text) }.getOrElse { JSONObject() })
        } finally {
            connection.disconnect()
        }
    }
}

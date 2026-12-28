package io.github.wicolian.pingthrough

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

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

    private fun call(link: Link, body: JSONObject?, path: String = "", limit: Int = 4096): Answer {
        val connection = URL(link.url + path).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false // a redirect would leave the paired host
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "pingthrough-android/${BuildConfig.VERSION_NAME}")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val text = stream?.use { input ->
                val buffer = ByteArray(limit)
                var size = 0
                while (size < buffer.size) {
                    val read = input.read(buffer, size, buffer.size - size)
                    if (read < 0) break
                    size += read
                }
                String(buffer, 0, size)
            }.orEmpty()
            return Answer(status, runCatching { JSONObject(text) }.getOrElse { JSONObject() })
        } finally {
            connection.disconnect()
        }
    }
}

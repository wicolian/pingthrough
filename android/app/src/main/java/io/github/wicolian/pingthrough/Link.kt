package io.github.wicolian.pingthrough

import java.net.URI
import java.net.URLDecoder

/** The secret address of the person's own server: https://HOST[:PORT]/p/TOKEN. Only [host] is ever shown. */
class Link private constructor(val url: String, val host: String) {
    companion object {
        private val PATH = Regex("/p/[A-Za-z0-9_-]{43}")

        /**
         * Reads a pasted https link or a pingthrough://pair?url=... link. Null if it is anything else.
         * [allowHttp] is true only in the debug build, for the emulator test.
         */
        fun parse(text: String, allowHttp: Boolean = false): Link? = try {
            val given = text.trim()
            val prefix = "pingthrough://pair?url="
            val uri = URI(if (given.startsWith(prefix, true)) URLDecoder.decode(given.substring(prefix.length), "UTF-8") else given)
            val scheme = uri.scheme?.lowercase()
            val good = (scheme == "https" || (allowHttp && scheme == "http")) &&
                !uri.host.isNullOrEmpty() &&
                uri.rawUserInfo == null && // https://github.com@evil.example shows a name that is not the host
                uri.rawQuery == null && uri.rawFragment == null &&
                PATH.matches(uri.rawPath.orEmpty())
            if (!good) null else {
                val host = uri.host.lowercase() + if (uri.port == -1) "" else ":${uri.port}"
                Link("$scheme://$host${uri.rawPath}", host)
            }
        } catch (e: Exception) { // URISyntaxException, or a bad % escape
            null
        }
    }
}

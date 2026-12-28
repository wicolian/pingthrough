package io.github.wicolian.pingthrough

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * What one QR code of an authenticator app holds: a single account, or a Google Authenticator export with several.
 * Plain Kotlin, no Android. [uri] is what goes to the server. It holds secrets, so it is never logged, stored or shown.
 */
class Authenticator private constructor(
    /** Null if every account in it stays on the phone. */
    val uri: String?,
    /** Names of the accounts in [uri]. */
    val names: List<String>,
    /** Names of accounts that are about money or identity. They are taken out of [uri]. */
    val held: List<String>,
    /** An export can be several codes: this is number [index] (from 0) of [size]. [batch] is the same in all of them. */
    val batch: Long, val index: Int, val size: Int,
) {
    companion object {
        /** Null if this is not from an authenticator app. */
        fun read(text: String): Authenticator? = try {
            val uri = text.trim()
            when {
                uri.startsWith("otpauth://", true) -> single(uri)
                uri.startsWith("otpauth-migration://", true) -> export(uri)
                else -> null
            }
        } catch (e: Exception) { // a bad escape, bad base64, or a message that is cut short
            null
        }

        private fun single(text: String): Authenticator? {
            val uri = URI(text.replace(" ", "%20"))
            val query = uri.rawQuery.orEmpty().split('&').associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
            if (query["secret"].isNullOrBlank()) return null
            val label = decode(uri.rawPath.orEmpty().trimStart('/'))
            val name = title(query["issuer"] ?: label.substringBeforeLast(':', ""), label.substringAfterLast(':'))
            val held = Filter.isPrivate(name)
            return Authenticator(text.takeUnless { held }, listOf(name).filterNot { held }, listOfNotNull(name.takeIf { held }), 0, 0, 1)
        }

        /** The export is a protobuf message: field 1 is an account (again and again), 3 the size, 4 the index, 5 the batch. */
        private fun export(text: String): Authenticator? {
            val data = Regex("[?&]data=([^&]+)").find(text)?.groupValues?.get(1) ?: return null
            // A plus sign means itself here, not a space.
            val plain = decode(data.replace("+", "%2B")).trimEnd('=')
            val bytes = Base64.getDecoder().decode(plain)
            val held = ArrayList<String>()
            val names = ArrayList<String>()
            var rest = ByteArray(0)
            var accounts = 0
            val numbers = HashMap<Int, Long>()
            for (field in fields(bytes)) {
                if (field.number == 1 && field.value != null) {
                    accounts++
                    val parts = fields(field.value).associateBy { it.number }
                    val word = { number: Int -> parts[number]?.value?.toString(Charsets.UTF_8).orEmpty().trim() }
                    val name = title(word(3), word(2))
                    if (Filter.isPrivate(name)) {
                        held += name
                        continue
                    }
                    names += name
                } else if (field.value == null) {
                    numbers[field.number] = field.amount
                }
                rest += bytes.copyOfRange(field.start, field.end)
            }
            if (accounts == 0) return null
            val uri = "otpauth-migration://offline?data=" + URLEncoder.encode(Base64.getEncoder().encodeToString(rest), "UTF-8")
            val size = (numbers[3] ?: 1).coerceIn(1, 100).toInt()
            return Authenticator(uri.takeIf { names.isNotEmpty() }, names, held, numbers[5] ?: 0, (numbers[4] ?: 0).coerceIn(0, size - 1L).toInt(), size)
        }

        /** The same name as the server makes, see title() in pingthrough.py. */
        private fun title(issuer: String, name: String) = issuer.trim().let { from ->
            if (from.isNotEmpty() && !name.trim().startsWith(from)) "$from: ${name.trim()}" else name.trim()
        }

        private fun decode(text: String) = URLDecoder.decode(text, "UTF-8")

        /** [value] is set for text and messages, [amount] for numbers. */
        private class Field(val number: Int, val value: ByteArray?, val amount: Long, val start: Int, val end: Int)

        private fun fields(data: ByteArray): List<Field> {
            val found = ArrayList<Field>()
            var at = 0
            fun number(): Long {
                var result = 0L
                var shift = 0
                while (true) {
                    val byte = data[at++].toInt()
                    result = result or ((byte and 127).toLong() shl shift)
                    if (byte >= 0) return result
                    shift += 7
                    require(shift < 64)
                }
            }
            while (at < data.size) {
                val start = at
                val key = number()
                when ((key and 7).toInt()) {
                    0 -> number().let { found += Field((key shr 3).toInt(), null, it, start, at) }
                    2 -> {
                        val size = number()
                        require(size in 0..(data.size - at)) { "cut short" }
                        val value = data.copyOfRange(at, at + size.toInt())
                        at += size.toInt()
                        found += Field((key shr 3).toInt(), value, 0, start, at)
                    }
                    else -> throw IllegalArgumentException("not an export")
                }
            }
            return found
        }
    }
}

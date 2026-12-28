package io.github.wicolian.pingthrough

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

class AuthenticatorTest {
    private fun text(field: Int, value: ByteArray) = byteArrayOf((field shl 3 or 2).toByte(), value.size.toByte()) + value
    private fun number(field: Int, value: Int) = byteArrayOf((field shl 3).toByte(), value.toByte())
    private fun account(issuer: String, secret: String) =
        text(1, text(1, secret.toByteArray()) + text(2, "sam".toByteArray()) + text(3, issuer.toByteArray()) + number(6, 2))
    private fun export(message: ByteArray) =
        "otpauth-migration://offline?data=" + URLEncoder.encode(Base64.getEncoder().encodeToString(message), "UTF-8")
    private fun sent(code: Authenticator?) = code?.uri?.let {
        String(Base64.getDecoder().decode(URLDecoder.decode(it.substringAfter("data="), "UTF-8")), Charsets.ISO_8859_1)
    }

    @Test fun aBankAccountNeverLeavesThePhone() {
        val code = Authenticator.read(export(account("GitHub", "first-secret") + account("Example Bank", "bank-secret") + account("Figma", "last-secret")))
        assertEquals(listOf("Example Bank: sam"), code?.held)
        assertFalse(sent(code)!!.contains("bank-secret"))
        assertTrue("the others go, with their secrets", listOf("first-secret", "last-secret").all { it in sent(code)!! })

        assertNull("nothing is left to send", Authenticator.read(export(account("Example Bank", "bank-secret")))?.uri)
        val single = Authenticator.read("otpauth://totp/Example%20Bank:sam?secret=JBSWY3DPEHPK3PXP&issuer=Example%20Bank")
        assertNull(single?.uri)
        assertEquals(listOf("Example Bank: sam"), single?.held)
    }

    @Test fun anExportCanBeSeveralCodes() {
        val second = Authenticator.read(export(account("GitHub", "secret") + number(2, 1) + number(3, 3) + number(4, 1) + number(5, 77)))
        assertEquals(listOf<Any?>(3, 1, 77L), listOf(second?.size, second?.index, second?.batch))
        val alone = Authenticator.read("otpauth://totp/GitHub:sam?secret=JBSWY3DPEHPK3PXP")
        assertEquals(listOf<Any?>(1, 0), listOf(alone?.size, alone?.index))
    }

    @Test fun refusesWhatIsNotFromAnAuthenticator() {
        val whole = export(account("GitHub", "secret"))
        val cut = export(account("GitHub", "secret").dropLast(3).toByteArray())
        val bad = listOf(
            "", "https://example.com", "otpauth://totp/GitHub:sam", "otpauth-migration://offline",
            "otpauth-migration://offline?data=%zz", "otpauth-migration://offline?data=!!!!", cut, export(number(3, 1)),
        )
        for (text in bad) assertNull(text, Authenticator.read(text))
        assertTrue(Authenticator.read(whole)?.uri != null)
    }
}

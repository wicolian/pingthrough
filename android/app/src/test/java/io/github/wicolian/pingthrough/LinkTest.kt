package io.github.wicolian.pingthrough

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LinkTest {
    private val token = "A".repeat(43)

    @Test fun readsPastedAndPairLinks() {
        assertEquals("box.example.com", Link.parse(" https://box.example.com/p/$token\n")?.host)
        val pair = Link.parse("pingthrough://pair?url=https%3A%2F%2Fbox.example.com%3A8443%2Fp%2F$token")
        assertEquals("box.example.com:8443", pair?.host)
        assertEquals("https://box.example.com:8443/p/$token", pair?.url)
    }

    /** The server prints this one as a QR code. */
    @Test fun readsTheLinkOfTheSetupPage() {
        assertEquals("https://box.example.com/p/$token", Link.parse("https://box.example.com/setup#$token")?.url)
        assertNull(Link.parse("https://github.com@evil.example/setup#$token"))
        assertNull(Link.parse("https://box.example.com/setup#short"))
    }

    @Test fun refusesEverythingElse() {
        val bad = listOf(
            "", "hello", "https://box.example.com/", "https://box.example.com/p/short",
            "https://github.com@evil.example/p/$token",
            "https://box.example.com/p/$token?next=evil", "https://box.example.com/x/../p/$token",
            "ftp://box.example.com/p/$token", "pingthrough://pair?url=%zz", "pingthrough://pair",
            "http://box.example.com/p/$token", "pingthrough://pair?url=http%3A%2F%2Fbox.example.com%2Fp%2F$token",
        )
        for (text in bad) assertNull(text, Link.parse(text))
        assertNotNull("the debug build may use http", Link.parse("http://10.0.2.2:8080/p/$token", allowHttp = true))
    }
}

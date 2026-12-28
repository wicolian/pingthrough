package io.github.wicolian.pingthrough

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test

class InboxTest {
    private fun message(id: String, priority: Int = 3, sequence: String = "", event: String = "message", receipt: Receipt? = null) =
        Message(id, event, 1000L + id.length, "build", "", id, priority, sequence = sequence, receipt = receipt)

    @Test fun nightIsNightOnThisPhone() {
        val india = nightInUtc(330)
        assertEquals("16:30" to "01:30", clock(india.first) to clock(india.second))
        val newYork = nightInUtc(-300)
        assertEquals("03:00" to "12:00", clock(newYork.first) to clock(newYork.second))
        fun quietAt(utc: String, night: Pair<Int, Int>) = Topic("build", false, night).isQuiet(minuteOf(utc)!!)
        // 23:30 and 6:59 in India are night, 7:00 and 21:59 are not.
        assertEquals(listOf(true, true, false, false), listOf("18:00", "01:29", "01:30", "16:29").map { quietAt(it, india) })
        assertEquals(listOf(true, false), listOf("11:59", "12:00").map { quietAt(it, newYork) })
    }

    @Test fun onlyWhatIsUrgentRingsAtNight() {
        val asleep = Topic("build", false, nightInUtc(0))
        val night = minuteOf("23:00")!!
        assertEquals(
            listOf(Alert.NONE, Alert.SILENT, Alert.SILENT, Alert.SOUND, Alert.ALARM),
            (1..5).map { alertFor(message("a", it), asleep, night) },
        )
        assertEquals(Alert.SOUND, alertFor(message("a"), asleep, minuteOf("12:00")!!))
        for (priority in 1..5) assertEquals(Alert.NONE, alertFor(message("a", priority), Topic("build", true, null), night))
    }

    @Test fun aLaterMessageReplacesOrRemovesAnEarlierOne() {
        val inbox = Inbox()
        fun ids() = inbox.messages.map { it.id }
        assertTrue(inbox.take(message("a", sequence = "job")))
        assertFalse("the stream repeats it after a gap", inbox.take(message("a", sequence = "job")))
        inbox.take(message("bb"))
        assertTrue(inbox.take(message("ccc", sequence = "job")))
        assertEquals(listOf("bb", "ccc"), ids())
        inbox.take(message("x", sequence = "job", event = "clear"))
        assertEquals(listOf(false, true), inbox.messages.map { it.read })
        inbox.take(message("y", sequence = "job", event = "delete"))
        assertEquals(listOf("bb"), ids())
        val alarm = message("alarm", 5, receipt = Receipt("r"))
        assertTrue(inbox.take(alarm))
        assertTrue("an alarm that nobody took rings again", inbox.take(alarm))
        inbox.markRead("alarm")
        assertFalse("and is over when it is taken", inbox.take(alarm))
    }

    @Test fun anAlarmThatSomebodyTookIsQuietEverywhere() {
        fun sent(receipt: String) = Message.of(JSONObject(
            """{"id":"a","event":"message","time":1000,"topic":"shop","message":"Down","priority":5,"read":false,"receipt":$receipt}""",
        ))!!
        val open = """{"id":"r","acknowledged":false,"expired":false,"by":""}"""
        val ends = listOf("""{"id":"r","acknowledged":true,"expired":false,"by":"Priya"}""", """{"id":"r","acknowledged":false,"expired":true,"by":""}""")
        for (end in ends) {
            val inbox = Inbox()
            assertTrue(inbox.take(sent(open)))
            assertTrue(inbox.messages.single().isAlarm(1010))
            assertFalse("no ring for $end", inbox.take(sent(end)))
            assertFalse(inbox.messages.single().isAlarm(1010))
            assertFalse("an answer that was late does not open it again", inbox.take(sent(open)))
            assertFalse(inbox.messages.single().isAlarm(1010))
        }
    }

    @Test fun aLinkInAMessageStaysOutOfTheHomeNetwork() {
        assertEquals("https://example.com/a?b=1", publicLink("https://example.com/a?b=1"))
        val bad = listOf(
            "http://example.com", "https://192.168.1.1/admin", "https://2130706433/", "https://[::1]/", "https://localhost/x", "https://router/",
            "https://printer.local/", "https://sam:pass@example.com/", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "",
        )
        for (link in bad) assertNull(link, publicLink(link))
    }
}

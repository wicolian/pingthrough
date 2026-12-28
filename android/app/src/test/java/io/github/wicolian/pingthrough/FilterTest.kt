package io.github.wicolian.pingthrough

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterTest {
    @Test fun findsTheCode() {
        val cases = mapOf(
            "771203 is your GitHub code" to "771203",
            "Your code is 4821" to "4821",
            "G-552910 is your Google verification code." to "552910",
            "Slack confirmation code: ABC-123. Or type 902 117 to sign in" to "902117",
            "Use 884-201 to log in to Example. Call 18005550199 for help" to "884201",
            "Your verification code is a7k2q9" to "a7k2q9",
            "Ref 99887766. Your one-time code: 304958" to "304958",
            "2031 is your login code" to "2031",
            "Tu código es 552118" to "552118",
            "Ihr Bestätigungscode ist 660142" to "660142",
            "您的验证码是482913，请勿泄露" to "482913",
            "Your code is １２３４５６" to "123456",
            "Your Example code is 445566\n\n@example.com #445566" to "445566",
        )
        for ((text, code) in cases) assertEquals(text, code, Filter.findCode(text))
    }

    @Test fun ignoresMessagesWithoutACode() {
        val cases = listOf(
            "Dinner at 1930? I will bring 2 friends",
            "Your parcel 88213377 arrives today",
            "New sign-in from Chrome on 14 May 2026",
            "To verify your account, call 18005550199",
            "Verify here: https://example.com/v/123456",
            "Version 1234.5 of the login page is out",
        )
        for (text in cases) assertEquals(text, null, Filter.findCode(text))
    }

    @Test fun holdsBackMoneyAndIdentity() {
        val cases = listOf(
            "482913 is the OTP for your transaction of Rs. 4,500 at Example",
            "Your HDFC Bank login code is 482913",
            "Use code 482913 to approve $25.00",
            "Code 482913 for 25 € at Example",
            "Code 482913 to confirm 120 EUR",
            "482913 is your Zerodha login code",
            "Your Coinbase verification code is 482913",
            "482913 is your Aadhaar OTP",
            "Login.gov: your one-time code is 482913",
            "HMRC: your access code is 482913",
            "Code 482913 for your card ending 1234",
            "Chase: 482913 is your code",
            "Sparkasse: Ihr Code ist 482913",
            "482913 is your UPI PIN reset code",
            "Your Ｂａｎｋ code is 482913",
            "Your B\u200Bank code is 482913",
            "Your B\u3164ank code is 482913",
            "Your B\uFE0Fank code is 482913",
            "Mercury: 482913 is your code",
            "Your Brex code is 482913",
            "Your PayPal code is 482913",
            "482913 is your passport application code",
        )
        for (text in cases) assertTrue(text, Filter.isPrivate("Messages", "12345", text))
        assertTrue("sender alone", Filter.isPrivate("Messages", "VM-ICICIB", "482913 is your code"))
        assertTrue("app alone", Filter.isPrivate("Example Bank", "Hello", "482913 is your code"))
    }

    @Test fun letsOrdinaryCodesThrough() {
        val cases = listOf(
            "771203 is your GitHub code",
            "G-552910 is your Google verification code.",
            "Your Apple Account code is: 552910. Don't share it with anyone.",
            "Your Discord verification code is 552910",
            "Your Uber code is 5529. Never share this code.",
            "552910 is your Facebook confirmation code",
            "Your OpenAI verification code is 552910",
            "Two cities, one login: 552910 is your code",
        )
        for (text in cases) assertFalse(text, Filter.isPrivate("Messages", "12345", text))
    }
}

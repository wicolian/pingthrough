package io.github.wicolian.pingthrough

import java.text.Normalizer

/**
 * Decides, on the phone, what a message is. Plain Kotlin, no Android, so the tests run anywhere.
 *
 * `\b`, `\w` and `\d` mean different things on Android and on a desktop JVM (one knows Unicode, the other
 * does not), so the patterns spell out their own character sets.
 */
object Filter {
    private const val START = """(?<![\p{L}\p{N}])"""
    private const val END = """(?![\p{L}\p{N}])"""
    private const val CURRENCY = "inr|usd|eur|gbp|aud|cad|nzd|sgd|hkd|chf|jpy|cny|aed|sar|zar|ngn|kes|brl|mxn|sek|nok|dkk|pln|czk|huf|ron|try|idr|php|thb|vnd|myr|krw|pkr|bdt|lkr|npr|rs"

    /**
     * Money or identity. Such a message never leaves the phone. When unsure, hold it back:
     * the person can still type that code.
     */
    private val PRIVATE = Regex(
        listOf(
            // Banks and cards
            """[\p{L}]*(bank|banco|banque|banca)[\p{L}]*""",
            """(debit|credit|visa|mastercard|maestro|rupay|amex|american\s*express|cvv|cvc|m?pin)[\p{L}]*""",
            """cards?\s*(ending|no|num|number|\W{0,4}[0-9x*]{4})""", """(tarjeta|carte\s*(bancaire|bleue)|kreditkarte|girocard)""",
            """(iban|sepa|swift\s*(code|transfer|payment)|sort\s*code|routing\s*number|a/c|acct|overdraft|cheque)""",
            // Moving money
            """(txn|transactions?|payments?|pay(ing|ees?|out|roll)?|paid|transfer(red|s|encia)?|withdraw[\p{L}]*|deposit(s|ed)?)""",
            """(beneficiary|purchase[ds]?|wallet|loans?|emi|mortgage|salary|invoices?|refund(s|ed)?|remittance|insurance)""",
            """(zahlung[\p{L}]*|[\p{L}]*überweisung|virement|paiement|pagos?|pagamento|bonifico|pix)""",
            """(paypal|venmo|zelle|cash\s*app|revolut|monzo|n26|wise|stripe|mercury|brex|klarna|afterpay|clearpay|alipay|m-?pesa|gcash|western\s*union|moneygram)""",
            """(upi|neft|imps|rtgs|paytm[\p{L}]*|phonepe|gpay|(google|apple|samsung|amazon|wechat)\s*pay|razorpay|cred|slice|jupiter)""",
            // Bank names that do not say "bank"
            """(chase|wells\s*fargo|citi|citigroup|capital\s*one|bofa|barclays[\p{L}]*|hsbc|lloyds|natwest|halifax|santander|bbva|sparkasse|ubs|nubank|itau|bradesco)""",
            """(hdfc|icici|sbi|axis|kotak|idfc|indusind|canara|yesb|rbl)[\p{L}]*""",
            // Trading
            """(broker[\p{L}]*|trading|demat|mutual\s*funds?|invest(ing|ments?|or)?|crypto[\p{L}]*|bitcoin|btc|ethereum|seed\s*phrase)""",
            """(coinbase|binance|kraken|metamask|robinhood|fidelity|schwab|vanguard|e\*?trade|groww|zerodha|kite|upstox|cdsl[\p{L}]*|nsdl[\p{L}]*)""",
            // Tax and national identity
            """(tax[\p{L}]*|irs|hmrc|gst|vat|itd|e-?filing|elster|steuer[\p{L}]*|imp[oô]ts)""",
            """(aadhaa?r|uidai|digilocker|e-?sign|e-?verif[\p{L}]*|kyc|ssn|social\s*security|national\s*(insurance|id[\p{L}]*)|nhs)""",
            """(passport|identity\s*(card|document|check|proof|verification)|id\s*card|driv(er'?s|ing)\s*licen[cs]e)""",
            """(id\.me|login\.gov|gov\.uk|mitid|itsme|singpass|nric|personnummer|cpf|cnpj|curp|dni|nie|nif)""",
            // Amounts
            """($CURRENCY)\.?\s*[0-9][0-9,.]*""", """[0-9][0-9,.]*\s*($CURRENCY)""", """(inr|rupees?|dollars?|euros?|pounds?)""",
        ).joinToString("|", "$START(?:", ")$END") +
            """|\p{Sc}\s?[0-9]|[0-9]\s?\p{Sc}""",
        RegexOption.IGNORE_CASE,
    )

    private const val CODE_WORD =
        "otp|codes?|passcode|c[oó]digo|codice|kode|kod|код|[\\p{L}]*code|验证码|驗證碼|校验码|認証コード|認証番号|인증번호"
    private val WORD = Regex(
        """$START(?:$CODE_WORD|one[\s-]?time|verification|verify|2fa|log[\s-]?in|sign[\s-]?in)$END|验证码|驗證碼|校验码|認証コード|認証番号|인증번호""",
        RegexOption.IGNORE_CASE,
    )
    private val STATED = Regex(
        """(?:$START(?:$CODE_WORD)|验证码|驗證碼|校验码|認証コード|認証番号|인증번호)\s*(?:is|ist|est|es|è|[:：是は])\s*((?=[a-z]*[0-9])[a-z0-9]{4,8})(?![a-z0-9/:-]|\.[0-9])""",
        RegexOption.IGNORE_CASE,
    )
    private val CODE = Regex(
        """(?<![A-Za-z0-9_+./:-])(?:[A-Z]{1,3}-)?([0-9]{4,8}|[0-9]{3}[ -][0-9]{3}|(?=[A-Z0-9]*[0-9])(?=[A-Z0-9]*[A-Z])[A-Z0-9]{5,8})(?![A-Za-z0-9_/:-]|\.[0-9])""",
    )
    private val PHONE_BEFORE = Regex("""(call|phone|tel|helpline)[^\p{L}\p{N}]*$""", RegexOption.IGNORE_CASE)
    private val YEAR = Regex("(19|20)[0-9]{2}")
    private val IS_AFTER = Regex("""^\s+(is|ist|est|es)\s""", RegexOption.IGNORE_CASE)

    fun isPrivate(vararg parts: String) = PRIVATE.containsMatchIn(clean(parts.joinToString(" ")))

    /** The sign-in code in a message, or null. The number closest to a word like "code" wins. */
    fun findCode(message: String): String? {
        val text = clean(message)
        val words = WORD.findAll(text).map { it.range.first }.toList()
        if (words.isEmpty()) return null
        STATED.find(text)?.let { return it.groupValues[1] }
        return CODE.findAll(text)
            .map { it.groups[1]!! }
            .filterNot { PHONE_BEFORE.containsMatchIn(text.substring(0, it.range.first)) }
            // "New sign-in, 14 May 2026" has a year in it, not a code.
            .filterNot { YEAR.matches(it.value) && !IS_AFTER.containsMatchIn(text.substring(it.range.last + 1)) }
            .minByOrNull { hit -> words.minOf { kotlin.math.abs(hit.range.first - it) } }
            ?.value?.replace(Regex("[ -]"), "")
    }

    private val INVISIBLE = Regex("""[\p{Cf}\x{34F}\x{115F}\x{1160}\x{17B4}\x{17B5}\x{2800}\x{3164}\x{FFA0}\x{FE00}-\x{FE0F}\x{E0000}-\x{E0FFF}]""")

    /** Fullwidth letters, odd spaces and invisible characters must not hide a word from the filter. */
    private fun clean(text: String) =
        Normalizer.normalize(text, Normalizer.Form.NFKC).replace(INVISIBLE, "").replace('’', '\'')
}

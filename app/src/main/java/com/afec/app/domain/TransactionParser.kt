package com.afec.app.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

enum class TxnKind { SPEND, REFUND }

enum class SpendCategory { FOOD, GROCERY, TRANSPORT, BILLS, SUBSCRIPTION, SHOPPING, CASH, OTHER }

data class Spend(
    val amountMinor: Long,
    val kind: TxnKind,
    val occurredOn: LocalDate,
    val merchant: String?,
    val category: SpendCategory
)

/**
 * Read-only, debit-only SMS expense parser (docs/expense_tracking_v2.md §7).
 *
 * Returns null for: promotional senders, balance/limit figures, loan and offer adverts,
 * statements and minimum-due reminders, income, credit-card bill payments, intents,
 * failures, OTPs, non-INR amounts and anything unparseable. Never throws.
 *
 * The bar for "this is a spend" is a *debit verb sitting next to the amount*. A payment
 * rail word ("card", "upi", "emi") is not evidence that money left the account — every
 * bank marketing SMS mentions the card and quotes a rupee figure.
 */
object TransactionParser {

    private val currency = Regex("""(?i)(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)""")

    /** Balance, limit and due figures sit next to the amount but are never the amount moved. */
    private val balanceTokens = listOf(
        "avl bal", "avail bal", "available balance", "bal:", "total bal",
        "closing bal", "opening bal", "current bal", "current balance",
        "balance is", "balance of",
        "avl limit", "avail limit", "available limit", "credit limit", "limit:",
        "avl lmt", "avail lmt", "lmt inr", "available credit",
        "outstanding", "total due", "due inr", "due amt", "due amount"
    )

    /** An outflow actually happened. Used to decide direction *and* to anchor the amount. */
    private val debitVerbs = listOf(
        "spent", "spend", "debited", "debit of", "paid", "withdrawn",
        "purchase", "charged", "used at", "used for", "deducted", "transferred to"
    )

    private val refundKeywords = listOf("refund", "reversed", "reversal", "chargeback")

    /** Money moving the other way: salary, transfers in, bill payments, reversals. */
    private val inflowKeywords = listOf(
        "salary", "interest credited", "deposit", "transfer in", "cashback",
        "cheque", "amount credited", "credited to your", "received from",
        "credited:", "has been credited", "is credited", "credited with",
        "received towards", "credit of rs"
    )

    /**
     * Bank marketing: loan/EMI offers, "limit is ready", statements, minimum-due
     * reminders and standing-instruction activations. All quote real rupee figures,
     * usually a limit or an *up to* amount, but no money moved.
     */
    private val advertKeywords = listOf(
        "loan on card", "loan amount", "loan of", "personal loan",
        "instant discount", "assured", "exchange bonus", "festive", "offer",
        "apply now", "cashback", "smartemi", "convert today", "convert your",
        "consent here", "require consent", "is ready",
        "min. trxn", "min trxn", "minimum transaction", "up to rs", "save up to",
        "discount", "interest rate", "lowest rate", "lowest interest",
        "bill generated", "statement is sent", "statement for", "statement of",
        "minimum due", "total outstanding", "amount due", "standing instruction",
        "has been activated", "maximum amount"
    )

    private val intentKeywords = listOf(
        "will be debited", "scheduled", "due on", "requested", "declined",
        "failed", "unsuccessful", "cancelled", "canceled", "otp",
        "one time password", "promo", "over limit", "exceeds the limit"
    )

    private val categoryRules: List<Pair<SpendCategory, List<String>>> = listOf(
        SpendCategory.FOOD to listOf(
            "swiggy", "zomato", "domino", "pizza", "burger", "restaurant",
            "cafe", "bar", "hotel", "food", "dine", "kitchen", "kfc", "starbucks"
        ),
        SpendCategory.GROCERY to listOf(
            "big basket", "bigbasket", "blinkit", "zepto", "grofers", "dmart",
            "grocery", "kirana", "supermarket", "fresh", "vegetable", "instamart"
        ),
        SpendCategory.TRANSPORT to listOf(
            "uber", "ola", "rapido", "metro", "bus", "train", "flight", "irctc",
            "indigo", "air india", "fuel", "petrol", "diesel", "highway", "toll", "fastag"
        ),
        SpendCategory.BILLS to listOf(
            "electricity", "water", "gas", "broadband", "internet", "phone",
            "bill", "mobile recharge", "recharge", "rent", "property tax", "insurance"
        ),
        SpendCategory.SUBSCRIPTION to listOf(
            "spotify", "netflix", "prime", "hotstar", "subscription",
            "monthly", "annual", "plan", "youtube"
        ),
        SpendCategory.SHOPPING to listOf(
            "amazon", "flipkart", "myntra", "ajio", "shopping", "store", "mall", "meesho"
        ),
        SpendCategory.CASH to listOf("atm", "cash", "withdrawal")
    )

    private val vpaRegex = Regex("""(?i)vpa\s*:?\s*(\S+)""")
    /** India UPI merchant tags: "… X3757 @UPI_PAWAN SWEETS 25-11-2026". */
    private val upiMerchantRegex = Regex("""@UPI[_-]([A-Za-z0-9 .&'/-]{2,30})""")
    private val atMerchantRegex = Regex("""(?i)\bat\s+([A-Za-z0-9 &'./-]{2,40})""")
    private val toMerchantRegex = Regex("""(?i)\bto\s+([A-Za-z0-9 &'./-]{2,40})""")

    private val numericDate = Regex("""\b(\d{1,2})[/-](\d{1,2})[/-](\d{2,4})\b""")
    private val namedDate = Regex("""\b(\d{1,2})[\s-]([A-Za-z]{3,9})[\s-](\d{2,4})\b""")
    private val monthNames = listOf(
        "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"
    )

    /**
     * India DLT header shape: `AX-HDFCBN-S` (service), `AX-HDFCBN-P` (promotional),
     * `AX-HDFCBN-T` (transactional). A trailing `P` is marketing, never a transaction.
     */
    fun isPromotionalSender(sender: String): Boolean {
        val parts = sender.trim().uppercase(Locale.ROOT).split('-')
        return parts.size >= 2 && parts.last() == "P"
    }

    fun parse(
        sender: String,
        body: String,
        receivedAt: Instant,
        zone: ZoneId = ZoneId.systemDefault()
    ): Spend? {
        // 0. Marketing senders never move money.
        if (isPromotionalSender(sender)) return null

        // 1. Normalise.
        val text = body.replace('\u00A0', ' ').replace('\u200B', ' ').trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.ROOT)

        // 2. Notices: intents, failures, adverts, statements, limit/loan offers.
        if (intentKeywords.any { lower.contains(it) }) return null
        if (advertKeywords.any { lower.contains(it) }) return null

        // 3. Direction. A debit verb means money left; a refund word without one means
        //    money came back. Rails ("via UPI", "to your card") decide nothing.
        val hasDebitVerb = debitVerbs.any { lower.contains(it) }
        val isRefund = refundKeywords.any { lower.contains(it) }
        val kind = when {
            hasDebitVerb && !isRefund -> TxnKind.SPEND
            isRefund -> TxnKind.REFUND
            else -> return null
        }
        // A debit described together with an inflow phrase is a transfer, not a spend.
        if (kind == TxnKind.SPEND && inflowKeywords.any { lower.contains(it) }) return null

        // 4. Amount tokens, dropping balance/limit/due figures.
        val tokens = currency.findAll(text).mapNotNull { m ->
            val start = m.range.first
            val prefix = text.substring((start - 40).coerceAtLeast(0), start).lowercase(Locale.ROOT)
            if (balanceTokens.any { prefix.contains(it) }) return@mapNotNull null
            val minor = toMinor(m.groupValues[1].replace(",", "")) ?: return@mapNotNull null
            if (minor <= 0L) return@mapNotNull null
            minor to start
        }.toList()
        if (tokens.isEmpty()) return null

        // 5. The amount must have the direction word next to it; nearest one wins, and a
        //    tie means we cannot tell which figure moved.
        val ranked = if (kind == TxnKind.SPEND) {
            val scored = tokens.mapNotNull { t ->
                nearestDebitVerb(lower, t.second)?.let { d -> Triple(t.first, d, t.second) }
            }
            if (scored.isEmpty()) return null
            scored.sortedWith(compareBy({ it.second }, { it.third }))
        } else {
            val anchor = refundKeywords
                .mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }
                .minOrNull() ?: 0
            tokens
                .map { Triple(it.first, kotlin.math.abs(it.second - anchor), it.second) }
                .sortedWith(compareBy({ it.second }, { it.third }))
        }
        if (ranked.size > 1 && ranked[0].second == ranked[1].second) return null
        val amountMinor = ranked.first().first

        // 6. Date from the body, else the SMS timestamp (not today).
        val occurredOn = parseDate(text) ?: receivedAt.atZone(zone).toLocalDate()

        // 7. Merchant, then category.
        val merchant = extractMerchant(text)
        return Spend(
            amountMinor = amountMinor,
            kind = kind,
            occurredOn = occurredOn,
            merchant = merchant,
            category = categorize(lower, merchant)
        )
    }

    /** Distance in characters to the closest debit verb within a short window, else null. */
    private fun nearestDebitVerb(lower: String, amountStart: Int): Int? {
        val from = (amountStart - 60).coerceAtLeast(0)
        val to = (amountStart + 60).coerceAtMost(lower.length)
        var best: Int? = null
        for (verb in debitVerbs) {
            var idx = lower.indexOf(verb, from)
            while (idx in from until to) {
                val distance = kotlin.math.abs(idx - amountStart)
                if (best == null || distance < best) best = distance
                idx = lower.indexOf(verb, idx + 1)
            }
        }
        return best
    }

    private fun toMinor(raw: String): Long? {
        val parts = raw.split(".")
        val whole = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val frac = parts.getOrNull(1)
        val minorFrac = when (frac) {
            null, "" -> 0L
            else -> (frac + "00").take(2).toLongOrNull() ?: return null
        }
        return whole * 100 + minorFrac
    }

    private fun parseDate(text: String): LocalDate? {
        for (m in numericDate.findAll(text)) {
            val date = buildDate(
                year = m.groupValues[3].toIntOrNull(),
                month = m.groupValues[2].toIntOrNull(),
                day = m.groupValues[1].toIntOrNull()
            )
            if (date != null) return date
        }
        for (m in namedDate.findAll(text)) {
            val idx = monthNames.indexOf(m.groupValues[2].take(3).lowercase(Locale.ROOT))
            if (idx < 0) continue
            val date = buildDate(
                year = m.groupValues[3].toIntOrNull(),
                month = idx + 1,
                day = m.groupValues[1].toIntOrNull()
            )
            if (date != null) return date
        }
        return null
    }

    private fun buildDate(year: Int?, month: Int?, day: Int?): LocalDate? {
        if (year == null || month == null || day == null) return null
        val fullYear = if (year < 100) 2000 + year else year
        return runCatching { LocalDate.of(fullYear, month, day) }.getOrNull()
    }

    private fun extractMerchant(text: String): String? {
        vpaRegex.find(text)?.groupValues?.get(1)?.let { return clean(it) }
        upiMerchantRegex.find(text)?.groupValues?.get(1)?.let { return clean(it) }
        atMerchantRegex.find(text)?.groupValues?.get(1)?.let { return clean(it) }
        toMerchantRegex.find(text)?.groupValues?.get(1)?.let { return clean(it) }
        return null
    }

    private fun clean(s: String): String? {
        val t = s.trim().trimEnd('.', ',', ';', ':', ')').trim()
        return if (t.isBlank()) null else t.take(40)
    }

    private fun categorize(lower: String, merchant: String?): SpendCategory {
        val hay = lower + " " + (merchant ?: "").lowercase(Locale.ROOT)
        for ((cat, keys) in categoryRules) {
            if (keys.any { hay.contains(it) }) return cat
        }
        return SpendCategory.OTHER
    }
}

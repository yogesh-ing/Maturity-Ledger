package com.afec.app.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Orders tab parser: recognises shopping / courier order SMS and extracts the handful
 * of facts the Orders screen shows — who the order is from, what was ordered, the order
 * id or AWB, the tracking link, the amount and an expected delivery date *if one is
 * written in the message*.
 *
 * Many order SMS never mention a delivery date ("your LPG booking was successful",
 * "your order has been shipped"). Those are still returned, with a null
 * [ParsedOrder.expectedDelivery]; the UI keeps them open under "To be delivered" until
 * the user marks them delivered.
 *
 * Pure Kotlin / java.time only — unit-testable on the JVM without Android.
 */
enum class OrderStatus {
    PLACED, SHIPPED, OUT_FOR_DELIVERY, DELIVERED;

    /** Higher means further along the delivery lifecycle. */
    val rank: Int get() = ordinal

    val label: String get() = when (this) {
        PLACED -> "Placed"
        SHIPPED -> "Shipped"
        OUT_FOR_DELIVERY -> "Out for delivery"
        DELIVERED -> "Delivered"
    }
}

data class ParsedOrder(
    val merchant: String,
    val itemSummary: String?,
    val amountMinor: Long?,
    val orderNumber: String?,
    val awb: String?,
    val trackingUrl: String?,
    val status: OrderStatus,
    val expectedDelivery: LocalDate?
)

object OrderParser {

    /** Quick-commerce brands: the Orders tab can leave these out (Settings toggle). */
    val QUICK_COMMERCE_MERCHANTS = listOf(
        "blinkit", "zepto", "instamart", "bigbasket", "big basket", "grofers",
        "dunzo", "milkbasket", "jiomart", "jio mart", "amazon fresh",
        "flipkart minutes", "country delight", "licious", "dmart ready", "magicpin"
    )

    /** Brand names as they should read in the Orders list (longest key wins). */
    private val merchants: List<Pair<String, String>> = listOf(
        "amazon fresh" to "Amazon Fresh",
        "flipkart minutes" to "Flipkart Minutes",
        "reliance digital" to "Reliance Digital",
        "big basket" to "BigBasket",
        "country delight" to "Country Delight",
        "ecom express" to "Ecom Express",
        "vijay sales" to "Vijay Sales",
        "bigbasket" to "BigBasket",
        "blue dart" to "Blue Dart",
        "bluedart" to "Blue Dart",
        "flipkart" to "Flipkart",
        "snapdeal" to "Snapdeal",
        "amazon" to "Amazon",
        "myntra" to "Myntra",
        "jiomart" to "JioMart",
        "jio mart" to "JioMart",
        "blinkit" to "Blinkit",
        "instamart" to "Instamart",
        "milkbasket" to "Milkbasket",
        "delhivery" to "Delhivery",
        "xpressbees" to "Xpressbees",
        "shadowfax" to "Shadowfax",
        "pharmeasy" to "PharmEasy",
        "decathlon" to "Decathlon",
        "lenskart" to "Lenskart",
        "meesho" to "Meesho",
        "zepto" to "Zepto",
        "dunzo" to "Dunzo",
        "grofers" to "Grofers",
        "swiggy" to "Swiggy",
        "zomato" to "Zomato",
        "nykaa" to "Nykaa",
        "netmeds" to "Netmeds",
        "croma" to "Croma",
        "ikea" to "IKEA",
        "dtdc" to "DTDC",
        "ekart" to "Ekart",
        "hp pay" to "HP Pay",
        "tata neu" to "Tata Neu",
        "cred" to "CRED",
        "ajio" to "AJIO",
        "1mg" to "Tata 1mg"
    ).sortedByDescending { it.first.length }

    private val currency = Regex("""(?i)(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)""")
    private val urlRegex = Regex("""https?://[^\s]+""")
    private val awbRegex = Regex("""(?i)\bawb\s*(?:no\.?|number|#)?\s*[:.\-]?\s*([A-Z0-9]{6,24})\b""")
    private val orderNumberRegexes = listOf(
        Regex("""(?i)\border\s*(?:id|no\.?|number|#)\s*[:.\-]?\s*([A-Z0-9][A-Z0-9\-]{4,})"""),
        Regex("""(?i)\border\s*[:#]\s*([A-Z0-9\-]{5,})"""),
        Regex("""(?i)\b(?:shipment|consignment)\s*(?:id|no\.?|number|#)\s*[:.\-]?\s*([A-Z0-9\-]{5,})""")
    )

    private val outForDeliveryWords = listOf("out for delivery", "arriving today", "will arrive today")
    private val deliveredWords = listOf(
        "has been delivered", "was delivered", "delivered to", "delivery completed",
        "delivered successfully", "has been handed over", "delivered"
    )
    private val shippedWords = listOf(
        "has been shipped", "was shipped", "shipped", "dispatched", "in transit",
        "on the way", "picked up", "left the warehouse", "out of the warehouse"
    )

    private val orderPhrases = listOf(
        "your order", "order update", "store order", "order confirmed", "order placed",
        "order has been", "order status", "placed your order", "your booking",
        "your package", "your parcel", "has been shipped", "out for delivery",
        "expected delivery", "delivery by"
    )

    private val deliveryDateWords = Regex(
        "(?i)(expected|arriv|delivery by|deliver by|will be delivered|delivery on|" +
            "due on|reaching|delivery date|delivery expected)"
    )

    /** Never an order notice: OTPs and credential messages. */
    private val excludeWords = listOf("otp", "one time password", "do not share", "password")

    private val dltPrefixes = setOf("AX", "AD", "VK", "BD", "BP", "JD", "JK", "TA", "TM", "VI", "AW")

    private val itemPatterns = listOf(
        Regex("""(?i)\bbearing\s+(.{3,60}?)\s+order\s*(?:id|no|number|#)"""),
        Regex("""(?i)\border\s+of\s+(.{3,60}?)\s+(?:with|has been|is being|was|from|is|for|and)\b"""),
        Regex("""(?i)\bfor\s+your\s+(.{2,50}?)\s+(?:order|booking)\b"""),
        Regex("""(?i)\byour\s+(.{2,50}?)\s+(?:order|booking)\b""")
    )

    fun isQuickCommerce(sender: String, body: String): Boolean {
        val hay = "$sender $body".lowercase(Locale.ROOT)
        return QUICK_COMMERCE_MERCHANTS.any { hay.contains(it) }
    }

    fun parse(
        sender: String,
        body: String,
        receivedDate: LocalDate = LocalDate.now()
    ): ParsedOrder? {
        val text = body.replace('\u00A0', ' ').replace('\u200B', ' ').trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.ROOT)
        if (excludeWords.any { lower.contains(it) }) return null

        val awb = awbRegex.find(text)?.groupValues?.get(1)?.trim()
        val orderNumber = orderNumberRegexes
            .firstNotNullOfOrNull { r -> r.find(text)?.groupValues?.get(1)?.trim() }
        val status = detectStatus(lower)

        val mentionsOrder = lower.contains("order") || lower.contains("package") ||
            lower.contains("parcel") || lower.contains("shipment") || awb != null
        if (!mentionsOrder) return null

        // A real order notice carries an id/AWB, a lifecycle word, or an explicit phrase.
        val hasSignal = awb != null || orderNumber != null ||
            status != OrderStatus.PLACED || orderPhrases.any { lower.contains(it) }
        if (!hasSignal) return null

        return ParsedOrder(
            merchant = merchantFor(sender, text),
            itemSummary = itemSummary(text),
            amountMinor = currency.find(text)?.groupValues?.get(1)
                ?.replace(",", "")?.let { toMinor(it) },
            orderNumber = orderNumber,
            awb = awb,
            trackingUrl = urlRegex.find(text)?.value?.trimEnd('.', ',', ')', '"', '\'', ';'),
            status = status,
            expectedDelivery = if (deliveryDateWords.containsMatchIn(text)) {
                extractDate(text, receivedDate)
            } else null
        )
    }

    private fun detectStatus(lower: String): OrderStatus = when {
        outForDeliveryWords.any { lower.contains(it) } -> OrderStatus.OUT_FOR_DELIVERY
        deliveredWords.any { lower.contains(it) } -> OrderStatus.DELIVERED
        shippedWords.any { lower.contains(it) } -> OrderStatus.SHIPPED
        else -> OrderStatus.PLACED
    }

    private fun merchantFor(sender: String, text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        merchants.firstOrNull { (key, _) -> lower.contains(key) }?.let { return it.second }
        return senderBrand(sender)
    }

    /** DLT header `AX-CRED-T` / `VK-HDFCBK` -> "Cred" / "Hdfcbk". */
    fun senderBrand(sender: String): String {
        val parts = sender.trim().uppercase(Locale.ROOT).split('-', '_', ' ')
            .filter { it.isNotBlank() }
        val brand = parts.firstOrNull { it.length >= 3 && it !in dltPrefixes && it.length > 2 }
            ?: parts.lastOrNull()
            ?: return "Order"
        val cleaned = brand.filter { it.isLetterOrDigit() }.take(12)
        if (cleaned.isBlank()) return "Order"
        return cleaned.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
    }

    private fun itemSummary(text: String): String? {
        for (pattern in itemPatterns) {
            val raw = pattern.find(text)?.groupValues?.get(1) ?: continue
            val cleaned = raw.trim().trim('-', '.', ',', ';', ':', ' ', '"', '\'')
                .replace(Regex("""\s+"""), " ")
            if (cleaned.length >= 3 && cleaned.none { it.isDigit() }) return cleaned.take(60)
        }
        return null
    }

    private fun extractDate(text: String, receivedDate: LocalDate): LocalDate? {
        val lower = text.lowercase(Locale.ROOT)
        if (Regex("""\btomorrow\b""").containsMatchIn(lower)) return receivedDate.plusDays(1)
        if (Regex("""\btoday\b""").containsMatchIn(lower)) return receivedDate
        return SmsParser.extractDate(text, receivedDate)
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

    /** Start-of-day epoch for a parsed expected delivery date. */
    fun expectedDeliveryEpoch(
        order: ParsedOrder,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long? = order.expectedDelivery?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()

    fun receivedDate(receivedAtEpoch: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(receivedAtEpoch).atZone(zone).toLocalDate()
}

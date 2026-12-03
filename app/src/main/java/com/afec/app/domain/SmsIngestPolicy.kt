package com.afec.app.domain

import java.time.Instant
import java.time.ZoneId

/**
 * Single ingest gate for the whole app: an SMS is stored if *any* consumer can use it.
 *
 * Dues needs maturity notices; Expenses needs debits and refunds; Orders needs shipping
 * and delivery notices (which often carry no amount at all). The row is kept when any
 * consumer matches, so every tab reads from the same sms_messages table and the same
 * ingestSms entry point. Routing/confidence still happen once inside ingestSms.
 */
object SmsIngestPolicy {

    fun shouldIngest(
        sender: String,
        body: String,
        receivedAtEpoch: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (SmsParser.KEYWORDS.any { body.contains(it, ignoreCase = true) }) return true
        val receivedAt = Instant.ofEpochMilli(receivedAtEpoch)
        if (TransactionParser.parse(sender, body, receivedAt, zone) != null) return true
        val receivedDate = receivedAt.atZone(zone).toLocalDate()
        return OrderParser.parse(sender, body, receivedDate) != null
    }
}

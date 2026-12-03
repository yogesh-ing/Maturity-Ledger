package com.afec.app.sms

import android.content.Context
import android.provider.Telephony
import com.afec.app.data.AfecRepository
import com.afec.app.domain.SmsIngestPolicy

/**
 * Onboarding step 4 (PRD §04): after READ_SMS is granted, scan the last 90 days
 * of the SMS inbox once and store everything either tab can use — maturity notices
 * for Dues, debits/refunds for Expenses (see [SmsIngestPolicy]). Requires READ_SMS.
 */
object HistoricalSmsScanner {
    suspend fun scanLast90Days(context: Context): Int {
        val repo = AfecRepository(context)
        val cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
        var ingested = 0
        val cursor = runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(cutoff.toString()),
                "${Telephony.Sms.DATE} ASC"
            )
        }.getOrNull() ?: return 0
        cursor.use {
            val addr = it.getColumnIndex(Telephony.Sms.ADDRESS)
            val bodyIdx = it.getColumnIndex(Telephony.Sms.BODY)
            val dateIdx = it.getColumnIndex(Telephony.Sms.DATE)
            while (it.moveToNext()) {
                val sender = if (addr >= 0) it.getString(addr) ?: continue else continue
                val body = if (bodyIdx >= 0) it.getString(bodyIdx) ?: continue else continue
                val date = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()
                // One pull, two consumers: keep a row if Dues or Expenses can use it.
                // Full parse, scoring and routing still happen once inside ingestSms.
                if (SmsIngestPolicy.shouldIngest(sender, body, date)) {
                    repo.ingestSms(sender, body, date)
                    ingested++
                }
            }
        }
        return ingested
    }
}

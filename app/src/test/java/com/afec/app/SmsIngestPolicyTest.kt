package com.afec.app

import com.afec.app.domain.SmsIngestPolicy
import com.afec.app.domain.TransactionParser
import com.afec.app.domain.TxnKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SmsIngestPolicyTest {

    private val zone = ZoneId.of("Asia/Kolkata")
    private val stamp = Instant.parse("2025-11-26T06:30:00Z").toEpochMilli()

    @Test
    fun `plain spend sms is ingested for the expense tab`() {
        assertTrue(
            SmsIngestPolicy.shouldIngest(
                "VK-HDFCBK",
                "Rs.340.00 spent on your HDFC Bank Card xx1234 at SWIGGY on 26/11/25.",
                stamp,
                zone
            )
        )
    }

    @Test
    fun `refund sms is ingested for the expense tab`() {
        assertTrue(
            SmsIngestPolicy.shouldIngest(
                "VK-HDFCBK",
                "Refund of Rs.500.00 reversed to your card on 26/11/25.",
                stamp,
                zone
            )
        )
    }

    @Test
    fun `maturity sms is ingested for the dues tab`() {
        assertTrue(
            SmsIngestPolicy.shouldIngest(
                "AD-ICICIB",
                "Your FD of Rs.1,00,000 matures on 12/03/26. Value date 12/03/21.",
                stamp,
                zone
            )
        )
    }

    @Test
    fun `otp sms is ingested by neither tab`() {
        assertFalse(
            SmsIngestPolicy.shouldIngest(
                "VK-HDFCBK",
                "123456 is your OTP. Do not share it with anyone.",
                stamp,
                zone
            )
        )
    }

    @Test
    fun `credit card spend quoting the available limit keeps the spent amount`() {
        val body = "Rs.500.00 spent on your HDFC Bank Credit Card xx1234 at SWIGGY. " +
            "Avl limit Rs.25,000.00. 26/11/25."
        assertTrue(SmsIngestPolicy.shouldIngest("VK-HDFCBK", body, stamp, zone))
        val spend = TransactionParser.parse("VK-HDFCBK", body, Instant.ofEpochMilli(stamp), zone)
        assertEquals(TxnKind.SPEND, spend?.kind)
        assertEquals(50_000L, spend?.amountMinor)
    }
}

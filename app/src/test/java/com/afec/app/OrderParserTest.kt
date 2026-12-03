package com.afec.app

import com.afec.app.domain.OrderParser
import com.afec.app.domain.OrderStatus
import com.afec.app.domain.SmsIngestPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** The three real order SMS that motivated the Orders tab, plus routing edge cases. */
class OrderParserTest {

    private val zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 12, 1)

    private val lpgBooking =
        "Dear Customer, Transaction of Rs. 944.50 for your LPG booking  is successful  " +
            "bearing LPG Refill Order ID.  1261273200157235  .  Regards, HP PAY Team"

    private val credShipped =
        "Update on your CRED store order:\nYour order of unisex arm sleeves with thu... has " +
            "been successfully shipped.\nTrack your order here: " +
            "https://link.cred.club/CREDIN/link/AK7iHsdE - CRED"

    private val blueDartDelivered =
        "Your order with Blue Dart AWB# 36803520191 was delivered to YOGESHSOMNINGINGALE. " +
            "Please Rate our Service on https://acl.cc/BLUDRT/gnldlAmv"

    @Test
    fun `lpg booking is an order with no delivery date`() {
        val parsed = OrderParser.parse("HP-PAY", lpgBooking, today)
        assertNotNull(parsed)
        parsed!!
        assertEquals("HP Pay", parsed.merchant)
        assertEquals("LPG Refill", parsed.itemSummary)
        assertEquals("1261273200157235", parsed.orderNumber)
        assertEquals(94_450L, parsed.amountMinor)
        assertEquals(OrderStatus.PLACED, parsed.status)
        assertNull(parsed.expectedDelivery)
    }

    @Test
    fun `cred store order is shipped and keeps its tracking link`() {
        val parsed = OrderParser.parse("CRED", credShipped, today)
        assertNotNull(parsed)
        parsed!!
        assertEquals("CRED", parsed.merchant)
        assertEquals("unisex arm sleeves", parsed.itemSummary)
        assertEquals(OrderStatus.SHIPPED, parsed.status)
        assertEquals("https://link.cred.club/CREDIN/link/AK7iHsdE", parsed.trackingUrl)
        assertNull(parsed.expectedDelivery)
    }

    @Test
    fun `blue dart delivery notice is delivered and carries the awb`() {
        val parsed = OrderParser.parse("BLUDRT", blueDartDelivered, today)
        assertNotNull(parsed)
        parsed!!
        assertEquals("Blue Dart", parsed.merchant)
        assertEquals("36803520191", parsed.awb)
        assertEquals(OrderStatus.DELIVERED, parsed.status)
    }

    @Test
    fun `expected delivery date is read when the sms states one`() {
        val parsed = OrderParser.parse(
            "AMAZON",
            "Your order of USB-C cable has been shipped. Expected delivery by 12 Dec 2026. " +
                "Order ID 402-1234567-1234567",
            today
        )
        assertNotNull(parsed)
        assertEquals(LocalDate.of(2026, 12, 12), parsed!!.expectedDelivery)
        assertEquals(OrderStatus.SHIPPED, parsed.status)
    }

    @Test
    fun `arriving tomorrow resolves against the sms date`() {
        val parsed = OrderParser.parse(
            "FLIPKART",
            "Your order of running shoes is arriving tomorrow. Order ID OD1234567890",
            today
        )
        assertEquals(today.plusDays(1), parsed?.expectedDelivery)
    }

    @Test
    fun `otp sms is not an order`() {
        assertNull(
            OrderParser.parse(
                "VK-HDFCBK",
                "123456 is your OTP for your order payment. Do not share it with anyone.",
                today
            )
        )
    }

    @Test
    fun `plain debit sms is not an order`() {
        assertNull(
            OrderParser.parse(
                "VK-HDFCBK",
                "Rs.340.00 spent on your HDFC Bank Card xx1234 at SWIGGY on 26/11/26.",
                today
            )
        )
    }

    @Test
    fun `quick commerce detection`() {
        assertTrue(OrderParser.isQuickCommerce("BLINKIT", "Your order is on its way"))
        assertTrue(
            OrderParser.isQuickCommerce(
                "SWIGGY",
                "Your Instamart order of milk has been delivered"
            )
        )
        assertFalse(OrderParser.isQuickCommerce("AMAZON", "Your order has been shipped"))
    }

    @Test
    fun `order sms without an amount is ingested for the orders tab`() {
        assertTrue(
            SmsIngestPolicy.shouldIngest(
                "CRED",
                credShipped,
                java.time.Instant.parse("2026-12-01T06:30:00Z").toEpochMilli(),
                zone
            )
        )
        assertTrue(
            SmsIngestPolicy.shouldIngest(
                "BLUDRT",
                blueDartDelivered,
                java.time.Instant.parse("2026-12-01T06:30:00Z").toEpochMilli(),
                zone
            )
        )
    }
}

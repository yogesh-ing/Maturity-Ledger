package com.afec.app

import com.afec.app.domain.AppAlerts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAlertsTest {

    @Test
    fun cleanCollapsesWhitespaceAndTrims() {
        assertEquals("Order shipped", AppAlerts.clean("  Order\n\tshipped  "))
    }

    @Test
    fun cleanDropsBlankText() {
        assertNull(AppAlerts.clean(null))
        assertNull(AppAlerts.clean("   \n "))
    }

    @Test
    fun cleanCapsLongText() {
        val cleaned = AppAlerts.clean("a".repeat(AppAlerts.MAX_TEXT * 2))
        assertTrue(cleaned != null)
        assertTrue(cleaned!!.length <= AppAlerts.MAX_TEXT)
        assertTrue(cleaned.endsWith("…"))
    }

    @Test
    fun dedupeKeyIsStableForTheSamePost() {
        val first = AppAlerts.dedupeKey("com.blinkit", 1_700_000_000_000, "Delivered", "Your order")
        val second = AppAlerts.dedupeKey("com.blinkit", 1_700_000_000_000, "Delivered", "Your order")
        assertEquals(first, second)
        assertEquals(40, first.length)
    }

    @Test
    fun dedupeKeyDiffersByPostTimeOrPackage() {
        val base = AppAlerts.dedupeKey("com.blinkit", 1_700_000_000_000, "Delivered", "Your order")
        assertNotEquals(base, AppAlerts.dedupeKey("com.blinkit", 1_700_000_000_001, "Delivered", "Your order"))
        assertNotEquals(base, AppAlerts.dedupeKey("com.zepto", 1_700_000_000_000, "Delivered", "Your order"))
    }
}

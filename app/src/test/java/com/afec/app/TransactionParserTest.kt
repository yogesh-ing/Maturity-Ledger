package com.afec.app

import com.afec.app.domain.SpendCategory
import com.afec.app.domain.TransactionParser
import com.afec.app.domain.TxnKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class TransactionParserTest {

    private val zone = ZoneId.of("Asia/Kolkata")

    // ── Amount extraction ──────────────────────────────

    @Test
    fun `debit with trailing Avl Bal returns the debit not the balance`() {
        val spend = TransactionParser.parse(
            "HDFCBANK", TestFixtures.SWIGGY_DEBIT,
            TestFixtures.instant("2025-11-26"), zone
        )
        assertNotNull(spend)
        assertEquals(34_000L, spend!!.amountMinor)
        assertEquals(TxnKind.SPEND, spend.kind)
    }

    @Test
    fun `balance-only message returns null`() {
        assertNull(
            TransactionParser.parse(
                "HDFCBANK", TestFixtures.BALANCE_ONLY,
                TestFixtures.instant("2025-11-26"), zone
            )
        )
    }

    @Test
    fun `Indian format lakh grouping parses to 12345678 paise`() {
        val spend = TransactionParser.parse(
            "DMART", TestFixtures.INDIAN_FORMAT_AMOUNT,
            TestFixtures.instant("2025-11-20"), zone
        )
        assertNotNull(spend)
        assertEquals(12_345_678L, spend!!.amountMinor)
    }

    @Test
    fun `voucher applied returns the gross spend not the net`() {
        val spend = TransactionParser.parse(
            "SWIGGY", TestFixtures.VOUCHER_APPLIED,
            TestFixtures.instant("2025-11-26"), zone
        )
        assertNotNull(spend)
        assertEquals(50_000L, spend!!.amountMinor)
    }

    // ── Direction ──────────────────────────────────────

    @Test
    fun `UPI debit with VPA is SPEND`() {
        val spend = TransactionParser.parse(
            "OKICICI", TestFixtures.UPI_DEBIT_VPA,
            TestFixtures.instant("2025-11-26"), zone
        )
        assertNotNull(spend)
        assertEquals(TxnKind.SPEND, spend!!.kind)
        assertEquals(SpendCategory.FOOD, spend.category)
    }

    @Test
    fun `card spend is SPEND`() {
        val spend = TransactionParser.parse(
            "HDFCCARD", TestFixtures.CARD_SPEND,
            TestFixtures.instant("2025-11-26"), zone
        )
        assertNotNull(spend)
        assertEquals(TxnKind.SPEND, spend!!.kind)
    }

    @Test
    fun `refund is REFUND`() {
        val spend = TransactionParser.parse(
            "AMAZON", TestFixtures.REFUND,
            TestFixtures.instant("2025-11-24"), zone
        )
        assertNotNull(spend)
        assertEquals(TxnKind.REFUND, spend!!.kind)
        assertEquals(49_900L, spend.amountMinor)
    }

    @Test
    fun `ATM withdrawal is SPEND CASH`() {
        val spend = TransactionParser.parse(
            "HDFCBANK", TestFixtures.ATM_WITHDRAWAL,
            TestFixtures.instant("2025-11-25"), zone
        )
        assertNotNull(spend)
        assertEquals(TxnKind.SPEND, spend!!.kind)
        assertEquals(SpendCategory.CASH, spend.category)
    }

    // ── Exclusions ─────────────────────────────────────

    @Test
    fun `salary credit returns null`() {
        assertNull(
            TransactionParser.parse(
                "SALARY", TestFixtures.SALARY_CREDIT,
                TestFixtures.instant("2025-11-01"), zone
            )
        )
    }

    @Test
    fun `credit card bill payment returns null`() {
        assertNull(
            TransactionParser.parse(
                "HDFCCARD", TestFixtures.CREDIT_CARD_PAYMENT,
                TestFixtures.instant("2025-11-26"), zone
            )
        )
    }

    @Test
    fun `scheduled mandate returns null`() {
        assertNull(
            TransactionParser.parse(
                "HDFCBANK", TestFixtures.SCHEDULED_DEBIT,
                TestFixtures.instant("2025-11-26"), zone
            )
        )
    }

    @Test
    fun `OTP returns null`() {
        assertNull(
            TransactionParser.parse(
                "OKICICI", TestFixtures.OTP_SMS,
                TestFixtures.instant("2025-11-26"), zone
            )
        )
    }

    @Test
    fun `declined transaction returns null`() {
        assertNull(
            TransactionParser.parse(
                "OKICICI", TestFixtures.DECLINED,
                TestFixtures.instant("2025-11-26"), zone
            )
        )
    }

    @Test
    fun `settled mandate is SPEND`() {
        val spend = TransactionParser.parse(
            "HDFCBANK", TestFixtures.SETTLED_MANDATE,
            TestFixtures.instant("2025-11-05"), zone
        )
        assertNotNull(spend)
        assertEquals(TxnKind.SPEND, spend!!.kind)
        assertEquals(500_000L, spend.amountMinor)
    }

    // ── Date ───────────────────────────────────────────

    @Test
    fun `date from SMS body is used not receivedAt`() {
        val spend = TransactionParser.parse(
            "HDFCBANK", TestFixtures.SWIGGY_DEBIT,
            TestFixtures.instant("2025-12-01"),
            zone
        )
        assertNotNull(spend)
        assertEquals(LocalDate.of(2025, 11, 26), spend!!.occurredOn)
    }

    @Test
    fun `receivedAt in 2025 gives occurredOn in 2025 not today`() {
        val body = "You have spent Rs.100.00 at CAFE. 15/06/2025."
        val spend = TransactionParser.parse(
            "Cafe", body,
            TestFixtures.instant("2025-06-15"), zone
        )
        assertNotNull(spend)
        assertEquals(2025, spend!!.occurredOn.year)
    }

    // ── Safety ─────────────────────────────────────────

    @Test
    fun `empty body returns null`() {
        assertNull(TransactionParser.parse("X", "", Instant.now(), zone))
    }

    @Test
    fun `no amount token returns null`() {
        assertNull(
            TransactionParser.parse(
                "X", "Thank you for banking with us.",
                Instant.now(), zone
            )
        )
    }

    @Test
    fun `non-INR currency returns null`() {
        val body = "USD 50.00 spent at GLOBAL STORE. 26/11/2025."
        assertNull(TransactionParser.parse("X", body, Instant.now(), zone))
    }

    // ── Marketing senders and adverts ──────────────────

    @Test
    fun `promotional DLT sender is never a spend`() {
        val body = "Spent Rs.4,00,000 on your Credit Card at XYZ. Avl limit Rs.10,00,000."
        assertNull(
            TransactionParser.parse("AX-HDFCBN-P", body, TestFixtures.instant("2026-11-26"), zone)
        )
        // The same words from a service header are still evaluated normally.
        assertNotNull(
            TransactionParser.parse("AX-HDFCBN-S", body, TestFixtures.instant("2026-11-26"), zone)
        )
    }

    @Test
    fun `loan on card advert returns null`() {
        val body = "Best deal alert! Get a Loan of Rs. 400000 on your HDFC Bank Credit Card " +
            "x2253 at the lowest rates! Check EMI: https://1.hdfcbank.example"
        assertNull(
            TransactionParser.parse("JD-HDFCBN-S", body, TestFixtures.instant("2026-11-26"), zone)
        )
    }

    @Test
    fun `minimum transaction advert returns null`() {
        val body = "Get Up to Rs. 9,000 Instant Discount at UMIYA MOBILES with SBI Credit Card. " +
            "Min. Trxn.: Rs. 22,500"
        assertNull(
            TransactionParser.parse("VM-SBICRD-S", body, TestFixtures.instant("2026-11-03"), zone)
        )
    }

    @Test
    fun `card limit ready advert returns null`() {
        val body = "Dear Customer, Your Tata Neu Card with up to Rs.4,00,000* limit is ready. " +
            "Confirm details to complete the process."
        assertNull(
            TransactionParser.parse("AD-PRCDRO-S", body, TestFixtures.instant("2026-11-13"), zone)
        )
    }

    @Test
    fun `statement reminder returns null`() {
        val body = "ICICI Bank Credit Card XX9013 Statement is sent to you. " +
            "Total of Rs 9,234.10 or minimum of Rs 462"
        assertNull(
            TransactionParser.parse("BP-ICICIT-S", body, TestFixtures.instant("2026-11-04"), zone)
        )
    }

    @Test
    fun `amount with no debit verb is refused`() {
        val body = "Rs.500.00 on your card at CAFE on 26/11/2025."
        assertNull(
            TransactionParser.parse("AD-HDFCBK-S", body, TestFixtures.instant("2026-11-26"), zone)
        )
    }

    @Test
    fun `salary credited with a colon is not a spend`() {
        val body = "ICICI Bank Account XX457 credited:Rs. 1,58,020.00 on 23-Nov-26. " +
            "SAL NO. Available Balance is Rs 10,00,000.00"
        assertNull(
            TransactionParser.parse("BP-ICICIT-S", body, TestFixtures.instant("2026-11-23"), zone)
        )
    }

    @Test
    fun `payment received towards a card is not a spend`() {
        val body = "DEAR CARDMEMBER, PAYMENT OF Rs. 12550.00 RECEIVED TOWARDS YOUR CREDIT CARD " +
            "ENDING WITH 8701 ON 13-11-2026."
        assertNull(
            TransactionParser.parse("AD-HDFCBK-S", body, TestFixtures.instant("2026-11-13"), zone)
        )
    }

    // ── Real debits that must keep working ─────────────

    @Test
    fun `HDFC spend with block-reissue footer still parses`() {
        val body = "Spent Rs.15000 On HDFC Bank Card 2253 At DEVI RATNA On 2026-11-16:19:17:36." +
            "Not You? To Block+Reissue Call 18002586161"
        val spend = TransactionParser.parse(
            "AD-HDFCBK-S", body, TestFixtures.instant("2026-11-16"), zone
        )
        assertNotNull(spend)
        assertEquals(1_500_000L, spend!!.amountMinor)
    }

    @Test
    fun `YES Bank spend beats the Avl Lmt figure`() {
        val body = "INR 6,800.00 spent on YES BANK Card X3757 @UPI_DEVI RATNA " +
            "17-11-2026 11:08:43 am. Avl Lmt INR 373,633.00"
        val spend = TransactionParser.parse(
            "AD-YESBNK-S", body, TestFixtures.instant("2026-11-17"), zone
        )
        assertNotNull(spend)
        assertEquals(680_000L, spend!!.amountMinor)
    }

    @Test
    fun `ICICI transfer naming a credited payee is still a debit`() {
        val body = "ICICI Bank Acct XX457 debited for Rs 21000.00 on 01-Nov-26; " +
            "GANESH BALU CHO credited. UPI:673865146704."
        val spend = TransactionParser.parse(
            "AX-ICICIT-S", body, TestFixtures.instant("2026-11-01"), zone
        )
        assertNotNull(spend)
        assertEquals(2_100_000L, spend!!.amountMinor)
    }
}

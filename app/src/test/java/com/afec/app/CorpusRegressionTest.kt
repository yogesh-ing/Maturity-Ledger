package com.afec.app

import com.afec.app.domain.Spend
import com.afec.app.domain.TransactionParser
import com.afec.app.domain.TxnKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Replays a real 90-day SMS corpus copied off the device (src/test/resources/sms).
 *
 * Before the marketing/direction rules this corpus produced 166 "spends" and
 * ₹46,33,514 for November — ten ₹4,00,000 loan adverts plus salary credits.
 * These assertions are the guard against that coming back; the resource never
 * leaves the test source set, so it is not packaged into the APK.
 */
class CorpusRegressionTest {

    private val zone = ZoneId.of("Asia/Kolkata")
    private val november = YearMonth.of(2026, 11)

    private data class Row(val epoch: Long, val sender: String, val body: String)
    private data class Parsed(val sender: String, val spend: Spend)

    private fun corpus(): List<Row> {
        val stream = javaClass.getResourceAsStream("/sms/corpus_90d.tsv")
            ?: error("sms/corpus_90d.tsv missing from test resources")
        return stream.bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() }
            .map { line ->
                val first = line.indexOf('\t')
                val second = line.indexOf('\t', first + 1)
                Row(
                    epoch = line.substring(0, first).toLong(),
                    sender = line.substring(first + 1, second),
                    body = unescape(line.substring(second + 1))
                )
            }
    }

    private fun unescape(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    else -> { out.append(c); i++ }
                }
            } else {
                out.append(c); i++
            }
        }
        return out.toString()
    }

    private fun parsedFor(month: YearMonth): List<Parsed> = corpus().mapNotNull { row ->
        val received = Instant.ofEpochMilli(row.epoch)
        val day = ZonedDateTime.ofInstant(received, zone).toLocalDate()
        if (YearMonth.from(day) != month) return@mapNotNull null
        val spend = TransactionParser.parse(row.sender, row.body, received, zone)
            ?: return@mapNotNull null
        if (spend.kind != TxnKind.SPEND) return@mapNotNull null
        if (YearMonth.from(spend.occurredOn) != month) return@mapNotNull null
        Parsed(row.sender, spend)
    }

    @Test
    fun `corpus is the full 90-day pull`() {
        assertEquals(1_636, corpus().size)
    }

    @Test
    fun `november total stays in the plausible band`() {
        val parsed = parsedFor(november)
        val total = parsed.sumOf { it.spend.amountMinor }
        assertTrue("spend count exploded: ${parsed.size}", parsed.size in 80..160)
        assertTrue("total far too high: $total", total < 300_000_00L)
        assertTrue("total suspiciously low: $total", total > 50_000_00L)
    }

    @Test
    fun `no advert amount survives as a spend`() {
        val big = parsedFor(november).filter { it.spend.amountMinor >= 1_00_000_00L }
        assertTrue("marketing amounts leaked in: $big", big.isEmpty())
    }

    @Test
    fun `promotional senders never produce a spend`() {
        val offenders = parsedFor(november).filter { it.sender.trim().endsWith("-P", true) }
        assertTrue("promotional senders leaked in: ${offenders.map { it.sender }}", offenders.isEmpty())
    }

    @Test
    fun `the four lakh loan advert parses to nothing`() {
        val body = "Best deal alert! Get a Loan of Rs. 400000 on your HDFC Bank Credit Card " +
            "x2253 at the lowest rates! Check EMI: https://1.hdfcbank.example"
        assertNull(
            TransactionParser.parse("JD-HDFCBN-P", body, Instant.parse("2026-11-26T05:00:00Z"), zone)
        )
        assertNull(
            TransactionParser.parse("JD-HDFCBN-S", body, Instant.parse("2026-11-26T05:00:00Z"), zone)
        )
    }
}

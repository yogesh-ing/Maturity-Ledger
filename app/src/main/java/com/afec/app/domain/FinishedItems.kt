package com.afec.app.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Lifecycle of a *finished* row — a completed instrument or a delivered order.
 *
 * A finished card is useful for a few days and then it is just noise, but deleting it at
 * the same moment would lose history and hand a rescan the chance to rebuild it. So the
 * row is kept and only the view stops showing it:
 *
 *  - hidden from the lists once it is [HIDE_AFTER_DAYS] days old,
 *  - removed from the database once it is [KEEP_DAYS] days old.
 *
 * Age is counted in whole local calendar days, not milliseconds: an order delivered at
 * 23:00 must disappear at midnight, not at 23:00 ten days later.
 *
 * Pure Kotlin / java.time only — unit-tested on the JVM without Android.
 */
object FinishedItems {

    /** Days a finished card stays on screen before the views drop it. */
    const val HIDE_AFTER_DAYS = 10L

    /** Days a finished row stays in the database before the purge removes it. */
    const val KEEP_DAYS = 90L

    /** Whole calendar days between [anchorEpoch]'s date and [nowEpoch]'s date. */
    fun daysSince(
        anchorEpoch: Long,
        nowEpoch: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long = dateOf(nowEpoch, zone).toEpochDay() - dateOf(anchorEpoch, zone).toEpochDay()

    /**
     * True when a finished card should already be hidden: it is at least
     * [HIDE_AFTER_DAYS] calendar days old. A null anchor means "not finished yet".
     */
    fun isHidden(
        anchorEpoch: Long,
        nowEpoch: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean = daysSince(anchorEpoch, nowEpoch, zone) >= HIDE_AFTER_DAYS

    /** True when the row is past its [KEEP_DAYS] history window and may be purged. */
    fun isBeyondRetention(
        anchorEpoch: Long,
        nowEpoch: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean = daysSince(anchorEpoch, nowEpoch, zone) >= KEEP_DAYS

    /**
     * Start of the oldest day still inside the retention window. Purge queries delete
     * rows anchored before this instant, which is exactly [isBeyondRetention].
     */
    fun purgeCutoff(
        nowEpoch: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long = dateOf(nowEpoch, zone)
        .minusDays(KEEP_DAYS - 1)
        .atStartOfDay(zone)
        .toInstant()
        .toEpochMilli()

    private fun dateOf(epoch: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(epoch).atZone(zone).toLocalDate()
}

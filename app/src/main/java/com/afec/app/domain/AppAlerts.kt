package com.afec.app.domain

import java.security.MessageDigest

/**
 * Pure helpers for the Alerts tab, kept free of Android types so they are unit-testable.
 *
 * Notification text arrives with newlines and padding from the posting app; it is
 * normalised once on the way in, capped so the feed rows stay small, and given a
 * deterministic id so a re-post of the same notification can never duplicate a row.
 */
object AppAlerts {

    /** Longest text kept per notification. Enough for a body line, small enough for a row. */
    const val MAX_TEXT = 400

    /** Feed size cap: older rows are dropped instead of purged on a timer. */
    const val FEED_LIMIT = 200

    /** The same title+text posted again inside this window is treated as a re-post. */
    const val DUPLICATE_WINDOW_MS = 60_000L

    /** Collapse whitespace, trim, and cap. Blank input becomes null (nothing to show). */
    fun clean(raw: String?): String? {
        val collapsed = raw?.replace(WHITESPACE, " ")?.trim().orEmpty()
        if (collapsed.isEmpty()) return null
        if (collapsed.length <= MAX_TEXT) return collapsed
        return collapsed.take(MAX_TEXT - 1).trimEnd() + "…"
    }

    /** Stable row id for one posted notification. */
    fun dedupeKey(packageName: String, postedAtEpoch: Long, title: String?, text: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$packageName|$postedAtEpoch|${title.orEmpty()}|${text.orEmpty()}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(40)
    }

    private val WHITESPACE = Regex("\\s+")
}

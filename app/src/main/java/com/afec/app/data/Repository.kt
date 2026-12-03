package com.afec.app.data

import android.content.Context
import com.afec.app.domain.AppAlerts
import com.afec.app.domain.FinishedItems
import com.afec.app.domain.SmsParser
import com.afec.app.domain.DaySummary
import com.afec.app.domain.MonthSummary
import com.afec.app.domain.MonthlySpend
import com.afec.app.domain.MonthlyTotal
import com.afec.app.domain.OrderParser
import com.afec.app.domain.OrderStatus
import com.afec.app.domain.ParsedOrder
import com.afec.app.domain.Spend
import com.afec.app.domain.SpendCategory
import com.afec.app.domain.TransactionParser
import com.afec.app.domain.TxnKind
import com.afec.app.notifications.AlarmScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/**
 * MVVM Repository (PRD §07): single source of truth over Room.
 * Also owns alarm (re)scheduling so every mutation keeps notifications correct.
 * Never logs raw SMS / amounts (PRD §11 — no sensitive logging).
 */
class AfecRepository(context: Context) {
    private val appContext = context.applicationContext
    private val db = AFECDatabase.getInstance(appContext)
    private val instruments = db.instrumentDao()
    private val sms = db.smsDao()
    private val spends = db.spendDao()
    private val orders = db.orderDao()
    private val alerts = db.appAlertDao()
    private val prefs = db.preferenceDao()
    private val patterns = db.patternDao()
    private val scheduler = AlarmScheduler(appContext)

    fun observeInstruments(): Flow<List<TrackedInstrument>> = instruments.observeAll()
    fun observeInstrument(id: String): Flow<TrackedInstrument?> = instruments.observeById(id)
    fun observeQueue(): Flow<List<SmsMessage>> = sms.observePending()
    fun observeOrders(): Flow<List<OrderRecord>> = orders.observeAll()
    fun observeWatchedApps(): Flow<List<WatchedApp>> = alerts.observeWatched()
    fun observeAppNotifications(): Flow<List<AppNotificationRecord>> =
        alerts.observeNotifications()

    /** Alerts tab: follow or unfollow one app. Unfollowing keeps the feed rows it produced. */
    suspend fun setAppWatched(packageName: String, label: String, watched: Boolean) =
        withContext(Dispatchers.IO) {
            if (watched) alerts.addWatched(WatchedApp(packageName, label))
            else alerts.removeWatched(packageName)
        }

    suspend fun clearAppNotifications() = withContext(Dispatchers.IO) {
        alerts.clearNotifications()
    }

    /**
     * Called by the notification listener for every post. The watch list is checked here,
     * not in the service, so an app that is not followed never reaches the database.
     */
    suspend fun recordAppNotification(
        packageName: String,
        appLabel: String,
        title: String?,
        text: String?,
        postedAtEpoch: Long
    ) = withContext(Dispatchers.IO) {
        if (alerts.watchedCount(packageName) == 0) return@withContext
        val cleanTitle = AppAlerts.clean(title) ?: AppAlerts.clean(appLabel) ?: packageName
        val cleanText = AppAlerts.clean(text)
        if (alerts.duplicatesSince(
                packageName = packageName,
                title = cleanTitle,
                text = cleanText,
                since = postedAtEpoch - AppAlerts.DUPLICATE_WINDOW_MS
            ) > 0
        ) return@withContext
        alerts.insertNotification(
            AppNotificationRecord(
                id = AppAlerts.dedupeKey(packageName, postedAtEpoch, cleanTitle, cleanText),
                packageName = packageName,
                appLabel = appLabel,
                title = cleanTitle,
                text = cleanText,
                postedAtEpoch = postedAtEpoch
            )
        )
        alerts.trimTo(AppAlerts.FEED_LIMIT)
    }
    fun observePreferences(): Flow<NotificationPreference> =
        prefs.observe().map { it ?: NotificationPreference() }

    suspend fun getPreferences(): NotificationPreference = prefs.get() ?: NotificationPreference()
    suspend fun savePreferences(p: NotificationPreference) {
        prefs.upsert(p)
        rescheduleAll()
    }

    suspend fun seedPatternsIfEmpty() {
        if (patterns.count() == 0) {
            patterns.insertAll(SmsParser.KNOWN_SENDERS.keys.map {
                ParserPattern(bankSenderId = it, baseConfidenceWeight = 30)
            })
        }
    }

    /** Entry point for every parsed SMS (live receiver, historical scan, tests). */
    suspend fun ingestSms(sender: String, body: String, receivedAtEpoch: Long): IngestResult {
        // The SMS timestamp is the transaction date. LocalDate.now() stamped every
        // backfilled message with today, which emptied last month's overview.
        val sentOn = java.time.Instant.ofEpochMilli(receivedAtEpoch)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDate()

        // Pluggable ParserPattern weights (PRD S07/S14): seeded + correction-tuned per sender.
        val dbPatterns = patterns.getAll()
        val upperSender = sender.uppercase(java.util.Locale.ROOT)
        val matched = dbPatterns.firstOrNull { upperSender.contains(it.bankSenderId.uppercase(java.util.Locale.ROOT)) }
        val outcome = if (matched != null) {
            SmsParser.parse(sender, body, sentOn, senderWeight = matched.baseConfidenceWeight)
        } else {
            SmsParser.parse(sender, body, sentOn)
        }
        val fields = outcome.fields
        val msg = SmsMessage(
            rawBody = body,
            sender = sender,
            receivedAtEpoch = receivedAtEpoch,
            parseResult = when {
                fields == null -> ParseResult.FAILED
                outcome.confidence >= 85 -> ParseResult.SUCCESS
                else -> ParseResult.PARTIAL
            },
            extractedFields = fields?.let { extractedJson(it, outcome.confidence) },
            confidenceScore = outcome.confidence,
            userAction = if (outcome.route == SmsParser.Route.VERIFICATION_QUEUE)
                SmsUserAction.PENDING else SmsUserAction.APPROVED
        )
        sms.insert(msg)
        // Spend ledger is written here, once per message. The Expenses tab then reads
        // stored amounts and dates and never re-parses SMS text on open.
        msg.toSpendRecord()?.let { spends.insertAll(listOf(it)) }
        // Orders tab: one row per order, merged across shipped/delivered notices.
        msg.toOrderRecord()?.let { upsertOrder(it) }

        return when (outcome.route) {
            SmsParser.Route.AUTO_ADD -> {
                val item = upsertFromParsed(requireNotNull(fields), msg.id, outcome.confidence)
                IngestResult.AutoAdded(item)
            }
            SmsParser.Route.VERIFICATION_QUEUE -> IngestResult.Queued(msg)
            SmsParser.Route.SILENT_LOG -> IngestResult.SilentlyLogged(msg)
        }
    }

    /** Duplicate-aware insert (PRD §12): same amount+date+institution updates in place. */
    private suspend fun upsertFromParsed(
        f: SmsParser.ParsedFields, smsId: String, confidence: Int
    ): TrackedInstrument {
        val existing = instruments.findDuplicate(f.maturityDateEpoch, f.institutionName, f.principalAmount)
        val item = if (existing != null) {
            existing.copy(
                sourceSmsId = smsId, confidenceScore = confidence,
                updatedAt = System.currentTimeMillis()
            )
        } else {
            TrackedInstrument(
                title = f.title, institutionName = f.institutionName,
                instrumentType = f.instrumentType, principalAmount = f.principalAmount,
                maturityDateEpoch = f.maturityDateEpoch,
                source = InstrumentSource.SMS_PARSED, sourceSmsId = smsId,
                confidenceScore = confidence,
                status = if (f.maturityDateEpoch < startOfToday()) InstrumentStatus.OVERDUE
                else InstrumentStatus.ACTIVE
            )
        }
        if (existing != null) instruments.update(item) else instruments.insert(item)
        scheduler.scheduleFor(item, getPreferences())
        return item
    }

    /** Queue action: Approve & Add (PRD §05 Screen 02), with any user-edited fields. */
    suspend fun approveSms(msg: SmsMessage, edited: TrackedInstrument): TrackedInstrument {
        recordCorrection(msg, edited)
        val item = edited.copy(
            source = InstrumentSource.SMS_PARSED, sourceSmsId = msg.id,
            status = if (edited.maturityDateEpoch < startOfToday()) InstrumentStatus.OVERDUE
            else InstrumentStatus.ACTIVE
        )
        instruments.insert(item)
        sms.update(msg.copy(userAction = SmsUserAction.APPROVED, parseResult = ParseResult.SUCCESS))
        scheduler.scheduleFor(item, getPreferences())
        return item
    }

    /**
     * PRD S04 error recovery: user corrections feed back into local heuristic weighting.
     * Edited date/amount -> trust this sender less (-5, floor 10); clean approve -> trust more (+2, cap 40).
     */
    private suspend fun recordCorrection(msg: SmsMessage, edited: TrackedInstrument) {
        val draft = draftFromSms(msg) ?: return
        val corrected = draft.maturityDateEpoch != edited.maturityDateEpoch ||
            draft.principalAmount != edited.principalAmount || draft.title != edited.title
        val upperSender = msg.sender.uppercase(java.util.Locale.ROOT)
        val existing = patterns.getAll()
            .firstOrNull { upperSender.contains(it.bankSenderId.uppercase(java.util.Locale.ROOT)) }
        val senderId = existing?.bankSenderId
            ?: msg.sender.filter { it.isLetterOrDigit() }.take(12).ifBlank { "UNKNOWN" }
        val newWeight = if (corrected) {
            ((existing?.baseConfidenceWeight ?: 30) - 5).coerceAtLeast(10)
        } else {
            ((existing?.baseConfidenceWeight ?: 30) + 2).coerceAtMost(40)
        }
        patterns.insertAll(listOf(
            (existing ?: ParserPattern(bankSenderId = senderId))
                .copy(bankSenderId = senderId, baseConfidenceWeight = newWeight)
        ))
    }

    suspend fun dismissSms(msg: SmsMessage) =
        sms.update(msg.copy(userAction = SmsUserAction.DISMISSED))

    suspend fun getSms(id: String): SmsMessage? = sms.getById(id)

    suspend fun saveInstrument(item: TrackedInstrument) {
        val stamped = item.copy(updatedAt = System.currentTimeMillis())
        if (instruments.getById(item.id) == null) instruments.insert(stamped) else instruments.update(stamped)
        scheduler.scheduleFor(stamped, getPreferences())
    }

    suspend fun markCompleted(item: TrackedInstrument) {
        val done = item.copy(status = InstrumentStatus.COMPLETED, updatedAt = System.currentTimeMillis())
        instruments.update(done)
        scheduler.cancelFor(done)
    }

    /** FR-05: one-click rollover to the next yearly cycle. */
    suspend fun renewYearly(item: TrackedInstrument) {
        val rolled = item.copy(
            maturityDateEpoch = plusOneYear(item.maturityDateEpoch),
            status = InstrumentStatus.ACTIVE, notificationsSent = emptyList(),
            deletedAtEpoch = null, updatedAt = System.currentTimeMillis()
        )
        instruments.update(rolled)
        scheduler.scheduleFor(rolled, getPreferences())
    }

    /** FR-08: soft-delete into Archived (recoverable 30 days). */
    suspend fun archive(item: TrackedInstrument) {
        val archived = item.copy(
            status = InstrumentStatus.DISMISSED, deletedAtEpoch = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        instruments.update(archived)
        scheduler.cancelFor(archived)
    }

    suspend fun restore(item: TrackedInstrument) {
        val back = item.copy(
            status = if (item.maturityDateEpoch < startOfToday()) InstrumentStatus.OVERDUE
            else InstrumentStatus.ACTIVE,
            deletedAtEpoch = null, updatedAt = System.currentTimeMillis()
        )
        instruments.update(back)
        scheduler.scheduleFor(back, getPreferences())
    }

    suspend fun deleteForever(item: TrackedInstrument) {
        scheduler.cancelFor(item)
        instruments.deleteById(item.id)
    }

    suspend fun markMilestoneSent(item: TrackedInstrument, offsetDays: Int) {
        if (offsetDays !in item.notificationsSent) {
            instruments.update(
                item.copy(notificationsSent = item.notificationsSent + offsetDays)
            )
        }
    }

    suspend fun rescheduleAll() {
        val pref = getPreferences()
        instruments.getAll()
            .filter { it.status == InstrumentStatus.ACTIVE || it.status == InstrumentStatus.OVERDUE }
            .forEach { scheduler.scheduleFor(it, pref) }
    }

    /**
     * Spend overview (money out only) for one month, aggregated from the spend ledger.
     */
    /** User action: the order arrived, even though no SMS said so (or said nothing usable). */
    suspend fun markOrderDelivered(order: OrderRecord) {
        orders.update(
            order.copy(
                status = OrderStatus.DELIVERED.name,
                deliveredAtEpoch = System.currentTimeMillis()
            )
        )
    }

    /** Backfill the Orders table once for databases written before the tab existed. */
    suspend fun ensureOrderLedger() = withContext(Dispatchers.IO) {
        if (orders.count() > 0) return@withContext
        rebuildOrderLedger()
    }

    /**
     * Explicit user-requested rescan: re-derive orders from stored SMS. Existing rows are
     * merged, never replaced, so a manual "delivered" mark survives a rescan.
     */
    suspend fun rebuildOrderLedger() = withContext(Dispatchers.IO) {
        sms.since(0L).forEach { row -> row.toOrderRecord()?.let { upsertOrder(it) } }
    }

    /**
     * Merge-aware insert: a later "delivered" SMS for the same order id / AWB advances the
     * existing row; a manual delivery mark is never cleared.
     */
    private suspend fun upsertOrder(candidate: OrderRecord) {
        // Past the history window: never re-create a purged row, not even on a rescan.
        val deliveredAt = candidate.deliveredAtEpoch
        if (deliveredAt != null &&
            FinishedItems.isBeyondRetention(deliveredAt, System.currentTimeMillis())
        ) return
        val all = orders.getAll()
        val existing = all.firstOrNull { it.id == candidate.id }
            ?: candidate.orderNumber?.let { n -> all.firstOrNull { it.orderNumber == n } }
            ?: candidate.awb?.let { a -> all.firstOrNull { it.awb == a } }
        if (existing == null) {
            orders.insert(candidate)
            return
        }
        val delivered = existing.deliveredAtEpoch != null || candidate.deliveredAtEpoch != null
        val candidateRank = runCatching { OrderStatus.valueOf(candidate.status).rank }
            .getOrDefault(OrderStatus.PLACED.rank)
        val existingRank = runCatching { OrderStatus.valueOf(existing.status).rank }
            .getOrDefault(OrderStatus.PLACED.rank)
        orders.update(
            existing.copy(
                merchant = candidate.merchant.ifBlank { existing.merchant },
                itemSummary = candidate.itemSummary ?: existing.itemSummary,
                amountMinor = candidate.amountMinor ?: existing.amountMinor,
                orderNumber = candidate.orderNumber ?: existing.orderNumber,
                awb = candidate.awb ?: existing.awb,
                trackingUrl = candidate.trackingUrl ?: existing.trackingUrl,
                expectedDeliveryEpoch =
                    candidate.expectedDeliveryEpoch ?: existing.expectedDeliveryEpoch,
                status = if (delivered) OrderStatus.DELIVERED.name
                else candidate.status.takeIf { candidateRank > existingRank } ?: existing.status,
                deliveredAtEpoch = existing.deliveredAtEpoch ?: candidate.deliveredAtEpoch,
                orderedAtEpoch = minOf(existing.orderedAtEpoch, candidate.orderedAtEpoch)
            )
        )
    }

    private fun SmsMessage.toOrderRecord(): OrderRecord? {
        val zone = java.time.ZoneId.systemDefault()
        val receivedDate = java.time.Instant.ofEpochMilli(receivedAtEpoch).atZone(zone).toLocalDate()
        val parsed = OrderParser.parse(sender, rawBody, receivedDate) ?: return null
        return OrderRecord(
            id = orderKey(parsed, receivedAtEpoch),
            merchant = parsed.merchant,
            itemSummary = parsed.itemSummary,
            amountMinor = parsed.amountMinor,
            orderNumber = parsed.orderNumber,
            awb = parsed.awb,
            trackingUrl = parsed.trackingUrl,
            status = parsed.status.name,
            orderedAtEpoch = receivedAtEpoch,
            expectedDeliveryEpoch = OrderParser.expectedDeliveryEpoch(parsed, zone),
            deliveredAtEpoch =
                if (parsed.status == OrderStatus.DELIVERED) receivedAtEpoch else null,
            sender = sender
        )
    }

    private fun orderKey(parsed: ParsedOrder, receivedAtEpoch: Long): String =
        parsed.awb?.let { "awb:$it" }
            ?: parsed.orderNumber?.let { "ord:$it" }
            ?: "m:${parsed.merchant.lowercase(java.util.Locale.ROOT)}|$receivedAtEpoch"

    suspend fun getSpendForMonth(month: YearMonth): MonthlyTotal = withContext(Dispatchers.IO) {
        ensureSpendLedger()
        MonthlySpend.summarize(ledgerSpends(), month)
    }

    /** Ledger rows as domain objects. No SMS parsing happens here. */
    private suspend fun ledgerSpends(): List<Spend> = spends.getAll().map { it.toSpend() }

    /**
     * One-time backfill for databases written before the ledger existed: build it from the
     * stored SMS once, then leave it alone. Later opens read the ledger only.
     */
    private suspend fun ensureSpendLedger() {
        if (spends.count() > 0) return
        val rows = sms.since(0L)
        if (rows.isEmpty()) return
        spends.insertAll(rows.mapNotNull { it.toSpendRecord() })
    }

    /** Explicit user-requested rescan: rebuild the ledger from stored SMS. */
    suspend fun rebuildSpendLedger() = withContext(Dispatchers.IO) {
        spends.clearAll()
        spends.insertAll(sms.since(0L).mapNotNull { it.toSpendRecord() })
    }

    /** Month list: gross spend per month, newest first (refunds not netted). */
    suspend fun getSpendMonths(): List<MonthSummary> = withContext(Dispatchers.IO) {
        ensureSpendLedger()
        MonthlySpend.summarizeMonths(ledgerSpends())
    }

    /** Day list for one month, newest day first; refunds are skipped by design. */
    suspend fun getSpendDays(month: YearMonth): List<DaySummary> = withContext(Dispatchers.IO) {
        ensureSpendLedger()
        MonthlySpend.summarizeDays(ledgerSpends(), month)
    }

    /**
     * §11 maintenance. Only archived instruments expire after their 30-day window:
     * stored SMS and the spend ledger are never deleted by the app, because the SMS
     * inbox is the user's and the ledger is what the overview reports.
     */
    suspend fun runPurge() {
        val now = System.currentTimeMillis()
        instruments.purgeArchivedBefore(now - 30L * 24 * 60 * 60 * 1000)
        // Finished rows are hidden by the views after 10 days but stay queryable for the
        // history window; only then are they deleted. Deleting earlier would let the SMS
        // rescan rebuild them anyway.
        val finishedCutoff = FinishedItems.purgeCutoff(now)
        instruments.purgeCompletedBefore(finishedCutoff)
        orders.purgeDeliveredBefore(finishedCutoff)
    }

    /** §11 explicit data deletion ("Reset Local Data"). */
    suspend fun resetAllData() {
        instruments.getAll().forEach { scheduler.cancelFor(it) }
        instruments.clearAll()
        sms.clearAll()
        spends.clearAll()
        orders.clearAll()
        alerts.clearNotifications()
        alerts.clearWatched()
        prefs.clearAll()
    }

    suspend fun allInstruments(): List<TrackedInstrument> = instruments.getAll()

    private fun startOfToday(): Long =
        LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun plusOneYear(epoch: Long): Long {
        val z = java.time.ZoneId.systemDefault()
        return java.time.Instant.ofEpochMilli(epoch).atZone(z).toLocalDate()
            .plusYears(1).atStartOfDay(z).toInstant().toEpochMilli()
    }

    /** Deterministic id so re-scanning the same message never creates a second row. */
    private fun spendRecordId(sender: String, epoch: Long, body: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$sender|$epoch|$body".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(40)
    }

    private fun SmsMessage.toSpendRecord(): SpendRecord? {
        val spend = TransactionParser.parse(
            sender = sender,
            body = rawBody,
            receivedAt = java.time.Instant.ofEpochMilli(receivedAtEpoch),
            zone = java.time.ZoneId.systemDefault()
        ) ?: return null
        return SpendRecord(
            id = spendRecordId(sender, receivedAtEpoch, rawBody),
            sender = sender,
            receivedAtEpoch = receivedAtEpoch,
            occurredOnEpochDay = spend.occurredOn.toEpochDay(),
            amountMinor = spend.amountMinor,
            kind = spend.kind.name,
            merchant = spend.merchant,
            category = spend.category.name
        )
    }

    private fun SpendRecord.toSpend(): Spend = Spend(
        amountMinor = amountMinor,
        kind = runCatching { TxnKind.valueOf(kind) }.getOrDefault(TxnKind.SPEND),
        occurredOn = LocalDate.ofEpochDay(occurredOnEpochDay),
        merchant = merchant,
        category = runCatching { SpendCategory.valueOf(category) }
            .getOrDefault(SpendCategory.OTHER)
    )

    sealed interface IngestResult {
        data class AutoAdded(val item: TrackedInstrument) : IngestResult
        data class Queued(val msg: SmsMessage) : IngestResult
        data class SilentlyLogged(val msg: SmsMessage) : IngestResult
    }

    companion object {
        fun extractedJson(f: SmsParser.ParsedFields, confidence: Int): String = JSONObject().apply {
            put("title", f.title)
            put("institutionName", f.institutionName)
            put("instrumentType", f.instrumentType.name)
            put("principalAmount", f.principalAmount ?: JSONObject.NULL)
            put("maturityDateEpoch", f.maturityDateEpoch)
            put("confidence", confidence)
        }.toString()

        /** Decode queue preview JSON back into a draft instrument. */
        fun draftFromSms(msg: SmsMessage): TrackedInstrument? {
            val j = runCatching { JSONObject(msg.extractedFields ?: return null) }.getOrNull() ?: return null
            return TrackedInstrument(
                title = j.optString("title", "Expiry"),
                institutionName = j.optString("institutionName", msg.sender),
                instrumentType = runCatching {
                    InstrumentType.valueOf(j.optString("instrumentType"))
                }.getOrDefault(InstrumentType.OTHER),
                principalAmount = if (j.isNull("principalAmount")) null else j.optDouble("principalAmount"),
                maturityDateEpoch = j.optLong("maturityDateEpoch"),
                source = InstrumentSource.SMS_PARSED, sourceSmsId = msg.id,
                confidenceScore = msg.confidenceScore
            )
        }
    }
}

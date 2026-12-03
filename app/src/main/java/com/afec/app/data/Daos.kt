package com.afec.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackedInstrumentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: TrackedInstrument)

    @Update
    suspend fun update(item: TrackedInstrument)

    @Query("SELECT * FROM tracked_instruments ORDER BY maturityDateEpoch ASC")
    fun observeAll(): Flow<List<TrackedInstrument>>

    @Query("SELECT * FROM tracked_instruments ORDER BY maturityDateEpoch ASC")
    suspend fun getAll(): List<TrackedInstrument>

    @Query("SELECT * FROM tracked_instruments WHERE id = :id")
    suspend fun getById(id: String): TrackedInstrument?

    @Query("SELECT * FROM tracked_instruments WHERE id = :id")
    fun observeById(id: String): Flow<TrackedInstrument?>

    /** Duplicate detection (PRD §12): same amount + date + institution. */
    @Query(
        "SELECT * FROM tracked_instruments WHERE status IN ('ACTIVE','OVERDUE') " +
            "AND maturityDateEpoch = :maturity AND institutionName = :institution " +
            "AND ((:amount IS NULL AND principalAmount IS NULL) OR principalAmount = :amount) LIMIT 1"
    )
    suspend fun findDuplicate(maturity: Long, institution: String, amount: Double?): TrackedInstrument?

    @Query("DELETE FROM tracked_instruments WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM tracked_instruments WHERE deletedAtEpoch IS NOT NULL AND deletedAtEpoch < :cutoff")
    suspend fun purgeArchivedBefore(cutoff: Long)

    /**
     * History window for finished items: a completed instrument is removed once it is
     * past [com.afec.app.domain.FinishedItems.KEEP_DAYS] days old. The dashboard hides it
     * much earlier, at [com.afec.app.domain.FinishedItems.HIDE_AFTER_DAYS] days.
     */
    @Query(
        "DELETE FROM tracked_instruments WHERE status = 'COMPLETED' " +
            "AND maturityDateEpoch < :cutoff"
    )
    suspend fun purgeCompletedBefore(cutoff: Long)

    @Query("DELETE FROM tracked_instruments")
    suspend fun clearAll()
}

@Dao
interface SmsMessageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(msg: SmsMessage)

    @Update
    suspend fun update(msg: SmsMessage)

    /** Verification Queue (FR-09): medium-confidence parses awaiting approval. */
    @Query("SELECT * FROM sms_messages WHERE userAction = 'PENDING' ORDER BY receivedAtEpoch DESC")
    fun observePending(): Flow<List<SmsMessage>>

    @Query("SELECT * FROM sms_messages WHERE id = :id")
    suspend fun getById(id: String): SmsMessage?

    /** All stored SMS (used by the spend overview; survives only within the 30-day purge window). */
    @Query("SELECT * FROM sms_messages")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<SmsMessage>>

    @Query("SELECT * FROM sms_messages WHERE receivedAtEpoch >= :cutoff")
    suspend fun since(cutoff: Long): List<SmsMessage>

    @Query("SELECT COUNT(*) FROM sms_messages")
    suspend fun count(): Int

    @Query("DELETE FROM sms_messages")
    suspend fun clearAll()
}

@Dao
interface SpendRecordDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<SpendRecord>)

    @Query("SELECT * FROM spend_records ORDER BY occurredOnEpochDay DESC")
    suspend fun getAll(): List<SpendRecord>

    @Query("SELECT COUNT(*) FROM spend_records")
    suspend fun count(): Int

    @Query("DELETE FROM spend_records")
    suspend fun clearAll()
}

@Dao
interface OrderRecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: OrderRecord)

    @Update
    suspend fun update(row: OrderRecord)

    /** Newest order first; the Orders tab splits open vs delivered itself. */
    @Query("SELECT * FROM order_records ORDER BY orderedAtEpoch DESC")
    fun observeAll(): Flow<List<OrderRecord>>

    @Query("SELECT * FROM order_records ORDER BY orderedAtEpoch DESC")
    suspend fun getAll(): List<OrderRecord>

    @Query("SELECT COUNT(*) FROM order_records")
    suspend fun count(): Int

    /** Delivered orders leave the database after their 90-day history window. */
    @Query(
        "DELETE FROM order_records WHERE deliveredAtEpoch IS NOT NULL " +
            "AND deliveredAtEpoch < :cutoff"
    )
    suspend fun purgeDeliveredBefore(cutoff: Long)

    @Query("DELETE FROM order_records")
    suspend fun clearAll()
}

@Dao
interface AppAlertDao {
    @Query("SELECT * FROM watched_apps ORDER BY label COLLATE NOCASE ASC")
    fun observeWatched(): Flow<List<WatchedApp>>

    @Query("SELECT * FROM watched_apps ORDER BY label COLLATE NOCASE ASC")
    suspend fun getWatched(): List<WatchedApp>

    @Query("SELECT COUNT(*) FROM watched_apps WHERE packageName = :packageName")
    suspend fun watchedCount(packageName: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addWatched(app: WatchedApp)

    @Query("DELETE FROM watched_apps WHERE packageName = :packageName")
    suspend fun removeWatched(packageName: String)

    @Query("DELETE FROM watched_apps")
    suspend fun clearWatched()

    /** Newest first, capped by [com.afec.app.domain.AppAlerts.FEED_LIMIT] at insert time. */
    @Query("SELECT * FROM app_notifications ORDER BY postedAtEpoch DESC LIMIT 200")
    fun observeNotifications(): Flow<List<AppNotificationRecord>>

    /** A repeated post of the same title/text inside the de-duplication window. */
    @Query(
        "SELECT COUNT(*) FROM app_notifications WHERE packageName = :packageName " +
            "AND title = :title AND COALESCE(text, '') = COALESCE(:text, '') " +
            "AND postedAtEpoch >= :since"
    )
    suspend fun duplicatesSince(
        packageName: String,
        title: String,
        text: String?,
        since: Long
    ): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(row: AppNotificationRecord)

    @Query(
        "DELETE FROM app_notifications WHERE id NOT IN " +
            "(SELECT id FROM app_notifications ORDER BY postedAtEpoch DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM app_notifications")
    suspend fun clearNotifications()
}

@Dao
interface NotificationPreferenceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pref: NotificationPreference)

    @Query("SELECT * FROM notification_preferences WHERE id = :id")
    fun observe(id: String = NotificationPreference.SINGLETON_ID): Flow<NotificationPreference?>

    @Query("SELECT * FROM notification_preferences WHERE id = :id")
    suspend fun get(id: String = NotificationPreference.SINGLETON_ID): NotificationPreference?

    @Query("DELETE FROM notification_preferences")
    suspend fun clearAll()
}

@Dao
interface ParserPatternDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(patterns: List<ParserPattern>)

    @Query("SELECT * FROM parser_patterns")
    suspend fun getAll(): List<ParserPattern>

    @Query("SELECT COUNT(*) FROM parser_patterns")
    suspend fun count(): Int
}

package com.afec.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/*
 * PRD SS11: Room DB encrypted at rest with SQLCipher; the passphrase is wrapped
 * by an Android Keystore AES-256-GCM key (see DatabaseKeyProvider).
 * The encrypted database uses a new file name: the pre-encryption plain database
 * (dev builds only, never released) is deleted on first launch of this build.
 * No network permission is declared, so data cannot leave the device (SS09/SS11).
 */
@Database(
    entities = [
        TrackedInstrument::class,
        SmsMessage::class,
        NotificationPreference::class,
        ParserPattern::class,
        SpendRecord::class,
        OrderRecord::class,
        WatchedApp::class,
        AppNotificationRecord::class
    ],
    version = 5,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AFECDatabase : RoomDatabase() {
    abstract fun instrumentDao(): TrackedInstrumentDao
    abstract fun smsDao(): SmsMessageDao
    abstract fun preferenceDao(): NotificationPreferenceDao
    abstract fun patternDao(): ParserPatternDao
    abstract fun spendDao(): SpendRecordDao
    abstract fun orderDao(): OrderRecordDao
    abstract fun appAlertDao(): AppAlertDao

    companion object {
        @Volatile private var INSTANCE: AFECDatabase? = null

        /** v2 adds the persisted spend ledger; existing local data is preserved. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spend_records` (" +
                        "`id` TEXT NOT NULL, `sender` TEXT NOT NULL, " +
                        "`receivedAtEpoch` INTEGER NOT NULL, `occurredOnEpochDay` INTEGER NOT NULL, " +
                        "`amountMinor` INTEGER NOT NULL, `kind` TEXT NOT NULL, " +
                        "`merchant` TEXT, `category` TEXT NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
            }
        }

        /**
         * v3 recreates the spend ledger. The ledger is derived from stored SMS, so it can
         * always be rebuilt ("Rescan"), and recreating it also repairs databases left at an
         * earlier v2 layout by a pre-release build, whose identity hash would otherwise
         * abort the open with "Room cannot verify the data integrity".
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `spend_records`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `spend_records` (" +
                        "`id` TEXT NOT NULL, `sender` TEXT NOT NULL, " +
                        "`receivedAtEpoch` INTEGER NOT NULL, `occurredOnEpochDay` INTEGER NOT NULL, " +
                        "`amountMinor` INTEGER NOT NULL, `kind` TEXT NOT NULL, " +
                        "`merchant` TEXT, `category` TEXT NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
            }
        }

        /** v4 adds the Orders ledger and the quick-commerce skip setting. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `notification_preferences` ADD COLUMN " +
                        "`skipQuickCommerceOrders` INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `order_records` (" +
                        "`id` TEXT NOT NULL, `merchant` TEXT NOT NULL, `itemSummary` TEXT, " +
                        "`amountMinor` INTEGER, `orderNumber` TEXT, `awb` TEXT, " +
                        "`trackingUrl` TEXT, `status` TEXT NOT NULL, " +
                        "`orderedAtEpoch` INTEGER NOT NULL, `expectedDeliveryEpoch` INTEGER, " +
                        "`deliveredAtEpoch` INTEGER, `sender` TEXT NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
            }
        }

        /** v5 adds the Alerts tab: the followed-app list and its notification feed. */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watched_apps` (" +
                        "`packageName` TEXT NOT NULL, `label` TEXT NOT NULL, " +
                        "`addedAtEpoch` INTEGER NOT NULL, PRIMARY KEY(`packageName`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `app_notifications` (" +
                        "`id` TEXT NOT NULL, `packageName` TEXT NOT NULL, " +
                        "`appLabel` TEXT NOT NULL, `title` TEXT NOT NULL, `text` TEXT, " +
                        "`postedAtEpoch` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
            }
        }

        fun getInstance(context: Context): AFECDatabase =
            INSTANCE ?: synchronized(this) {
                val appContext = context.applicationContext
                runCatching { System.loadLibrary("sqlcipher") }
                appContext.deleteDatabase("afec-database") // legacy plain DB from dev builds
                INSTANCE ?: Room.databaseBuilder(
                    appContext,
                    AFECDatabase::class.java,
                    "afec-secure-database"
                ).openHelperFactory(
                    SupportOpenHelperFactory(DatabaseKeyProvider.passphrase(appContext))
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration()
                    .build().also { INSTANCE = it }
            }
    }
}

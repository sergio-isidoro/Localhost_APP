package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import com.example.data.model.TrafficLog

@Database(
    entities = [
        ServerInstance::class,
        TrafficLog::class,
        ServerUser::class,
        ServerSession::class,
        ServerDataRecord::class,
        BabyFeedUser::class,
        BabyFeedSession::class,
        BabyFeedData::class,
        BabyFeedPushSubscription::class,
        BabyFeedPushEvent::class
    ],
    version = 7,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverDao(): ServerDao
    abstract fun trafficLogDao(): TrafficLogDao
    abstract fun serverBackendDao(): ServerBackendDao
    abstract fun babyFeedDao(): BabyFeedDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE servers ADD COLUMN backendApiEnabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `server_users` (
                        `serverId` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `passwordSalt` TEXT NOT NULL,
                        `passwordHash` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastLoginAt` INTEGER,
                        PRIMARY KEY(`serverId`, `username`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `server_sessions` (
                        `token` TEXT NOT NULL,
                        `serverId` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`token`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `server_data_records` (
                        `serverId` TEXT NOT NULL,
                        `collection` TEXT NOT NULL,
                        `recordKey` TEXT NOT NULL,
                        `ownerUsername` TEXT,
                        `payloadJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`serverId`, `collection`, `recordKey`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE servers ADD COLUMN pythonEnabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE servers ADD COLUMN babyFeedApiEnabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `babyfeed_users` (
                        `username` TEXT NOT NULL,
                        `salt` TEXT NOT NULL,
                        `hash` TEXT NOT NULL,
                        `iterations` INTEGER NOT NULL,
                        `created` INTEGER NOT NULL,
                        PRIMARY KEY(`username`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `babyfeed_sessions` (
                        `tokenHash` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `created` INTEGER NOT NULL,
                        `seen` INTEGER NOT NULL,
                        PRIMARY KEY(`tokenHash`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `babyfeed_data` (
                        `username` TEXT NOT NULL,
                        `rev` INTEGER NOT NULL,
                        `updated` INTEGER NOT NULL,
                        `json` TEXT NOT NULL,
                        PRIMARY KEY(`username`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE servers ADD COLUMN spaFallback INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE servers ADD COLUMN httpRedirectHttps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE servers ADD COLUMN autoStartOnBoot INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE babyfeed_users ADD COLUMN recoverySalt TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE babyfeed_users ADD COLUMN recoveryHash TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE babyfeed_users ADD COLUMN recoveryIterations INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `babyfeed_push_subs` (
                        `endpoint` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `p256dh` TEXT NOT NULL,
                        `auth` TEXT NOT NULL,
                        `added` INTEGER NOT NULL,
                        PRIMARY KEY(`endpoint`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `babyfeed_push_events` (
                        `username` TEXT NOT NULL,
                        `id` TEXT NOT NULL,
                        `at` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `silent` INTEGER NOT NULL,
                        PRIMARY KEY(`username`, `id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE servers ADD COLUMN corsAllowedOrigins TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE servers ADD COLUMN requireAuthForDataApi INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE servers ADD COLUMN basicAuthUsername TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE servers ADD COLUMN basicAuthPasswordHash TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE servers ADD COLUMN basicAuthSalt TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE servers ADD COLUMN allowedClientIps TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "localhost_servers.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

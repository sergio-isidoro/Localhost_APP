package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import kotlinx.coroutines.flow.Flow

@Dao
interface BabyFeedDao {

    @Query("SELECT * FROM babyfeed_users ORDER BY created DESC")
    fun observeAllUsers(): Flow<List<BabyFeedUser>>

    @Query("SELECT * FROM babyfeed_sessions ORDER BY seen DESC")
    fun observeAllSessions(): Flow<List<BabyFeedSession>>

    @Query("SELECT * FROM babyfeed_data ORDER BY updated DESC")
    fun observeAllData(): Flow<List<BabyFeedData>>

    @Query("SELECT * FROM babyfeed_push_subs ORDER BY added DESC")
    fun observeAllPushSubs(): Flow<List<BabyFeedPushSubscription>>

    @Query("SELECT * FROM babyfeed_push_events ORDER BY `at` ASC")
    fun observeAllPushEvents(): Flow<List<BabyFeedPushEvent>>

    @Query("SELECT * FROM babyfeed_users ORDER BY created DESC")
    fun getAllUsers(): List<BabyFeedUser>

    @Query("SELECT * FROM babyfeed_sessions ORDER BY seen DESC")
    fun getAllSessions(): List<BabyFeedSession>

    @Query("SELECT * FROM babyfeed_data ORDER BY updated DESC")
    fun getAllData(): List<BabyFeedData>

    @Query("SELECT * FROM babyfeed_push_events ORDER BY `at` ASC")
    fun getAllPushEvents(): List<BabyFeedPushEvent>

    @Query("SELECT * FROM babyfeed_users WHERE username = :username LIMIT 1")
    fun getUser(username: String): BabyFeedUser?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertUser(user: BabyFeedUser)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertUser(user: BabyFeedUser)

    @Query("DELETE FROM babyfeed_users WHERE username = :username")
    fun deleteUser(username: String)

    @Query("SELECT * FROM babyfeed_sessions WHERE tokenHash = :tokenHash LIMIT 1")
    fun getSession(tokenHash: String): BabyFeedSession?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSession(session: BabyFeedSession)

    @Query("UPDATE babyfeed_sessions SET seen = :seen WHERE tokenHash = :tokenHash")
    fun updateSessionSeen(tokenHash: String, seen: Long)

    @Query("DELETE FROM babyfeed_sessions WHERE tokenHash = :tokenHash")
    fun deleteSession(tokenHash: String)

    @Query("DELETE FROM babyfeed_sessions WHERE username = :username")
    fun deleteSessionsForUser(username: String)

    @Query("DELETE FROM babyfeed_sessions WHERE username = :username AND tokenHash != :keepTokenHash")
    fun deleteOtherSessionsForUser(username: String, keepTokenHash: String)

    @Query("SELECT * FROM babyfeed_data WHERE username = :username LIMIT 1")
    fun getData(username: String): BabyFeedData?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertData(data: BabyFeedData)

    @Query("DELETE FROM babyfeed_data WHERE username = :username")
    fun deleteData(username: String)

    @Query("SELECT * FROM babyfeed_push_subs ORDER BY added ASC")
    fun getAllPushSubs(): List<BabyFeedPushSubscription>

    @Query("SELECT * FROM babyfeed_push_subs WHERE username = :username ORDER BY added ASC")
    fun getPushSubsForUser(username: String): List<BabyFeedPushSubscription>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPushSub(sub: BabyFeedPushSubscription)

    @Query("DELETE FROM babyfeed_push_subs WHERE endpoint = :endpoint")
    fun deletePushSub(endpoint: String)

    @Query("DELETE FROM babyfeed_push_subs WHERE endpoint = :endpoint AND username = :username")
    fun deletePushSubForUser(endpoint: String, username: String)

    @Query("DELETE FROM babyfeed_push_subs WHERE username = :username")
    fun deletePushSubsForUser(username: String)

    @Query("SELECT * FROM babyfeed_push_events WHERE username = :username ORDER BY `at` ASC")
    fun getPushEventsForUser(username: String): List<BabyFeedPushEvent>

    @Query("SELECT * FROM babyfeed_push_events WHERE `at` <= :now ORDER BY `at` ASC")
    fun getDuePushEvents(now: Long): List<BabyFeedPushEvent>

    @Query("SELECT MIN(`at`) FROM babyfeed_push_events WHERE `at` > :now")
    fun getNextPushEventAt(now: Long): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPushEvent(event: BabyFeedPushEvent)

    @Query("DELETE FROM babyfeed_push_events WHERE username = :username AND id = :id")
    fun deletePushEvent(username: String, id: String)

    @Query("DELETE FROM babyfeed_push_events WHERE username = :username")
    fun deletePushEventsForUser(username: String)
}

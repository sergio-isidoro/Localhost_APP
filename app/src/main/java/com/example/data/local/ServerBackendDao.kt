package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerBackendDao {

    // --- Users / Logins ---

    @Query("SELECT * FROM server_users ORDER BY createdAt DESC")
    fun observeAllUsers(): Flow<List<ServerUser>>

    @Query("SELECT * FROM server_users WHERE serverId = :serverId ORDER BY createdAt DESC")
    fun observeUsersForServer(serverId: String): Flow<List<ServerUser>>

    @Query("SELECT * FROM server_users ORDER BY createdAt DESC")
    suspend fun getAllUsers(): List<ServerUser>

    @Query("SELECT * FROM server_users WHERE serverId = :serverId AND username = :username LIMIT 1")
    suspend fun getUser(serverId: String, username: String): ServerUser?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUser(user: ServerUser)

    @Query("UPDATE server_users SET lastLoginAt = :timestamp WHERE serverId = :serverId AND username = :username")
    suspend fun updateLastLogin(serverId: String, username: String, timestamp: Long)

    @Query("DELETE FROM server_users WHERE serverId = :serverId AND username = :username")
    suspend fun deleteUser(serverId: String, username: String)

    @Query("DELETE FROM server_users WHERE serverId = :serverId")
    suspend fun deleteUsersForServer(serverId: String)

    // --- Sessions ---

    @Query("SELECT * FROM server_sessions WHERE expiresAt > :now ORDER BY createdAt DESC")
    fun observeActiveSessions(now: Long = System.currentTimeMillis()): Flow<List<ServerSession>>

    @Query("SELECT * FROM server_sessions ORDER BY createdAt DESC")
    suspend fun getAllSessions(): List<ServerSession>

    @Query("SELECT * FROM server_sessions WHERE token = :token AND serverId = :serverId LIMIT 1")
    suspend fun getSession(serverId: String, token: String): ServerSession?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ServerSession)

    @Query("DELETE FROM server_sessions WHERE token = :token")
    suspend fun deleteSession(token: String)

    @Query("DELETE FROM server_sessions WHERE serverId = :serverId AND username = :username")
    suspend fun deleteSessionsForUser(serverId: String, username: String)

    @Query("DELETE FROM server_sessions WHERE serverId = :serverId")
    suspend fun deleteSessionsForServer(serverId: String)

    @Query("DELETE FROM server_sessions WHERE expiresAt <= :now")
    suspend fun pruneExpiredSessions(now: Long = System.currentTimeMillis())

    // --- JSON Data Records ---

    @Query("SELECT * FROM server_data_records ORDER BY updatedAt DESC")
    fun observeAllRecords(): Flow<List<ServerDataRecord>>

    @Query("SELECT * FROM server_data_records ORDER BY updatedAt DESC")
    suspend fun getAllRecords(): List<ServerDataRecord>

    @Query("SELECT * FROM server_data_records WHERE serverId = :serverId ORDER BY updatedAt DESC")
    fun observeRecordsForServer(serverId: String): Flow<List<ServerDataRecord>>

    @Query("SELECT DISTINCT collection FROM server_data_records WHERE serverId = :serverId ORDER BY collection ASC")
    suspend fun getCollections(serverId: String): List<String>

    @Query("SELECT COUNT(*) FROM server_data_records WHERE serverId = :serverId AND collection = :collection")
    suspend fun countCollectionRecords(serverId: String, collection: String): Int

    @Query("SELECT * FROM server_data_records WHERE serverId = :serverId AND collection = :collection ORDER BY updatedAt DESC")
    suspend fun getRecordsInCollection(serverId: String, collection: String): List<ServerDataRecord>

    @Query("SELECT * FROM server_data_records WHERE serverId = :serverId AND collection = :collection AND recordKey = :recordKey LIMIT 1")
    suspend fun getRecord(serverId: String, collection: String, recordKey: String): ServerDataRecord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecord(record: ServerDataRecord)

    @Query("DELETE FROM server_data_records WHERE serverId = :serverId AND collection = :collection AND recordKey = :recordKey")
    suspend fun deleteRecord(serverId: String, collection: String, recordKey: String)

    @Query("DELETE FROM server_data_records WHERE serverId = :serverId AND collection = :collection")
    suspend fun deleteCollection(serverId: String, collection: String)

    @Query("DELETE FROM server_data_records WHERE serverId = :serverId")
    suspend fun deleteRecordsForServer(serverId: String)
}

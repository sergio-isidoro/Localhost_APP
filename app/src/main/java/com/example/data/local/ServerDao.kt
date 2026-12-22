package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.ServerInstance
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerDao {
    @Query("SELECT * FROM servers ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ServerInstance>>

    @Query("SELECT * FROM servers ORDER BY createdAt ASC")
    suspend fun getAll(): List<ServerInstance>

    @Query("SELECT * FROM servers WHERE id = :id")
    suspend fun getById(id: String): ServerInstance?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(server: ServerInstance)

    @Update
    suspend fun update(server: ServerInstance)

    @Query("UPDATE servers SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE servers SET isEnabled = 0")
    suspend fun disableAll()

    @Query("DELETE FROM servers WHERE id = :id")
    suspend fun deleteById(id: String)
}

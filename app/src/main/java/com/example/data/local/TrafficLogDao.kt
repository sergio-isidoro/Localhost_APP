package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.data.model.TrafficLog
import kotlinx.coroutines.flow.Flow

@Dao
interface TrafficLogDao {
    @Query("SELECT * FROM traffic_logs ORDER BY timestamp DESC, id DESC LIMIT 250")
    fun observeRecentLogs(): Flow<List<TrafficLog>>

    @Insert
    suspend fun insert(log: TrafficLog)

    @Insert
    suspend fun insertAll(logs: List<TrafficLog>)

    @Query("DELETE FROM traffic_logs WHERE id NOT IN (SELECT id FROM traffic_logs ORDER BY timestamp DESC, id DESC LIMIT 500)")
    suspend fun pruneOldLogs()

    @Query("DELETE FROM traffic_logs")
    suspend fun clearAll()
}

package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "traffic_logs")
data class TrafficLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val serverId: String,
    val serverName: String,
    val method: String,
    val host: String,
    val path: String,
    val statusCode: Int,
    val bytesSent: Long,
    val durationMs: Long,
    val clientIp: String,
    val isHttps: Boolean,
    val sniHost: String? = null,
    val userAgent: String = "",
    val mimeType: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

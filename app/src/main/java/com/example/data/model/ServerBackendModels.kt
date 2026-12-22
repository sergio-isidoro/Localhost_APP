package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(
    tableName = "server_users",
    primaryKeys = ["serverId", "username"]
)
data class ServerUser(
    val serverId: String,
    val username: String,
    val displayName: String,
    val role: String = "user",
    val passwordSalt: String,
    val passwordHash: String,
    val createdAt: Long = System.currentTimeMillis(),
    val lastLoginAt: Long? = null
)

@Entity(tableName = "server_sessions")
data class ServerSession(
    @PrimaryKey val token: String,
    val serverId: String,
    val username: String,
    val displayName: String,
    val role: String,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long
)

@Entity(
    tableName = "server_data_records",
    primaryKeys = ["serverId", "collection", "recordKey"]
)
data class ServerDataRecord(
    val serverId: String,
    val collection: String,
    val recordKey: String,
    val ownerUsername: String? = null,
    val payloadJson: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

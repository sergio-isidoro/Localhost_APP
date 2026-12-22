package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "babyfeed_users")
data class BabyFeedUser(
    @PrimaryKey val username: String,
    val salt: String,
    val hash: String,
    val iterations: Int,
    val created: Long,
    val recoverySalt: String = "",
    val recoveryHash: String = "",
    val recoveryIterations: Int = 0
)

@Entity(tableName = "babyfeed_sessions")
data class BabyFeedSession(
    @PrimaryKey val tokenHash: String,
    val username: String,
    val created: Long,
    val seen: Long
)

@Entity(tableName = "babyfeed_data")
data class BabyFeedData(
    @PrimaryKey val username: String,
    val rev: Int,
    val updated: Long,
    val json: String
)

@Entity(tableName = "babyfeed_push_subs")
data class BabyFeedPushSubscription(
    @PrimaryKey val endpoint: String,
    val username: String,
    val p256dh: String,
    val auth: String,
    val added: Long
)

@Entity(
    tableName = "babyfeed_push_events",
    primaryKeys = ["username", "id"]
)
data class BabyFeedPushEvent(
    val username: String,
    val id: String,
    val at: Long,
    val title: String,
    val body: String,
    val silent: Int
)

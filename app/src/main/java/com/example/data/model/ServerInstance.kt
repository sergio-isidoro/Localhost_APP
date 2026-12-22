package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

enum class FolderSourceType {
    SAF_TREE,
    LOCAL_DIR
}

enum class SslMode {
    NONE,
    SELF_SIGNED,
    CUSTOM_PKCS12,
    CUSTOM_PEM,
    LETS_ENCRYPT
}

@Entity(tableName = "servers")
data class ServerInstance(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val folderUri: String,
    val folderDisplayName: String,
    val folderSourceType: FolderSourceType = FolderSourceType.SAF_TREE,
    val port: Int = 8080,
    val hostnames: List<String> = listOf("web.local"),
    val sslEnabled: Boolean = false,
    val sslMode: SslMode = SslMode.NONE,
    val sslKeystorePath: String? = null,
    val sslKeystorePassword: String = "localhost123",
    val sslSubjectCn: String? = null,
    val sslFingerprintSha256: String? = null,
    val sslExpiresAt: Long? = null,
    val autoIndex: Boolean = true,
    val directoryListing: Boolean = true,
    val corsEnabled: Boolean = true,
    val mdnsEnabled: Boolean = true,
    val backendApiEnabled: Boolean = true,
    val pythonEnabled: Boolean = true,
    val babyFeedApiEnabled: Boolean = true,
    val spaFallback: Boolean = false,
    val httpRedirectHttps: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val isEnabled: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val corsAllowedOrigins: List<String> = emptyList(),
    val requireAuthForDataApi: Boolean = false,
    val basicAuthUsername: String = "",
    val basicAuthPasswordHash: String = "",
    val basicAuthSalt: String = "",
    val allowedClientIps: List<String> = emptyList()
) {
    val scheme: String get() = if (sslEnabled && sslMode != SslMode.NONE) "https" else "http"
    val usesStandardPort: Boolean get() = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
    val basicAuthEnabled: Boolean get() = basicAuthUsername.isNotBlank() && basicAuthPasswordHash.isNotBlank()

    fun urlForHost(host: String): String {
        return if (usesStandardPort) "$scheme://$host" else "$scheme://$host:$port"
    }

    fun primaryUrl(fallbackIp: String): String {
        val host = hostnames.firstOrNull()?.takeIf { it.isNotBlank() } ?: fallbackIp
        return urlForHost(host)
    }
}

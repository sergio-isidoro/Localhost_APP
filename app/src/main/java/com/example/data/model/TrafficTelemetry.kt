package com.example.data.model

data class TrafficPoint(
    val epochSecond: Long,
    val bytesPerSec: Long,
    val requestsPerSec: Int
)

data class ServerRuntimeStats(
    val serverId: String,
    val totalRequests: Long = 0,
    val totalBytesSent: Long = 0,
    val errorRequests: Long = 0,
    val activeConnections: Int = 0,
    val lastRequestAt: Long? = null
)

data class ServerRuntimeError(
    val serverId: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class CertificateMetadata(
    val subjectCn: String,
    val issuerCn: String,
    val serialHex: String,
    val sanDnsNames: List<String>,
    val sanIpAddresses: List<String>,
    val validFrom: Long,
    val validUntil: Long,
    val sha256Fingerprint: String,
    val algorithm: String,
    val isSelfSigned: Boolean
)

data class FolderEntry(
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val mimeType: String
)

data class TestRequestResult(
    val success: Boolean,
    val statusCode: Int,
    val url: String,
    val hostHeader: String,
    val bytesReceived: Long,
    val durationMs: Long,
    val tlsProtocol: String?,
    val peerCertCn: String?,
    val bodyPreview: String,
    val errorMessage: String? = null
)

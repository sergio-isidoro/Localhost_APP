package com.example.security

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.example.data.model.CertificateMetadata
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager

class CertificateManager(private val context: Context) {

    private val certsDir: File
        get() = File(context.filesDir, "certs").apply { mkdirs() }

    private val exportDir: File
        get() = File(context.cacheDir, "certs").apply { mkdirs() }

    private val caLock = Any()
    private val secretStore = SecureSecretStore(context)

    private fun getOrCreateLocalCaPassword(): String {
        val stored = secretStore.getSecret(SecureSecretStore.KEY_LOCAL_CA_PASSWORD)
        if (!stored.isNullOrBlank()) return stored
        val generated = PasswordHasher.generateStrongPassword(28)
        secretStore.putSecret(SecureSecretStore.KEY_LOCAL_CA_PASSWORD, generated)
        return generated
    }

    data class StoredCertificateResult(
        val keystorePath: String,
        val password: String,
        val metadata: CertificateMetadata
    )

    data class LocalCaBundle(
        val privateKey: PrivateKey,
        val certificate: X509Certificate
    )

    fun getOrCreateLocalCa(): LocalCaBundle {
        synchronized(caLock) {
            val caFile = File(certsDir, LOCAL_CA_FILENAME)
            if (caFile.exists()) {
                val candidatePasswords = buildList {
                    secretStore.getSecret(SecureSecretStore.KEY_LOCAL_CA_PASSWORD)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { add(it) }
                    add(DEFAULT_PASSWORD)
                }.distinct()

                for (pwd in candidatePasswords) {
                    val loaded = runCatching {
                        val ks = KeyStore.getInstance("PKCS12")
                        FileInputStream(caFile).use { fis ->
                            ks.load(fis, pwd.toCharArray())
                        }
                        val key = ks.getKey(LOCAL_CA_ALIAS, pwd.toCharArray()) as? PrivateKey
                        val cert = ks.getCertificate(LOCAL_CA_ALIAS) as? X509Certificate
                        if (key != null && cert != null && cert.basicConstraints >= 0) {
                            LocalCaBundle(key, cert)
                        } else null
                    }.getOrNull()
                    if (loaded != null) {
                        if (secretStore.getSecret(SecureSecretStore.KEY_LOCAL_CA_PASSWORD).isNullOrBlank()) {
                            secretStore.putSecret(SecureSecretStore.KEY_LOCAL_CA_PASSWORD, pwd)
                        }
                        return loaded
                    }
                }
            }

            val caPassword = getOrCreateLocalCaPassword()
            val generated = X509SelfSignedGenerator.generateLocalCa(
                commonName = LOCAL_CA_CN,
                validityDays = LOCAL_CA_VALIDITY_DAYS
            )
            val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            ks.setKeyEntry(
                LOCAL_CA_ALIAS,
                generated.privateKey,
                caPassword.toCharArray(),
                arrayOf(generated.certificate)
            )
            FileOutputStream(caFile).use { fos ->
                ks.store(fos, caPassword.toCharArray())
            }
            return LocalCaBundle(generated.privateKey, generated.certificate)
        }
    }

    fun getLocalCaCertificatePem(): String {
        val ca = getOrCreateLocalCa()
        val b64 = Base64.encodeToString(ca.certificate.encoded, Base64.NO_WRAP)
        val wrapped = b64.chunked(64).joinToString("\n")
        return "-----BEGIN CERTIFICATE-----\n$wrapped\n-----END CERTIFICATE-----\n"
    }

    fun exportLocalCaCertFile(): File {
        val pem = getLocalCaCertificatePem()
        val outFile = File(exportDir, "localhost-ca.crt")
        outFile.writeText(pem)
        return outFile
    }

    fun inspectLocalCaMetadata(): CertificateMetadata {
        return extractMetadata(getOrCreateLocalCa().certificate)
    }

    fun generateSelfSignedForServer(
        serverId: String,
        commonName: String,
        hostnames: List<String>,
        ipAddresses: List<String>,
        password: String = DEFAULT_PASSWORD
    ): StoredCertificateResult {
        val ca = getOrCreateLocalCa()
        val allDns = (hostnames + "localhost").distinct()
        val allIps = (listOf("127.0.0.1") + ipAddresses).distinct()
        val bundle = X509SelfSignedGenerator.generateSignedByCa(
            caPrivateKey = ca.privateKey,
            caCertificate = ca.certificate,
            commonName = commonName,
            dnsNames = allDns,
            ipAddresses = allIps,
            validityDays = LEAF_CERT_VALIDITY_DAYS
        )
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry(
            "server",
            bundle.privateKey,
            password.toCharArray(),
            arrayOf(bundle.certificate, ca.certificate)
        )
        val outFile = File(certsDir, "$serverId.p12")
        FileOutputStream(outFile).use { fos ->
            ks.store(fos, password.toCharArray())
        }
        runCatching { chainSidecarFile(outFile).delete() }
        return StoredCertificateResult(
            keystorePath = outFile.absolutePath,
            password = password,
            metadata = extractMetadata(bundle.certificate)
        )
    }

    fun ensureValidServerCertificate(
        server: ServerInstance,
        currentIps: List<String>
    ): StoredCertificateResult? {
        if (!server.sslEnabled || server.sslMode != SslMode.SELF_SIGNED) return null
        val ca = getOrCreateLocalCa()
        val expectedIps = (listOf("127.0.0.1") + currentIps).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val expectedDns = (server.hostnames + "localhost").map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
        val path = server.sslKeystorePath

        val isUpToDate = if (path.isNullOrBlank() || !File(path).exists()) {
            false
        } else {
            runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                FileInputStream(path).use { fis ->
                    ks.load(fis, server.sslKeystorePassword.toCharArray())
                }
                val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) } ?: return@runCatching false
                val chain = ks.getCertificateChain(alias)?.filterIsInstance<X509Certificate>().orEmpty()
                if (chain.size < 2) return@runCatching false
                val leaf = chain.first()
                leaf.verify(ca.certificate.publicKey)
                val remainingMs = leaf.notAfter.time - System.currentTimeMillis()
                if (remainingMs < RENEWAL_THRESHOLD_MS) return@runCatching false
                val meta = extractMetadata(leaf)
                val hasAllIps = expectedIps.all { it in meta.sanIpAddresses }
                val hasAllDns = expectedDns.all { dns -> meta.sanDnsNames.any { it.equals(dns, ignoreCase = true) } }
                hasAllIps && hasAllDns
            }.getOrDefault(false)
        }

        if (isUpToDate) return null

        val cn = server.hostnames.firstOrNull()?.takeIf { it.isNotBlank() } ?: "localhost"
        return generateSelfSignedForServer(
            serverId = server.id,
            commonName = cn,
            hostnames = server.hostnames,
            ipAddresses = expectedIps,
            password = server.sslKeystorePassword.ifBlank { DEFAULT_PASSWORD }
        )
    }

    fun importPkcs12FromUri(
        serverId: String,
        uri: Uri,
        password: String
    ): StoredCertificateResult {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Não foi possível ler o ficheiro PKCS#12.")

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(ByteArrayInputStream(rawBytes), password.toCharArray())
        val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }
            ?: throw IllegalStateException("Nenhuma chave privada encontrada no ficheiro PKCS#12.")
        val cert = ks.getCertificate(alias) as? X509Certificate
            ?: throw IllegalStateException("Certificado X.509 inválido no ficheiro PKCS#12.")

        val outFile = File(certsDir, "$serverId.p12")
        outFile.writeBytes(rawBytes)
        val sidecar = chainSidecarFile(outFile)
        val fullChain = ks.getCertificateChain(alias)
            ?.filterIsInstance<X509Certificate>()
            .orEmpty()
        if (fullChain.size >= 2) {
            runCatching { sidecar.writeText(formatCertificatesPem(fullChain), Charsets.UTF_8) }
        } else {
            runCatching { sidecar.delete() }
        }
        return StoredCertificateResult(
            keystorePath = outFile.absolutePath,
            password = password,
            metadata = extractMetadata(cert)
        )
    }

    fun importPemFromUris(
        serverId: String,
        certUri: Uri,
        keyUri: Uri,
        password: String = DEFAULT_PASSWORD
    ): StoredCertificateResult {
        val certPem = context.contentResolver.openInputStream(certUri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalStateException("Não foi possível ler o certificado PEM.")

        val keyPem = context.contentResolver.openInputStream(keyUri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalStateException("Não foi possível ler a chave privada PEM.")

        val certs = parsePemCertificates(certPem)
        if (certs.isEmpty()) {
            throw IllegalStateException("Nenhum certificado X.509 válido encontrado no PEM.")
        }

        val privateKey = parsePkcs8PrivateKey(keyPem)
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("server", privateKey, password.toCharArray(), certs.toTypedArray())

        val outFile = File(certsDir, "$serverId.p12")
        FileOutputStream(outFile).use { fos ->
            ks.store(fos, password.toCharArray())
        }
        val sidecar = chainSidecarFile(outFile)
        if (certs.size >= 2) {
            runCatching { sidecar.writeText(formatCertificatesPem(certs), Charsets.UTF_8) }
        } else {
            runCatching { sidecar.delete() }
        }
        return StoredCertificateResult(
            keystorePath = outFile.absolutePath,
            password = password,
            metadata = extractMetadata(certs.first())
        )
    }

    fun storePemChainAndPrivateKey(
        serverId: String,
        pemChain: String,
        privateKey: PrivateKey,
        password: String = DEFAULT_PASSWORD
    ): StoredCertificateResult {
        val certs = parsePemCertificates(pemChain)
        if (certs.isEmpty()) {
            throw IllegalStateException("Nenhum certificado X.509 válido encontrado na cadeia PEM.")
        }
        val effectivePass = password.ifBlank { DEFAULT_PASSWORD }
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("server", privateKey, effectivePass.toCharArray(), certs.toTypedArray())

        val outFile = File(certsDir, "$serverId.p12")
        FileOutputStream(outFile).use { fos ->
            ks.store(fos, effectivePass.toCharArray())
        }
        val sidecar = chainSidecarFile(outFile)
        if (certs.size >= 2) {
            runCatching { sidecar.writeText(formatCertificatesPem(certs), Charsets.UTF_8) }
        } else {
            runCatching { sidecar.delete() }
        }
        return StoredCertificateResult(
            keystorePath = outFile.absolutePath,
            password = effectivePass,
            metadata = extractMetadata(certs.first())
        )
    }

    internal fun parsePemCertificates(pemChain: String): List<X509Certificate> {
        val certFactory = CertificateFactory.getInstance("X.509")
        val blockRegex = Regex("-----BEGIN CERTIFICATE-----[\\s\\S]*?-----END CERTIFICATE-----")
        val blocks = blockRegex.findAll(pemChain).map { it.value }.toList()
        val parsed = if (blocks.isNotEmpty()) {
            blocks.mapNotNull { block ->
                runCatching {
                    certFactory.generateCertificate(
                        ByteArrayInputStream(block.toByteArray(Charsets.US_ASCII))
                    ) as? X509Certificate
                }.getOrNull()
            }
        } else {
            runCatching {
                certFactory.generateCertificates(
                    ByteArrayInputStream(pemChain.toByteArray(Charsets.UTF_8))
                ).filterIsInstance<X509Certificate>()
            }.getOrDefault(emptyList())
        }
        if (parsed.isEmpty()) return emptyList()

        val unique = mutableListOf<X509Certificate>()
        for (cert in parsed) {
            if (unique.none { it.encoded.contentEquals(cert.encoded) }) {
                unique.add(cert)
            }
        }
        if (unique.size < 2) return unique

        val remaining = unique.toMutableList()
        val ordered = mutableListOf<X509Certificate>()
        val leafIdx = remaining.indexOfFirst { it.basicConstraints == -1 }.takeIf { it >= 0 } ?: 0
        ordered.add(remaining.removeAt(leafIdx))
        while (remaining.isNotEmpty()) {
            val currentIssuer = ordered.last().issuerX500Principal
            val nextIdx = remaining.indexOfFirst { it.subjectX500Principal == currentIssuer }
            if (nextIdx >= 0) {
                ordered.add(remaining.removeAt(nextIdx))
            } else {
                ordered.addAll(remaining)
                break
            }
        }
        return ordered
    }

    private fun formatCertificatesPem(certs: List<X509Certificate>): String {
        return certs.joinToString("\n") { cert ->
            val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
            val wrapped = b64.chunked(64).joinToString("\n")
            "-----BEGIN CERTIFICATE-----\n$wrapped\n-----END CERTIFICATE-----"
        } + "\n"
    }

    private fun chainSidecarFile(keystoreFile: File): File =
        File(keystoreFile.parentFile ?: certsDir, "${keystoreFile.nameWithoutExtension}.chain.pem")

    private fun acmeFullChainFile(): File =
        File(File(context.filesDir, "acme"), "fullchain.pem")

    private fun resolveCompleteChain(keystoreFile: File, ksChain: List<X509Certificate>): Array<X509Certificate> {
        if (ksChain.size >= 2) return ksChain.toTypedArray()
        val leaf = ksChain.firstOrNull() ?: return emptyArray()
        val sidecar = chainSidecarFile(keystoreFile)
        val candidates = listOf(sidecar, acmeFullChainFile())
        for (candidate in candidates) {
            if (!candidate.exists()) continue
            val parsed = runCatching {
                parsePemCertificates(candidate.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
            if (parsed.size >= 2 && parsed.first().encoded.contentEquals(leaf.encoded)) {
                if (candidate != sidecar || !sidecar.exists()) {
                    runCatching { sidecar.writeText(formatCertificatesPem(parsed), Charsets.UTF_8) }
                }
                return parsed.toTypedArray()
            }
        }
        return ksChain.toTypedArray()
    }

    fun inspectServerCertificate(server: ServerInstance): CertificateMetadata? {
        val path = server.sslKeystorePath ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            FileInputStream(file).use { fis ->
                ks.load(fis, server.sslKeystorePassword.toCharArray())
            }
            val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) } ?: return null
            val cert = ks.getCertificate(alias) as? X509Certificate ?: return null
            extractMetadata(cert)
        }.getOrNull()
    }

    fun exportPublicCertPem(server: ServerInstance): File? {
        val path = server.sslKeystorePath ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            FileInputStream(file).use { fis ->
                ks.load(fis, server.sslKeystorePassword.toCharArray())
            }
            val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) } ?: return null
            val cert = ks.getCertificate(alias) as? X509Certificate ?: return null
            val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
            val wrapped = b64.chunked(64).joinToString("\n")
            val pem = "-----BEGIN CERTIFICATE-----\n$wrapped\n-----END CERTIFICATE-----\n"
            val safeName = server.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
                .ifBlank { server.id.take(8) }
            val outFile = File(exportDir, "${safeName}_cert.crt")
            outFile.writeText(pem)
            outFile
        }.getOrNull()
    }

    fun deleteKeystore(serverId: String) {
        val ksFile = File(certsDir, "$serverId.p12")
        ksFile.delete()
        chainSidecarFile(ksFile).delete()
    }

    /**
     * Builds an SNI-capable SSLContext for all SSL-enabled instances listening on a shared port.
     */
    fun buildPortSslContext(instances: List<ServerInstance>): SSLContext? {
        val sslInstances = instances.filter { it.sslEnabled && it.sslMode != SslMode.NONE }
        if (sslInstances.isEmpty()) return null

        val bundles = mutableListOf<KeyBundle>()

        sslInstances.forEachIndexed { idx, instance ->
            val path = instance.sslKeystorePath ?: return@forEachIndexed
            val file = File(path)
            if (!file.exists()) return@forEachIndexed

            runCatching {
                val srcKs = KeyStore.getInstance("PKCS12")
                FileInputStream(file).use { fis ->
                    srcKs.load(fis, instance.sslKeystorePassword.toCharArray())
                }
                val srcAlias = srcKs.aliases().toList().firstOrNull { srcKs.isKeyEntry(it) }
                    ?: return@forEachIndexed
                val key = srcKs.getKey(srcAlias, instance.sslKeystorePassword.toCharArray()) as? PrivateKey
                    ?: return@forEachIndexed
                val ksChain = srcKs.getCertificateChain(srcAlias)
                    ?.filterIsInstance<X509Certificate>()
                    .orEmpty()
                    .ifEmpty { listOfNotNull(srcKs.getCertificate(srcAlias) as? X509Certificate) }
                if (ksChain.isNotEmpty()) {
                    val chain = resolveCompleteChain(file, ksChain)
                    val uniqueAlias = "srv_${idx}_${instance.id.take(8).lowercase()}"
                    bundles.add(
                        KeyBundle(
                            alias = uniqueAlias,
                            keyAlgorithm = key.algorithm.uppercase(),
                            privateKey = key,
                            chain = chain,
                            hostnames = instance.hostnames.map { it.lowercase() }
                        )
                    )
                }
            }
        }

        if (bundles.isEmpty()) return null

        val sniKm = SniX509KeyManager(bundles)
        return SSLContext.getInstance("TLS").apply {
            init(arrayOf(sniKm), null, null)
        }
    }

    fun extractMetadata(cert: X509Certificate): CertificateMetadata {
        val subjectCn = extractCn(cert.subjectX500Principal.name)
        val issuerCn = extractCn(cert.issuerX500Principal.name)
        val dnsList = mutableListOf<String>()
        val ipList = mutableListOf<String>()
        runCatching {
            cert.subjectAlternativeNames?.forEach { entry ->
                val type = entry.getOrNull(0) as? Int
                val value = entry.getOrNull(1)?.toString()
                if (type == 2 && !value.isNullOrBlank()) dnsList.add(value)
                if (type == 7 && !value.isNullOrBlank()) ipList.add(value)
            }
        }
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }

        return CertificateMetadata(
            subjectCn = subjectCn,
            issuerCn = issuerCn,
            serialHex = cert.serialNumber.toString(16).uppercase(),
            sanDnsNames = dnsList.distinct(),
            sanIpAddresses = ipList.distinct(),
            validFrom = cert.notBefore.time,
            validUntil = cert.notAfter.time,
            sha256Fingerprint = sha256,
            algorithm = cert.sigAlgName,
            isSelfSigned = cert.subjectX500Principal == cert.issuerX500Principal
        )
    }

    private fun extractCn(dn: String): String {
        return dn.split(",")
            .map { it.trim() }
            .firstOrNull { it.startsWith("CN=", ignoreCase = true) }
            ?.substringAfter("=")
            ?.trim()
            ?: dn
    }

    private fun parsePkcs8PrivateKey(pem: String): PrivateKey {
        if (pem.contains("BEGIN RSA PRIVATE KEY") || pem.contains("BEGIN EC PRIVATE KEY")) {
            throw IllegalArgumentException(
                "Formato PKCS#1 detetado. Converta para PKCS#8 (BEGIN PRIVATE KEY) ou importe em PKCS#12 (.p12)."
            )
        }
        val stripped = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace(Regex("\\s+"), "")
        val decoded = Base64.decode(stripped, Base64.DEFAULT)
        val spec = PKCS8EncodedKeySpec(decoded)
        return runCatching { KeyFactory.getInstance("RSA").generatePrivate(spec) }
            .getOrElse {
                runCatching { KeyFactory.getInstance("EC").generatePrivate(spec) }
                    .getOrElse {
                        throw IllegalArgumentException("Chave privada PKCS#8 inválida (apenas RSA ou EC suportados).")
                    }
            }
    }

    private class KeyBundle(
        val alias: String,
        val keyAlgorithm: String,
        val privateKey: PrivateKey,
        val chain: Array<X509Certificate>,
        val hostnames: List<String>
    )

    private class SniX509KeyManager(
        private val bundles: List<KeyBundle>
    ) : X509ExtendedKeyManager() {

        private val byAlias = bundles.associateBy { it.alias }

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? {
            val matching = bundles.filter { matchesKeyType(it.keyAlgorithm, keyType) }.map { it.alias }
            return if (matching.isEmpty()) null else matching.toTypedArray()
        }

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? {
            val sslSocket = socket as? SSLSocket
            val sniHost = extractSniHost(sslSocket?.handshakeSession)
            return selectAlias(keyType, sniHost)
        }

        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? {
            val sniHost = extractSniHost(engine?.handshakeSession)
            return selectAlias(keyType, sniHost)
        }

        private fun extractSniHost(session: javax.net.ssl.SSLSession?): String? {
            if (session == null) return null
            if (session is ExtendedSSLSession) {
                val standardSni = runCatching {
                    session.requestedServerNames
                        ?.filterIsInstance<SNIHostName>()
                        ?.firstOrNull()
                        ?.asciiName
                        ?.lowercase()
                }.getOrNull()
                if (!standardSni.isNullOrBlank()) return standardSni
            }
            // Fallback for Conscrypt wrapper sessions (Java7ExtendedSSLSession / delegate)
            val direct = invokeGetRequestedServerName(session)
            if (!direct.isNullOrBlank()) return direct

            val delegateObj = runCatching {
                val f = generateSequence<Class<*>>(session.javaClass) { it.superclass }
                    .mapNotNull { cls -> runCatching { cls.getDeclaredField("delegate") }.getOrNull() }
                    .firstOrNull()
                f?.apply { isAccessible = true }?.get(session)
            }.getOrNull()
            return delegateObj?.let { invokeGetRequestedServerName(it) }
        }

        private fun invokeGetRequestedServerName(target: Any): String? {
            return runCatching {
                val method = target.javaClass.getDeclaredMethod("getRequestedServerName")
                method.isAccessible = true
                (method.invoke(target) as? String)?.lowercase()
            }.getOrNull() ?: runCatching {
                val method = target.javaClass.getMethod("getRequestedServerName")
                method.isAccessible = true
                (method.invoke(target) as? String)?.lowercase()
            }.getOrNull()
        }

        private fun selectAlias(keyType: String?, sniHost: String?): String? {
            val candidates = bundles.filter { matchesKeyType(it.keyAlgorithm, keyType) }
            if (candidates.isEmpty()) return null
            if (!sniHost.isNullOrBlank()) {
                candidates.firstOrNull { bundle ->
                    bundle.hostnames.any { pattern -> matchesHost(sniHost, pattern) }
                }?.let { return it.alias }
            }
            return candidates.first().alias
        }

        private fun matchesKeyType(bundleAlg: String, requestedKeyType: String?): Boolean {
            if (requestedKeyType.isNullOrBlank()) return true
            val req = requestedKeyType.uppercase()
            return when {
                bundleAlg.contains("RSA") -> req.contains("RSA")
                bundleAlg.contains("EC") -> req.contains("EC")
                else -> bundleAlg.equals(req, ignoreCase = true)
            }
        }

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            alias?.let { byAlias[it]?.chain }

        override fun getPrivateKey(alias: String?): PrivateKey? =
            alias?.let { byAlias[it]?.privateKey }

        private fun matchesHost(requested: String, pattern: String): Boolean {
            if (requested == pattern) return true
            if (pattern.startsWith("*.")) {
                val suffix = pattern.removePrefix("*")
                return requested.endsWith(suffix) && requested.length > suffix.length
            }
            return false
        }
    }

    companion object {
        const val DEFAULT_PASSWORD = "localhost123"
        const val LOCAL_CA_FILENAME = "localhost_ca.p12"
        const val LOCAL_CA_ALIAS = "ca"
        const val LOCAL_CA_CN = "LocalHost local CA"
        const val LOCAL_CA_VALIDITY_DAYS = 3650
        const val LEAF_CERT_VALIDITY_DAYS = 396
        const val RENEWAL_THRESHOLD_MS = 30L * 86_400_000L
    }
}

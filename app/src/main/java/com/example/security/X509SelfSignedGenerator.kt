package com.example.security

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object X509SelfSignedGenerator {

    data class GeneratedBundle(
        val privateKey: PrivateKey,
        val certificate: X509Certificate
    )

    fun generateLocalCa(
        commonName: String = "LocalHost local CA",
        validityDays: Int = 3650
    ): GeneratedBundle {
        val keyPairGen = KeyPairGenerator.getInstance("RSA")
        keyPairGen.initialize(2048, SecureRandom())
        val keyPair: KeyPair = keyPairGen.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + validityDays.toLong() * 86_400_000L)
        val serial = randomPositiveSerial()

        val sha256WithRsaAlgId = sequence(
            oid("1.2.840.113549.1.1.11"),
            derNull()
        )

        val caName = sequence(
            set(sequence(oid("2.5.4.3"), utf8String(commonName))),
            set(sequence(oid("2.5.4.10"), utf8String("LocalHost Android")))
        )

        val validity = sequence(
            utcTime(notBefore),
            utcTime(notAfter)
        )

        val skiBytes = computeSubjectKeyIdentifier(keyPair.public.encoded)

        val extensionsList = listOf(
            // BasicConstraints (2.5.29.19) critical -> cA=true, pathLenConstraint=0
            sequence(
                oid("2.5.29.19"),
                derBoolean(true),
                octetString(sequence(derBoolean(true), integer(BigInteger.ZERO)))
            ),
            // KeyUsage (2.5.29.15) critical -> digitalSignature (0) | keyCertSign (5) | cRLSign (6)
            sequence(
                oid("2.5.29.15"),
                derBoolean(true),
                octetString(bitString(byteArrayOf(0x86.toByte()), unusedBits = 1))
            ),
            // SubjectKeyIdentifier (2.5.29.14)
            sequence(
                oid("2.5.29.14"),
                octetString(octetString(skiBytes))
            )
        )

        val tbsCertificate = sequence(
            taggedExplicit(0xA0, integer(BigInteger.valueOf(2))), // v3
            integer(serial),
            sha256WithRsaAlgId,
            caName,
            validity,
            caName,
            keyPair.public.encoded,
            taggedExplicit(0xA3, sequence(*extensionsList.toTypedArray()))
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCertificate)
        val signatureBytes = signer.sign()

        val fullCertDer = sequence(
            tbsCertificate,
            sha256WithRsaAlgId,
            bitString(signatureBytes, unusedBits = 0)
        )

        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = certFactory.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
        return GeneratedBundle(privateKey = keyPair.private, certificate = cert)
    }

    fun generateSignedByCa(
        caPrivateKey: PrivateKey,
        caCertificate: X509Certificate,
        commonName: String,
        dnsNames: List<String>,
        ipAddresses: List<String> = listOf("127.0.0.1"),
        validityDays: Int = 396
    ): GeneratedBundle {
        val keyPairGen = KeyPairGenerator.getInstance("RSA")
        keyPairGen.initialize(2048, SecureRandom())
        val keyPair: KeyPair = keyPairGen.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 3_600_000L)
        val notAfter = Date(now + validityDays.toLong() * 86_400_000L)
        val serial = randomPositiveSerial()

        val sha256WithRsaAlgId = sequence(
            oid("1.2.840.113549.1.1.11"),
            derNull()
        )

        val issuerDer = caCertificate.subjectX500Principal.encoded
        val subjectDer = sequence(
            set(sequence(oid("2.5.4.3"), utf8String(commonName.ifBlank { "localhost" }))),
            set(sequence(oid("2.5.4.10"), utf8String("LocalHost Android")))
        )

        val validity = sequence(
            utcTime(notBefore),
            utcTime(notAfter)
        )

        val sanEntries = buildSanEntries(commonName, dnsNames, ipAddresses)
        val leafSkiBytes = computeSubjectKeyIdentifier(keyPair.public.encoded)
        val caSkiBytes = computeSubjectKeyIdentifier(caCertificate.publicKey.encoded)

        val extensionsList = mutableListOf<ByteArray>()
        // BasicConstraints (2.5.29.19) critical -> cA = false
        extensionsList.add(
            sequence(
                oid("2.5.29.19"),
                derBoolean(true),
                octetString(sequence())
            )
        )
        // KeyUsage (2.5.29.15) critical -> digitalSignature (0) | keyEncipherment (2)
        extensionsList.add(
            sequence(
                oid("2.5.29.15"),
                derBoolean(true),
                octetString(bitString(byteArrayOf(0xA0.toByte()), unusedBits = 5))
            )
        )
        // ExtendedKeyUsage (2.5.29.37) -> id-kp-serverAuth (1.3.6.1.5.5.7.3.1)
        extensionsList.add(
            sequence(
                oid("2.5.29.37"),
                octetString(sequence(oid("1.3.6.1.5.5.7.3.1")))
            )
        )
        // SubjectKeyIdentifier (2.5.29.14)
        extensionsList.add(
            sequence(
                oid("2.5.29.14"),
                octetString(octetString(leafSkiBytes))
            )
        )
        // AuthorityKeyIdentifier (2.5.29.35) -> [0] keyIdentifier
        extensionsList.add(
            sequence(
                oid("2.5.29.35"),
                octetString(sequence(taggedPrimitive(0x80, caSkiBytes)))
            )
        )
        // SubjectAltName (2.5.29.17)
        if (sanEntries.isNotEmpty()) {
            extensionsList.add(
                sequence(
                    oid("2.5.29.17"),
                    octetString(sequence(*sanEntries.toTypedArray()))
                )
            )
        }

        val tbsCertificate = sequence(
            taggedExplicit(0xA0, integer(BigInteger.valueOf(2))), // v3
            integer(serial),
            sha256WithRsaAlgId,
            issuerDer,
            validity,
            subjectDer,
            keyPair.public.encoded,
            taggedExplicit(0xA3, sequence(*extensionsList.toTypedArray()))
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(caPrivateKey)
        signer.update(tbsCertificate)
        val signatureBytes = signer.sign()

        val fullCertDer = sequence(
            tbsCertificate,
            sha256WithRsaAlgId,
            bitString(signatureBytes, unusedBits = 0)
        )

        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = certFactory.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
        return GeneratedBundle(privateKey = keyPair.private, certificate = cert)
    }

    fun generate(
        commonName: String,
        dnsNames: List<String>,
        ipAddresses: List<String> = listOf("127.0.0.1"),
        validityDays: Int = 825
    ): GeneratedBundle {
        val keyPairGen = KeyPairGenerator.getInstance("RSA")
        keyPairGen.initialize(2048, SecureRandom())
        val keyPair: KeyPair = keyPairGen.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + validityDays.toLong() * 86_400_000L)
        val serial = randomPositiveSerial()

        val sha256WithRsaAlgId = sequence(
            oid("1.2.840.113549.1.1.11"),
            derNull()
        )

        val name = sequence(
            set(sequence(oid("2.5.4.3"), utf8String(commonName.ifBlank { "localhost" }))),
            set(sequence(oid("2.5.4.10"), utf8String("LocalHost Android")))
        )

        val validity = sequence(
            utcTime(notBefore),
            utcTime(notAfter)
        )

        val sanEntries = buildSanEntries(commonName, dnsNames, ipAddresses)

        val extensionsList = mutableListOf<ByteArray>()
        // BasicConstraints (2.5.29.19) -> cA = false
        extensionsList.add(
            sequence(
                oid("2.5.29.19"),
                octetString(sequence())
            )
        )
        // KeyUsage (2.5.29.15) critical -> digitalSignature (0) | keyEncipherment (2)
        extensionsList.add(
            sequence(
                oid("2.5.29.15"),
                derBoolean(true),
                octetString(bitString(byteArrayOf(0xA0.toByte()), unusedBits = 5))
            )
        )
        // ExtendedKeyUsage (2.5.29.37) -> id-kp-serverAuth (1.3.6.1.5.5.7.3.1)
        extensionsList.add(
            sequence(
                oid("2.5.29.37"),
                octetString(sequence(oid("1.3.6.1.5.5.7.3.1")))
            )
        )
        // SubjectAltName (2.5.29.17)
        if (sanEntries.isNotEmpty()) {
            extensionsList.add(
                sequence(
                    oid("2.5.29.17"),
                    octetString(sequence(*sanEntries.toTypedArray()))
                )
            )
        }

        val tbsCertificate = sequence(
            taggedExplicit(0xA0, integer(BigInteger.valueOf(2))), // v3
            integer(serial),
            sha256WithRsaAlgId,
            name,
            validity,
            name,
            keyPair.public.encoded,
            taggedExplicit(0xA3, sequence(*extensionsList.toTypedArray()))
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCertificate)
        val signatureBytes = signer.sign()

        val fullCertDer = sequence(
            tbsCertificate,
            sha256WithRsaAlgId,
            bitString(signatureBytes, unusedBits = 0)
        )

        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = certFactory.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
        return GeneratedBundle(privateKey = keyPair.private, certificate = cert)
    }

    /**
     * Generates a DER-encoded PKCS#10 CertificationRequest (RFC 2986) for an EC P-256 keypair,
     * setting CN to [dnsName] and SubjectAltName dNSName entries to [sanDnsNames], signed with SHA256withECDSA.
     */
    fun generateEcP256Pkcs10CsrDer(
        keyPair: KeyPair,
        dnsName: String,
        sanDnsNames: List<String> = listOf(dnsName)
    ): ByteArray {
        val cleanDns = dnsName.trim().lowercase(Locale.US).trimEnd('.')
        require(cleanDns.isNotBlank()) { "DNS name must not be blank" }
        val allSanDns = (listOf(cleanDns) + sanDnsNames)
            .map { it.trim().lowercase(Locale.US).trimEnd('.') }
            .filter { it.isNotBlank() }
            .distinct()

        val subjectDer = sequence(
            set(sequence(oid("2.5.4.3"), utf8String(cleanDns)))
        )

        val sanEntries = allSanDns.map { host ->
            taggedPrimitive(0x82, host.toByteArray(Charsets.US_ASCII))
        }
        val sanExtension = sequence(
            oid("2.5.29.17"),
            octetString(sequence(*sanEntries.toTypedArray()))
        )

        val extRequestAttr = sequence(
            oid("1.2.840.113549.1.9.14"),
            set(sequence(sanExtension))
        )

        val csrInfo = sequence(
            integer(BigInteger.ZERO),
            subjectDer,
            keyPair.public.encoded,
            taggedExplicit(0xA0, extRequestAttr)
        )

        // ecdsa-with-SHA256 OID 1.2.840.10045.4.3.2 (parameters MUST be omitted per RFC 5758)
        val ecdsaWithSha256AlgId = sequence(oid("1.2.840.10045.4.3.2"))
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(csrInfo)
        val sigBytes = signer.sign()

        return sequence(
            csrInfo,
            ecdsaWithSha256AlgId,
            bitString(sigBytes, unusedBits = 0)
        )
    }

    private fun randomPositiveSerial(): BigInteger {
        val serialBytes = ByteArray(8)
        SecureRandom().nextBytes(serialBytes)
        serialBytes[0] = (serialBytes[0].toInt() and 0x7F).toByte()
        if (serialBytes[0].toInt() == 0) serialBytes[0] = 0x01
        return BigInteger(serialBytes)
    }

    private fun buildSanEntries(
        commonName: String,
        dnsNames: List<String>,
        ipAddresses: List<String>
    ): List<ByteArray> {
        val sanEntries = mutableListOf<ByteArray>()
        val cleanDns = (listOf(commonName) + dnsNames)
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotBlank() && !isIpLiteral(it) }
            .distinct()
        cleanDns.forEach { host ->
            sanEntries.add(taggedPrimitive(0x82, host.toByteArray(Charsets.US_ASCII)))
        }
        ipAddresses.map { it.trim() }.filter { it.isNotBlank() }.distinct().forEach { ip ->
            runCatching { InetAddress.getByName(ip).address }.getOrNull()?.let { raw ->
                sanEntries.add(taggedPrimitive(0x87, raw))
            }
        }
        return sanEntries
    }

    private fun computeSubjectKeyIdentifier(spkiEncoded: ByteArray): ByteArray {
        val payload = runCatching {
            var pos = 0
            // Outer SEQUENCE
            if (spkiEncoded[pos++].toInt() != 0x30) throw IllegalStateException()
            pos = readDerLength(spkiEncoded, pos).second
            // Skip AlgorithmIdentifier SEQUENCE
            if (spkiEncoded[pos++].toInt() != 0x30) throw IllegalStateException()
            val (algLen, algStart) = readDerLength(spkiEncoded, pos)
            pos = algStart + algLen
            // BIT STRING
            if (spkiEncoded[pos++].toInt() != 0x03) throw IllegalStateException()
            val (bitLen, bitStart) = readDerLength(spkiEncoded, pos)
            // Skip unused-bits byte (bitStart)
            spkiEncoded.copyOfRange(bitStart + 1, bitStart + bitLen)
        }.getOrElse { spkiEncoded }
        return java.security.MessageDigest.getInstance("SHA-1").digest(payload)
    }

    private fun readDerLength(data: ByteArray, offset: Int): Pair<Int, Int> {
        val first = data[offset].toInt() and 0xFF
        if (first < 0x80) return first to (offset + 1)
        val numBytes = first and 0x7F
        var len = 0
        for (i in 1..numBytes) {
            len = (len shl 8) or (data[offset + i].toInt() and 0xFF)
        }
        return len to (offset + 1 + numBytes)
    }

    private fun isIpLiteral(value: String): Boolean {
        return value.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) || value.contains(":")
    }

    private fun sequence(vararg items: ByteArray): ByteArray = wrap(0x30, concat(*items))

    private fun set(vararg items: ByteArray): ByteArray = wrap(0x31, concat(*items))

    private fun taggedExplicit(tag: Int, content: ByteArray): ByteArray = wrap(tag, content)

    private fun taggedPrimitive(tag: Int, content: ByteArray): ByteArray = wrap(tag, content)

    private fun octetString(content: ByteArray): ByteArray = wrap(0x04, content)

    private fun utf8String(value: String): ByteArray = wrap(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derBoolean(value: Boolean): ByteArray =
        byteArrayOf(0x01, 0x01, if (value) 0xFF.toByte() else 0x00)

    private fun integer(value: BigInteger): ByteArray = wrap(0x02, value.toByteArray())

    private fun bitString(bytes: ByteArray, unusedBits: Int): ByteArray {
        val out = ByteArray(bytes.size + 1)
        out[0] = unusedBits.toByte()
        System.arraycopy(bytes, 0, out, 1, bytes.size)
        return wrap(0x03, out)
    }

    private fun utcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return wrap(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun oid(oidStr: String): ByteArray {
        val parts = oidStr.split(".").map { it.toInt() }
        val out = ByteArrayOutputStream()
        out.write(parts[0] * 40 + parts[1])
        for (i in 2 until parts.size) {
            encodeBase128(parts[i], out)
        }
        return wrap(0x06, out.toByteArray())
    }

    private fun encodeBase128(value: Int, out: ByteArrayOutputStream) {
        if (value < 128) {
            out.write(value)
            return
        }
        val stack = mutableListOf<Int>()
        var v = value
        while (v > 0) {
            stack.add(v and 0x7F)
            v = v ushr 7
        }
        for (i in stack.size - 1 downTo 0) {
            val b = if (i > 0) stack[i] or 0x80 else stack[i]
            out.write(b)
        }
    }

    private fun wrap(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            len < 65536 -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach { out.write(it) }
        return out.toByteArray()
    }
}

package com.example.server

import android.util.Base64
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Pure Kotlin EC P-256 (secp256r1) PKCS#8 PEM codec and public-key derivation.
 *
 * Compatible with Python cryptography's `vapid.pem` format ("-----BEGIN PRIVATE KEY-----"),
 * deriving the uncompressed public point Q = d * G directly from the private scalar so no
 * separate `.pub` file is needed.
 */
object EcP256KeyCodec {

    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val A = BigInteger("ffffffff00000001000000000000000000000000fffffffffffffffffffffffc", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
    private val N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    private val GX = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
    private val GY = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)
    private val TWO = BigInteger.valueOf(2L)
    private val THREE = BigInteger.valueOf(3L)

    private data class AffinePoint(val x: BigInteger, val y: BigInteger)

    fun generateKeyPair(random: SecureRandom = SecureRandom()): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), random)
        return kpg.generateKeyPair()
    }

    fun encodePrivateKeyPkcs8Pem(privateKey: PrivateKey): String =
        encodePkcs8DerToPem(privateKey.encoded)

    fun encodePkcs8DerToPem(pkcs8Der: ByteArray): String {
        val b64 = Base64.encodeToString(pkcs8Der, Base64.NO_WRAP)
        val wrapped = b64.chunked(64).joinToString("\n")
        return "-----BEGIN PRIVATE KEY-----\n$wrapped\n-----END PRIVATE KEY-----\n"
    }

    fun decodePkcs8PemToDer(pemText: String): ByteArray {
        val clean = pemText
            .replace("\r", "")
            .lines()
            .filterNot { it.trim().startsWith("-----") || it.isBlank() }
            .joinToString("")
        require(clean.isNotEmpty()) { "Empty PKCS#8 PEM key" }
        return Base64.decode(clean, Base64.DEFAULT)
    }

    fun loadKeyPairFromPkcs8Pem(pemText: String): KeyPair =
        loadKeyPairFromPkcs8Der(decodePkcs8PemToDer(pemText))

    fun loadKeyPairFromPkcs8Der(pkcs8Der: ByteArray): KeyPair {
        val kf = KeyFactory.getInstance("EC")
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(pkcs8Der)) as ECPrivateKey
        val pub = derivePublicKey(priv)
        return KeyPair(pub, priv)
    }

    fun derivePublicKey(privateKey: ECPrivateKey): ECPublicKey {
        val scalar = privateKey.s.mod(N)
        require(scalar > BigInteger.ZERO) { "Invalid EC private scalar" }
        val point = scalarMultiply(scalar, AffinePoint(GX, GY))
            ?: throw IllegalStateException("Derived EC public point is infinity")

        // Sanity check curve equation: y^2 == x^3 + a*x + b (mod p)
        val lhs = point.y.modPow(TWO, P)
        val rhs = (point.x.modPow(THREE, P) + A.multiply(point.x) + B).mod(P)
        require(lhs == rhs) { "Derived point not on secp256r1 curve" }

        val ecSpec = runCatching { privateKey.params }.getOrNull() ?: ecP256Params()
        val pubSpec = ECPublicKeySpec(ECPoint(point.x, point.y), ecSpec)
        return KeyFactory.getInstance("EC").generatePublic(pubSpec) as ECPublicKey
    }

    private fun ecP256Params(): ECParameterSpec {
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        return params.getParameterSpec(ECParameterSpec::class.java)
    }

    private fun scalarMultiply(k: BigInteger, base: AffinePoint): AffinePoint? {
        var result: AffinePoint? = null
        var addend: AffinePoint? = base
        var n = k
        while (n > BigInteger.ZERO) {
            if (n.testBit(0)) {
                result = pointAdd(result, addend)
            }
            addend = pointDouble(addend)
            n = n.shiftRight(1)
        }
        return result
    }

    private fun pointAdd(p1: AffinePoint?, p2: AffinePoint?): AffinePoint? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        if (p1.x == p2.x) {
            if ((p1.y + p2.y).mod(P) == BigInteger.ZERO) return null
            return pointDouble(p1)
        }
        val num = (p2.y - p1.y).mod(P)
        val den = (p2.x - p1.x).mod(P)
        val lambda = num.multiply(den.modInverse(P)).mod(P)
        val x3 = (lambda.multiply(lambda) - p1.x - p2.x).mod(P)
        val y3 = (lambda.multiply(p1.x - x3) - p1.y).mod(P)
        return AffinePoint(x3, y3)
    }

    private fun pointDouble(p: AffinePoint?): AffinePoint? {
        if (p == null) return null
        if (p.y == BigInteger.ZERO) return null
        val num = (THREE.multiply(p.x).multiply(p.x) + A).mod(P)
        val den = TWO.multiply(p.y).mod(P)
        val lambda = num.multiply(den.modInverse(P)).mod(P)
        val x3 = (lambda.multiply(lambda) - TWO.multiply(p.x)).mod(P)
        val y3 = (lambda.multiply(p.x - x3) - p.y).mod(P)
        return AffinePoint(x3, y3)
    }
}

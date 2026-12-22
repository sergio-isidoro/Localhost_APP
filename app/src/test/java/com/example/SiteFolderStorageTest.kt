package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.ServerRepository
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import com.example.data.model.SslMode
import com.example.data.settings.AppLanguage
import com.example.security.CertificateManager
import com.example.security.PasswordHasher
import com.example.server.BabyFeedApiHandler
import com.example.server.EcP256KeyCodec
import com.example.server.HttpServerEngine
import com.example.server.LocalBackendHandler
import com.example.server.SiteDataStorage
import com.example.server.TrafficMonitor
import com.example.server.WebPushManager
import com.example.ui.i18n.AppStringsRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SiteFolderStorageTest {

    private data class RawResp(
        val code: Int,
        val headers: Map<String, String>,
        val bytes: ByteArray
    ) {
        val text: String get() = bytes.toString(Charsets.UTF_8)
    }

    private fun newTempDir(context: Context, name: String): File {
        return File(context.cacheDir, "site_folder_test_${name}_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun ecPubRaw65(pub: ECPublicKey): ByteArray {
        fun toFixed32(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            val out = ByteArray(32)
            val srcStart = if (raw.size > 32) raw.size - 32 else 0
            val copyLen = minOf(raw.size, 32)
            System.arraycopy(raw, srcStart, out, 32 - copyLen, copyLen)
            return out
        }
        val out = ByteArray(65)
        out[0] = 0x04
        System.arraycopy(toFixed32(pub.w.affineX), 0, out, 1, 32)
        System.arraycopy(toFixed32(pub.w.affineY), 0, out, 33, 32)
        return out
    }

    private fun trustAllSslContext(): SSLContext {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(tm), SecureRandom())
        }
    }

    private fun requestRaw(
        url: String,
        method: String = "GET",
        body: ByteArray? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
        sslContext: SSLContext? = null
    ): RawResp {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection && sslContext != null) {
                sslSocketFactory = sslContext.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 15_000
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                if (body.size > 64 * 1024) {
                    setFixedLengthStreamingMode(body.size)
                }
                outputStream.use { it.write(body) }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val respHeaders = linkedMapOf<String, String>()
        conn.headerFields.forEach { (k, v) ->
            if (k != null && !v.isNullOrEmpty()) {
                respHeaders[k.lowercase()] = v.joinToString(", ")
            }
        }
        conn.disconnect()
        return RawResp(code, respHeaders, bytes)
    }

    private fun requestStreamPut(
        url: String,
        totalBytes: Long,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        patternByte: Int = 0x5A
    ): RawResp {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("Content-Type", contentType)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            doOutput = true
            setFixedLengthStreamingMode(totalBytes)
        }
        val chunk = ByteArray(64 * 1024) { idx -> ((idx + patternByte) and 0xFF).toByte() }
        runCatching {
            conn.outputStream.use { out ->
                var remaining = totalBytes
                while (remaining > 0L) {
                    val toWrite = minOf(remaining, chunk.size.toLong()).toInt()
                    out.write(chunk, 0, toWrite)
                    remaining -= toWrite.toLong()
                }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val respHeaders = linkedMapOf<String, String>()
        conn.headerFields.forEach { (k, v) ->
            if (k != null && !v.isNullOrEmpty()) {
                respHeaders[k.lowercase()] = v.joinToString(", ")
            }
        }
        conn.disconnect()
        return RawResp(code, respHeaders, bytes)
    }

    private fun rawSocketStatus(port: Int, rawPath: String, method: String = "GET"): Int {
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 5000
            val req = "$method $rawPath HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            sock.getOutputStream().flush()
            val statusLine = sock.getInputStream().bufferedReader().readLine().orEmpty()
            return statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
        }
    }

    @Test
    fun oneTimeRoomMigrationToSiteFolderPreservesAuthSessionsVapidAndRoomBackup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(
            context = context,
            serverDao = db.serverDao(),
            trafficLogDao = db.trafficLogDao(),
            backendDao = db.serverBackendDao(),
            babyFeedDao = db.babyFeedDao()
        )
        val siteDir = newTempDir(context, "migration")
        File(siteDir, "index.html").writeText("<h1>Site</h1>")

        // Seed legacy Room data for BabyFeed & /_api backend & legacy VAPID pk8
        val bfSaltBytes = ByteArray(16) { (it + 7).toByte() }
        val bfSaltHex = bfSaltBytes.joinToString("") { "%02x".format(it) }
        val spec = PBEKeySpec("segredo123".toCharArray(), bfSaltBytes, 240_000, 32 * 8)
        val bfHashHex = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded.joinToString("") { "%02x".format(it) }
        spec.clearPassword()

        val rawBfToken = "legacy_bf_token_1234567890"
        val bfTokenHash = MessageDigest.getInstance("SHA-256")
            .digest(rawBfToken.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val now = System.currentTimeMillis()
        db.babyFeedDao().insertUser(
            BabyFeedUser(
                username = "maria.migrada",
                salt = bfSaltHex,
                hash = bfHashHex,
                iterations = 240_000,
                created = now - 10_000L,
                recoverySalt = "00112233",
                recoveryHash = "aabbccdd",
                recoveryIterations = 240_000
            )
        )
        db.babyFeedDao().upsertSession(
            BabyFeedSession(
                tokenHash = bfTokenHash,
                username = "maria.migrada",
                created = now - 5_000L,
                seen = now - 1_000L
            )
        )
        db.babyFeedDao().upsertData(
            BabyFeedData(
                username = "maria.migrada",
                rev = 4,
                updated = now - 2_000L,
                json = """{"baby":"Sofia","entries":[1,2,3]}"""
            )
        )
        db.babyFeedDao().upsertPushSub(
            BabyFeedPushSubscription(
                endpoint = "https://fcm.googleapis.com/fcm/send/migrated1",
                username = "maria.migrada",
                p256dh = "B".repeat(87),
                auth = "A".repeat(22),
                added = now - 3_000L
            )
        )
        db.babyFeedDao().upsertPushEvent(
            BabyFeedPushEvent(
                id = "feed:1",
                username = "maria.migrada",
                at = now + 120_000L,
                title = "Mamada",
                body = "Daqui a pouco",
                silent = 0
            )
        )

        // Legacy VAPID key in filesDir/push/vapid.pk8
        val legacyPushDir = File(context.filesDir, "push").apply { mkdirs() }
        val legacyPk8 = File(legacyPushDir, "vapid.pk8")
        val legacyKpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val legacyKeyPair = legacyKpg.generateKeyPair()
        legacyPk8.writeBytes(legacyKeyPair.private.encoded)
        val expectedVapidPubRaw = ecPubRaw65(legacyKeyPair.public as ECPublicKey)
        val expectedVapidB64 = Base64.encodeToString(
            expectedVapidPubRaw,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        // Seed legacy Room /_api backend data
        val port = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srv_mig",
            name = "Site Migrado",
            folderUri = siteDir.absolutePath,
            folderDisplayName = siteDir.name,
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            backendApiEnabled = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        runBlocking {
            repo.saveServer(server)
            val bSalt = PasswordHasher.generateSalt()
            val bHash = PasswordHasher.hashPassword("pass4321", bSalt)
            db.serverBackendDao().upsertUser(
                ServerUser(
                    serverId = server.id,
                    username = "joao",
                    displayName = "João",
                    role = "admin",
                    passwordSalt = bSalt,
                    passwordHash = bHash,
                    createdAt = now - 9_000L,
                    lastLoginAt = null
                )
            )
            db.serverBackendDao().upsertSession(
                ServerSession(
                    token = "legacy_backend_token_xyz",
                    serverId = server.id,
                    username = "joao",
                    displayName = "João",
                    role = "admin",
                    createdAt = now - 5_000L,
                    expiresAt = now + 86_400_000L
                )
            )
            db.serverBackendDao().upsertRecord(
                ServerDataRecord(
                    serverId = server.id,
                    collection = "notas",
                    recordKey = "nota1",
                    ownerUsername = "joao",
                    payloadJson = """{"titulo":"Migrado"}""",
                    createdAt = now - 4_000L,
                    updatedAt = now - 4_000L
                )
            )
        }

        val siteStorage = SiteDataStorage(context)
        val webPushManager = WebPushManager(
            context = context,
            database = db,
            siteStorage = siteStorage,
            serversProvider = { listOf(server) }
        )
        val backendHandler = LocalBackendHandler(
            repository = repo,
            siteStorage = siteStorage,
            database = db,
            allServersProvider = { listOf(server) }
        )
        val babyFeedHandler = BabyFeedApiHandler(
            database = db,
            webPushManager = webPushManager,
            siteStorage = siteStorage
        )
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = backendHandler,
            babyFeedApiHandler = babyFeedHandler
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            // 1. Trigger BabyFeed ping -> migrates babycare/ + vapid.pem, matching legacy VAPID key, plus files:true
            val ping = requestRaw("http://127.0.0.1:$port/api/ping")
            assertEquals(200, ping.code)
            val pingJson = JSONObject(ping.text)
            assertEquals(expectedVapidB64, pingJson.getString("push"))
            assertTrue(pingJson.getBoolean("files"))

            // 2. Existing BabyFeed Bearer token works without re-login
            val bfDataResp = requestRaw(
                "http://127.0.0.1:$port/api/data",
                headers = mapOf("Authorization" to "Bearer $rawBfToken")
            )
            assertEquals(200, bfDataResp.code)
            val bfJson = JSONObject(bfDataResp.text)
            assertEquals(4, bfJson.getInt("rev"))
            assertEquals("Sofia", bfJson.getJSONObject("data").getString("baby"))

            // 3. Existing BabyFeed password still logs in cleanly
            val bfLogin = requestRaw(
                url = "http://127.0.0.1:$port/api/login",
                method = "POST",
                contentType = "application/json",
                body = """{"user":"maria.migrada","password":"segredo123"}""".toByteArray()
            )
            assertEquals(200, bfLogin.code)
            assertEquals("maria.migrada", JSONObject(bfLogin.text).getString("user"))

            // 4. Existing /_api backend session & migrated collection record work without re-login
            val meResp = requestRaw(
                "http://127.0.0.1:$port/_api/auth/me",
                headers = mapOf("Authorization" to "Bearer legacy_backend_token_xyz")
            )
            assertEquals(200, meResp.code)
            assertEquals("joao", JSONObject(meResp.text).getJSONObject("user").getString("username"))

            val recResp = requestRaw("http://127.0.0.1:$port/_api/data/notas/nota1")
            assertEquals(200, recResp.code)
            assertEquals("Migrado", JSONObject(recResp.text).getJSONObject("item").getJSONObject("data").getString("titulo"))

            // 5. Verify physical file structure inside <site>/localhost-data/
            val dataRoot = File(siteDir, "localhost-data")
            val usersJsonFile = File(dataRoot, "babycare/users.json")
            assertTrue(usersJsonFile.exists())
            val usersJson = JSONObject(usersJsonFile.readText())
            val mariaObj = usersJson.getJSONObject("maria.migrada")
            assertEquals(240_000, mariaObj.getInt("iterations"))
            assertEquals(bfSaltHex, mariaObj.getString("salt"))
            assertEquals(bfHashHex, mariaObj.getString("hash"))
            assertFalse(mariaObj.has("password"))
            assertEquals("00112233", mariaObj.getJSONObject("recovery").getString("salt"))

            val hashName = SiteDataStorage.babyFeedDataFileHash("maria.migrada")
            assertEquals(32, hashName.length)
            assertTrue(File(dataRoot, "babycare/data/$hashName.json").exists())
            assertTrue(File(dataRoot, "babycare/sessions.json").exists())
            assertTrue(File(dataRoot, "babycare/push/vapid.pem").exists())
            assertTrue(File(dataRoot, "babycare/push/vapid.pem").readText().contains("BEGIN PRIVATE KEY"))
            assertTrue(File(dataRoot, "babycare/push/state.json").exists())
            assertTrue(File(dataRoot, "backend/users.json").exists())
            assertTrue(File(dataRoot, "backend/sessions.json").exists())
            assertTrue(File(dataRoot, "backend/collections/notas.json").exists())

            // 6. Room backup tables must NOT have been deleted
            assertEquals(1, db.babyFeedDao().getAllUsers().size)
            assertEquals(1, db.babyFeedDao().getAllData().size)
            assertEquals(1, db.babyFeedDao().getAllPushSubs().size)
            runBlocking {
                assertEquals(1, db.serverBackendDao().getAllUsers().size)
                assertEquals(1, db.serverBackendDao().getAllRecords().size)
            }
        } finally {
            engine.shutdownAll()
            db.close()
            legacyPk8.delete()
            siteDir.deleteRecursively()
        }
    }

    @Test
    fun localhostDataIsBlockedOverHttpAndHttpsAndHiddenFromDirectoryListing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(
            context = context,
            serverDao = db.serverDao(),
            trafficLogDao = db.trafficLogDao(),
            backendDao = db.serverBackendDao(),
            babyFeedDao = db.babyFeedDao()
        )
        val certManager = CertificateManager(context)
        val siteDir = newTempDir(context, "security_block")
        File(siteDir, "hello.txt").writeText("public ok")
        File(siteDir, "localhost-data/babycare").mkdirs()
        File(siteDir, "localhost-data/babycare/users.json").writeText("""{"secret":"nope"}""")
        File(siteDir, "bebe/localhost-data").mkdirs()
        File(siteDir, "bebe/localhost-data/x").writeText("nested secret")

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }
        val cert = certManager.generateSelfSignedForServer(
            serverId = "sec_https",
            commonName = "localhost",
            hostnames = listOf("localhost"),
            ipAddresses = listOf("127.0.0.1")
        )
        val httpSrv = ServerInstance(
            id = "sec_http",
            name = "Sec HTTP",
            folderUri = siteDir.absolutePath,
            folderDisplayName = siteDir.name,
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            autoIndex = false,
            directoryListing = true,
            isEnabled = true
        )
        val httpsSrv = httpSrv.copy(
            id = "sec_https",
            name = "Sec HTTPS",
            port = httpsPort,
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = cert.keystorePath,
            sslKeystorePassword = cert.password
        )
        val siteStorage = SiteDataStorage(context)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = LocalBackendHandler(
                repository = repo,
                siteStorage = siteStorage,
                database = db,
                allServersProvider = { listOf(httpSrv, httpsSrv) }
            ),
            babyFeedApiHandler = BabyFeedApiHandler(
                database = db,
                webPushManager = WebPushManager(context, db, siteStorage = siteStorage),
                siteStorage = siteStorage
            )
        )

        try {
            engine.syncActiveServers(listOf(httpSrv, httpsSrv))
            Thread.sleep(250)

            // Normal static file still works
            val okFile = requestRaw("http://127.0.0.1:$httpPort/hello.txt")
            assertEquals(200, okFile.code)
            assertEquals("public ok", okFile.text)

            // Directory listing must NOT mention localhost-data
            val listing = requestRaw("http://127.0.0.1:$httpPort/")
            assertEquals(200, listing.code)
            assertTrue(listing.text.contains("hello.txt"))
            assertFalse("Directory listing leaked localhost-data!", listing.text.lowercase().contains("localhost-data"))

            // Blocked variants over HTTP
            val blockedPaths = listOf(
                "/localhost-data/babycare/users.json",
                "/localhost-data/",
                "/localhost-data",
                "/bebe/localhost-data/x",
                "/LocalHost-Data/BabyCare/users.json",
                "/%6cocalhost-data/babycare/users.json",
                "/localhost-data%2Fbabycare%2Fusers.json",
                "/localhost-data%252Fbabycare%252Fusers.json"
            )
            for (path in blockedPaths) {
                assertEquals("Expected 404 for HTTP $path", 404, rawSocketStatus(httpPort, path))
            }

            // Blocked over HTTPS too
            val sslCtx = trustAllSslContext()
            val httpsBlocked = requestRaw(
                "https://127.0.0.1:$httpsPort/localhost-data/babycare/users.json",
                sslContext = sslCtx
            )
            assertEquals(404, httpsBlocked.code)
            val httpsCaseBlocked = requestRaw(
                "https://127.0.0.1:$httpsPort/LocalHost-Data/babycare/users.json",
                sslContext = sslCtx
            )
            assertEquals(404, httpsCaseBlocked.code)
        } finally {
            engine.shutdownAll()
            db.close()
            siteDir.deleteRecursively()
        }
    }

    @Test
    fun babyFeedIncreasedLimitsRevConflictAndConcurrentAtomicWritesWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val siteDir = newTempDir(context, "limits_concurrency")
        val port = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srv_limits",
            name = "Limits Site",
            folderUri = siteDir.absolutePath,
            folderDisplayName = siteDir.name,
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val siteStorage = SiteDataStorage(context)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = null,
            babyFeedApiHandler = BabyFeedApiHandler(
                database = db,
                webPushManager = WebPushManager(context, db, siteStorage = siteStorage),
                siteStorage = siteStorage
            )
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            val reg = requestRaw(
                url = "http://127.0.0.1:$port/api/register",
                method = "POST",
                contentType = "application/json",
                body = """{"user":"limit.user","password":"password123"}""".toByteArray()
            )
            assertEquals(200, reg.code)
            val token = JSONObject(reg.text).getString("token")
            val authHeader = mapOf("Authorization" to "Bearer $token")

            // 1. 3,000,000-byte payload -> 200 OK
            val threeMbValue = "a".repeat(2_999_990)
            val body3Mb = """{"rev":0,"data":{"blob":"$threeMbValue"}}""".toByteArray(Charsets.UTF_8)
            assertTrue(body3Mb.size in 3_000_000..3_001_000)
            val put3Mb = requestRaw(
                url = "http://127.0.0.1:$port/api/data",
                method = "PUT",
                contentType = "application/json",
                headers = authHeader,
                body = body3Mb
            )
            assertEquals(200, put3Mb.code)
            assertEquals(1, JSONObject(put3Mb.text).getInt("rev"))

            // 2. Same rev=0 again -> 409 stale
            val stalePut = requestRaw(
                url = "http://127.0.0.1:$port/api/data",
                method = "PUT",
                contentType = "application/json",
                headers = authHeader,
                body = """{"rev":0,"data":{"x":1}}""".toByteArray()
            )
            assertEquals(409, stalePut.code)
            assertEquals("stale", JSONObject(stalePut.text).getString("error"))

            // 3. 4,100,000-byte "data" payload -> 413 too_big
            val bigValue = "b".repeat(4_100_000)
            val bodyTooBig = """{"rev":1,"data":{"blob":"$bigValue"}}""".toByteArray(Charsets.UTF_8)
            val putTooBig = requestRaw(
                url = "http://127.0.0.1:$port/api/data",
                method = "PUT",
                contentType = "application/json",
                headers = authHeader,
                body = bodyTooBig
            )
            assertEquals(413, putTooBig.code)
            assertEquals("too_big", JSONObject(putTooBig.text).getString("error"))

            // 4. Concurrent PUTs with rev=1 -> exactly 1 succeeds (200), others get 409 stale, file stays valid JSON
            val pool = Executors.newFixedThreadPool(6)
            val okCount = AtomicInteger(0)
            val conflictCount = AtomicInteger(0)
            val tasks = (1..6).map { idx ->
                Callable {
                    val r = requestRaw(
                        url = "http://127.0.0.1:$port/api/data",
                        method = "PUT",
                        contentType = "application/json",
                        headers = authHeader,
                        body = """{"rev":1,"data":{"winner":$idx}}""".toByteArray()
                    )
                    when (r.code) {
                        200 -> okCount.incrementAndGet()
                        409 -> conflictCount.incrementAndGet()
                    }
                    r.code
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
            pool.shutdown()
            assertEquals(1, okCount.get())
            assertEquals(5, conflictCount.get())

            val dataFile = File(
                siteDir,
                "localhost-data/babycare/data/${SiteDataStorage.babyFeedDataFileHash("limit.user")}.json"
            )
            assertTrue(dataFile.exists())
            val parsedFinal = JSONObject(dataFile.readText())
            assertEquals(2, parsedFinal.getInt("rev"))

            // 5. Atomic .tmp fallback: if main file disappeared mid-swap, readTextAtomic recovers from .tmp
            val tmpFile = File(dataFile.parentFile, "${dataFile.name}.tmp")
            dataFile.copyTo(tmpFile, overwrite = true)
            assertTrue(dataFile.delete())
            val recovered = siteStorage.readTextAtomic(
                server,
                listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash("limit.user")}.json")
            )
            assertNotNull(recovered)
            assertEquals(2, JSONObject(recovered!!).getInt("rev"))
        } finally {
            engine.shutdownAll()
            db.close()
            siteDir.deleteRecursively()
        }
    }

    @Test
    fun babyFeedDiaryFilesApiSupportsPutListGetDeleteIsolationValidationAndLimits() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val siteDir = newTempDir(context, "babycare_files")
        val port = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srv_bf_files",
            name = "BabyCare Files Site",
            folderUri = siteDir.absolutePath,
            folderDisplayName = siteDir.name,
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            babyFeedApiEnabled = true,
            corsEnabled = true,
            isEnabled = true
        )
        val siteStorage = SiteDataStorage(context)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = null,
            babyFeedApiHandler = BabyFeedApiHandler(
                database = db,
                webPushManager = WebPushManager(context, db, siteStorage = siteStorage),
                siteStorage = siteStorage
            )
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            // 1. GET /api/ping has "files": true and "files_max": 50000000
            val ping = requestRaw("http://127.0.0.1:$port/api/ping")
            assertEquals(200, ping.code)
            val pingJson = JSONObject(ping.text)
            assertTrue(pingJson.getBoolean("files"))
            assertEquals(50_000_000, pingJson.getInt("files_max"))

            // 2. OPTIONS CORS advertises DELETE
            Socket("127.0.0.1", port).use { sock ->
                val preflight = "OPTIONS /api/files/diary-1.jpg HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nOrigin: http://localhost\r\nAccess-Control-Request-Method: DELETE\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().write(preflight.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(rawResp.startsWith("HTTP/1.1 204"))
                assertTrue(rawResp.contains("DELETE"))
            }

            // 3. Unauthenticated -> 401 no_session
            val noAuthPut = requestRaw(
                "http://127.0.0.1:$port/api/files/diary-1.jpg",
                method = "PUT",
                contentType = "image/jpeg",
                body = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
            )
            assertEquals(401, noAuthPut.code)
            assertEquals("no_session", JSONObject(noAuthPut.text).getString("error"))
            assertEquals(401, requestRaw("http://127.0.0.1:$port/api/files").code)

            // Register two BabyFeed users
            val reg1 = requestRaw(
                "http://127.0.0.1:$port/api/register",
                method = "POST",
                contentType = "application/json",
                body = """{"user":"familia.um","password":"password123"}""".toByteArray()
            )
            assertEquals(200, reg1.code)
            val token1 = JSONObject(reg1.text).getString("token")
            val auth1 = mapOf("Authorization" to "Bearer $token1")

            val reg2 = requestRaw(
                "http://127.0.0.1:$port/api/register",
                method = "POST",
                contentType = "application/json",
                body = """{"user":"familia.dois","password":"password123"}""".toByteArray()
            )
            assertEquals(200, reg2.code)
            val token2 = JSONObject(reg2.text).getString("token")
            val auth2 = mapOf("Authorization" to "Bearer $token2")

            // 4. Invalid names -> 400 bad_name
            val badNames = listOf("..%2Fx.jpg", ".x", ".tmp-abc", "sub/a.jpg", "a".repeat(121))
            for (bad in badNames) {
                val r = requestRaw(
                    "http://127.0.0.1:$port/api/files/$bad",
                    method = "PUT",
                    contentType = "image/jpeg",
                    headers = auth1,
                    body = byteArrayOf(1, 2, 3)
                )
                assertEquals("Expected 400 for $bad", 400, r.code)
                assertEquals("bad_name", JSONObject(r.text).getString("error"))
            }

            // 5. Empty body -> 400 empty
            val emptyPut = requestRaw(
                "http://127.0.0.1:$port/api/files/diary-empty.jpg",
                method = "PUT",
                contentType = "image/jpeg",
                headers = auth1,
                body = ByteArray(0)
            )
            assertEquals(400, emptyPut.code)
            assertEquals("empty", JSONObject(emptyPut.text).getString("error"))

            // 6. > 50,000,000 bytes (50,100,000) -> 413 too_big (no leftover file or .tmp)
            val tooBigPut = requestStreamPut(
                "http://127.0.0.1:$port/api/files/huge.jpg",
                totalBytes = 50_100_000L,
                contentType = "image/jpeg",
                headers = auth1,
                patternByte = 0x42
            )
            assertEquals(413, tooBigPut.code)
            assertEquals("too_big", JSONObject(tooBigPut.text).getString("error"))

            val user1Hash = SiteDataStorage.babyFeedDataFileHash("familia.um")
            assertFalse(File(siteDir, "localhost-data/files/babycare/$user1Hash/huge.jpg").exists())
            assertFalse(File(siteDir, "localhost-data/files/babycare/$user1Hash/huge.jpg.tmp").exists())

            // 6b. 25,000,000-byte original photo streamed untouched (> old 20 MB limit) -> 200 OK
            val put25Mb = requestStreamPut(
                "http://127.0.0.1:$port/api/files/x.jpg",
                totalBytes = 25_000_000L,
                contentType = "image/jpeg",
                headers = auth1,
                patternByte = 0x29
            )
            assertEquals(200, put25Mb.code)
            assertEquals(25_000_000, JSONObject(put25Mb.text).getInt("size"))
            val physical25Mb = File(siteDir, "localhost-data/files/babycare/$user1Hash/x.jpg")
            assertTrue(physical25Mb.exists())
            assertEquals(25_000_000L, physical25Mb.length())
            val get25MbConn = (URL("http://127.0.0.1:$port/api/files/x.jpg").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                auth1.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            assertEquals(200, get25MbConn.responseCode)
            assertEquals("image/jpeg", get25MbConn.getHeaderField("Content-Type"))
            assertEquals("no-store", get25MbConn.getHeaderField("Cache-Control"))
            var downloadedBytes = 0L
            val readBuf = ByteArray(64 * 1024)
            get25MbConn.inputStream.use { inp ->
                while (true) {
                    val n = inp.read(readBuf)
                    if (n <= 0) break
                    downloadedBytes += n.toLong()
                }
            }
            get25MbConn.disconnect()
            assertEquals(25_000_000L, downloadedBytes)
            // Delete the 25 MB test file before listing assertions below
            assertEquals(200, requestRaw("http://127.0.0.1:$port/api/files/x.jpg", method = "DELETE", headers = auth1).code)
            assertFalse(physical25Mb.exists())

            // 7. Valid PUT diary photo -> 200, written to <site>/localhost-data/files/babycare/<32 hex>/diary-2026.jpg
            val photoBytes = ByteArray(64_000) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
            val putOk = requestRaw(
                "http://127.0.0.1:$port/api/files/diary-2026.jpg",
                method = "PUT",
                contentType = "image/jpeg",
                headers = auth1,
                body = photoBytes
            )
            assertEquals(200, putOk.code)
            val putJson = JSONObject(putOk.text)
            assertTrue(putJson.getBoolean("ok"))
            assertEquals("diary-2026.jpg", putJson.getString("name"))
            assertEquals(photoBytes.size, putJson.getInt("size"))
            assertTrue(putJson.getLong("updated") > 0L)

            val physicalPhoto = File(siteDir, "localhost-data/files/babycare/$user1Hash/diary-2026.jpg")
            assertTrue(physicalPhoto.exists())
            assertArrayEquals(photoBytes, physicalPhoto.readBytes())

            // Direct HTTP access to localhost-data/files/babycare/... is STILL blocked (404)
            assertEquals(404, rawSocketStatus(port, "/localhost-data/files/babycare/$user1Hash/diary-2026.jpg"))

            // 8. GET /api/files lists user1's file (and skips any .tmp- files), user2 sees empty list
            File(physicalPhoto.parentFile, ".tmp-leftover").writeText("ignored")
            val list1 = requestRaw("http://127.0.0.1:$port/api/files", headers = auth1)
            assertEquals(200, list1.code)
            val arr1 = JSONObject(list1.text).getJSONArray("files")
            assertEquals(1, arr1.length())
            assertEquals("diary-2026.jpg", arr1.getJSONObject(0).getString("name"))

            val list2 = requestRaw("http://127.0.0.1:$port/api/files", headers = auth2)
            assertEquals(200, list2.code)
            assertEquals(0, JSONObject(list2.text).getJSONArray("files").length())

            // 9. GET /api/files/diary-2026.jpg returns exact bytes, image/jpeg, Cache-Control: no-store
            val get1 = requestRaw("http://127.0.0.1:$port/api/files/diary-2026.jpg", headers = auth1)
            assertEquals(200, get1.code)
            assertEquals("image/jpeg", get1.headers["content-type"])
            assertEquals("no-store", get1.headers["cache-control"])
            assertArrayEquals(photoBytes, get1.bytes)

            // User 2 cannot read User 1's file -> 404 no_file
            val get2 = requestRaw("http://127.0.0.1:$port/api/files/diary-2026.jpg", headers = auth2)
            assertEquals(404, get2.code)
            assertEquals("no_file", JSONObject(get2.text).getString("error"))

            // StorageScreen listAllUploadedFiles sees the diary file too
            val allUploaded = siteStorage.listAllUploadedFiles(server)
            assertTrue(allUploaded.any { it.owner == "babycare" && it.relativeName == "$user1Hash/diary-2026.jpg" })

            // 10. DELETE removes file and returns 200 ok:true (idempotent when already deleted)
            val del1 = requestRaw("http://127.0.0.1:$port/api/files/diary-2026.jpg", method = "DELETE", headers = auth1)
            assertEquals(200, del1.code)
            assertTrue(JSONObject(del1.text).getBoolean("ok"))
            assertFalse(physicalPhoto.exists())

            val delAgain = requestRaw("http://127.0.0.1:$port/api/files/diary-2026.jpg", method = "DELETE", headers = auth1)
            assertEquals(200, delAgain.code)
            assertTrue(JSONObject(delAgain.text).getBoolean("ok"))

            val getAfterDel = requestRaw("http://127.0.0.1:$port/api/files/diary-2026.jpg", headers = auth1)
            assertEquals(404, getAfterDel.code)
            assertEquals("no_file", JSONObject(getAfterDel.text).getString("error"))
        } finally {
            engine.shutdownAll()
            db.close()
            siteDir.deleteRecursively()
        }
    }

    @Test
    fun readOnlyFolderReturns503StorageAndFlagsUnwritableFolders() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val siteDir = newTempDir(context, "readonly_site")
        val port = ServerSocket(0).use { it.localPort }

        // Simulate a SAF_TREE folder without persisted write permission -> SiteDataStorage throws SiteStoragePermissionException
        val server = ServerInstance(
            id = "srv_ro",
            name = "ReadOnly SAF",
            folderUri = "content://com.android.externalstorage.documents/tree/primary%3AReadOnlyTest",
            folderDisplayName = "ReadOnlyTest",
            folderSourceType = FolderSourceType.SAF_TREE,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            backendApiEnabled = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val repo = ServerRepository(context, db.serverDao(), db.trafficLogDao(), db.serverBackendDao(), db.babyFeedDao())
        val siteStorage = SiteDataStorage(context)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = LocalBackendHandler(
                repository = repo,
                siteStorage = siteStorage,
                database = db,
                allServersProvider = { listOf(server) }
            ),
            babyFeedApiHandler = BabyFeedApiHandler(
                database = db,
                webPushManager = WebPushManager(context, db, siteStorage = siteStorage),
                siteStorage = siteStorage
            )
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            val bfResp = requestRaw(
                url = "http://127.0.0.1:$port/api/register",
                method = "POST",
                contentType = "application/json",
                body = """{"user":"ro.user","password":"password123"}""".toByteArray()
            )
            assertEquals(503, bfResp.code)
            assertEquals("storage", JSONObject(bfResp.text).getString("error"))
            assertTrue(siteStorage.normalizeFolderKey(server.folderUri) in siteStorage.unwritableFolders.value)
            assertFalse(siteStorage.hasWritePermission(server))

            val backendResp = requestRaw(
                url = "http://127.0.0.1:$port/_api/auth/register",
                method = "POST",
                contentType = "application/json",
                body = """{"username":"rouser","password":"password123"}""".toByteArray()
            )
            assertEquals(503, backendResp.code)
            assertEquals("storage", JSONObject(backendResp.text).getString("error"))
        } finally {
            engine.shutdownAll()
            db.close()
            siteDir.deleteRecursively()
        }
    }

    @Test
    fun uploadedFilesApiSupports3MbPutListGetRangeHeadDeleteUserIsolationAndValidation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(context, db.serverDao(), db.trafficLogDao(), db.serverBackendDao(), db.babyFeedDao())
        val siteDir = newTempDir(context, "uploaded_files")
        val port = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srv_files",
            name = "Files Site",
            folderUri = siteDir.absolutePath,
            folderDisplayName = siteDir.name,
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            backendApiEnabled = true,
            isEnabled = true
        )
        val siteStorage = SiteDataStorage(context)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = LocalBackendHandler(
                repository = repo,
                siteStorage = siteStorage,
                database = db,
                allServersProvider = { listOf(server) }
            ),
            babyFeedApiHandler = null
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            // 1. GET /_api lists /_api/files endpoints
            val apiInfo = requestRaw("http://127.0.0.1:$port/_api")
            assertEquals(200, apiInfo.code)
            val endpointsArr = JSONObject(apiInfo.text).getJSONArray("endpoints")
            val endpointsList = (0 until endpointsArr.length()).map { endpointsArr.getString(it) }
            assertTrue(endpointsList.any { it.contains("/_api/files") })

            // 2. Unauthenticated requests -> 401
            assertEquals(401, requestRaw("http://127.0.0.1:$port/_api/files").code)
            assertEquals(
                401,
                requestRaw(
                    "http://127.0.0.1:$port/_api/files/fotos/teste.jpg",
                    method = "PUT",
                    contentType = "image/jpeg",
                    body = byteArrayOf(1, 2, 3)
                ).code
            )

            // Register two users
            val reg1 = requestRaw(
                "http://127.0.0.1:$port/_api/auth/register",
                method = "POST",
                contentType = "application/json",
                body = """{"username":"alice","password":"password123"}""".toByteArray()
            )
            assertEquals(201, reg1.code)
            val tokenAlice = JSONObject(reg1.text).getString("token")
            val authAlice = mapOf("Authorization" to "Bearer $tokenAlice")

            val reg2 = requestRaw(
                "http://127.0.0.1:$port/_api/auth/register",
                method = "POST",
                contentType = "application/json",
                body = """{"username":"bob","password":"password123"}""".toByteArray()
            )
            assertEquals(201, reg2.code)
            val tokenBob = JSONObject(reg2.text).getString("token")
            val authBob = mapOf("Authorization" to "Bearer $tokenBob")

            // 3. Invalid names -> 400 bad_name
            val badNames = listOf(
                ".hidden.jpg",
                "a/b/c/d.jpg",
                "foo:bar.jpg",
                "a".repeat(121) + ".jpg"
            )
            for (bad in badNames) {
                val r = requestRaw(
                    "http://127.0.0.1:$port/_api/files/$bad",
                    method = "PUT",
                    contentType = "application/octet-stream",
                    headers = authAlice,
                    body = byteArrayOf(9, 8, 7)
                )
                assertEquals("Expected 400 for $bad", 400, r.code)
                assertEquals("bad_name", JSONObject(r.text).getString("error"))
            }
            val travResp = requestRaw(
                "http://127.0.0.1:$port/_api/files/fotos/..%2Fsecret.txt",
                method = "PUT",
                contentType = "text/plain",
                headers = authAlice,
                body = "x".toByteArray()
            )
            assertEquals(400, travResp.code)

            // 4. PUT 3 MB JPEG -> 200 + physical file & .meta.json
            val jpgBytes = ByteArray(3 * 1024 * 1024) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
            val putResp = requestRaw(
                "http://127.0.0.1:$port/_api/files/fotos/teste.jpg",
                method = "PUT",
                contentType = "image/jpeg",
                headers = authAlice,
                body = jpgBytes
            )
            assertEquals(200, putResp.code)
            val putJson = JSONObject(putResp.text)
            assertTrue(putJson.getBoolean("ok"))
            assertEquals("fotos/teste.jpg", putJson.getString("name"))
            assertEquals(jpgBytes.size.toLong(), putJson.getLong("size"))
            assertEquals("image/jpeg", putJson.getString("type"))

            val storedFile = File(siteDir, "localhost-data/files/alice/fotos/teste.jpg")
            val storedMeta = File(siteDir, "localhost-data/files/alice/fotos/teste.jpg.meta.json")
            assertTrue(storedFile.exists())
            assertTrue(storedMeta.exists())
            assertEquals(jpgBytes.size.toLong(), storedFile.length())

            // 5. GET /_api/files lists Alice's file, NOT visible to Bob
            val listAlice = requestRaw("http://127.0.0.1:$port/_api/files", headers = authAlice)
            assertEquals(200, listAlice.code)
            val filesArr = JSONObject(listAlice.text).getJSONArray("files")
            assertEquals(1, filesArr.length())
            assertEquals("fotos/teste.jpg", filesArr.getJSONObject(0).getString("name"))

            val listBob = requestRaw("http://127.0.0.1:$port/_api/files", headers = authBob)
            assertEquals(200, listBob.code)
            assertEquals(0, JSONObject(listBob.text).getJSONArray("files").length())

            // Bob cannot download Alice's file -> 404
            val bobGet = requestRaw("http://127.0.0.1:$port/_api/files/fotos/teste.jpg", headers = authBob)
            assertEquals(404, bobGet.code)

            // 6. Alice GET returns exact 3 MB bytes & Content-Type
            val aliceGet = requestRaw("http://127.0.0.1:$port/_api/files/fotos/teste.jpg", headers = authAlice)
            assertEquals(200, aliceGet.code)
            assertTrue(aliceGet.headers["content-type"].orEmpty().startsWith("image/jpeg"))
            assertArrayEquals(jpgBytes, aliceGet.bytes)

            // 7. Range request returns 206 Partial Content with exact slice
            val rangeResp = requestRaw(
                "http://127.0.0.1:$port/_api/files/fotos/teste.jpg",
                headers = authAlice + ("Range" to "bytes=0-1023")
            )
            assertEquals(206, rangeResp.code)
            assertEquals(1024, rangeResp.bytes.size)
            assertArrayEquals(jpgBytes.copyOfRange(0, 1024), rangeResp.bytes)
            assertTrue(rangeResp.headers["content-range"].orEmpty().startsWith("bytes 0-1023/"))

            // 8. HEAD returns 200 with Content-Length and empty body
            val headResp = requestRaw(
                "http://127.0.0.1:$port/_api/files/fotos/teste.jpg",
                method = "HEAD",
                headers = authAlice
            )
            assertEquals(200, headResp.code)
            assertEquals(jpgBytes.size.toString(), headResp.headers["content-length"])
            assertEquals(0, headResp.bytes.size)

            // 9a. 22 MiB upload (> old 20 MB limit) succeeds via streaming
            val big22Size = 22L * 1024L * 1024L
            val put22Resp = requestStreamPut(
                "http://127.0.0.1:$port/_api/files/big22.bin",
                totalBytes = big22Size,
                contentType = "application/octet-stream",
                headers = authAlice,
                patternByte = 0x33
            )
            assertEquals(200, put22Resp.code)
            assertEquals(big22Size, JSONObject(put22Resp.text).getLong("size"))
            val stored22 = File(siteDir, "localhost-data/files/alice/big22.bin")
            assertEquals(big22Size, stored22.length())
            assertEquals(200, requestRaw("http://127.0.0.1:$port/_api/files/big22.bin", method = "DELETE", headers = authAlice).code)
            assertFalse(stored22.exists())

            // 9b. > 50 MiB upload rejected with 413 too_big
            val tooBigResp = requestStreamPut(
                "http://127.0.0.1:$port/_api/files/huge.bin",
                totalBytes = 50L * 1024L * 1024L + 1024L,
                contentType = "application/octet-stream",
                headers = authAlice,
                patternByte = 0x77
            )
            assertEquals(413, tooBigResp.code)
            assertEquals("too_big", JSONObject(tooBigResp.text).getString("error"))

            // 10. DELETE removes file + .meta.json
            val delResp = requestRaw(
                "http://127.0.0.1:$port/_api/files/fotos/teste.jpg",
                method = "DELETE",
                headers = authAlice
            )
            assertEquals(200, delResp.code)
            assertFalse(storedFile.exists())
            assertFalse(storedMeta.exists())

            val afterDelGet = requestRaw("http://127.0.0.1:$port/_api/files/fotos/teste.jpg", headers = authAlice)
            assertEquals(404, afterDelGet.code)
        } finally {
            engine.shutdownAll()
            db.close()
            siteDir.deleteRecursively()
        }
    }

    @Test
    fun ecP256KeyCodecRoundTripsPemAndDerivesExactPublicKey() {
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val original = kpg.generateKeyPair()
        val pem = EcP256KeyCodec.encodePrivateKeyPkcs8Pem(original.private)
        assertTrue(pem.startsWith("-----BEGIN PRIVATE KEY-----"))
        assertTrue(pem.trim().endsWith("-----END PRIVATE KEY-----"))

        val reloaded = EcP256KeyCodec.loadKeyPairFromPkcs8Pem(pem)
        val origRaw = ecPubRaw65(original.public as ECPublicKey)
        val reloadedRaw = ecPubRaw65(reloaded.public as ECPublicKey)
        assertArrayEquals(origRaw, reloadedRaw)
    }

    @Test
    fun allSixLanguagesProvideNonBlankSiteStorageStrings() {
        for (lang in AppLanguage.entries) {
            val s = AppStringsRegistry.forLanguage(lang)
            assertTrue(s.dashSiteDataCardTitle.isNotBlank())
            assertTrue(s.dashSiteDataPathFmt.contains("%s"))
            assertTrue(s.dashSiteDataStatsFmt.contains("%s") && s.dashSiteDataStatsFmt.contains("%d"))
            assertTrue(s.folderWritePermWarning.isNotBlank())
            assertTrue(s.folderRegrantBtn.isNotBlank())
            assertTrue(s.vmFolderWriteGrantedFmt.contains("%s"))
            assertTrue(s.vmFolderStillReadOnly.isNotBlank())
            assertTrue(s.stTabFilesFmt.contains("%d"))
            assertTrue(s.stEmptyFilesTitle.isNotBlank())
            assertTrue(s.stEmptyFilesSub.isNotBlank())
            assertTrue(s.stDeleteFileDesc.isNotBlank())
            assertTrue(s.vmFileDeletedFmt.contains("%s"))
        }
    }
}

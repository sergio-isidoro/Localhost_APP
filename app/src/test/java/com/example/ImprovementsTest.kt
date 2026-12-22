package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.ServerRepository
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import com.example.data.settings.AppLanguage
import com.example.security.AcmeDuckDnsManager
import com.example.security.CertificateManager
import com.example.security.PasswordHasher
import com.example.security.SecureSecretStore
import com.example.security.X509SelfSignedGenerator
import com.example.server.HttpServerEngine
import com.example.server.LocalBackendHandler
import com.example.server.MdnsAdvertiser
import com.example.server.PythonRequestContext
import com.example.server.PythonScriptEngine
import com.example.server.SiteDataStorage
import com.example.server.SseEventBroker
import com.example.server.TrafficMonitor
import com.example.ui.i18n.AppStringsRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImprovementsTest {

    private data class RawResp(
        val statusCode: Int,
        val headers: Map<String, String>,
        val bodyBytes: ByteArray
    ) {
        val body: String get() = bodyBytes.toString(Charsets.UTF_8)
    }

    private fun newDir(context: Context, prefix: String): File {
        return File(context.cacheDir, "imp_${prefix}_${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun rawHttp(port: Int, rawRequest: String): RawResp {
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().write(rawRequest.toByteArray(Charsets.ISO_8859_1))
            sock.getOutputStream().flush()
            val all = sock.getInputStream().readBytes()
            val sep = findHeaderEnd(all)
            val headerStr = if (sep >= 0) String(all, 0, sep, Charsets.ISO_8859_1) else String(all, Charsets.ISO_8859_1)
            val body = if (sep >= 0) all.copyOfRange(sep + 4, all.size) else ByteArray(0)
            val lines = headerStr.split("\r\n")
            val code = lines.firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            val map = linkedMapOf<String, String>()
            lines.drop(1).forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) map[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            return RawResp(code, map, body)
        }
    }

    private fun findHeaderEnd(data: ByteArray): Int {
        for (i in 0..data.size - 4) {
            if (data[i] == '\r'.code.toByte() &&
                data[i + 1] == '\n'.code.toByte() &&
                data[i + 2] == '\r'.code.toByte() &&
                data[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    @Test
    fun corsWildcardOmitsCredentialsAndAllowlistAllowsOnlyConfiguredOrigins() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = newDir(context, "cors")
        File(dir, "index.html").writeText("<h1>CORS</h1>")
        val port = ServerSocket(0).use { it.localPort }

        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {}
        )

        val defaultSrv = ServerInstance(
            id = "srv_cors_def",
            name = "CORS Default",
            folderUri = dir.absolutePath,
            folderDisplayName = "cors",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            corsEnabled = true,
            corsAllowedOrigins = emptyList(),
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(defaultSrv))
            Thread.sleep(150)

            val respWildcard = rawHttp(
                port,
                "GET / HTTP/1.1\r\nHost: localhost:$port\r\nOrigin: https://evil.example\r\nConnection: close\r\n\r\n"
            )
            assertEquals(200, respWildcard.statusCode)
            assertEquals("*", respWildcard.headers["access-control-allow-origin"])
            assertFalse(respWildcard.headers.containsKey("access-control-allow-credentials"))

            // Switch to explicit allowlist
            engine.syncActiveServers(
                listOf(defaultSrv.copy(corsAllowedOrigins = listOf("https://trusted.local", "https://*.corp.example")))
            )
            Thread.sleep(100)

            val respEvil = rawHttp(
                port,
                "GET / HTTP/1.1\r\nHost: localhost:$port\r\nOrigin: https://evil.example\r\nConnection: close\r\n\r\n"
            )
            assertEquals(200, respEvil.statusCode)
            assertFalse(respEvil.headers.containsKey("access-control-allow-origin"))
            assertFalse(respEvil.headers.containsKey("access-control-allow-credentials"))

            val respTrusted = rawHttp(
                port,
                "GET / HTTP/1.1\r\nHost: localhost:$port\r\nOrigin: https://app.corp.example\r\nConnection: close\r\n\r\n"
            )
            assertEquals(200, respTrusted.statusCode)
            assertEquals("https://app.corp.example", respTrusted.headers["access-control-allow-origin"])
            assertEquals("true", respTrusted.headers["access-control-allow-credentials"])
        } finally {
            engine.shutdownAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun backendDataAuthAclHashedSessionsAndRateLimitWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(context, db.serverDao(), db.trafficLogDao(), db.serverBackendDao())
        val siteStorage = SiteDataStorage(context)
        val dir = newDir(context, "backend_acl")
        File(dir, "index.html").writeText("<h1>ACL</h1>")
        val port = ServerSocket(0).use { it.localPort }

        val server = ServerInstance(
            id = "srv_acl",
            name = "ACL Server",
            folderUri = dir.absolutePath,
            folderDisplayName = "backend_acl",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            backendApiEnabled = true,
            requireAuthForDataApi = true,
            isEnabled = true
        )
        runBlocking { repo.saveServer(server) }

        val backend = LocalBackendHandler(
            repository = repo,
            siteStorage = siteStorage,
            database = db,
            allServersProvider = { listOf(server) }
        )
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            backendHandler = backend
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(150)

            // 1. Unauthenticated /_api/data must return 401
            val unauth = rawHttp(port, "GET /_api/data/notes HTTP/1.1\r\nHost: localhost:$port\r\nConnection: close\r\n\r\n")
            assertEquals(401, unauth.statusCode)

            // 2. Register alice & bob
            val regAliceBody = """{"username":"alice","password":"password1"}"""
            val regAlice = rawHttp(
                port,
                "POST /_api/auth/register HTTP/1.1\r\nHost: localhost:$port\r\nContent-Type: application/json\r\nContent-Length: ${regAliceBody.length}\r\nConnection: close\r\n\r\n$regAliceBody"
            )
            assertEquals(201, regAlice.statusCode)
            val aliceToken = JSONObject(regAlice.body).getString("token")

            // Verify sessions.json does NOT store plaintext token
            val sessionsJsonText = File(dir, "localhost-data/backend/sessions.json").readText()
            assertFalse("Session token must be hashed on disk", sessionsJsonText.contains(aliceToken))
            assertTrue(sessionsJsonText.contains(PasswordHasher.sha256Hex(aliceToken)))

            val regBobBody = """{"username":"bob","password":"password2"}"""
            val regBob = rawHttp(
                port,
                "POST /_api/auth/register HTTP/1.1\r\nHost: localhost:$port\r\nContent-Type: application/json\r\nContent-Length: ${regBobBody.length}\r\nConnection: close\r\n\r\n$regBobBody"
            )
            assertEquals(201, regBob.statusCode)
            val bobToken = JSONObject(regBob.body).getString("token")

            // 3. Alice creates note; Bob cannot delete Alice's note (403)
            val noteBody = """{"key":"alice_note","text":"Secret"}"""
            val createNote = rawHttp(
                port,
                "POST /_api/data/notes HTTP/1.1\r\nHost: localhost:$port\r\nAuthorization: Bearer $aliceToken\r\nContent-Type: application/json\r\nContent-Length: ${noteBody.length}\r\nConnection: close\r\n\r\n$noteBody"
            )
            assertEquals(201, createNote.statusCode)

            val bobDelete = rawHttp(
                port,
                "DELETE /_api/data/notes/alice_note HTTP/1.1\r\nHost: localhost:$port\r\nAuthorization: Bearer $bobToken\r\nConnection: close\r\n\r\n"
            )
            assertEquals(403, bobDelete.statusCode)

            // 4. Rate limit kicks in after 10 failures
            val badLogin = """{"username":"alice","password":"wrong"}"""
            repeat(10) {
                val res = backend.handle(server, "POST", "/_api/auth/login", emptyMap(), badLogin.toByteArray(), clientIp = "10.0.0.99")
                assertEquals(401, res.statusCode)
            }
            val blocked = backend.handle(server, "POST", "/_api/auth/login", emptyMap(), badLogin.toByteArray(), clientIp = "10.0.0.99")
            assertEquals(429, blocked.statusCode)
        } finally {
            engine.shutdownAll()
            db.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun basicAuthAndIpAllowlistWorkProperly() {
        assertTrue(HttpServerEngine.isClientIpAllowed("127.0.0.1", listOf("192.168.1.0/24")))
        assertTrue(HttpServerEngine.isClientIpAllowed("192.168.1.42", listOf("192.168.1.0/24")))
        assertFalse(HttpServerEngine.isClientIpAllowed("192.168.2.1", listOf("192.168.1.0/24")))
        assertTrue(HttpServerEngine.isClientIpAllowed("10.1.2.3", listOf("10.1.2.")))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = newDir(context, "basic_auth")
        File(dir, "index.html").writeText("<h1>Protected</h1>")
        val port = ServerSocket(0).use { it.localPort }

        val salt = PasswordHasher.generateSalt()
        val hash = PasswordHasher.hashPassword("s3cr3t!", salt)
        val srv = ServerInstance(
            id = "srv_basic",
            name = "Secret Portal",
            folderUri = dir.absolutePath,
            folderDisplayName = "basic_auth",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            basicAuthUsername = "admin",
            basicAuthSalt = salt,
            basicAuthPasswordHash = hash,
            isEnabled = true
        )

        val engine = HttpServerEngine(context, CertificateManager(context), TrafficMonitor(), {})
        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(150)

            val noAuth = rawHttp(port, "GET / HTTP/1.1\r\nHost: localhost:$port\r\nConnection: close\r\n\r\n")
            assertEquals(401, noAuth.statusCode)
            assertTrue(noAuth.headers["www-authenticate"]?.contains("Basic") == true)

            val creds = Base64.encodeToString("admin:s3cr3t!".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val ok = rawHttp(
                port,
                "GET / HTTP/1.1\r\nHost: localhost:$port\r\nAuthorization: Basic $creds\r\nConnection: close\r\n\r\n"
            )
            assertEquals(200, ok.statusCode)
            assertTrue(ok.body.contains("Protected"))
        } finally {
            engine.shutdownAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun passwordHasherSupportsVersioned210kAndLegacy12kHashes() {
        val salt = PasswordHasher.generateSalt()
        val v2 = PasswordHasher.hashPassword("minhaSenha123", salt)
        assertTrue(v2.startsWith("pbkdf2\$210000\$"))
        assertTrue(PasswordHasher.verifyPassword("minhaSenha123", salt, v2))
        assertFalse(PasswordHasher.verifyPassword("errada", salt, v2))

        val legacy = PasswordHasher.hashPassword("antiga123", salt, iterations = PasswordHasher.LEGACY_ITERATIONS)
            .substringAfterLast('$')
        assertTrue(PasswordHasher.verifyPassword("antiga123", salt, legacy))
    }

    @Test
    fun secureSecretStoreAndAcmeTokenNeverSavedInPlaintext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SecureSecretStore(context)
        store.putSecret("test_key", "super-secret-token")
        assertEquals("super-secret-token", store.getSecret("test_key"))

        val acmeDir = File(context.filesDir, "acme").apply { mkdirs() }
        val configFile = File(acmeDir, "config.json")
        configFile.delete()

        val mgr = AcmeDuckDnsManager(
            context = context,
            certificateManager = CertificateManager(context)
        )
        val saved = mgr.saveConfiguration(
            rawSubdomain = "app1.duckdns.org, app2",
            token = "duck-secret-token-xyz",
            tosAccepted = true,
            targetServerId = "srv1"
        )
        assertTrue(saved.isSuccess)
        assertEquals(listOf("app1", "app2"), saved.getOrThrow().allSubdomains)
        assertEquals(listOf("app1.duckdns.org", "app2.duckdns.org"), saved.getOrThrow().allFullDomains)
        assertEquals("duck-secret-token-xyz", mgr.getCurrentToken())

        val diskJson = configFile.readText(Charsets.UTF_8)
        assertFalse("DuckDNS token must not be written plaintext to config.json", diskJson.contains("duck-secret-token-xyz"))
        assertFalse(JSONObject(diskJson).has("token"))
    }

    @Test
    fun directoryRedirect301Range416IfRangeAndChunkedGzipWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = newDir(context, "http_proto")
        val sub = File(dir, "docs").apply { mkdirs() }
        File(sub, "index.html").writeText("<h1>Docs</h1>")
        File(dir, "small.txt").writeText("0123456789")
        val largeText = "LocalHost streaming gzip payload line!\n".repeat(3_000) // > 64 KB
        File(dir, "large.txt").writeText(largeText)

        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "srv_proto",
            name = "Proto",
            folderUri = dir.absolutePath,
            folderDisplayName = "http_proto",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            isEnabled = true
        )
        val engine = HttpServerEngine(context, CertificateManager(context), TrafficMonitor(), {})
        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(150)

            // 1. Directory without trailing slash -> 301 Location: /docs/
            val redirect = rawHttp(port, "GET /docs HTTP/1.1\r\nHost: localhost:$port\r\nConnection: close\r\n\r\n")
            assertEquals(301, redirect.statusCode)
            assertEquals("/docs/", redirect.headers["location"])

            // 2. Unsatisfiable range -> 416 Range Not Satisfiable
            val range416 = rawHttp(
                port,
                "GET /small.txt HTTP/1.1\r\nHost: localhost:$port\r\nRange: bytes=99-120\r\nConnection: close\r\n\r\n"
            )
            assertEquals(416, range416.statusCode)
            assertEquals("bytes */10", range416.headers["content-range"])

            // 3. If-Range mismatch -> 200 OK full body
            val ifRangeMismatch = rawHttp(
                port,
                "GET /small.txt HTTP/1.1\r\nHost: localhost:$port\r\nRange: bytes=0-2\r\nIf-Range: \"wrong-etag\"\r\nConnection: close\r\n\r\n"
            )
            assertEquals(200, ifRangeMismatch.statusCode)
            assertEquals("0123456789", ifRangeMismatch.body)

            // 4. Streaming chunked GZIP for file > 64 KB
            val conn = (URL("http://127.0.0.1:$port/large.txt").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Accept-Encoding", "gzip")
                connectTimeout = 5000
                readTimeout = 5000
            }
            assertEquals(200, conn.responseCode)
            assertEquals("gzip", conn.getHeaderField("Content-Encoding"))
            assertEquals("chunked", conn.getHeaderField("Transfer-Encoding"))
            val decoded = GZIPInputStream(conn.inputStream).use { it.readBytes().toString(Charsets.UTF_8) }
            assertEquals(largeText, decoded)
            conn.disconnect()
        } finally {
            engine.shutdownAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun headerInjectionSanitizedAndDemoHtmlEscapesXss() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(context, db.serverDao(), db.trafficLogDao())
        val demoDir = repo.provisionDemoFolder("xss_test", "Demo", "web.local")
        val demoHtml = File(demoDir, "index.html").readText()
        assertFalse(demoHtml.contains("ul.innerHTML"))
        val demoPy = File(demoDir, "hello.py").readText()
        assertTrue(demoPy.contains("html.escape"))

        val dir = newDir(context, "py_hdr")
        File(dir, "inj.py").writeText(
            """
            def handle(req):
                return ("ok", 200, {"X-Safe": "a\r\nX-Injected: pwned"})
            """.trimIndent()
        )
        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "srv_inj",
            name = "Inj",
            folderUri = dir.absolutePath,
            folderDisplayName = "py_hdr",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            pythonEnabled = true,
            isEnabled = true
        )
        val engine = HttpServerEngine(context, CertificateManager(context), TrafficMonitor(), {})
        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(150)
            val resp = rawHttp(port, "GET /inj.py HTTP/1.1\r\nHost: localhost:$port\r\nConnection: close\r\n\r\n")
            assertEquals(200, resp.statusCode)
            assertFalse("CRLF header injection must be blocked", resp.headers.containsKey("x-injected"))
        } finally {
            engine.shutdownAll()
            db.close()
            dir.deleteRecursively()
            demoDir.deleteRecursively()
        }
    }

    @Test
    fun sseEndpointStreamsConnectedAndDataUpdatedEvents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = newDir(context, "sse")
        File(dir, "index.html").writeText("<h1>SSE</h1>")
        val port = ServerSocket(0).use { it.localPort }
        val broker = SseEventBroker()
        val srv = ServerInstance(
            id = "srv_sse",
            name = "SSE",
            folderUri = dir.absolutePath,
            folderDisplayName = "sse",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            backendApiEnabled = true,
            isEnabled = true
        )
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {},
            sseEventBroker = broker
        )
        val exec = Executors.newSingleThreadExecutor()
        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(150)

            val received = mutableListOf<String>()
            val sock = Socket("127.0.0.1", port).apply { soTimeout = 4_000 }
            val future = exec.submit {
                sock.getOutputStream().write(
                    "GET /_api/events HTTP/1.1\r\nHost: localhost:$port\r\nAccept: text/event-stream\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII)
                )
                sock.getOutputStream().flush()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                while (received.size < 20) {
                    val line = reader.readLine() ?: break
                    received.add(line)
                    if (line.contains("note_1")) break
                }
            }

            Thread.sleep(250)
            broker.publish(dir.absolutePath, "data_updated", """{"collection":"notes","key":"note_1"}""")
            future.get(4, TimeUnit.SECONDS)
            sock.close()

            val joined = received.joinToString("\n")
            assertTrue(joined.contains("text/event-stream"))
            assertTrue(joined.contains("event: connected"))
            assertTrue(joined.contains("event: data_updated"))
            assertTrue(joined.contains("note_1"))
        } finally {
            exec.shutdownNow()
            engine.shutdownAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun mdnsBuildsValidIpv6AaaaResponseAndCsrSupportsMultipleSans() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mdns = MdnsAdvertiser(context)
        val pkt = mdns.buildMdnsAAAARecordResponse(
            transactionId = 0x1234,
            hostname = "app.local",
            ipv6 = "fe80::1",
            includeQuestion = false
        )
        assertTrue(pkt.size > 28)
        // Check ANCOUNT == 1
        assertEquals(0, pkt[6].toInt())
        assertEquals(1, pkt[7].toInt())
        // Last 16 bytes match fe80::1
        assertEquals(0xFE.toByte(), pkt[pkt.size - 16])
        assertEquals(0x80.toByte(), pkt[pkt.size - 15])
        assertEquals(0x01.toByte(), pkt[pkt.size - 1])

        // Multi-SAN CSR check
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        val csr = X509SelfSignedGenerator.generateEcP256Pkcs10CsrDer(
            kp,
            "app1.duckdns.org",
            listOf("app1.duckdns.org", "app2.duckdns.org")
        )
        val csrStr = String(csr, Charsets.ISO_8859_1)
        assertTrue(csrStr.contains("app1.duckdns.org"))
        assertTrue(csrStr.contains("app2.duckdns.org"))
    }

    @Test
    fun roomMigration6To7AddsSecurityColumnsWithDefaults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "mig_6_7_${System.nanoTime()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `servers` (
                                `id` TEXT NOT NULL PRIMARY KEY,
                                `name` TEXT NOT NULL,
                                `folderUri` TEXT NOT NULL,
                                `folderDisplayName` TEXT NOT NULL,
                                `folderSourceType` TEXT NOT NULL,
                                `port` INTEGER NOT NULL,
                                `hostnames` TEXT NOT NULL,
                                `sslEnabled` INTEGER NOT NULL,
                                `sslMode` TEXT NOT NULL,
                                `sslKeystorePath` TEXT,
                                `sslKeystorePassword` TEXT NOT NULL,
                                `sslSubjectCn` TEXT,
                                `sslFingerprintSha256` TEXT,
                                `sslExpiresAt` INTEGER,
                                `autoIndex` INTEGER NOT NULL,
                                `directoryListing` INTEGER NOT NULL,
                                `corsEnabled` INTEGER NOT NULL,
                                `mdnsEnabled` INTEGER NOT NULL,
                                `backendApiEnabled` INTEGER NOT NULL,
                                `pythonEnabled` INTEGER NOT NULL,
                                `babyFeedApiEnabled` INTEGER NOT NULL,
                                `spaFallback` INTEGER NOT NULL,
                                `httpRedirectHttps` INTEGER NOT NULL,
                                `autoStartOnBoot` INTEGER NOT NULL,
                                `isEnabled` INTEGER NOT NULL,
                                `createdAt` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO servers VALUES (
                                'legacy1', 'Legacy', '/tmp/site', 'site', 'LOCAL_DIR', 8080, 'web.local',
                                0, 'NONE', NULL, 'localhost123', NULL, NULL, NULL,
                                1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 1, 1000
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        AppDatabase.MIGRATION_6_7.migrate(db)
                    }
                })
                .build()
        )
        helper.writableDatabase.use { db ->
            AppDatabase.MIGRATION_6_7.migrate(db)
            db.query("SELECT id, corsAllowedOrigins, requireAuthForDataApi, basicAuthUsername, allowedClientIps FROM servers WHERE id='legacy1'")
                .use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("legacy1", c.getString(0))
                    assertEquals("", c.getString(1))
                    assertEquals(0, c.getInt(2))
                    assertEquals("", c.getString(3))
                    assertEquals("", c.getString(4))
                }
        }
        context.deleteDatabase(dbName)
    }

    @Test
    fun pythonScriptEngineUsesExtractedLexerAndAllLanguagesHaveSecurityStrings() {
        val py = PythonScriptEngine()
        val req = PythonRequestContext(
            method = "GET",
            path = "/hello.py?x=7",
            rawQuery = "x=7",
            queryParams = mapOf("x" to "7"),
            headers = emptyMap(),
            body = "",
            host = "localhost",
            port = 8080,
            clientIp = "127.0.0.1"
        )
        val okRes = py.execute("def handle(req):\n    return {'v': int(req['query']['x']) * 6}", req)
        assertEquals(200, okRes.statusCode)
        assertEquals(42, JSONObject(okRes.bodyBytes.toString(Charsets.UTF_8)).getInt("v"))

        val errRes = py.execute("def handle(req):\n    return @@@", req)
        assertEquals(500, errRes.statusCode)

        for (lang in AppLanguage.entries) {
            val s = AppStringsRegistry.forLanguage(lang)
            assertTrue(s.edSecurityTitle.isNotBlank())
            assertTrue(s.edOptRequireAuthData.isNotBlank())
            assertTrue(s.edCorsOriginsLabel.isNotBlank())
            assertTrue(s.edBasicAuthUserLabel.isNotBlank())
            assertTrue(s.edAllowedIpsLabel.isNotBlank())
        }
    }
}

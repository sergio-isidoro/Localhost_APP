package com.example

import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.ServerRepository
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import com.example.security.AcmeDuckDnsManager
import com.example.security.AcmePublicCertState
import com.example.security.AutoRenewalOutcome
import com.example.security.CertificateManager
import com.example.security.X509SelfSignedGenerator
import com.example.server.BabyFeedApiHandler
import com.example.server.FolderSource
import com.example.server.HttpServerEngine
import com.example.server.LocalBackendHandler
import com.example.server.MdnsAdvertiser
import com.example.server.NetworkUtils
import com.example.server.ResolvedResource
import com.example.server.TrafficMonitor
import com.example.data.model.TrafficLog
import com.example.data.settings.AppThemePalette
import com.example.data.settings.SettingsRepository
import com.example.data.settings.ThemeMode
import com.example.data.settings.UiDensity
import com.example.service.AcmeRenewalNotifier
import com.example.service.NotificationContentFormatter
import com.example.ui.components.QrCodeEncoder
import com.example.ui.theme.resolveIsDarkTheme
import org.robolectric.Shadows
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayInputStream as StreamByteArrayInputStream
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import android.content.Intent
import android.util.Base64
import com.example.server.WebPushManager
import com.example.service.BackgroundProtectionHelper
import com.example.service.FileServerForegroundService
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerAndSslTest {

    @Test
    fun selfSignedGeneratorProducesValidX509WithSans() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val bundle = X509SelfSignedGenerator.generate(
            commonName = "web.local",
            dnsNames = listOf("web.local", "www.web.local", "api.web.local"),
            ipAddresses = listOf("127.0.0.1")
        )
        val meta = certManager.extractMetadata(bundle.certificate)
        assertEquals("web.local", meta.subjectCn)
        assertTrue(meta.sanDnsNames.contains("web.local"))
        assertTrue(meta.sanDnsNames.contains("www.web.local"))
        assertTrue(meta.sanDnsNames.contains("api.web.local"))
        assertTrue(meta.sanIpAddresses.contains("127.0.0.1"))
        assertTrue(meta.isSelfSigned)

        val stdHttp = ServerInstance(name = "Web", folderUri = "", folderDisplayName = "site", port = 80, hostnames = listOf("web.local"), sslEnabled = false)
        assertEquals("http://web.local", stdHttp.urlForHost("web.local"))
        val stdHttps = ServerInstance(name = "Web", folderUri = "", folderDisplayName = "site", port = 443, hostnames = listOf("web.local"), sslEnabled = true, sslMode = SslMode.SELF_SIGNED)
        assertEquals("https://web.local", stdHttps.urlForHost("web.local"))
    }

    @Test
    fun multiVirtualHostHttpsSniAndTrafficMonitorWorkEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {}
        )

        val dirA = File(context.cacheDir, "site_a").apply { mkdirs() }
        File(dirA, "index.html").writeText("<h1>Portal Web Site</h1>")

        val dirB = File(context.cacheDir, "site_b").apply { mkdirs() }
        File(dirB, "index.html").writeText("<h1>Loja Local Site</h1>")

        val freePort = ServerSocket(0).use { it.localPort }

        val certA = certManager.generateSelfSignedForServer(
            serverId = "srvA",
            commonName = "web.local",
            hostnames = listOf("web.local", "www.web.local"),
            ipAddresses = listOf("127.0.0.1")
        )
        val certB = certManager.generateSelfSignedForServer(
            serverId = "srvB",
            commonName = "loja.local",
            hostnames = listOf("loja.local"),
            ipAddresses = listOf("127.0.0.1")
        )

        val srvA = ServerInstance(
            id = "srvA",
            name = "Portal Web",
            folderUri = dirA.absolutePath,
            folderDisplayName = "site_a",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("web.local", "www.web.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = certA.keystorePath,
            sslKeystorePassword = certA.password,
            isEnabled = true
        )
        val srvB = ServerInstance(
            id = "srvB",
            name = "Loja",
            folderUri = dirB.absolutePath,
            folderDisplayName = "site_b",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("loja.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = certB.keystorePath,
            sslKeystorePassword = certB.password,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(srvA, srvB))
            Thread.sleep(250)

            val resA = engine.sendRealTestRequest(srvA, "web.local", "/")
            assertTrue("Expected 200 OK for web.local, got ${resA.statusCode} (${resA.errorMessage})", resA.success)
            assertEquals(200, resA.statusCode)
            assertTrue(resA.bodyPreview.contains("Portal Web Site"))
            assertTrue(resA.peerCertCn?.contains("web.local") == true)

            val resB = engine.sendRealTestRequest(srvB, "loja.local", "/")
            assertTrue("Expected 200 OK for loja.local, got ${resB.statusCode} (${resB.errorMessage})", resB.success)
            assertEquals(200, resB.statusCode)
            assertTrue(resB.bodyPreview.contains("Loja Local Site"))
            assertTrue(resB.peerCertCn?.contains("loja.local") == true)

            assertTrue(trafficMonitor.liveLogs.value.size >= 2)
        } finally {
            engine.shutdownAll()
        }
    }

    @Test
    fun backendAuthAndDataStorageEndpointsWorkEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(
            context = context,
            serverDao = db.serverDao(),
            trafficLogDao = db.trafficLogDao(),
            backendDao = db.serverBackendDao()
        )
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val backendHandler = LocalBackendHandler(repo)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            backendHandler = backendHandler
        )

        val dir = File(context.cacheDir, "site_api").apply { mkdirs() }
        File(dir, "index.html").writeText("<h1>API App</h1>")
        val freePort = ServerSocket(0).use { it.localPort }

        val server = ServerInstance(
            id = "srvApi",
            name = "Portal Web API",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_api",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            backendApiEnabled = true,
            isEnabled = true
        )
        runBlocking { repo.saveServer(server) }

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            // 1. Register user
            val (regCode, regBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/register",
                method = "POST",
                jsonBody = """{"username":"maria","displayName":"Maria Silva","password":"secret123"}"""
            )
            assertEquals(201, regCode)
            val regJson = JSONObject(regBody)
            assertTrue(regJson.getBoolean("ok"))
            val token = regJson.getString("token")
            assertTrue(token.length >= 16)

            // 2. Login with wrong password fails
            val (badCode, _) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/login",
                method = "POST",
                jsonBody = """{"username":"maria","password":"wrong"}"""
            )
            assertEquals(401, badCode)

            // 3. Login with valid password succeeds
            val (loginCode, loginBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/login",
                method = "POST",
                jsonBody = """{"username":"maria","password":"secret123"}"""
            )
            assertEquals(200, loginCode)
            val sessionToken = JSONObject(loginBody).getString("token")

            // 4. Verify /_api/auth/me with Bearer token
            val (meCode, meBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/me",
                method = "GET",
                bearerToken = sessionToken
            )
            assertEquals(200, meCode)
            assertEquals("maria", JSONObject(meBody).getJSONObject("user").getString("username"))

            // 5. Save JSON record into notes collection
            val (postCode, postBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/data/notes",
                method = "POST",
                jsonBody = """{"key":"feed_1","title":"Biberão","ml":150}""",
                bearerToken = sessionToken
            )
            assertEquals(201, postCode)
            assertEquals("feed_1", JSONObject(postBody).getJSONObject("item").getString("key"))

            // 6. Read notes collection back
            val (getCode, getBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/data/notes",
                method = "GET"
            )
            assertEquals(200, getCode)
            val listJson = JSONObject(getBody)
            assertEquals(1, listJson.getInt("count"))
            assertEquals("maria", listJson.getJSONArray("items").getJSONObject(0).getString("owner"))

            // 7. Delete record
            val (delCode, _) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/data/notes/feed_1",
                method = "DELETE"
            )
            assertEquals(200, delCode)

            // 8. Logout invalidates token
            val (logoutCode, _) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/logout",
                method = "POST",
                bearerToken = sessionToken
            )
            assertEquals(200, logoutCode)
            val (meAfterCode, _) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/me",
                method = "GET",
                bearerToken = sessionToken
            )
            assertEquals(401, meAfterCode)
            assertFalse(meAfterCode == 200)
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun pythonScriptsInHostedFolderWorkEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = ServerRepository(
            context = context,
            serverDao = db.serverDao(),
            trafficLogDao = db.trafficLogDao(),
            backendDao = db.serverBackendDao()
        )
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val backendHandler = LocalBackendHandler(repo)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            backendHandler = backendHandler
        )

        val dir = File(context.cacheDir, "site_python").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "helpers.py").writeText(
            """
            def greet(name):
                return f"Ola, {name}!"
            """.trimIndent()
        )
        File(dir, "index.py").writeText(
            """
            import json
            import helpers

            def handle(req):
                who = req["query"].get("name", "Mundo")
                return {
                    "ok": True,
                    "greeting": helpers.greet(who),
                    "method": req["method"],
                    "path": req["path"]
                }
            """.trimIndent()
        )
        File(dir, "hello.py").writeText(
            """
            def handle(req):
                if req["method"] == "POST":
                    data = req["json"] or {}
                    saved = db.save("py_notes", data.get("key", "k1"), data)
                    return ({"saved": True, "key": saved["key"]}, 201)
                items = db.list("py_notes")
                return {"items": items, "count": len(items)}
            """.trimIndent()
        )
        File(dir, "cgi.py").writeText(
            """
            print("Content-Type: text/html; charset=utf-8")
            print("X-Py-Header: active")
            print("")
            print("<h1>CGI Python OK</h1>")
            """.trimIndent()
        )
        File(dir, "broken.py").writeText(
            """
            def handle(req):
                raise ValueError("falha intencional")
            """.trimIndent()
        )

        val freePort = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srvPy",
            name = "Python Site",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_python",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            autoIndex = true,
            backendApiEnabled = true,
            pythonEnabled = true,
            isEnabled = true
        )
        runBlocking { repo.saveServer(server) }

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            // 1. Auto-index index.py with local module import & query params
            val (idxCode, idxBody) = httpCall(
                url = "http://127.0.0.1:$freePort/?name=LocalHost",
                method = "GET"
            )
            assertEquals("Expected 200 for index.py, got $idxCode: $idxBody", 200, idxCode)
            val idxJson = JSONObject(idxBody)
            assertTrue(idxJson.getBoolean("ok"))
            assertEquals("Ola, LocalHost!", idxJson.getString("greeting"))
            assertEquals("GET", idxJson.getString("method"))

            // 2. POST JSON to hello.py persisting to Room via db bridge
            val (postCode, postBody) = httpCall(
                url = "http://127.0.0.1:$freePort/hello.py",
                method = "POST",
                jsonBody = """{"key":"item_1","title":"Python + Room"}"""
            )
            assertEquals("Expected 201 for POST /hello.py, got $postCode: $postBody", 201, postCode)
            assertEquals("item_1", JSONObject(postBody).getString("key"))

            // 3. GET hello.py reading back from Room
            val (getCode, getBody) = httpCall(
                url = "http://127.0.0.1:$freePort/hello.py",
                method = "GET"
            )
            assertEquals(200, getCode)
            val getJson = JSONObject(getBody)
            assertEquals(1, getJson.getInt("count"))

            // 4. CGI-style print() headers & HTML body
            val (cgiCode, cgiBody) = httpCall(
                url = "http://127.0.0.1:$freePort/cgi.py",
                method = "GET"
            )
            assertEquals(200, cgiCode)
            assertTrue(cgiBody.contains("<h1>CGI Python OK</h1>"))

            // 5. ?raw=1 returns raw source code instead of executing
            val (rawCode, rawBody) = httpCall(
                url = "http://127.0.0.1:$freePort/cgi.py?raw=1",
                method = "GET"
            )
            assertEquals(200, rawCode)
            assertTrue(rawBody.contains("print(\"Content-Type:"))

            // 6. Python exception returns HTTP 500 safely
            val (errCode, errBody) = httpCall(
                url = "http://127.0.0.1:$freePort/broken.py",
                method = "GET"
            )
            assertEquals(500, errCode)
            assertTrue(errBody.contains("falha intencional"))
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun localCaEndpointAndTrustedCertificateChainWorkEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {}
        )

        val dir = File(context.cacheDir, "site_ca").apply { mkdirs() }
        File(dir, "index.html").writeText("<h1>HTTPS Trusted</h1>")

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }
        val detectedIps = NetworkUtils.getLocalIpv4Addresses()
        val testIps = (listOf("127.0.0.1", "192.168.1.42") + detectedIps).distinct()

        val certRes = certManager.generateSelfSignedForServer(
            serverId = "srvBabyHttps",
            commonName = "babycare.local",
            hostnames = listOf("babycare.local"),
            ipAddresses = testIps
        )

        val httpServer = ServerInstance(
            id = "srvBabyHttp",
            name = "Baby Feed HTTP",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_ca",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("babycare.local", "localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            isEnabled = true
        )
        val httpsServer = ServerInstance(
            id = "srvBabyHttps",
            name = "Baby Feed HTTPS",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_ca",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("babycare.local", "localhost"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = certRes.keystorePath,
            sslKeystorePassword = certRes.password,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(httpServer, httpsServer))
            Thread.sleep(250)

            // 1. GET /ca.crt on HTTP returns PEM with CA:TRUE and required headers, without private key
            val caResp = fullHttpCall("http://127.0.0.1:$httpPort/ca.crt", "GET")
            assertEquals(200, caResp.code)
            assertTrue(caResp.contentType.contains("application/x-x509-ca-cert"))
            assertTrue(caResp.contentDisposition.contains("attachment"))
            assertTrue(caResp.contentDisposition.contains("localhost-ca.crt"))
            assertTrue(caResp.body.contains("BEGIN CERTIFICATE"))
            assertFalse(caResp.body.contains("PRIVATE KEY"))

            val cf = CertificateFactory.getInstance("X.509")
            val downloadedCaCert = cf.generateCertificate(
                ByteArrayInputStream(caResp.body.toByteArray(Charsets.UTF_8))
            ) as X509Certificate

            assertEquals("LocalHost local CA", certManager.extractMetadata(downloadedCaCert).subjectCn)
            assertTrue("Expected basicConstraints >= 0 (CA:TRUE), was ${downloadedCaCert.basicConstraints}", downloadedCaCert.basicConstraints >= 0)
            // keyUsage[5] = keyCertSign, keyUsage[6] = cRLSign, keyUsage[0] = digitalSignature
            assertTrue(downloadedCaCert.keyUsage[0])
            assertTrue(downloadedCaCert.keyUsage[5])
            assertTrue(downloadedCaCert.keyUsage[6])

            // 2. HTTPS handshake validates cleanly against ONLY downloadedCaCert in TrustManager + PKIX CertPathValidator
            val trustKs = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("localhost_ca", downloadedCaCert)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(trustKs)
            }
            val trustedSslContext = SSLContext.getInstance("TLS").apply {
                init(null, tmf.trustManagers, null)
            }

            val conn = (URL("https://127.0.0.1:$httpsPort/").openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = trustedSslContext.socketFactory
                setHostnameVerifier { _, _ -> true }
                connectTimeout = 4000
                readTimeout = 4000
            }
            assertEquals(200, conn.responseCode)
            val peerChain = conn.serverCertificates.map { it as X509Certificate }
            assertEquals("TLS server must send [leaf, ca] chain", 2, peerChain.size)
            val leafCert = peerChain[0]
            val sentCaCert = peerChain[1]
            assertEquals(downloadedCaCert.serialNumber, sentCaCert.serialNumber)
            conn.disconnect()

            // Verify PKIX certificate chain validation (equivalent to openssl verify -CAfile ca.crt)
            val certPath = cf.generateCertPath(listOf(leafCert))
            val pkixParams = PKIXParameters(setOf(TrustAnchor(downloadedCaCert, null))).apply {
                isRevocationEnabled = false
                date = Date()
            }
            CertPathValidator.getInstance("PKIX").validate(certPath, pkixParams)

            // Verify leaf constraints, SANs & 397-day limit
            assertEquals(-1, leafCert.basicConstraints)
            val validityDays = (leafCert.notAfter.time - leafCert.notBefore.time) / 86_400_000.0
            assertTrue("Leaf validity ($validityDays days) must be <= 398 days for iOS", validityDays <= 398.0 && validityDays >= 395.0)
            val leafMeta = certManager.extractMetadata(leafCert)
            assertTrue(leafMeta.sanDnsNames.contains("babycare.local"))
            assertTrue(leafMeta.sanDnsNames.contains("localhost"))
            assertTrue(leafMeta.sanIpAddresses.contains("127.0.0.1"))
            assertTrue(leafMeta.sanIpAddresses.contains("192.168.1.42"))
            detectedIps.forEach { ip ->
                assertTrue("Expected device IP $ip in SAN", leafMeta.sanIpAddresses.contains(ip))
            }

            // 3. Static HTML still works on HTTPS and /ca.crt also works on HTTPS
            val httpsCaResp = fullHttpCall(
                url = "https://127.0.0.1:$httpsPort/ca.crt",
                method = "GET",
                sslContext = trustedSslContext
            )
            assertEquals(200, httpsCaResp.code)
            assertEquals(caResp.body, httpsCaResp.body)

            // 4. Local CA persists without regenerating; leaf auto-renews if new device IP appears
            val caBefore = certManager.getOrCreateLocalCa().certificate.serialNumber
            val noRenew = certManager.ensureValidServerCertificate(httpsServer, testIps)
            assertNull("Should not renew when IPs match and validity > 30d", noRenew)

            val renewedForNewIp = certManager.ensureValidServerCertificate(httpsServer, testIps + "10.0.0.88")
            assertNotNull("Should auto-renew leaf when device IP changes", renewedForNewIp)
            assertTrue(renewedForNewIp!!.metadata.sanIpAddresses.contains("10.0.0.88"))
            assertEquals("Local CA must NEVER regenerate on leaf renewal", caBefore, certManager.getOrCreateLocalCa().certificate.serialNumber)
        } finally {
            engine.shutdownAll()
        }
    }

    @Test
    fun babyFeedApiProtocolWorksAcrossHttpAndHttps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        lateinit var engine: HttpServerEngine
        val babyFeedHandler = BabyFeedApiHandler(
            database = db,
            activeServersProvider = { engine.getActiveInstances() }
        )
        engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = babyFeedHandler
        )

        val dir = File(context.cacheDir, "site_babyfeed").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "index.html").writeText("<html><body>Baby Feed App</body></html>")

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }

        val httpsCert = certManager.generateSelfSignedForServer(
            serverId = "bfHttps",
            commonName = "babycare.local",
            hostnames = listOf("babycare.local"),
            ipAddresses = listOf("127.0.0.1")
        )

        val httpSrv = ServerInstance(
            id = "bfHttp",
            name = "Baby Feed HTTP",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_babyfeed",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("babycare.local", "localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val httpsSrv = ServerInstance(
            id = "bfHttps",
            name = "Baby Feed HTTPS",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_babyfeed",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("babycare.local", "localhost"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = httpsCert.keystorePath,
            sslKeystorePassword = httpsCert.password,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        val caCert = certManager.getOrCreateLocalCa().certificate
        val trustKs = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("ca", caCert)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustKs) }
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }

        try {
            engine.syncActiveServers(listOf(httpSrv, httpsSrv))
            Thread.sleep(250)

            // 1. GET /api/ping and /bebe/api/ping return https port serving same folder
            val ping = fullHttpCall("http://127.0.0.1:$httpPort/api/ping", "GET")
            assertEquals(200, ping.code)
            assertEquals("no-store", ping.cacheControl)
            val pingJson = JSONObject(ping.body)
            assertTrue(pingJson.getBoolean("ok"))
            assertTrue(pingJson.getBoolean("accounts"))
            assertEquals(httpsPort, pingJson.getInt("https"))

            val prefixedPing = fullHttpCall("http://127.0.0.1:$httpPort/bebe/api/ping", "GET")
            assertEquals(200, prefixedPing.code)
            assertEquals(httpsPort, JSONObject(prefixedPing.body).getInt("https"))

            // 2. POST /api/register {"user":"Familia","password":"segredo1"} -> 200, "user":"familia"
            val reg = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/register",
                method = "POST",
                jsonBody = """{"user":"Familia","password":"segredo1"}"""
            )
            assertEquals(200, reg.code)
            val regJson = JSONObject(reg.body)
            assertTrue(regJson.getBoolean("ok"))
            assertEquals("familia", regJson.getString("user"))
            val token = regJson.getString("token")
            assertFalse(token.contains("="))

            // 3. Repeat register -> 409 name_taken; invalid user -> 400 bad_name; bad password -> 400 bad_password
            val dup = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/register",
                method = "POST",
                jsonBody = """{"user":"familia","password":"segredo1"}"""
            )
            assertEquals(409, dup.code)
            assertEquals("name_taken", JSONObject(dup.body).getString("error"))

            val badName = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/register",
                method = "POST",
                jsonBody = """{"user":"a","password":"segredo1"}"""
            )
            assertEquals(400, badName.code)
            assertEquals("bad_name", JSONObject(badName.body).getString("error"))

            val badPass = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/register",
                method = "POST",
                jsonBody = """{"user":"outro","password":"123"}"""
            )
            assertEquals(400, badPass.code)
            assertEquals("bad_password", JSONObject(badPass.body).getString("error"))

            // 4. GET /api/data with token -> rev 0, data null
            val getEmpty = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/data",
                method = "GET",
                bearerToken = token
            )
            assertEquals(200, getEmpty.code)
            val emptyJson = JSONObject(getEmpty.body)
            assertTrue(emptyJson.getBoolean("ok"))
            assertEquals(0, emptyJson.getInt("rev"))
            assertTrue(emptyJson.isNull("data"))

            // 5. PUT /api/data {"rev":0,"data":{"x":1}} -> rev 1
            val put1 = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/data",
                method = "PUT",
                jsonBody = """{"rev":0,"data":{"x":1}}""",
                bearerToken = token
            )
            assertEquals(200, put1.code)
            assertEquals(1, JSONObject(put1.body).getInt("rev"))

            // 6. PUT {"rev":0,"data":{"x":2}} -> 409 stale
            val stalePut = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/data",
                method = "PUT",
                jsonBody = """{"rev":0,"data":{"x":2}}""",
                bearerToken = token
            )
            assertEquals(409, stalePut.code)
            assertEquals("stale", JSONObject(stalePut.body).getString("error"))

            // 7. Same token works on HTTPS port -> GET /api/data returns rev 1, data {"x":1}
            val getHttps = fullHttpCall(
                url = "https://127.0.0.1:$httpsPort/api/data",
                method = "GET",
                bearerToken = token,
                sslContext = sslContext
            )
            assertEquals(200, getHttps.code)
            val httpsDataJson = JSONObject(getHttps.body)
            assertEquals(1, httpsDataJson.getInt("rev"))
            assertEquals(1, httpsDataJson.getJSONObject("data").getInt("x"))

            // 8. POST /api/logout -> subsequent GET /api/data returns 401 no_session on both ports
            val logout = fullHttpCall(
                url = "https://127.0.0.1:$httpsPort/api/logout",
                method = "POST",
                bearerToken = token,
                sslContext = sslContext
            )
            assertEquals(200, logout.code)

            val afterLogout = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/data",
                method = "GET",
                bearerToken = token
            )
            assertEquals(401, afterLogout.code)
            assertEquals("no_session", JSONObject(afterLogout.body).getString("error"))

            // 9. Unknown /api/unknown route -> 404 not_found, static index.html still works
            val unknown = fullHttpCall("http://127.0.0.1:$httpPort/api/unknown", "GET")
            assertEquals(404, unknown.code)
            assertEquals("not_found", JSONObject(unknown.body).getString("error"))

            val staticHtml = fullHttpCall("http://127.0.0.1:$httpPort/", "GET")
            assertEquals(200, staticHtml.code)
            assertTrue(staticHtml.body.contains("Baby Feed App"))
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun babyFeedApiRateLimitBlocksOnNinthFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val handler = BabyFeedApiHandler(database = db)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = handler
        )

        val dir = File(context.cacheDir, "site_bf_ratelimit").apply { mkdirs() }
        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "bfRate",
            name = "Rate Test",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_bf_ratelimit",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(200)

            val reg = fullHttpCall(
                url = "http://127.0.0.1:$port/api/register",
                method = "POST",
                jsonBody = """{"user":"teste.user","password":"password123"}"""
            )
            assertEquals(200, reg.code)

            // 8 failed login attempts return 401 wrong_login
            repeat(8) { attempt ->
                val fail = fullHttpCall(
                    url = "http://127.0.0.1:$port/api/login",
                    method = "POST",
                    jsonBody = """{"user":"teste.user","password":"wrong_$attempt"}"""
                )
                assertEquals("Attempt ${attempt + 1} should return 401", 401, fail.code)
                assertEquals("wrong_login", JSONObject(fail.body).getString("error"))
            }

            // 9th consecutive failure triggers 429 too_many_attempts
            val locked = fullHttpCall(
                url = "http://127.0.0.1:$port/api/login",
                method = "POST",
                jsonBody = """{"user":"teste.user","password":"wrong_9"}"""
            )
            assertEquals(429, locked.code)
            assertEquals("too_many_attempts", JSONObject(locked.body).getString("error"))
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun roomMigration3To4PreservesDataAndAddsBabyFeedTables() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_3_4.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory()
        val v3Db = helper.create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `servers` (
                                `id` TEXT NOT NULL,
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
                                `isEnabled` INTEGER NOT NULL,
                                `autoIndex` INTEGER NOT NULL,
                                `corsEnabled` INTEGER NOT NULL,
                                `backendApiEnabled` INTEGER NOT NULL DEFAULT 1,
                                `pythonEnabled` INTEGER NOT NULL DEFAULT 1,
                                `createdAt` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO servers (id, name, folderUri, folderDisplayName, folderSourceType, port, hostnames, sslEnabled, sslMode, sslKeystorePassword, isEnabled, autoIndex, corsEnabled, backendApiEnabled, pythonEnabled, createdAt)
                            VALUES ('legacy1', 'Legacy Site', '/tmp/site', 'site', 'LOCAL_DIR', 8080, '["web.local"]', 0, 'NONE', 'pass', 1, 1, 1, 1, 1, 12345)
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val writable = v3Db.writableDatabase
        AppDatabase.MIGRATION_3_4.migrate(writable)

        writable.query("SELECT id, babyFeedApiEnabled FROM servers WHERE id = 'legacy1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("legacy1", c.getString(0))
            assertEquals(1, c.getInt(1))
        }
        writable.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('babyfeed_users','babyfeed_sessions','babyfeed_data')").use { c ->
            assertEquals(3, c.count)
        }
        v3Db.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun mdnsMultiQuestionCompressedQueryAndResponseWorkCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mdns = MdnsAdvertiser(context)

        // Build an mDNS query packet with 2 questions (like iPhone Safari sends):
        // Q1: babycare.local AAAA (28) QU=true
        // Q2: compressed pointer to babycare.local A (1) QU=false
        val pkt = ByteArrayOutputStream().apply {
            // Header: txId=0x1234, flags=0x0000, QDCOUNT=2
            write(byteArrayOf(0x12, 0x34, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
            // Offset 12: "babycare" "local" \0
            write(8); write("babycare".toByteArray(Charsets.US_ASCII))
            write(5); write("local".toByteArray(Charsets.US_ASCII))
            write(0)
            // QTYPE=AAAA (28), QCLASS=IN|QU (0x8001)
            write(byteArrayOf(0x00, 0x1C, 0x80.toByte(), 0x01))
            // Q2: pointer to offset 12 (0xC0 0x0C), QTYPE=A (1), QCLASS=IN (1)
            write(byteArrayOf(0xC0.toByte(), 0x0C, 0x00, 0x01, 0x00, 0x01))
        }.toByteArray()

        val parsed = mdns.parseMdnsQuery(pkt)
        assertNotNull(parsed)
        assertEquals(0x1234, parsed!!.transactionId)
        assertEquals(2, parsed.questions.size)
        assertEquals("babycare.local", parsed.questions[0].name)
        assertEquals(28, parsed.questions[0].qType)
        assertTrue(parsed.questions[0].unicastResponse)
        assertEquals("babycare.local", parsed.questions[1].name)
        assertEquals(1, parsed.questions[1].qType)
        assertFalse(parsed.questions[1].unicastResponse)

        val resp = mdns.buildMdnsARecordResponse(
            transactionId = 0x1234,
            hostname = "babycare.local",
            ipv4 = "192.168.1.50",
            includeQuestion = true
        )
        // Verify transactionId and response flag (0x8400), QD=1, AN=1, and last 4 bytes = 192.168.1.50
        assertEquals(0x12, resp[0].toInt() and 0xFF)
        assertEquals(0x34, resp[1].toInt() and 0xFF)
        assertEquals(0x84, resp[2].toInt() and 0xFF)
        assertEquals(1, resp[5].toInt() and 0xFF)
        assertEquals(1, resp[7].toInt() and 0xFF)
        assertEquals(192, resp[resp.size - 4].toInt() and 0xFF)
        assertEquals(168, resp[resp.size - 3].toInt() and 0xFF)
        assertEquals(1, resp[resp.size - 2].toInt() and 0xFF)
        assertEquals(50, resp[resp.size - 1].toInt() and 0xFF)
    }

    @Test
    fun loggedInSettingsPutPatchAndChunkedBabyFeedPutWork() {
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
        val trafficMonitor = TrafficMonitor()
        val backendHandler = LocalBackendHandler(repo)
        val babyFeedHandler = BabyFeedApiHandler(database = db)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            backendHandler = backendHandler,
            babyFeedApiHandler = babyFeedHandler
        )

        val dir = File(context.cacheDir, "site_settings_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val freePort = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srvSettings",
            name = "Settings Site",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_settings_test",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            backendApiEnabled = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        runBlocking { repo.saveServer(server) }

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            // 1. Register user via /_api/auth/register
            val (regCode, regBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/auth/register",
                method = "POST",
                jsonBody = """{"username":"joao","password":"secret12"}"""
            )
            assertEquals(201, regCode)
            val apiToken = JSONObject(regBody).getString("token")

            // 2. PUT /_api/data/settings without key suffix saves under logged-in username
            val (putSettingsCode, putSettingsBody) = httpCall(
                url = "http://127.0.0.1:$freePort/_api/data/settings",
                method = "PUT",
                jsonBody = """{"theme":"dark","unit":"ml"}""",
                bearerToken = apiToken
            )
            assertEquals(200, putSettingsCode)
            val putItem = JSONObject(putSettingsBody).getJSONObject("item")
            assertEquals("joao", putItem.getString("key"))
            assertEquals("joao", putItem.getString("owner"))

            // 3. PATCH /_api/data/settings merges fields without losing existing ones
            val patchJsonBody = """{"reminders":true}"""
            val patchBody = java.net.Socket("127.0.0.1", freePort).use { sock ->
                val rawReq = buildString {
                    append("PATCH /_api/data/settings HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:$freePort\r\n")
                    append("Authorization: Bearer $apiToken\r\n")
                    append("Content-Type: application/json; charset=utf-8\r\n")
                    append("Content-Length: ${patchJsonBody.toByteArray(Charsets.UTF_8).size}\r\n")
                    append("Connection: close\r\n\r\n")
                    append(patchJsonBody)
                }
                sock.getOutputStream().write(rawReq.toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue("Expected 200 OK for PATCH, got: $rawResp", rawResp.startsWith("HTTP/1.1 200"))
                rawResp.substringAfter("\r\n\r\n")
            }
            val mergedData = JSONObject(patchBody).getJSONObject("item").getJSONObject("data")
            assertEquals("dark", mergedData.getString("theme"))
            assertEquals("ml", mergedData.getString("unit"))
            assertTrue(mergedData.getBoolean("reminders"))

            // 4. OPTIONS preflight echoes custom Access-Control-Request-Headers
            java.net.Socket("127.0.0.1", freePort).use { sock ->
                val rawReq = buildString {
                    append("OPTIONS /api/data HTTP/1.1\r\n")
                    append("Host: web.local:$freePort\r\n")
                    append("Origin: http://web.local:8080\r\n")
                    append("Access-Control-Request-Method: PUT\r\n")
                    append("Access-Control-Request-Headers: Authorization, Content-Type, X-Client-Version\r\n")
                    append("Connection: close\r\n\r\n")
                }
                sock.getOutputStream().write(rawReq.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(rawResp.startsWith("HTTP/1.1 204"))
                assertTrue(rawResp.contains("X-Client-Version"))
            }

            // 5. Baby Feed register + chunked PUT /api/data
            val (bfRegCode, bfRegBody) = httpCall(
                url = "http://127.0.0.1:$freePort/api/register",
                method = "POST",
                jsonBody = """{"user":"ana.silva","password":"password123"}"""
            )
            assertEquals(200, bfRegCode)
            val bfToken = JSONObject(bfRegBody).getString("token")

            val payload = """{"rev":0,"data":{"settings":{"theme":"night","keepAwake":true},"logs":[1,2]}}"""
            val hexLen = payload.toByteArray(Charsets.UTF_8).size.toString(16)
            java.net.Socket("127.0.0.1", freePort).use { sock ->
                val chunkedReq = buildString {
                    append("PUT /api/data HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:$freePort\r\n")
                    append("Authorization: Bearer $bfToken\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Transfer-Encoding: chunked\r\n")
                    append("Connection: close\r\n\r\n")
                    append("$hexLen\r\n$payload\r\n0\r\n\r\n")
                }
                sock.getOutputStream().write(chunkedReq.toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue("Expected 200 OK for chunked PUT /api/data, got: $rawResp", rawResp.startsWith("HTTP/1.1 200"))
                val jsonPart = rawResp.substringAfter("\r\n\r\n")
                assertEquals(1, JSONObject(jsonPart).getInt("rev"))
            }

            val dataFile = File(
                File(File(File(dir, "localhost-data"), "babycare"), "data"),
                "${com.example.server.SiteDataStorage.babyFeedDataFileHash("ana.silva")}.json"
            )
            assertTrue("Expected data file in localhost-data/babycare/data", dataFile.exists())
            val savedObj = JSONObject(dataFile.readText(Charsets.UTF_8))
            assertEquals(1, savedObj.getInt("rev"))
            assertTrue(savedObj.getJSONObject("data").toString().contains("keepAwake"))
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    private data class FullHttpResponse(
        val code: Int,
        val body: String,
        val contentType: String,
        val contentDisposition: String,
        val cacheControl: String
    )

    private fun fullHttpCall(
        url: String,
        method: String,
        jsonBody: String? = null,
        bearerToken: String? = null,
        sslContext: SSLContext? = null
    ): FullHttpResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection && sslContext != null) {
                sslSocketFactory = sslContext.socketFactory
                setHostnameVerifier { _, _ -> true }
            }
            requestMethod = method
            connectTimeout = 6000
            readTimeout = 6000
            if (bearerToken != null) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.readText().orEmpty()
        val resp = FullHttpResponse(
            code = code,
            body = body,
            contentType = conn.getHeaderField("Content-Type").orEmpty(),
            contentDisposition = conn.getHeaderField("Content-Disposition").orEmpty(),
            cacheControl = conn.getHeaderField("Cache-Control").orEmpty()
        )
        conn.disconnect()
        return resp
    }

    private fun httpCall(
        url: String,
        method: String,
        jsonBody: String? = null,
        bearerToken: String? = null
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 4000
            readTimeout = 4000
            if (bearerToken != null) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to body
    }

    private data class RawHttpMessage(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    private fun readSingleHttpMessage(input: BufferedInputStream): RawHttpMessage {
        val headerBuf = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b == -1) break
            headerBuf.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val headerText = headerBuf.toString(Charsets.ISO_8859_1.name())
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        val statusCode = lines.first().split(" ")[1].toInt()
        val headers = linkedMapOf<String, String>()
        lines.drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (statusCode == 304 || statusCode == 204 || contentLength <= 0) {
            ByteArray(0)
        } else {
            val buf = ByteArray(contentLength)
            var off = 0
            while (off < contentLength) {
                val r = input.read(buf, off, contentLength - off)
                if (r <= 0) break
                off += r
            }
            buf
        }
        return RawHttpMessage(statusCode, headers, body)
    }

    @Test
    fun http11KeepAliveEtag304AndGzipWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {}
        )

        val dir = File(context.cacheDir, "site_perf_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val jsContent = "console.log('LocalHost Keep-Alive & Gzip Test');\n".repeat(24)
        File(dir, "app.js").writeText(jsContent)

        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "srvPerf",
            name = "Perf Site",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_perf_test",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(200)

            java.net.Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 4000
                val out = sock.getOutputStream()
                val inp = BufferedInputStream(sock.getInputStream())

                // 1. Keep-Alive GET with Accept-Encoding: gzip
                val req1 = "GET /app.js HTTP/1.1\r\nHost: localhost:$port\r\nAccept-Encoding: gzip\r\nConnection: keep-alive\r\n\r\n"
                out.write(req1.toByteArray(Charsets.US_ASCII))
                out.flush()
                val res1 = readSingleHttpMessage(inp)
                assertEquals(200, res1.statusCode)
                assertEquals("keep-alive", res1.headers["connection"])
                assertEquals("gzip", res1.headers["content-encoding"])
                val etag = res1.headers["etag"]
                val lastMod = res1.headers["last-modified"]
                assertNotNull(etag)
                assertNotNull(lastMod)
                val gunzipped = GZIPInputStream(ByteArrayInputStream(res1.body)).bufferedReader().readText()
                assertEquals(jsContent, gunzipped)

                // 2. Same persistent socket: If-None-Match -> 304 Not Modified
                val req2 = "GET /app.js HTTP/1.1\r\nHost: localhost:$port\r\nIf-None-Match: $etag\r\nConnection: keep-alive\r\n\r\n"
                out.write(req2.toByteArray(Charsets.US_ASCII))
                out.flush()
                val res2 = readSingleHttpMessage(inp)
                assertEquals(304, res2.statusCode)
                assertEquals(0, res2.body.size)

                // 3. Same persistent socket: If-Modified-Since -> 304 Not Modified
                val req3 = "GET /app.js HTTP/1.1\r\nHost: localhost:$port\r\nIf-Modified-Since: $lastMod\r\nConnection: close\r\n\r\n"
                out.write(req3.toByteArray(Charsets.US_ASCII))
                out.flush()
                val res3 = readSingleHttpMessage(inp)
                assertEquals(304, res3.statusCode)
            }
        } finally {
            engine.shutdownAll()
        }
    }

    @Test
    fun spaFallbackAndHttpRedirectToHttpsWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        lateinit var engine: HttpServerEngine
        val babyFeedHandler = BabyFeedApiHandler(
            database = db,
            activeServersProvider = { engine.getActiveInstances() }
        )
        engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = babyFeedHandler
        )

        val dir = File(context.cacheDir, "site_spa_redir").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "index.html").writeText("<html><body>SPA Shell</body></html>")

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }
        val certRes = certManager.generateSelfSignedForServer(
            serverId = "spaHttps",
            commonName = "web.local",
            hostnames = listOf("web.local", "localhost"),
            ipAddresses = listOf("127.0.0.1")
        )

        val httpSrvRedirect = ServerInstance(
            id = "spaHttp",
            name = "SPA HTTP",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_spa_redir",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            spaFallback = true,
            httpRedirectHttps = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val httpsSrv = ServerInstance(
            id = "spaHttps",
            name = "SPA HTTPS",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_spa_redir",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = certRes.keystorePath,
            sslKeystorePassword = certRes.password,
            spaFallback = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(httpSrvRedirect, httpsSrv))
            Thread.sleep(250)

            // 1. /ca.crt stays accessible over HTTP even when redirect is enabled
            val caResp = fullHttpCall("http://127.0.0.1:$httpPort/ca.crt", "GET")
            assertEquals(200, caResp.code)

            // 2. /api/ping stays accessible over HTTP even when redirect is enabled
            val pingResp = fullHttpCall("http://127.0.0.1:$httpPort/api/ping", "GET")
            assertEquals(200, pingResp.code)

            // 3. Regular GET redirects 302 to HTTPS
            val redirConn = (URL("http://127.0.0.1:$httpPort/dashboard/settings").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
            }
            assertEquals(302, redirConn.responseCode)
            val location = redirConn.getHeaderField("Location").orEmpty()
            assertEquals("https://127.0.0.1:$httpsPort/dashboard/settings", location)
            redirConn.disconnect()

            // 4. With redirect off and spaFallback on: extensionless path serves index.html, missing .js returns 404
            engine.syncActiveServers(listOf(httpSrvRedirect.copy(httpRedirectHttps = false), httpsSrv))
            Thread.sleep(200)

            val spaRoute = fullHttpCall("http://127.0.0.1:$httpPort/app/feedings/42", "GET")
            assertEquals(200, spaRoute.code)
            assertTrue(spaRoute.body.contains("SPA Shell"))

            val missingAsset = fullHttpCall("http://127.0.0.1:$httpPort/assets/missing.js", "GET")
            assertEquals(404, missingAsset.code)

            val missingApi = fullHttpCall("http://127.0.0.1:$httpPort/api/does-not-exist", "GET")
            assertEquals(404, missingApi.code)
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun roomMigration4To5BackupExportImportAndBabyFeedManagementWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_4_5.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory()
        val v4Db = helper.create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `servers` (
                                `id` TEXT NOT NULL,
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
                                `isEnabled` INTEGER NOT NULL,
                                `autoIndex` INTEGER NOT NULL,
                                `corsEnabled` INTEGER NOT NULL,
                                `backendApiEnabled` INTEGER NOT NULL DEFAULT 1,
                                `pythonEnabled` INTEGER NOT NULL DEFAULT 1,
                                `babyFeedApiEnabled` INTEGER NOT NULL DEFAULT 1,
                                `createdAt` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO servers (id, name, folderUri, folderDisplayName, folderSourceType, port, hostnames, sslEnabled, sslMode, sslKeystorePassword, isEnabled, autoIndex, corsEnabled, backendApiEnabled, pythonEnabled, babyFeedApiEnabled, createdAt)
                            VALUES ('srv4', 'V4 Site', '/tmp/v4', 'v4', 'LOCAL_DIR', 8080, '["web.local"]', 0, 'NONE', 'pass', 1, 1, 1, 1, 1, 1, 99999)
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val writable = v4Db.writableDatabase
        AppDatabase.MIGRATION_4_5.migrate(writable)
        writable.query("SELECT id, spaFallback, httpRedirectHttps, autoStartOnBoot FROM servers WHERE id = 'srv4'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("srv4", c.getString(0))
            assertEquals(0, c.getInt(1))
            assertEquals(0, c.getInt(2))
            assertEquals(0, c.getInt(3))
        }
        v4Db.close()
        context.deleteDatabase(dbName)

        // Test repository /api account creation, password reset, JSON edit, and backup export/import
        val db1 = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val db2 = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val repo1 = ServerRepository(context, db1.serverDao(), db1.trafficLogDao(), db1.serverBackendDao(), db1.babyFeedDao())
        val repo2 = ServerRepository(context, db2.serverDao(), db2.trafficLogDao(), db2.serverBackendDao(), db2.babyFeedDao())

        try {
            val srv = ServerInstance(
                id = "srv_backup_1",
                name = "Portal Backup",
                folderUri = context.cacheDir.absolutePath,
                folderDisplayName = "cache",
                folderSourceType = FolderSourceType.LOCAL_DIR,
                port = 8080,
                hostnames = listOf("web.local")
            )
            runBlocking {
                repo1.saveServer(srv)
                repo1.createOrRegisterUser(srv.id, "maria", "pass1234", "Maria", "admin").getOrThrow()
                repo1.upsertRecord(srv.id, "settings", "maria", """{"theme":"dark"}""", "maria")
                val createdBf = repo1.createOrUpdateBabyFeedUser("familia.web", "inicial123", overwriteIfExists = false)
                assertTrue(createdBf.isSuccess)
                // Reset password
                val resetBf = repo1.createOrUpdateBabyFeedUser("familia.web", "novasenha99", overwriteIfExists = true)
                assertTrue(resetBf.isSuccess)
                val updatedBfData = repo1.updateBabyFeedData("familia.web", """{"feeds":[1,2,3],"theme":"light"}""")
                assertTrue(updatedBfData.isSuccess)
                assertEquals(1, updatedBfData.getOrThrow().rev)
            }

            val exportedJson = runBlocking { repo1.exportBackupJson() }

            // Destination DB has a different server ID but same name
            val targetSrv = srv.copy(id = "srv_backup_target")
            val summary = runBlocking {
                repo2.saveServer(targetSrv)
                repo2.importBackupJson(exportedJson).getOrThrow()
            }
            assertEquals(1, summary.hostedUsersImported)
            assertEquals(1, summary.hostedRecordsImported)
            assertEquals(1, summary.babyFeedUsersImported)
            assertEquals(1, summary.babyFeedDataImported)

            val restoredRecord = runBlocking { repo2.getRecord(targetSrv.id, "settings", "maria") }
            assertNotNull(restoredRecord)
            assertTrue(restoredRecord!!.payloadJson.contains("dark"))

            // Verify reset password hash in restored DB works against /api/login
            val handler = BabyFeedApiHandler(database = db2)
            val engine = HttpServerEngine(context, CertificateManager(context), TrafficMonitor(), {}, babyFeedApiHandler = handler)
            val port = ServerSocket(0).use { it.localPort }
            try {
                engine.syncActiveServers(listOf(targetSrv.copy(port = port, isEnabled = true)))
                Thread.sleep(200)
                val (loginCode, loginBody) = httpCall(
                    url = "http://127.0.0.1:$port/api/login",
                    method = "POST",
                    jsonBody = """{"user":"familia.web","password":"novasenha99"}"""
                )
                assertEquals(200, loginCode)
                assertTrue(JSONObject(loginBody).getBoolean("ok"))
            } finally {
                engine.shutdownAll()
            }
        } finally {
            db1.close()
            db2.close()
        }
    }

    @Test
    fun qrCodeEncoderGeneratesValidMatrixWithFinderPatterns() {
        val qr = QrCodeEncoder.encode("http://192.168.1.42:8080/ca.crt")
        assertTrue("QR size must be >= 21, was ${qr.size}", qr.size >= 21)
        assertEquals(qr.size * qr.size, qr.modules.size)
        // Top-left 7x7 finder corners & center
        assertTrue(qr.get(0, 0))
        assertTrue(qr.get(6, 0))
        assertTrue(qr.get(0, 6))
        assertTrue(qr.get(3, 3))
        assertFalse(qr.get(1, 1))
        // Top-right & bottom-left finder centers
        assertTrue(qr.get(qr.size - 4, 3))
        assertTrue(qr.get(3, qr.size - 4))
        // Mandatory dark module at (8, size - 8)
        assertTrue(qr.get(8, qr.size - 8))
    }

    @Test
    fun httpEdgeCasesSuffixRangeUnknownSizeOversizedBodyAndPrefixedPingWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()

        val dir = File(context.cacheDir, "site_edge_cases").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "sample.txt").writeText("ABCDEFGHIJKL") // 12 bytes
        val unknownPayload = "UNKNOWN_SIZE_STREAM_PAYLOAD".toByteArray(Charsets.UTF_8)

        val customFolderSource = object : FolderSource(context) {
            override fun resolve(server: ServerInstance, rawRequestPath: String): ResolvedResource {
                if (rawRequestPath.substringBefore('?') == "/stream-unknown.bin") {
                    return ResolvedResource.FileResource(
                        name = "stream-unknown.bin",
                        mimeType = "application/octet-stream",
                        sizeBytes = -1L,
                        lastModified = 0L,
                        openStream = { StreamByteArrayInputStream(unknownPayload) }
                    )
                }
                return super.resolve(server, rawRequestPath)
            }
        }

        lateinit var engine: HttpServerEngine
        val babyFeedHandler = BabyFeedApiHandler(
            database = db,
            activeServersProvider = { engine.getActiveInstances() }
        )
        engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = babyFeedHandler,
            folderSource = customFolderSource
        )

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }
        val certRes = certManager.generateSelfSignedForServer(
            serverId = "edgeHttps",
            commonName = "web.local",
            hostnames = listOf("web.local", "localhost"),
            ipAddresses = listOf("127.0.0.1")
        )

        val httpSrv = ServerInstance(
            id = "edgeHttp",
            name = "Edge HTTP",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_edge_cases",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            httpRedirectHttps = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val httpsSrv = ServerInstance(
            id = "edgeHttps",
            name = "Edge HTTPS",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_edge_cases",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = certRes.keystorePath,
            sslKeystorePassword = certRes.password,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(httpSrv, httpsSrv))
            Thread.sleep(250)

            // 1. Prefixed /bebe/api/ping must stay 200 OK even with httpRedirectHttps = true
            val prefixedPing = fullHttpCall("http://127.0.0.1:$httpPort/bebe/api/ping", "GET")
            assertEquals(200, prefixedPing.code)
            assertEquals(httpsPort, JSONObject(prefixedPing.body).getInt("https"))

            // Turn off redirect for static range / stream / framing checks
            engine.syncActiveServers(listOf(httpSrv.copy(httpRedirectHttps = false), httpsSrv))
            Thread.sleep(200)

            // 2. Suffix Range: bytes=-5 returns "HIJKL" (bytes 7-11/12)
            java.net.Socket("127.0.0.1", httpPort).use { sock ->
                sock.soTimeout = 4000
                val req = "GET /sample.txt HTTP/1.1\r\nHost: localhost:$httpPort\r\nRange: bytes=-5\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue("Expected 206 Partial Content, got: $rawResp", rawResp.startsWith("HTTP/1.1 206"))
                assertTrue(rawResp.contains("Content-Range: bytes 7-11/12"))
                assertEquals("HIJKL", rawResp.substringAfter("\r\n\r\n"))
            }

            // 3. Unknown totalSize (-1L) omits Content-Length and closes socket via Connection: close
            java.net.Socket("127.0.0.1", httpPort).use { sock ->
                sock.soTimeout = 3000
                val req = "GET /stream-unknown.bin HTTP/1.1\r\nHost: localhost:$httpPort\r\nConnection: keep-alive\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                val headersPart = rawResp.substringBefore("\r\n\r\n")
                val bodyPart = rawResp.substringAfter("\r\n\r\n")
                assertTrue(headersPart.startsWith("HTTP/1.1 200 OK"))
                assertFalse("Unknown size must omit Content-Length", headersPart.contains("Content-Length:", ignoreCase = true))
                assertTrue("Unknown size must send Connection: close", headersPart.contains("Connection: close", ignoreCase = true))
                assertEquals("UNKNOWN_SIZE_STREAM_PAYLOAD", bodyPart)
            }

            // 4. Oversized Content-Length (> 2 MB) forces Connection: close (does not reuse socket)
            java.net.Socket("127.0.0.1", httpPort).use { sock ->
                sock.soTimeout = 3000
                val oversizedBody = "a".repeat(32)
                val req = "POST /api/unknown HTTP/1.1\r\nHost: localhost:$httpPort\r\nContent-Length: 5000000\r\nConnection: keep-alive\r\n\r\n$oversizedBody"
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.shutdownOutput()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                val headersPart = rawResp.substringBefore("\r\n\r\n")
                assertTrue("Oversized request must close connection", headersPart.contains("Connection: close", ignoreCase = true))
            }
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun trafficMonitorConcurrentLoggingAndMdnsInterfaceRefreshAreSafe() {
        // 1. Verify TrafficMonitor retains all concurrent log entries without lost updates
        val monitor = TrafficMonitor()
        val threads = 8
        val perThread = 25
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        for (t in 0 until threads) {
            pool.submit {
                try {
                    for (i in 0 until perThread) {
                        monitor.recordRequest(
                            TrafficLog(
                                serverId = "srv1",
                                serverName = "S1",
                                method = "GET",
                                host = "web.local",
                                path = "/item/$t/$i",
                                statusCode = 200,
                                bytesSent = 100L,
                                durationMs = 2L,
                                clientIp = "127.0.0.1",
                                isHttps = false
                            )
                        )
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertEquals(threads * perThread, monitor.liveLogs.value.size)

        // 2. Verify MdnsAdvertiser keeps joined interfaces when repeat joinGroup throws EADDRINUSE
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mdns = MdnsAdvertiser(context)
        val joinedMap = mutableMapOf<String, String>()
        val activeNames = mutableSetOf<String>()
        val leftNames = mutableListOf<String>()

        // First join succeeds
        val first = mdns.reconcileJoinedInterfaces(
            currentlyJoined = joinedMap,
            allInterfaces = listOf("wlan0", "eth0"),
            isUsable = { true },
            ifaceName = { it },
            joinAction = { iface ->
                if (!activeNames.add(iface)) throw SocketException("Address already in use")
            },
            leaveAction = { iface ->
                activeNames.remove(iface)
                leftNames.add(iface)
            },
            fallbackJoin = {}
        )
        assertEquals(setOf("wlan0", "eth0"), first.toSet())

        // Second refresh 30s later: joinAction throws EADDRINUSE for already-joined wlan0; eth0 went down
        val second = mdns.reconcileJoinedInterfaces(
            currentlyJoined = joinedMap,
            allInterfaces = listOf("wlan0"),
            isUsable = { true },
            ifaceName = { it },
            joinAction = { iface ->
                if (!activeNames.add(iface)) throw SocketException("Address already in use")
            },
            leaveAction = { iface ->
                activeNames.remove(iface)
                leftNames.add(iface)
            },
            fallbackJoin = {}
        )
        assertEquals(listOf("wlan0"), second)
        assertEquals(listOf("eth0"), leftNames)
    }

    @Test
    fun networkUtilsRankingAndDirectoryListingEncodingForSafariWork() {
        // 1. NetworkUtils ranks wlan0 site-local LAN IP above VPN/cellular/link-local
        val ranked = NetworkUtils.rankIpv4Candidates(
            listOf(
                NetworkUtils.Ipv4Candidate("tun0", "10.8.0.2", isSiteLocal = true, isLinkLocal = false),
                NetworkUtils.Ipv4Candidate("rmnet_data0", "100.64.12.5", isSiteLocal = false, isLinkLocal = false),
                NetworkUtils.Ipv4Candidate("eth0", "169.254.1.9", isSiteLocal = false, isLinkLocal = true),
                NetworkUtils.Ipv4Candidate("ap0", "192.168.43.1", isSiteLocal = true, isLinkLocal = false),
                NetworkUtils.Ipv4Candidate("wlan0", "192.168.1.55", isSiteLocal = true, isLinkLocal = false)
            )
        )
        assertEquals(listOf("192.168.1.55", "192.168.43.1", "169.254.1.9"), ranked)

        // 2. Directory listing encodes spaces and '#' so Safari links open cleanly
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {}
        )

        val dir = File(context.cacheDir, "site_safari_listing").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "foto ferias #1.txt").writeText("OK_SAFARI_LINK")

        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "srvSafariList",
            name = "Safari <Test>",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_safari_listing",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost", "web.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            autoIndex = false,
            directoryListing = true,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(200)

            val listResp = fullHttpCall("http://127.0.0.1:$port/", "GET")
            assertEquals(200, listResp.code)
            assertTrue(listResp.body.contains("href=\"/foto%20ferias%20%231.txt\""))
            assertTrue(listResp.body.contains("Safari &lt;Test&gt;"))

            val fileResp = fullHttpCall("http://127.0.0.1:$port/foto%20ferias%20%231.txt", "GET")
            assertEquals(200, fileResp.code)
            assertEquals("OK_SAFARI_LINK", fileResp.body)
        } finally {
            engine.shutdownAll()
        }
    }

    @Test
    fun settingsRepositoryPersistsSanitizesAndResetsCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("localhost_app_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val repo = SettingsRepository(context)
        assertEquals(ThemeMode.DARK, repo.current.themeMode)
        assertEquals(AppThemePalette.OBSIDIAN_EMERALD, repo.current.themePalette)
        assertTrue(repo.current.maxBackgroundPerformance)
        assertTrue(repo.current.showLinksInNotification)
        assertTrue(repo.current.showLinksOnLockScreen)
        assertTrue(repo.current.showStatsInNotification)
        assertTrue(repo.current.aggressiveKeepAliveAlarm)
        assertEquals(20, repo.current.keepAliveWatchdogSeconds)

        repo.update {
            it.copy(
                themeMode = ThemeMode.LIGHT,
                themePalette = AppThemePalette.NORDIC_COBALT,
                uiDensity = UiDensity.COMPACT,
                dynamicColors = true,
                maxBackgroundPerformance = false,
                keepAliveWatchdogSeconds = 77, // invalid -> sanitized to 20
                socketTimeoutSeconds = 999, // clamped to 120
                maxLiveLogs = 10, // clamped to 50
                showLinksInNotification = false,
                showStatsInNotification = false,
                aggressiveKeepAliveAlarm = false,
                gzipEnabled = false,
                httpKeepAliveEnabled = false
            )
        }

        // Reload fresh instance from SharedPreferences
        val reloaded = SettingsRepository(context)
        assertEquals(ThemeMode.LIGHT, reloaded.current.themeMode)
        assertEquals(AppThemePalette.NORDIC_COBALT, reloaded.current.themePalette)
        assertEquals(UiDensity.COMPACT, reloaded.current.uiDensity)
        assertTrue(reloaded.current.dynamicColors)
        assertFalse(reloaded.current.maxBackgroundPerformance)
        assertEquals(20, reloaded.current.keepAliveWatchdogSeconds)
        assertEquals(120, reloaded.current.socketTimeoutSeconds)
        assertEquals(50, reloaded.current.maxLiveLogs)
        assertFalse(reloaded.current.showLinksInNotification)
        assertFalse(reloaded.current.showStatsInNotification)
        assertFalse(reloaded.current.aggressiveKeepAliveAlarm)
        assertFalse(reloaded.current.gzipEnabled)
        assertFalse(reloaded.current.httpKeepAliveEnabled)

        // Test 10s aggressive watchdog interval persists cleanly
        reloaded.update { it.copy(keepAliveWatchdogSeconds = 10) }
        assertEquals(10, SettingsRepository(context).current.keepAliveWatchdogSeconds)

        reloaded.resetToDefaults()
        assertEquals(ThemeMode.DARK, reloaded.current.themeMode)
        assertEquals(AppThemePalette.OBSIDIAN_EMERALD, reloaded.current.themePalette)
        assertEquals(250, reloaded.current.maxLiveLogs)
        assertEquals(20, reloaded.current.keepAliveWatchdogSeconds)
        assertTrue(reloaded.current.showLinksInNotification)
        assertTrue(reloaded.current.showStatsInNotification)
        assertTrue(reloaded.current.aggressiveKeepAliveAlarm)
    }

    @Test
    fun themeResolutionAndNotificationFormatterWorkForMinimizedAndExpandedStates() {
        assertTrue(resolveIsDarkTheme(ThemeMode.DARK, systemIsDark = false))
        assertFalse(resolveIsDarkTheme(ThemeMode.LIGHT, systemIsDark = true))
        assertTrue(resolveIsDarkTheme(ThemeMode.SYSTEM, systemIsDark = true))
        assertFalse(resolveIsDarkTheme(ThemeMode.SYSTEM, systemIsDark = false))
        assertEquals(5, AppThemePalette.entries.size)

        val httpSrv = ServerInstance(
            id = "s1",
            name = "HTTP 8080",
            folderUri = "/tmp",
            folderDisplayName = "site",
            port = 8080,
            hostnames = listOf("web.local"),
            sslEnabled = false,
            mdnsEnabled = true,
            isEnabled = true
        )
        val httpsSrv = ServerInstance(
            id = "s2",
            name = "HTTPS 8443",
            folderUri = "/tmp",
            folderDisplayName = "site",
            port = 8443,
            hostnames = listOf("web.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            mdnsEnabled = true,
            isEnabled = true
        )

        val withLinksAndStats = NotificationContentFormatter.format(
            activeServers = listOf(httpsSrv, httpSrv),
            localIps = listOf("192.168.1.44", "127.0.0.1"),
            showLinks = true,
            maxBackgroundPerformance = true,
            mdnsActive = true,
            bytesPerSec = 153_600L, // 150.0 KB/s
            totalBytesSent = 5_242_880L, // 5.00 MB
            totalRequests = 42L,
            activeConnections = 3,
            requestsPerSec = 4,
            showStats = true
        )
        assertTrue(withLinksAndStats.title.contains("2 online"))
        assertTrue(withLinksAndStats.title.contains("192.168.1.44"))
        assertTrue(withLinksAndStats.subText.contains("150.0 KB/s"))
        assertTrue(withLinksAndStats.subText.contains("5.00 MB"))
        assertTrue(withLinksAndStats.subText.contains("42 req"))
        assertTrue(withLinksAndStats.compactText.contains("150.0 KB/s"))
        assertTrue(withLinksAndStats.compactText.contains("5.00 MB"))
        assertTrue(withLinksAndStats.compactText.contains("http://192.168.1.44:8080"))
        assertTrue(withLinksAndStats.compactText.contains("https://192.168.1.44:8443"))
        assertTrue(withLinksAndStats.compactText.contains("web.local"))
        assertEquals("http://192.168.1.44:8080", withLinksAndStats.primaryCopyUrl)
        assertTrue(withLinksAndStats.expandedText.contains("Throughput: 150.0 KB/s (4 req/s)"))
        assertTrue(withLinksAndStats.expandedText.contains("5.00 MB"))
        assertTrue(withLinksAndStats.expandedText.contains("https://web.local:8443"))
        assertTrue(withLinksAndStats.expandedText.contains("mDNS OK"))

        val hiddenLinksStatsStillVisible = NotificationContentFormatter.format(
            activeServers = listOf(httpSrv),
            localIps = listOf("192.168.1.44"),
            showLinks = false,
            maxBackgroundPerformance = false,
            mdnsActive = false,
            bytesPerSec = 25_600L, // 25.0 KB/s
            totalBytesSent = 512_000L, // 500.0 KB
            totalRequests = 7L,
            showStats = true
        )
        assertFalse(hiddenLinksStatsStillVisible.compactText.contains("http://"))
        assertTrue(hiddenLinksStatsStillVisible.compactText.contains("25.0 KB/s"))
        assertTrue(hiddenLinksStatsStillVisible.compactText.contains("500.0 KB"))
        assertTrue(hiddenLinksStatsStillVisible.compactText.contains("8080"))

        val hiddenStats = NotificationContentFormatter.format(
            activeServers = listOf(httpSrv),
            localIps = listOf("192.168.1.44"),
            showLinks = true,
            maxBackgroundPerformance = true,
            mdnsActive = true,
            bytesPerSec = 10_240L,
            totalBytesSent = 10_240L,
            showStats = false
        )
        assertFalse(hiddenStats.compactText.contains("KB/s"))
        assertTrue(hiddenStats.compactText.contains("http://192.168.1.44:8080"))
    }

    @Test
    fun backgroundProtectionReportInspectsDeviceCapabilitiesAndSystemRisksCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val report = com.example.service.BackgroundProtectionHelper.inspect(context)
        assertEquals(4, report.coreTotal)
        assertTrue(report.coreGranted in 0..report.coreTotal)
        assertFalse(report.isBackgroundRestrictedBySystem)
        assertFalse(report.isPowerSaveModeEnabled)
        assertNull(report.isSystemProcessLimiterEnabled)
        assertFalse(report.hasSystemBlockingRisk)

        val restrictedReport = report.copy(isBackgroundRestrictedBySystem = true)
        assertTrue(restrictedReport.hasSystemBlockingRisk)

        val powerSaveReport = report.copy(isPowerSaveModeEnabled = true)
        assertTrue(powerSaveReport.hasSystemBlockingRisk)

        val limiterReport = report.copy(isSystemProcessLimiterEnabled = true)
        assertTrue(limiterReport.hasSystemBlockingRisk)

        val limiterOffReport = report.copy(isSystemProcessLimiterEnabled = false)
        assertFalse(limiterOffReport.hasSystemBlockingRisk)
    }

    @Test
    fun foregroundServiceAcquiresDualWifiAndWakeLocksAndMdnsRebindIsSafe() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mdns = MdnsAdvertiser(context)
        // Rebind on empty hosts is a clean no-op
        mdns.rebindResponderSocket()
        mdns.ensureResponderAlive(forceRebind = true)
        assertFalse(mdns.status.value.isResponderRunning)
        mdns.shutdown()

        val controller = org.robolectric.Robolectric.buildService(
            com.example.service.FileServerForegroundService::class.java,
            android.content.Intent(context, com.example.service.FileServerForegroundService::class.java).apply {
                action = com.example.service.FileServerForegroundService.ACTION_START_OR_UPDATE
                putExtra(com.example.service.FileServerForegroundService.EXTRA_COUNT, 1)
                putExtra(com.example.service.FileServerForegroundService.EXTRA_PORTS, "8080")
            }
        ).create().startCommand(0, 1)

        val lockStatus = com.example.service.FileServerForegroundService.lockStatus.value
        assertTrue(lockStatus.serviceRunning)
        assertTrue(lockStatus.wakeLockHeld)
        assertTrue(lockStatus.wifiLockHeld)
        assertTrue(lockStatus.multicastLockHeld)
        assertTrue(lockStatus.exactAlarmScheduled)

        controller.destroy()
        assertFalse(com.example.service.FileServerForegroundService.lockStatus.value.serviceRunning)
    }

    @Test
    fun enginePerformanceConfigAndWatchdogListenerRecoveryWork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {}
        )

        val dir = File(context.cacheDir, "site_perf_cfg").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "index.html").writeText("<html><body>" + "A".repeat(2048) + "</body></html>")

        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "srvPerf",
            name = "Perf Server",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_perf_cfg",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            isEnabled = true
        )

        try {
            engine.updatePerformanceConfig(
                HttpServerEngine.EnginePerformanceConfig(
                    lowLatencyTcp = true,
                    gzipEnabled = false,
                    httpKeepAliveEnabled = false,
                    socketTimeoutSeconds = 15
                )
            )
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(200)

            java.net.Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 3000
                val req = "GET /index.html HTTP/1.1\r\nHost: localhost:$port\r\nAccept-Encoding: gzip\r\nConnection: keep-alive\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val rawResp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                val headersPart = rawResp.substringBefore("\r\n\r\n")
                assertTrue(headersPart.startsWith("HTTP/1.1 200 OK"))
                assertFalse("gzipEnabled=false must not encode response", headersPart.contains("Content-Encoding: gzip", ignoreCase = true))
                assertTrue("httpKeepAliveEnabled=false must return Connection: close", headersPart.contains("Connection: close", ignoreCase = true))
            }

            // Watchdog should return false when listener is healthy
            assertFalse(engine.ensureListenersHealthy())
            // Watchdog should recover if expected list contains an unbound/missing instance
            val extraMissing = srv.copy(id = "srvMissing", port = ServerSocket(0).use { it.localPort })
            assertTrue(engine.ensureListenersHealthy(listOf(srv, extraMissing)))
        } finally {
            engine.shutdownAll()
        }
    }

    @Test
    fun babyFeedRecoveryPasswordAndRotationWorkEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val webPushManager = WebPushManager(context, db, trafficMonitor)
        val handler = BabyFeedApiHandler(database = db, webPushManager = webPushManager)
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = handler
        )

        val dir = File(context.cacheDir, "site_bf_recovery").apply {
            deleteRecursively()
            mkdirs()
        }
        val port = ServerSocket(0).use { it.localPort }
        val srv = ServerInstance(
            id = "bfRec",
            name = "Recovery Test",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_bf_recovery",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(200)

            // 1. Register returns XXXX-XXXX-XXXX recovery code
            val reg = fullHttpCall(
                url = "http://127.0.0.1:$port/api/register",
                method = "POST",
                jsonBody = """{"user":"familia.rec","password":"segredo1"}"""
            )
            assertEquals(200, reg.code)
            val regJson = JSONObject(reg.body)
            val tok1 = regJson.getString("token")
            val code1 = regJson.getString("recovery")
            assertTrue("Expected XXXX-XXXX-XXXX, got $code1", Regex("^[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$").matches(code1))

            // 2. Recover using lowercase code without dashes -> resets password, deletes tok1, rotates recovery code
            val codeInput = code1.replace("-", "").lowercase()
            val recResp = fullHttpCall(
                url = "http://127.0.0.1:$port/api/recover",
                method = "POST",
                jsonBody = """{"user":"familia.rec","code":"$codeInput","password":"novaSenha2"}"""
            )
            assertEquals(200, recResp.code)
            val recJson = JSONObject(recResp.body)
            val tok2 = recJson.getString("token")
            val code2 = recJson.getString("recovery")
            assertFalse(tok2 == tok1)
            assertFalse(code2 == code1)

            // Old token invalidated
            val oldTokCheck = fullHttpCall("http://127.0.0.1:$port/api/data", "GET", bearerToken = tok1)
            assertEquals(401, oldTokCheck.code)
            assertEquals("no_session", JSONObject(oldTokCheck.body).getString("error"))

            // Old password invalidated
            val oldPassCheck = fullHttpCall(
                url = "http://127.0.0.1:$port/api/login",
                method = "POST",
                jsonBody = """{"user":"familia.rec","password":"segredo1"}"""
            )
            assertEquals(401, oldPassCheck.code)

            // Old recovery code invalidated
            val oldCodeCheck = fullHttpCall(
                url = "http://127.0.0.1:$port/api/recover",
                method = "POST",
                jsonBody = """{"user":"familia.rec","code":"$code1","password":"outraSenha9"}"""
            )
            assertEquals(401, oldCodeCheck.code)
            assertEquals("wrong_code", JSONObject(oldCodeCheck.body).getString("error"))

            // Login with new password gives tok3
            val loginNew = fullHttpCall(
                url = "http://127.0.0.1:$port/api/login",
                method = "POST",
                jsonBody = """{"user":"familia.rec","password":"novaSenha2"}"""
            )
            assertEquals(200, loginNew.code)
            val tok3 = JSONObject(loginNew.body).getString("token")

            // 3. POST /api/password validates short password and keeps tok2 while dropping tok3
            val badPassResp = fullHttpCall(
                url = "http://127.0.0.1:$port/api/password",
                method = "POST",
                jsonBody = """{"password":"123"}""",
                bearerToken = tok2
            )
            assertEquals(400, badPassResp.code)
            assertEquals("bad_password", JSONObject(badPassResp.body).getString("error"))

            val chPassResp = fullHttpCall(
                url = "http://127.0.0.1:$port/api/password",
                method = "POST",
                jsonBody = """{"password":"senhaFinal3"}""",
                bearerToken = tok2
            )
            assertEquals(200, chPassResp.code)

            assertEquals(200, fullHttpCall("http://127.0.0.1:$port/api/data", "GET", bearerToken = tok2).code)
            assertEquals(401, fullHttpCall("http://127.0.0.1:$port/api/data", "GET", bearerToken = tok3).code)

            // 4. POST /api/recovery rotates code2 -> code3
            val rotResp = fullHttpCall(
                url = "http://127.0.0.1:$port/api/recovery",
                method = "POST",
                bearerToken = tok2
            )
            assertEquals(200, rotResp.code)
            val code3 = JSONObject(rotResp.body).getString("recovery")
            assertFalse(code3 == code2)
            assertTrue(Regex("^[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$").matches(code3))

            // 5. Rate-limit blocks on the 9th failure (2 prior failures already recorded above: oldPassCheck + oldCodeCheck)
            repeat(6) {
                val r = fullHttpCall(
                    url = "http://127.0.0.1:$port/api/recover",
                    method = "POST",
                    jsonBody = """{"user":"familia.rec","code":"AAAA-AAAA-AAAA","password":"senhaQualquer"}"""
                )
                assertEquals(401, r.code)
            }
            val blocked = fullHttpCall(
                url = "http://127.0.0.1:$port/api/recover",
                method = "POST",
                jsonBody = """{"user":"familia.rec","code":"$code3","password":"senhaQualquer"}"""
            )
            assertEquals(429, blocked.code)
            assertEquals("too_many_attempts", JSONObject(blocked.body).getString("error"))
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun roomMigration5To6PreservesRowsAndAddsRecoveryAndPushTables() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_5_6.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory()
        val v5Db = helper.create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `babyfeed_users` (
                                `username` TEXT NOT NULL,
                                `salt` TEXT NOT NULL,
                                `hash` TEXT NOT NULL,
                                `iterations` INTEGER NOT NULL,
                                `created` INTEGER NOT NULL,
                                PRIMARY KEY(`username`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO `babyfeed_users` (`username`, `salt`, `hash`, `iterations`, `created`)
                            VALUES ('pais', 'salt1', 'hash1', 200000, 123456789)
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val writable = v5Db.writableDatabase
        AppDatabase.MIGRATION_5_6.migrate(writable)

        writable.query("SELECT username, recoverySalt, recoveryHash, recoveryIterations FROM babyfeed_users WHERE username = 'pais'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("pais", c.getString(0))
            assertEquals("", c.getString(1))
            assertEquals("", c.getString(2))
            assertEquals(0, c.getInt(3))
        }
        writable.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('babyfeed_push_subs','babyfeed_push_events')").use { c ->
            assertEquals(2, c.count)
        }
        v5Db.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun babyFeedWebPushAssetsEndpointsAndScheduleWorkEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        var currentTimeMs = 1_700_000_000_000L
        var alarmUpdates = 0
        val webPushManager = WebPushManager(
            context = context,
            database = db,
            trafficMonitor = trafficMonitor,
            clock = { currentTimeMs },
            onScheduleUpdated = { alarmUpdates++ }
        )
        lateinit var engine: HttpServerEngine
        val handler = BabyFeedApiHandler(
            database = db,
            activeServersProvider = { engine.getActiveInstances() },
            webPushManager = webPushManager
        )
        engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = handler
        )

        val png1x1Base64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        val dir = File(context.cacheDir, "site_webpush_test").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "index.html").writeText(
            """
            <!doctype html><html><head>
            <link rel="apple-touch-icon" id="app-touch-icon" href="data:image/png;base64,$png1x1Base64">
            </head><body>
            <script type="text/plain" id="sw-source">'use strict';
            self.addEventListener('push', function(e){});
            </script>
            </body></html>
            """.trimIndent()
        )
        val subDir = File(dir, "custom").apply { mkdirs() }
        File(subDir, "sw.js").writeText("// disk-sw\nself.addEventListener('fetch',()=>{});")
        File(subDir, "index.html").writeText("<html><body>No embedded push icon here</body></html>")

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }
        val httpsCert = certManager.generateSelfSignedForServer("wpHttps", "web.local", listOf("localhost"), listOf("127.0.0.1"))
        val httpSrv = ServerInstance(
            id = "wpHttp",
            name = "WP HTTP",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_webpush_test",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            httpRedirectHttps = true, // verify /sw.js and /push-icon.png are NOT redirected!
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val httpsSrv = ServerInstance(
            id = "wpHttps",
            name = "WP HTTPS",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_webpush_test",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("localhost"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = httpsCert.keystorePath,
            sslKeystorePassword = httpsCert.password,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(httpSrv, httpsSrv))
            Thread.sleep(250)

            // 1. Ping includes 87-char VAPID public key under "push"
            val pingResp = fullHttpCall("http://127.0.0.1:$httpPort/api/ping", "GET")
            assertEquals(200, pingResp.code)
            val pingJson = JSONObject(pingResp.body)
            val vapidPub = pingJson.getString("push")
            assertEquals(87, vapidPub.length)
            assertEquals(webPushManager.publicKeyB64, vapidPub)

            // 2. /sw.js and /bebe/sw.js extracted from root index.html even when httpRedirectHttps = true
            val swResp = fullHttpCall("http://127.0.0.1:$httpPort/sw.js", "GET")
            assertEquals(200, swResp.code)
            assertTrue(swResp.contentType.contains("text/javascript"))
            assertEquals("no-cache", swResp.cacheControl)
            assertTrue(swResp.body.startsWith("'use strict';"))

            val subFolderFallbackSw = fullHttpCall("http://127.0.0.1:$httpPort/bebe/sw.js", "GET")
            assertEquals(200, subFolderFallbackSw.code)
            assertTrue(subFolderFallbackSw.body.startsWith("'use strict';"))

            // Real /custom/sw.js overrides HTML extraction
            val diskSw = fullHttpCall("http://127.0.0.1:$httpPort/custom/sw.js", "GET")
            assertEquals(200, diskSw.code)
            assertTrue(diskSw.body.startsWith("// disk-sw"))

            // 3. /push-icon.png extracted as raw PNG bytes, /custom/push-icon.png -> 404
            val iconConn = (URL("http://127.0.0.1:$httpPort/push-icon.png").openConnection() as HttpURLConnection)
            assertEquals(200, iconConn.responseCode)
            assertTrue(iconConn.getHeaderField("Content-Type").orEmpty().contains("image/png"))
            val iconBytes = iconConn.inputStream.readBytes()
            iconConn.disconnect()
            assertEquals(0x89, iconBytes[0].toInt() and 0xFF)
            assertEquals('P'.code, iconBytes[1].toInt() and 0xFF)
            assertEquals('N'.code, iconBytes[2].toInt() and 0xFF)
            assertEquals('G'.code, iconBytes[3].toInt() and 0xFF)

            val missingIcon = fullHttpCall("http://127.0.0.1:$httpPort/custom/push-icon.png", "GET")
            assertEquals(404, missingIcon.code)

            // 4. Register user and test /api/push/subscribe, schedule, unsubscribe
            val reg = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/register",
                method = "POST",
                jsonBody = """{"user":"push.user","password":"segredo1"}"""
            )
            val token = JSONObject(reg.body).getString("token")

            val clientKpg = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }
            val uaRaw = ecPublicToRaw65(clientKpg.generateKeyPair().public as ECPublicKey)
            val p256dhB64 = Base64.encodeToString(uaRaw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val authB64 = Base64.encodeToString(ByteArray(16) { (it + 1).toByte() }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

            // Unauth -> 401
            val unauthSub = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/subscribe",
                method = "POST",
                jsonBody = """{"subscription":{"endpoint":"https://fcm.googleapis.com/fcm/send/abc","keys":{"p256dh":"$p256dhB64","auth":"$authB64"}}}"""
            )
            assertEquals(401, unauthSub.code)

            // Invalid http:// endpoint -> 400 bad_subscription
            val badSub = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/subscribe",
                method = "POST",
                jsonBody = """{"subscription":{"endpoint":"http://insecure.local/push","keys":{"p256dh":"$p256dhB64","auth":"$authB64"}}}""",
                bearerToken = token
            )
            assertEquals(400, badSub.code)
            assertEquals("bad_subscription", JSONObject(badSub.body).getString("error"))

            // Valid subscribe -> 200
            val okSub = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/subscribe",
                method = "POST",
                jsonBody = """{"subscription":{"endpoint":"https://fcm.googleapis.com/fcm/send/ep1","keys":{"p256dh":"$p256dhB64","auth":"$authB64"}}}""",
                bearerToken = token
            )
            assertEquals(200, okSub.code)
            assertEquals(1, webPushManager.getPushSubs(httpSrv, "push.user").size)

            // Invalid events format -> 400 bad_events
            val badEvents = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/schedule",
                method = "POST",
                jsonBody = """{"events":{"evt:1":{"at":123}}}""",
                bearerToken = token
            )
            assertEquals(400, badEvents.code)
            assertEquals("bad_events", JSONObject(badEvents.body).getString("error"))

            // Schedule 14 events + 1 deletion (at:0) -> keeps nearest 12
            val eventsArr = org.json.JSONArray()
            eventsArr.put(JSONObject().put("id", "del:0").put("at", 0).put("title", "Del"))
            for (i in 14 downTo 1) {
                eventsArr.put(
                    JSONObject()
                        .put("id", "evt:$i")
                        .put("at", currentTimeMs + i * 60_000L)
                        .put("title", "Mamada #$i")
                        .put("body", "Hora prevista")
                        .put("silent", i % 2 == 0)
                )
            }
            val schedResp = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/schedule",
                method = "POST",
                jsonBody = JSONObject().put("events", eventsArr).toString(),
                bearerToken = token
            )
            assertEquals(200, schedResp.code)
            assertTrue(alarmUpdates >= 1)
            val savedEvents = webPushManager.getPushEvents(httpSrv, "push.user")
            assertEquals(12, savedEvents.size)
            assertEquals("evt:1", savedEvents.first().id)
            assertEquals("evt:12", savedEvents.last().id)

            // Delete evt:1 via at:null
            val delResp = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/schedule",
                method = "POST",
                jsonBody = """{"events":[{"id":"evt:1","at":null}]}""",
                bearerToken = token
            )
            assertEquals(200, delResp.code)
            assertEquals(11, webPushManager.getPushEvents(httpSrv, "push.user").size)

            // Unsubscribe removes endpoint
            val unsub = fullHttpCall(
                url = "http://127.0.0.1:$httpPort/api/push/unsubscribe",
                method = "POST",
                jsonBody = """{"endpoint":"https://fcm.googleapis.com/fcm/send/ep1"}""",
                bearerToken = token
            )
            assertEquals(200, unsub.code)
            assertEquals(0, webPushManager.getPushSubs(httpSrv, "push.user").size)
        } finally {
            engine.shutdownAll()
            db.close()
        }
    }

    @Test
    fun webPushRfc8291EncryptionAndVapidJwtVerificationSucceed() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val fixedNow = 1_700_000_000_000L
        val manager = WebPushManager(context = context, database = db, clock = { fixedNow })

        try {
            // 1. Verify RFC 8291 aes128gcm round-trip decrypt with UA EC P-256 private key
            val kpg = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }
            val uaKeyPair = kpg.generateKeyPair()
            val uaPublic = uaKeyPair.public as ECPublicKey
            val uaRaw = ecPublicToRaw65(uaPublic)
            val uaPubB64 = Base64.encodeToString(uaRaw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val authSecret = ByteArray(16) { (0xA0 + it).toByte() }
            val authB64 = Base64.encodeToString(authSecret, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

            val payloadText = """{"title":"Baby Feed Care","body":"Hora da mamada","tag":"feed"}"""
            val encrypted = manager.encryptAes128Gcm(
                payload = payloadText.toByteArray(Charsets.UTF_8),
                uaPublicB64 = uaPubB64,
                authB64 = authB64
            )

            // Parse RFC 8291 content coding header
            val salt = encrypted.copyOfRange(0, 16)
            val rs = ((encrypted[16].toInt() and 0xFF) shl 24) or
                ((encrypted[17].toInt() and 0xFF) shl 16) or
                ((encrypted[18].toInt() and 0xFF) shl 8) or
                (encrypted[19].toInt() and 0xFF)
            assertEquals(4096, rs)
            val idlen = encrypted[20].toInt() and 0xFF
            assertEquals(65, idlen)
            val asPublicRaw = encrypted.copyOfRange(21, 86)
            val ciphertext = encrypted.copyOfRange(86, encrypted.size)

            val asX = BigInteger(1, asPublicRaw.copyOfRange(1, 33))
            val asY = BigInteger(1, asPublicRaw.copyOfRange(33, 65))
            val asPubKey = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(asX, asY), uaPublic.params))
            val shared = KeyAgreement.getInstance("ECDH").apply {
                init(uaKeyPair.private)
                doPhase(asPubKey, true)
            }.generateSecret()

            val keyInfo = ByteArrayOutputStream().apply {
                write("WebPush: info".toByteArray(Charsets.UTF_8))
                write(0x00)
                write(uaRaw)
                write(asPublicRaw)
            }.toByteArray()
            val ikm = testHkdfSha256(authSecret, shared, keyInfo, 32)
            val cek = testHkdfSha256(salt, ikm, "Content-Encoding: aes128gcm".toByteArray() + byteArrayOf(0x00), 16)
            val nonce = testHkdfSha256(salt, ikm, "Content-Encoding: nonce".toByteArray() + byteArrayOf(0x00), 12)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
            val decryptedPadded = cipher.doFinal(ciphertext)
            assertEquals(0x02.toByte(), decryptedPadded.last())
            val decryptedText = String(decryptedPadded.copyOfRange(0, decryptedPadded.size - 1), Charsets.UTF_8)
            assertEquals(payloadText, decryptedText)

            // 2. Verify RFC 8292 ES256 VAPID JWT signature with manager.vapidPublicKey
            val header = manager.buildVapidAuthorizationHeader("https://web.push.apple.com/Q/sample")
            assertTrue(header.startsWith("vapid t="))
            val jwt = header.substringAfter("vapid t=").substringBefore(", k=")
            val pubFromHdr = header.substringAfter(", k=")
            assertEquals(manager.publicKeyB64, pubFromHdr)

            val parts = jwt.split('.')
            assertEquals(3, parts.size)
            val jwtHeader = JSONObject(String(Base64.decode(parts[0], Base64.URL_SAFE), Charsets.UTF_8))
            assertEquals("JWT", jwtHeader.getString("typ"))
            assertEquals("ES256", jwtHeader.getString("alg"))
            val jwtClaims = JSONObject(String(Base64.decode(parts[1], Base64.URL_SAFE), Charsets.UTF_8))
            assertEquals("https://web.push.apple.com", jwtClaims.getString("aud"))
            assertEquals("mailto:babycare@example.com", jwtClaims.getString("sub"))
            assertEquals((fixedNow / 1000L) + 12 * 3600L, jwtClaims.getLong("exp"))

            val rawSig = Base64.decode(parts[2], Base64.URL_SAFE)
            assertEquals(64, rawSig.size)
            val derSig = WebPushManager.raw64ToDerEcdsa(rawSig)
            val verifier = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(manager.vapidPublicKey)
                update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            }
            assertTrue("VAPID ES256 signature must verify", verifier.verify(derSig))

            // 3. Stale events older than 1 hour are pruned by processDueEvents()
            db.babyFeedDao().upsertPushEvent(
                com.example.data.model.BabyFeedPushEvent(
                    username = "pais",
                    id = "stale:1",
                    at = fixedNow - 3_600_001L,
                    title = "Old",
                    body = "Stale",
                    silent = 0
                )
            )
            assertEquals(1, manager.processDueEvents())
            assertTrue(db.babyFeedDao().getPushEventsForUser("pais").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun backgroundHardeningIntentsAndFlagsWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Unused app restrictions intent must NOT add FLAG_ACTIVITY_NEW_TASK (fixes Android 11+ toggle)
        val hibernationIntent = BackgroundProtectionHelper.buildManageUnusedAppRestrictionsIntent(context)
        assertEquals(0, hibernationIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)

        // 2. Service expected-active persistence flag
        FileServerForegroundService.setActiveServersExpected(context, true)
        assertTrue(FileServerForegroundService.isActiveServersExpected(context))
        FileServerForegroundService.setActiveServersExpected(context, false)
        assertFalse(FileServerForegroundService.isActiveServersExpected(context))

        // 3. Gateway IP little-endian int formatter
        assertEquals("192.168.1.1", NetworkUtils.formatLittleEndianIpv4(0x0101A8C0))
        assertNull(NetworkUtils.formatLittleEndianIpv4(0))
    }

    @Test
    fun duckDnsValidationTokenSafetyAndPkcs10CsrWorkCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        File(context.filesDir, "acme").deleteRecursively()

        // 1. Domain normalization & regex checks
        assertEquals("babycare-silva", AcmeDuckDnsManager.normalizeDuckDnsDomain("babycare-silva"))
        assertEquals("babycare-silva", AcmeDuckDnsManager.normalizeDuckDnsDomain("  BabyCare-Silva.DuckDNS.Org  "))
        assertEquals("babycare-silva", AcmeDuckDnsManager.normalizeDuckDnsDomain("https://babycare-silva.duckdns.org:8443/app"))
        assertTrue(AcmeDuckDnsManager.isValidDuckDnsSubdomain("a"))
        assertTrue(AcmeDuckDnsManager.isValidDuckDnsSubdomain("babycare-silva"))
        assertTrue(AcmeDuckDnsManager.isValidDuckDnsSubdomain("baby-123"))
        assertFalse(AcmeDuckDnsManager.isValidDuckDnsSubdomain(""))
        assertFalse(AcmeDuckDnsManager.isValidDuckDnsSubdomain("-baby"))
        assertFalse(AcmeDuckDnsManager.isValidDuckDnsSubdomain("baby-"))
        assertFalse(AcmeDuckDnsManager.isValidDuckDnsSubdomain("sub.baby"))
        assertFalse(AcmeDuckDnsManager.isValidDuckDnsSubdomain("baby_silva"))

        // 2. Canonical JWK key order & SHA-256 thumbprint
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val kp = kpg.generateKeyPair()
        val (canonicalJwk, thumbprint) = AcmeDuckDnsManager.computeJwkAndThumbprint(kp.public as ECPublicKey)
        assertTrue(canonicalJwk.startsWith("""{"crv":"P-256","kty":"EC","x":"""))
        assertFalse(canonicalJwk.contains(" "))
        assertEquals(43, thumbprint.length)

        // 3. PKCS#10 DER CSR generation + signature & extension verification
        val fqdn = "babycare-silva.duckdns.org"
        val csrDer = X509SelfSignedGenerator.generateEcP256Pkcs10CsrDer(kp, fqdn)
        assertTrue(csrDer.isNotEmpty())
        assertEquals(0x30, csrDer[0].toInt() and 0xFF) // Outer SEQUENCE
        val csrAscii = String(csrDer, Charsets.US_ASCII)
        assertTrue("CSR must embed DNS FQDN", csrAscii.contains(fqdn))

        // Extract CSRInfo (first element inside outer SEQUENCE) and BIT STRING signature (third element)
        var pos = 1
        pos = readDerLengthPair(csrDer, pos).second // step inside outer SEQUENCE
        val infoStart = pos
        val (infoLen, infoContentStart) = readDerLengthPair(csrDer, pos + 1)
        val infoEnd = infoContentStart + infoLen
        val csrInfoBytes = csrDer.copyOfRange(infoStart, infoEnd)

        pos = infoEnd
        val (algLen, algStart) = readDerLengthPair(csrDer, pos + 1)
        pos = algStart + algLen
        assertEquals(0x03, csrDer[pos].toInt() and 0xFF) // BIT STRING
        val (bitLen, bitStart) = readDerLengthPair(csrDer, pos + 1)
        assertEquals(0, csrDer[bitStart].toInt() and 0xFF) // unusedBits == 0
        val csrSigBytes = csrDer.copyOfRange(bitStart + 1, bitStart + bitLen)

        val csrVerifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(kp.public)
            update(csrInfoBytes)
        }
        assertTrue("PKCS#10 CSR ECDSA signature must verify cleanly", csrVerifier.verify(csrSigBytes))

        // 4. Wrong DuckDNS token ("KO") returns "nome ou token errados" and NEVER leaks secret token
        val secretToken = "deadbeef-secret-duck-token-9988"
        val manager = AcmeDuckDnsManager(
            context = context,
            certificateManager = certManager,
            duckDnsBaseUrl = "https://mock-duck.invalid",
            localIpProvider = { "192.168.1.50" },
            httpTransport = object : AcmeDuckDnsManager.AcmeHttpTransport {
                override fun execute(
                    method: String,
                    url: String,
                    headers: Map<String, String>,
                    body: ByteArray?
                ): AcmeDuckDnsManager.HttpResult {
                    return AcmeDuckDnsManager.HttpResult(200, emptyMap(), "KO")
                }
            }
        )
        manager.saveConfiguration(
            rawSubdomain = "babycare-silva.duckdns.org",
            token = secretToken,
            tosAccepted = true,
            targetServerId = "https_srv"
        ).getOrThrow()
        assertEquals("babycare-silva", manager.state.value.subdomain)
        assertTrue(manager.state.value.hasToken)
        assertFalse(manager.state.value.toString().contains(secretToken))

        val ipUpdateRes = runBlocking { manager.updateDuckDnsIp(force = true) }
        assertTrue(ipUpdateRes.isFailure)
        val errMsg = ipUpdateRes.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected 'nome ou token errados', got: $errMsg", errMsg.contains("nome ou token errados"))
        assertFalse(errMsg.contains(secretToken))
        assertFalse((manager.state.value.lastError ?: "").contains(secretToken))
        assertTrue(AcmeDuckDnsManager.sanitizeErrorMessage("GET https://www.duckdns.org/update?token=$secretToken&ip=1.2.3.4", secretToken).contains("token=***"))
        assertFalse(AcmeDuckDnsManager.sanitizeErrorMessage("Error $secretToken", secretToken).contains(secretToken))
    }

    @Test
    fun acmeDns01FullFlowHotTlsReloadPingAndRedirectWorkEndToEnd() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        File(context.filesDir, "acme").deleteRecursively()

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val trafficMonitor = TrafficMonitor()

        val siteDir = File(context.cacheDir, "acme_baby_site").apply {
            deleteRecursively()
            mkdirs()
        }
        File(siteDir, "index.html").writeText("<html><body><h1>Baby Feed Public HTTPS</h1></body></html>")

        val secretToken = "duckdns-secret-token-xyz-123"
        val caBundle = certManager.getOrCreateLocalCa()

        // Local mock DuckDNS + Let's Encrypt ACME v2 server over real TCP sockets
        val mockServerSocket = ServerSocket(0)
        val mockPort = mockServerSocket.localPort
        val mockBaseUrl = "http://127.0.0.1:$mockPort"

        val txtValueWritten = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val txtClearedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val ipUpdatedTo = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val orderBadNonceRejected = java.util.concurrent.atomic.AtomicBoolean(false)
        val forceAuthInvalid = java.util.concurrent.atomic.AtomicBoolean(false)
        var registeredJwkPub: ECPublicKey? = null
        var nonceSeq = 100
        val challengeToken = "test-dns01-challenge-token-abc"
        var challengeTriggered = false
        var authPollCount = 0
        var orderStatus = "pending"
        var issuedLeafPemChain = ""

        val mockExecutor = Executors.newCachedThreadPool()
        val acceptFuture = mockExecutor.submit {
            while (!mockServerSocket.isClosed) {
                val client = try {
                    mockServerSocket.accept()
                } catch (_: Throwable) {
                    break
                }
                mockExecutor.submit {
                    client.use { sock ->
                        val inp = BufferedInputStream(sock.getInputStream())
                        val reqRaw = StringBuilder()
                        val headerBuf = ByteArrayOutputStream()
                        var p1 = 0; var p2 = 0; var p3 = 0
                        while (true) {
                            val b = inp.read()
                            if (b == -1) return@submit
                            headerBuf.write(b)
                            if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
                            p3 = p2; p2 = p1; p1 = b
                        }
                        val headerStr = String(headerBuf.toByteArray(), Charsets.ISO_8859_1)
                        val lines = headerStr.split("\r\n").filter { it.isNotEmpty() }
                        val firstLine = lines.firstOrNull()?.split(" ") ?: return@submit
                        val method = firstLine.getOrNull(0) ?: return@submit
                        val rawTarget = firstLine.getOrNull(1) ?: "/"
                        val path = rawTarget.substringBefore('?')
                        val query = rawTarget.substringAfter('?', "")
                        var contentLen = 0
                        for (i in 1 until lines.size) {
                            val colon = lines[i].indexOf(':')
                            if (colon > 0 && lines[i].substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                                contentLen = lines[i].substring(colon + 1).trim().toIntOrNull() ?: 0
                            }
                        }
                        val bodyBytes = if (contentLen > 0) {
                            val buf = ByteArray(contentLen)
                            var off = 0
                            while (off < contentLen) {
                                val r = inp.read(buf, off, contentLen - off)
                                if (r <= 0) break
                                off += r
                            }
                            buf.copyOf(off)
                        } else ByteArray(0)
                        val bodyStr = String(bodyBytes, Charsets.UTF_8)

                        fun sendMockResp(code: Int, statusText: String, respBody: String, headers: Map<String, String> = emptyMap()) {
                            val out = sock.getOutputStream()
                            val bBytes = respBody.toByteArray(Charsets.UTF_8)
                            val hdr = buildString {
                                append("HTTP/1.1 $code $statusText\r\n")
                                append("Content-Length: ${if (method == "HEAD") 0 else bBytes.size}\r\n")
                                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                                append("Connection: close\r\n\r\n")
                            }.toByteArray(Charsets.US_ASCII)
                            out.write(hdr)
                            if (method != "HEAD" && bBytes.isNotEmpty()) out.write(bBytes)
                            out.flush()
                        }

                        if (path == "/duckdns/update") {
                            val params = query.split('&').associate {
                                it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
                            }
                            if (params["token"] != secretToken || params["domains"] != "babycare-silva") {
                                sendMockResp(200, "OK", "KO")
                                return@submit
                            }
                            params["ip"]?.let { ipUpdatedTo.set(it) }
                            if (params["clear"] == "true") {
                                txtValueWritten.set(null)
                                txtClearedCount.incrementAndGet()
                            } else if (params.containsKey("txt")) {
                                txtValueWritten.set(params["txt"])
                            }
                            sendMockResp(200, "OK", "OK\nUPDATED")
                            return@submit
                        }

                        if (path == "/acme/directory") {
                            val dirJson = JSONObject()
                                .put("newNonce", "$mockBaseUrl/acme/new-nonce")
                                .put("newAccount", "$mockBaseUrl/acme/new-acct")
                                .put("newOrder", "$mockBaseUrl/acme/new-order")
                                .toString()
                            sendMockResp(200, "OK", dirJson, mapOf("Content-Type" to "application/json"))
                            return@submit
                        }

                        val nextNonce = "nonce-${++nonceSeq}"
                        if (path == "/acme/new-nonce") {
                            sendMockResp(200, "OK", "", mapOf("Replay-Nonce" to nextNonce))
                            return@submit
                        }

                        // Verify JWS envelope + ES256 raw R||S signature for all signed POST requests
                        val jws = JSONObject(bodyStr)
                        val prot64 = jws.getString("protected")
                        val pay64 = jws.getString("payload")
                        val sig64 = jws.getString("signature")
                        val protJson = JSONObject(String(WebPushManager.decodeBase64Url(prot64)!!, Charsets.UTF_8))
                        assertEquals("ES256", protJson.getString("alg"))
                        val rawSig64 = WebPushManager.decodeBase64Url(sig64)!!
                        assertEquals(64, rawSig64.size)

                        if (protJson.has("jwk")) {
                            val jwkObj = protJson.getJSONObject("jwk")
                            val xBytes = WebPushManager.decodeBase64Url(jwkObj.getString("x"))!!
                            val yBytes = WebPushManager.decodeBase64Url(jwkObj.getString("y"))!!
                            val ecParams = WebPushManager.ecP256Params()
                            val spec = ECPublicKeySpec(ECPoint(BigInteger(1, xBytes), BigInteger(1, yBytes)), ecParams)
                            registeredJwkPub = KeyFactory.getInstance("EC").generatePublic(spec) as ECPublicKey
                        }
                        val verifierKey = registeredJwkPub!!
                        val derSig = WebPushManager.raw64ToDerEcdsa(rawSig64)
                        val okSig = Signature.getInstance("SHA256withECDSA").run {
                            initVerify(verifierKey)
                            update("$prot64.$pay64".toByteArray(Charsets.US_ASCII))
                            verify(derSig)
                        }
                        assertTrue("ACME ES256 JWS signature must verify", okSig)

                        val payloadText = if (pay64.isEmpty()) "" else String(WebPushManager.decodeBase64Url(pay64)!!, Charsets.UTF_8)

                        when (path) {
                            "/acme/new-acct" -> {
                                sendMockResp(
                                    201,
                                    "Created",
                                    JSONObject().put("status", "valid").toString(),
                                    mapOf(
                                        "Replay-Nonce" to nextNonce,
                                        "Location" to "$mockBaseUrl/acme/acct/1",
                                        "Content-Type" to "application/json"
                                    )
                                )
                            }
                            "/acme/new-order" -> {
                                if (!orderBadNonceRejected.getAndSet(true)) {
                                    sendMockResp(
                                        400,
                                        "Bad Request",
                                        JSONObject()
                                            .put("type", "urn:ietf:params:acme:error:badNonce")
                                            .put("detail", "JWS has an invalid anti-replay nonce")
                                            .toString(),
                                        mapOf("Replay-Nonce" to nextNonce, "Content-Type" to "application/problem+json")
                                    )
                                    return@submit
                                }
                                orderStatus = "pending"
                                challengeTriggered = false
                                authPollCount = 0
                                val orderJson = JSONObject()
                                    .put("status", "pending")
                                    .put("authorizations", org.json.JSONArray().put("$mockBaseUrl/acme/authz/1"))
                                    .put("finalize", "$mockBaseUrl/acme/finalize/1")
                                    .toString()
                                sendMockResp(
                                    201,
                                    "Created",
                                    orderJson,
                                    mapOf(
                                        "Replay-Nonce" to nextNonce,
                                        "Location" to "$mockBaseUrl/acme/order/1",
                                        "Content-Type" to "application/json"
                                    )
                                )
                            }
                            "/acme/authz/1" -> {
                                val st = when {
                                    forceAuthInvalid.get() -> "invalid"
                                    challengeTriggered && ++authPollCount >= 2 -> {
                                        orderStatus = "ready"
                                        "valid"
                                    }
                                    else -> "pending"
                                }
                                val challObj = JSONObject()
                                    .put("type", "dns-01")
                                    .put("status", if (st == "valid") "valid" else "pending")
                                    .put("url", "$mockBaseUrl/acme/chall/1")
                                    .put("token", challengeToken)
                                val authJson = JSONObject()
                                    .put("status", st)
                                    .put("challenges", org.json.JSONArray().put(challObj))
                                    .toString()
                                sendMockResp(200, "OK", authJson, mapOf("Replay-Nonce" to nextNonce, "Content-Type" to "application/json"))
                            }
                            "/acme/chall/1" -> {
                                // Check TXT already present in DuckDNS!
                                assertNotNull("TXT record must be set in DuckDNS before challenge trigger", txtValueWritten.get())
                                challengeTriggered = true
                                sendMockResp(
                                    200,
                                    "OK",
                                    JSONObject().put("type", "dns-01").put("status", "processing").put("url", "$mockBaseUrl/acme/chall/1").put("token", challengeToken).toString(),
                                    mapOf("Replay-Nonce" to nextNonce, "Content-Type" to "application/json")
                                )
                            }
                            "/acme/order/1" -> {
                                val obj = JSONObject()
                                    .put("status", orderStatus)
                                    .put("authorizations", org.json.JSONArray().put("$mockBaseUrl/acme/authz/1"))
                                    .put("finalize", "$mockBaseUrl/acme/finalize/1")
                                if (orderStatus == "valid") {
                                    obj.put("certificate", "$mockBaseUrl/acme/cert/1")
                                }
                                sendMockResp(200, "OK", obj.toString(), mapOf("Replay-Nonce" to nextNonce, "Content-Type" to "application/json"))
                            }
                            "/acme/finalize/1" -> {
                                val finReq = JSONObject(payloadText)
                                val csrBytes = WebPushManager.decodeBase64Url(finReq.getString("csr"))!!
                                assertTrue("CSR sent to finalize must contain domain", String(csrBytes, Charsets.US_ASCII).contains("babycare-silva.duckdns.org"))

                                var p = readDerLengthPair(csrBytes, 1).second
                                val csrInfoStart = p
                                val (csrInfoLen, csrInfoContentStart) = readDerLengthPair(csrBytes, p + 1)
                                val csrInfoBytes = csrBytes.copyOfRange(csrInfoStart, csrInfoContentStart + csrInfoLen)
                                p = csrInfoContentStart
                                val (verLen, verStart) = readDerLengthPair(csrBytes, p + 1)
                                p = verStart + verLen
                                val (subjLen, subjStart) = readDerLengthPair(csrBytes, p + 1)
                                p = subjStart + subjLen
                                val spkiStart = p
                                val (spkiLen, spkiContentStart) = readDerLengthPair(csrBytes, p + 1)
                                val spkiBytes = csrBytes.copyOfRange(spkiStart, spkiContentStart + spkiLen)

                                val csrPubKey = KeyFactory.getInstance("EC")
                                    .generatePublic(java.security.spec.X509EncodedKeySpec(spkiBytes))
                                assertNotNull(csrPubKey)

                                // Generate signed leaf cert from caBundle using the CSR's actual EC public key
                                val leafCert = buildMockSignedLeafForSpki(
                                    caPrivateKey = caBundle.privateKey,
                                    caCertificate = caBundle.certificate,
                                    commonName = "babycare-silva.duckdns.org",
                                    dnsName = "babycare-silva.duckdns.org",
                                    subjectPublicKeyInfoDer = spkiBytes,
                                    validityDays = 90
                                )
                                assertTrue("Signed leaf cert must embed CSR public key", leafCert.publicKey.encoded.contentEquals(spkiBytes))
                                val leafB64 = Base64.encodeToString(leafCert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n")
                                val caB64 = Base64.encodeToString(caBundle.certificate.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n")
                                issuedLeafPemChain = "-----BEGIN CERTIFICATE-----\n$leafB64\n-----END CERTIFICATE-----\n-----BEGIN CERTIFICATE-----\n$caB64\n-----END CERTIFICATE-----\n"
                                orderStatus = "valid"

                                val obj = JSONObject()
                                    .put("status", "valid")
                                    .put("certificate", "$mockBaseUrl/acme/cert/1")
                                    .toString()
                                sendMockResp(200, "OK", obj, mapOf("Replay-Nonce" to nextNonce, "Content-Type" to "application/json"))
                            }
                            "/acme/cert/1" -> {
                                sendMockResp(200, "OK", issuedLeafPemChain, mapOf("Replay-Nonce" to nextNonce, "Content-Type" to "application/pem-certificate-chain"))
                            }
                            else -> sendMockResp(404, "Not Found", "not found")
                        }
                    }
                }
            }
        }

        val httpPort = ServerSocket(0).use { it.localPort }
        val httpsPort = ServerSocket(0).use { it.localPort }

        var httpsServer = ServerInstance(
            id = "bf_https",
            name = "Baby Feed HTTPS",
            folderUri = siteDir.absolutePath,
            folderDisplayName = "acme_baby_site",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("babycare.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            babyFeedApiEnabled = true,
            isEnabled = true
        )
        val initialSelfCert = certManager.generateSelfSignedForServer(
            serverId = httpsServer.id,
            commonName = "babycare.local",
            hostnames = httpsServer.hostnames,
            ipAddresses = listOf("127.0.0.1")
        )
        httpsServer = httpsServer.copy(
            sslKeystorePath = initialSelfCert.keystorePath,
            sslKeystorePassword = initialSelfCert.password,
            sslSubjectCn = initialSelfCert.metadata.subjectCn,
            sslExpiresAt = initialSelfCert.metadata.validUntil
        )
        val httpServer = ServerInstance(
            id = "bf_http",
            name = "Baby Feed HTTP",
            folderUri = siteDir.absolutePath,
            folderDisplayName = "acme_baby_site",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpPort,
            hostnames = listOf("babycare.local"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            babyFeedApiEnabled = true,
            httpRedirectHttps = true,
            isEnabled = true
        )

        var fixedNow = 1_750_000_000_000L
        lateinit var engine: HttpServerEngine
        lateinit var acmeManager: AcmeDuckDnsManager

        acmeManager = AcmeDuckDnsManager(
            context = context,
            certificateManager = certManager,
            duckDnsBaseUrl = "$mockBaseUrl/duckdns",
            acmeDirectoryUrl = "$mockBaseUrl/acme/directory",
            challengePropagationMs = 20L,
            pollIntervalMs = 20L,
            challengeTimeoutMs = 5_000L,
            localIpProvider = { "192.168.1.77" },
            clock = { fixedNow },
            onCertificateInstalled = { target, stored, fqdn ->
                httpsServer = httpsServer.copy(
                    sslMode = SslMode.LETS_ENCRYPT,
                    sslKeystorePath = stored.keystorePath,
                    sslKeystorePassword = stored.password,
                    sslSubjectCn = stored.metadata.subjectCn,
                    sslFingerprintSha256 = stored.metadata.sha256Fingerprint,
                    sslExpiresAt = stored.metadata.validUntil,
                    hostnames = if (target.hostnames.any { it.equals(fqdn, ignoreCase = true) }) target.hostnames else target.hostnames + fqdn
                )
                assertTrue("Hot SSLContext reload must succeed without stopping socket", engine.reloadPortSslContext(httpsServer.port, listOf(httpsServer)))
            }
        )

        val publicUrlProvider: (String) -> String? = { folderUri ->
            acmeManager.resolvePublicSecureBaseUrl(folderUri, engine.getActiveInstances(), nowMs = fixedNow)
        }
        val apiHandler = BabyFeedApiHandler(
            database = db,
            activeServersProvider = { engine.getActiveInstances() },
            publicSecureUrlProvider = publicUrlProvider
        )
        engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {},
            babyFeedApiHandler = apiHandler,
            publicSecureUrlProvider = publicUrlProvider
        )

        try {
            engine.syncActiveServers(listOf(httpServer, httpsServer))

            acmeManager.saveConfiguration(
                rawSubdomain = "https://babycare-silva.duckdns.org",
                token = secretToken,
                tosAccepted = true,
                targetServerId = httpsServer.id
            ).getOrThrow()

            // Before cert issued: /api/ping has secure_public = false, secure_url = ""
            val pingBefore = JSONObject(fullHttpCall("http://127.0.0.1:$httpPort/api/ping", "GET").body)
            assertEquals("", pingBefore.getString("secure_url"))
            assertFalse(pingBefore.getBoolean("secure_public"))

            // 1. Failure path test: force invalid challenge -> TXT still cleared & autoRenew disabled blocks checkAndRenewIfNeeded
            forceAuthInvalid.set(true)
            val failRes = acmeManager.requestCertificateNow(httpsServer)
            assertTrue(failRes.isFailure)
            assertEquals(1, txtClearedCount.get())
            assertNull(txtValueWritten.get())
            assertFalse("Auto-renewal must not run when checkbox is disabled", acmeManager.checkAndRenewIfNeeded(listOf(httpServer, httpsServer), forceCheck = true))

            // 2. Manual request succeeds end-to-end (including badNonce retry + DNS-01 + CSR + chain + hot-reload)
            forceAuthInvalid.set(false)
            fixedNow += AcmeDuckDnsManager.FAILURE_BACKOFF_MS + 1000L
            val issued = acmeManager.requestCertificateNow(httpsServer)
            assertTrue("ACME cert should issue cleanly on retry", issued.isSuccess)
            assertEquals("192.168.1.77", ipUpdatedTo.get())
            assertEquals(2, txtClearedCount.get())
            assertNull("TXT record must be cleared after completion", txtValueWritten.get())
            assertTrue(File(context.filesDir, "acme/account.pk8").exists())
            assertTrue(File(context.filesDir, "acme/server.pk8").exists())
            assertTrue(File(context.filesDir, "acme/fullchain.pem").exists())
            assertEquals("babycare-silva.duckdns.org", acmeManager.state.value.certSubjectCn)
            assertTrue(acmeManager.state.value.hasValidCert(fixedNow))

            // 3. Hot-reloaded HTTPS socket immediately serves the new cert chain (leaf + CA) with CN=babycare-silva.duckdns.org
            val trustAllCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                    override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                    override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }), java.security.SecureRandom())
            }
            val sslSock = (trustAllCtx.socketFactory.createSocket("127.0.0.1", httpsPort) as javax.net.ssl.SSLSocket).apply {
                sslParameters = sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName("babycare-silva.duckdns.org")) }
                startHandshake()
            }
            sslSock.use { sock ->
                val chain = sock.session.peerCertificates.filterIsInstance<X509Certificate>()
                assertTrue("TLS handshake should serve full leaf + CA chain, got ${chain.size}", chain.size >= 2)
                assertTrue(chain.first().subjectX500Principal.name.contains("babycare-silva.duckdns.org"))
                sock.getOutputStream().write("GET /index.html HTTP/1.1\r\nHost: babycare-silva.duckdns.org:$httpsPort\r\nConnection: close\r\n\r\n".toByteArray())
                sock.getOutputStream().flush()
                val httpPayload = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(httpPayload.contains("200 OK"))
                assertTrue(httpPayload.contains("Baby Feed Public HTTPS"))
            }

            // 4. GET /api/ping now advertises secure_url and secure_public = true
            val pingAfter = JSONObject(fullHttpCall("http://127.0.0.1:$httpPort/api/ping", "GET").body)
            assertEquals("https://babycare-silva.duckdns.org:$httpsPort/", pingAfter.getString("secure_url"))
            assertTrue(pingAfter.getBoolean("secure_public"))

            // 5. httpRedirectHttps redirects to https://<nome>.duckdns.org:<port><path> instead of request Host
            val redirectConn = (URL("http://127.0.0.1:$httpPort/home?ok=1").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
            }
            assertEquals(302, redirectConn.responseCode)
            assertEquals("https://babycare-silva.duckdns.org:$httpsPort/home?ok=1", redirectConn.getHeaderField("Location"))
            redirectConn.disconnect()

            // 6. Standard port 443 omits :443 in resolved public URL
            val port443Srv = httpsServer.copy(port = 443)
            assertEquals(
                "https://babycare-silva.duckdns.org",
                acmeManager.resolvePublicSecureBaseUrl(siteDir.absolutePath, listOf(port443Srv), nowMs = fixedNow)
            )

            // 7. DuckDNS secret token never appears anywhere in TrafficMonitor logs
            val allLoggedText = trafficMonitor.liveLogs.value.joinToString("\n") { "${it.host} ${it.path} ${it.userAgent}" }
            assertFalse("DuckDNS token must NEVER appear in TrafficMonitor", allLoggedText.contains(secretToken))
        } finally {
            engine.shutdownAll()
            runCatching { mockServerSocket.close() }
            mockExecutor.shutdownNow()
            acceptFuture.cancel(true)
            db.close()
        }
    }

    private fun readDerLengthPair(data: ByteArray, offset: Int): Pair<Int, Int> {
        val first = data[offset].toInt() and 0xFF
        if (first < 0x80) return first to (offset + 1)
        val count = first and 0x7F
        var len = 0
        for (i in 1..count) {
            len = (len shl 8) or (data[offset + i].toInt() and 0xFF)
        }
        return len to (offset + 1 + count)
    }

    private fun ecPublicToRaw65(pub: ECPublicKey): ByteArray {
        val w = pub.w
        val x = w.affineX.toByteArray()
        val y = w.affineY.toByteArray()
        val out = ByteArray(65)
        out[0] = 0x04
        val xSrc = if (x.size > 32) x.copyOfRange(x.size - 32, x.size) else x
        val ySrc = if (y.size > 32) y.copyOfRange(y.size - 32, y.size) else y
        System.arraycopy(xSrc, 0, out, 1 + (32 - xSrc.size), xSrc.size)
        System.arraycopy(ySrc, 0, out, 33 + (32 - ySrc.size), ySrc.size)
        return out
    }

    private fun testHkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, len: Int): ByteArray {
        val prk = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(salt, "HmacSHA256"))
            doFinal(ikm)
        }
        val t1 = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(prk, "HmacSHA256"))
            update(info)
            update(0x01)
            doFinal()
        }
        return t1.copyOfRange(0, len)
    }

    private fun buildMockSignedLeafForSpki(
        caPrivateKey: java.security.PrivateKey,
        caCertificate: X509Certificate,
        commonName: String,
        dnsName: String,
        subjectPublicKeyInfoDer: ByteArray,
        validityDays: Int
    ): X509Certificate {
        fun wrap(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val len = content.size
            when {
                len < 128 -> out.write(len)
                len < 256 -> { out.write(0x81); out.write(len) }
                else -> { out.write(0x82); out.write((len ushr 8) and 0xFF); out.write(len and 0xFF) }
            }
            out.write(content)
            return out.toByteArray()
        }
        fun cat(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            parts.forEach { out.write(it) }
            return out.toByteArray()
        }
        fun seq(vararg parts: ByteArray) = wrap(0x30, cat(*parts))
        fun set(vararg parts: ByteArray) = wrap(0x31, cat(*parts))
        fun oid(s: String): ByteArray {
            val parts = s.split(".").map { it.toInt() }
            val out = ByteArrayOutputStream()
            out.write(parts[0] * 40 + parts[1])
            for (i in 2 until parts.size) {
                var v = parts[i]
                if (v < 128) out.write(v) else {
                    val stack = mutableListOf<Int>()
                    while (v > 0) { stack.add(v and 0x7F); v = v ushr 7 }
                    for (j in stack.size - 1 downTo 0) out.write(if (j > 0) stack[j] or 0x80 else stack[j])
                }
            }
            return wrap(0x06, out.toByteArray())
        }
        fun utc(d: java.util.Date): ByteArray {
            val f = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            return wrap(0x17, f.format(d).toByteArray(Charsets.US_ASCII))
        }
        fun bitStr(b: ByteArray, unused: Int = 0) = wrap(0x03, byteArrayOf(unused.toByte()) + b)

        val now = System.currentTimeMillis()
        val serial = BigInteger(63, java.security.SecureRandom()).max(BigInteger.ONE)
        val sha256Rsa = seq(oid("1.2.840.113549.1.1.11"), byteArrayOf(0x05, 0x00))
        val subject = seq(set(seq(oid("2.5.4.3"), wrap(0x0C, commonName.toByteArray(Charsets.UTF_8)))))
        val extensions = seq(
            seq(oid("2.5.29.19"), byteArrayOf(0x01, 0x01, 0xFF.toByte()), wrap(0x04, seq())),
            seq(oid("2.5.29.15"), byteArrayOf(0x01, 0x01, 0xFF.toByte()), wrap(0x04, bitStr(byteArrayOf(0x80.toByte()), 7))),
            seq(oid("2.5.29.37"), wrap(0x04, seq(oid("1.3.6.1.5.5.7.3.1")))),
            seq(oid("2.5.29.17"), wrap(0x04, seq(wrap(0x82, dnsName.toByteArray(Charsets.US_ASCII)))))
        )
        val tbs = seq(
            wrap(0xA0, wrap(0x02, BigInteger.valueOf(2).toByteArray())),
            wrap(0x02, serial.toByteArray()),
            sha256Rsa,
            caCertificate.subjectX500Principal.encoded,
            seq(utc(java.util.Date(now - 3_600_000L)), utc(java.util.Date(now + validityDays.toLong() * 86_400_000L))),
            subject,
            subjectPublicKeyInfoDer,
            wrap(0xA3, extensions)
        )
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(caPrivateKey)
            update(tbs)
            sign()
        }
        val der = seq(tbs, sha256Rsa, bitStr(sig, 0))
        return java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(java.io.ByteArrayInputStream(der)) as X509Certificate
    }

    @Test
    @org.robolectric.annotation.Config(sdk = [34])
    fun launcherAdaptiveAndLegacyIconsInflateCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bg = context.resources.getDrawable(R.drawable.ic_launcher_background, null)
        val fg = context.resources.getDrawable(R.drawable.ic_launcher_foreground, null)
        val icon = context.resources.getDrawable(R.mipmap.ic_launcher, null)
        val roundIcon = context.resources.getDrawable(R.mipmap.ic_launcher_round, null)
        val appIcon = context.packageManager.getApplicationIcon(context.applicationInfo)

        assertNotNull(bg)
        assertNotNull(fg)
        assertTrue(icon is android.graphics.drawable.AdaptiveIconDrawable)
        assertTrue(roundIcon is android.graphics.drawable.AdaptiveIconDrawable)
        assertNotNull(appIcon)
    }

    @Test
    fun quietScheduleIntervalAndBoundaryCalculationWorkAcrossMidnightAndSameDay() {
        val tz = java.util.TimeZone.getTimeZone("UTC")
        // Overnight 23:00 (1380) -> 07:00 (420)
        assertFalse(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(22 * 60 + 59, 23 * 60, 7 * 60))
        assertTrue(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(23 * 60, 23 * 60, 7 * 60))
        assertTrue(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(0, 23 * 60, 7 * 60))
        assertTrue(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(6 * 60 + 59, 23 * 60, 7 * 60))
        assertFalse(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(7 * 60, 23 * 60, 7 * 60))

        // Same-day 13:00 -> 15:00
        assertFalse(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(12 * 60 + 59, 13 * 60, 15 * 60))
        assertTrue(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(13 * 60, 13 * 60, 15 * 60))
        assertTrue(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(14 * 60 + 59, 13 * 60, 15 * 60))
        assertFalse(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(15 * 60, 13 * 60, 15 * 60))

        // Equal start == end disables interval safely
        assertFalse(com.example.data.settings.QuietScheduleHelper.isMinuteInOffInterval(23 * 60, 23 * 60, 23 * 60))
        val settings = com.example.data.settings.AppSettings(
            scheduledOffEnabled = true,
            scheduledOffStartMinute = 23 * 60,
            scheduledOffEndMinute = 7 * 60
        )
        assertNull(
            com.example.data.settings.QuietScheduleHelper.computeNextBoundaryEpochMs(
                settings.copy(scheduledOffEndMinute = 23 * 60),
                nowMs = 1_700_000_000_000L,
                timeZone = tz
            )
        )

        fun utcMs(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int): Long =
            java.util.Calendar.getInstance(tz).apply {
                set(year, monthZeroBased, day, hour, minute, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis

        val t2330 = utcMs(2026, 10, 16, 23, 30)
        val t0215NextDay = utcMs(2026, 10, 17, 2, 15)
        val t0700NextDay = utcMs(2026, 10, 17, 7, 0)
        val t1000NextDay = utcMs(2026, 10, 17, 10, 0)
        val t2300NextDay = utcMs(2026, 10, 17, 23, 0)

        assertTrue(com.example.data.settings.QuietScheduleHelper.isInOffInterval(settings, t2330, tz))
        assertTrue(com.example.data.settings.QuietScheduleHelper.isInOffInterval(settings, t0215NextDay, tz))
        assertFalse(com.example.data.settings.QuietScheduleHelper.isInOffInterval(settings, t0700NextDay, tz))

        // Same overnight window key before and after midnight
        val key1 = com.example.data.settings.QuietScheduleHelper.activeWindowKey(settings, t2330, tz)
        val key2 = com.example.data.settings.QuietScheduleHelper.activeWindowKey(settings, t0215NextDay, tz)
        assertNotNull(key1)
        assertEquals(key1, key2)
        assertNull(com.example.data.settings.QuietScheduleHelper.activeWindowKey(settings, t0700NextDay, tz))

        // Next boundary from 23:30 is 07:00 next day; from 10:00 is 23:00 same day
        assertEquals(
            t0700NextDay,
            com.example.data.settings.QuietScheduleHelper.computeNextBoundaryEpochMs(settings, t2330, tz)
        )
        assertEquals(
            t2300NextDay,
            com.example.data.settings.QuietScheduleHelper.computeNextBoundaryEpochMs(settings, t1000NextDay, tz)
        )
    }

    @Test
    fun settingsRepositoryPersistsAndSanitizesQuietSchedule() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo1 = SettingsRepository(context)
        repo1.update {
            it.copy(
                scheduledOffEnabled = true,
                scheduledOffStartMinute = 23 * 60 + 15,
                scheduledOffEndMinute = 9999 // clamped to 1439
            )
        }

        val repo2 = SettingsRepository(context)
        assertTrue(repo2.current.scheduledOffEnabled)
        assertEquals(23 * 60 + 15, repo2.current.scheduledOffStartMinute)
        assertEquals(23 * 60 + 59, repo2.current.scheduledOffEndMinute)
        assertEquals("23:15", com.example.data.settings.QuietScheduleHelper.formatMinuteOfDay(repo2.current.scheduledOffStartMinute))
        repo2.resetToDefaults()
        assertFalse(repo2.current.scheduledOffEnabled)
    }

    @Test
    fun serverRuntimeManagerPausesInsideOffWindowAndResumesOutsideWindow() = runBlocking {
        val prevTz = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val runtime = com.example.server.ServerRuntimeManager(context)
            runtime.stopAllServers()
            val dir = File(context.cacheDir, "quiet_site").apply { mkdirs() }
            File(dir, "index.html").writeText("<h1>Quiet Test</h1>")
            val freePort = ServerSocket(0).use { it.localPort }

            val srv = ServerInstance(
                id = "quietSrv1",
                name = "Quiet Site",
                folderUri = dir.absolutePath,
                folderDisplayName = "quiet_site",
                folderSourceType = FolderSourceType.LOCAL_DIR,
                port = freePort,
                hostnames = listOf("localhost"),
                sslEnabled = false,
                sslMode = SslMode.NONE,
                isEnabled = true
            )
            runtime.repository.saveServer(srv)
            runtime.settingsRepository.update {
                it.copy(
                    scheduledOffEnabled = true,
                    scheduledOffStartMinute = 23 * 60,
                    scheduledOffEndMinute = 7 * 60
                )
            }

            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                set(2026, 10, 16, 23, 30, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val insideOffMs = cal.timeInMillis
            cal.set(2026, 10, 17, 7, 5, 0)
            val outsideOffMs = cal.timeInMillis

            runtime.evaluateScheduledOffState(forceReapply = true, nowMs = insideOffMs)
            val duringPause = runtime.repository.getServerById("quietSrv1")
            assertNotNull(duringPause)
            assertFalse("Server must be disabled inside off-interval", duringPause!!.isEnabled)
            assertTrue(runtime.quietScheduleState.value.pausedServerIds.contains("quietSrv1"))

            runtime.evaluateScheduledOffState(forceReapply = true, nowMs = outsideOffMs)
            val afterResume = runtime.repository.getServerById("quietSrv1")
            assertNotNull(afterResume)
            assertTrue("Server must auto-resume outside off-interval", afterResume!!.isEnabled)
            assertFalse(runtime.quietScheduleState.value.pausedServerIds.contains("quietSrv1"))

            // Cleanup
            runtime.settingsRepository.resetToDefaults()
            runtime.deleteServer("quietSrv1")
        } finally {
            java.util.TimeZone.setDefault(prevTz)
        }
    }

    @Test
    fun httpServerEngineEscapes404AndUnknownHostHtmlAndFallsBackToSniOnBlankHost() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val trafficMonitor = TrafficMonitor()
        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = {}
        )

        val dir = File(context.cacheDir, "xss_sni_site").apply { mkdirs() }
        File(dir, "index.html").writeText("<h1>SNI OK</h1>")
        val freePort = ServerSocket(0).use { it.localPort }
        val cert = certManager.generateSelfSignedForServer(
            serverId = "sniXssSrv",
            commonName = "snihost.local",
            hostnames = listOf("snihost.local"),
            ipAddresses = listOf("127.0.0.1")
        )
        val srv = ServerInstance(
            id = "sniXssSrv",
            name = "Site <XSS>",
            folderUri = dir.absolutePath,
            folderDisplayName = "xss_sni_site",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("snihost.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = cert.keystorePath,
            sslKeystorePassword = cert.password,
            isEnabled = true
        )

        try {
            engine.syncActiveServers(listOf(srv))
            Thread.sleep(200)

            val trustAllCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                    override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                    override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }), java.security.SecureRandom())
            }

            // 1. Blank Host header must fall back to TLS SNI ("snihost.local") and return 200 OK
            val sniSock = (trustAllCtx.socketFactory.createSocket("127.0.0.1", freePort) as javax.net.ssl.SSLSocket).apply {
                sslParameters = sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName("snihost.local")) }
                startHandshake()
            }
            sniSock.use { sock ->
                sock.getOutputStream().write("GET / HTTP/1.1\r\nHost:   \r\nConnection: close\r\n\r\n".toByteArray())
                sock.getOutputStream().flush()
                val resp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue("Expected 200 OK via SNI fallback on blank Host header, got: $resp", resp.contains("200 OK"))
                assertTrue(resp.contains("SNI OK"))
            }

            // 2. 404 HTML escapes path and server name (<script> / <XSS>)
            val sock404 = (trustAllCtx.socketFactory.createSocket("127.0.0.1", freePort) as javax.net.ssl.SSLSocket).apply {
                sslParameters = sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName("snihost.local")) }
                startHandshake()
            }
            sock404.use { sock ->
                sock.getOutputStream().write("GET /<script>alert(1)</script> HTTP/1.1\r\nHost: snihost.local\r\nConnection: close\r\n\r\n".toByteArray())
                sock.getOutputStream().flush()
                val resp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(resp.contains("404"))
                assertFalse("404 HTML must not reflect unescaped <script>", resp.contains("<script>alert(1)</script>"))
                assertTrue(resp.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
                assertTrue(resp.contains("Site &lt;XSS&gt;"))
            }

            // 3. Unknown virtual host HTML escapes Host header
            val sockUnknown = (trustAllCtx.socketFactory.createSocket("127.0.0.1", freePort) as javax.net.ssl.SSLSocket).apply {
                startHandshake()
            }
            sockUnknown.use { sock ->
                sock.getOutputStream().write("GET / HTTP/1.1\r\nHost: <img src=x onerror=alert(1)>\r\nConnection: close\r\n\r\n".toByteArray())
                sock.getOutputStream().flush()
                val resp = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(resp.contains("404"))
                assertFalse("Unknown host HTML must not reflect unescaped tag", resp.contains("<img src=x"))
                assertTrue(resp.contains("&lt;img src=x onerror=alert(1)&gt;"))
            }
        } finally {
            engine.shutdownAll()
        }
    }

    @Test
    fun settingsRepositoryPersistsAllAppLanguagesAndResetsToDefault() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SettingsRepository(context)
        try {
            com.example.data.settings.AppLanguage.entries.forEach { lang ->
                repo.update { it.copy(language = lang) }
                val reloaded = SettingsRepository(context)
                assertEquals(
                    "Persisted language must reload cleanly for ${lang.name}",
                    lang,
                    reloaded.current.language
                )
            }
            repo.resetToDefaults()
            assertEquals(com.example.data.settings.AppLanguage.PT, SettingsRepository(context).current.language)
        } finally {
            repo.resetToDefaults()
        }
    }

    @Test
    fun appStringsRegistryResolvesLocalesAndAllLanguagesFormatCleanly() {
        val registry = com.example.ui.i18n.AppStringsRegistry

        assertEquals(com.example.data.settings.AppLanguage.PT, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.forLanguageTag("pt-PT")))
        assertEquals(com.example.data.settings.AppLanguage.EN, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.US))
        assertEquals(com.example.data.settings.AppLanguage.ES, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.forLanguageTag("es-ES")))
        assertEquals(com.example.data.settings.AppLanguage.FR, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.FRANCE))
        assertEquals(com.example.data.settings.AppLanguage.DE, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.GERMANY))
        assertEquals(com.example.data.settings.AppLanguage.IT, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.ITALY))
        assertEquals(com.example.data.settings.AppLanguage.EN, registry.resolveLanguage(com.example.data.settings.AppLanguage.SYSTEM, java.util.Locale.JAPAN))

        val concreteLanguages = listOf(
            com.example.data.settings.AppLanguage.PT,
            com.example.data.settings.AppLanguage.EN,
            com.example.data.settings.AppLanguage.ES,
            com.example.data.settings.AppLanguage.FR,
            com.example.data.settings.AppLanguage.DE,
            com.example.data.settings.AppLanguage.IT
        )
        val dummyServer = ServerInstance(
            id = "i18nSrv",
            name = "Portal",
            folderUri = "/tmp/portal",
            folderDisplayName = "portal",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = 8443,
            hostnames = listOf("portal.local"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            isEnabled = true
        )

        concreteLanguages.forEach { lang ->
            val s = registry.forLanguage(lang)
            assertTrue("navDashboard blank for $lang", s.navDashboard.isNotBlank())
            assertTrue("navSettings blank for $lang", s.navSettings.isNotBlank())
            assertTrue("setLangCardTitle blank for $lang", s.setLangCardTitle.isNotBlank())

            ThemeMode.entries.forEach { assertTrue(s.themeModeLabel(it).isNotBlank()) }
            UiDensity.entries.forEach { assertTrue(s.densityLabel(it).isNotBlank()) }
            AppThemePalette.entries.forEach {
                assertTrue(s.paletteLabel(it).isNotBlank())
                assertTrue(s.paletteSubtitle(it).isNotBlank())
            }

            // Exercise every *Fmt string with its expected runtime arguments
            val locale = java.util.Locale.US
            assertTrue(String.format(locale, s.copiedFormat, "https://test.local").isNotBlank())
            assertTrue(String.format(locale, s.dashActiveCountFmt, 2).isNotBlank())
            assertTrue(String.format(locale, s.dashIpCopiedFmt, "192.168.1.50").isNotBlank())
            assertTrue(String.format(locale, s.dashPermsFmt, 4, 5).isNotBlank())
            assertTrue(String.format(locale, s.dashQuietPausedTitleFmt, "23:00", "07:00").isNotBlank())
            assertTrue(String.format(locale, s.dashQuietPausedDescFmt, 2, "07:00").isNotBlank())
            assertTrue(String.format(locale, s.dashBgPermsTitleFmt, 5, 5).isNotBlank())
            assertTrue(String.format(locale, s.dashBgIncompleteTitleFmt, 3, 5).isNotBlank())
            assertTrue(String.format(locale, s.dashSuccessRateFmt, 99).isNotBlank())
            assertTrue(String.format(locale, s.dashAllServersFmt, 3).isNotBlank())
            assertTrue(String.format(locale, s.dashCertCnFmt, "portal.local").isNotBlank())
            assertTrue(String.format(locale, s.dashBabyFeedPushSummaryFmt, 2, 4).isNotBlank())
            assertTrue(String.format(locale, s.telemetryPeakFmt, "1.2 MB/s").isNotBlank())

            assertTrue(String.format(locale, s.srvConfiguredActiveFmt, 3, 2).isNotBlank())
            assertTrue(String.format(locale, s.srvMdnsWarningFmt, "timeout").isNotBlank())
            assertTrue(String.format(locale, s.srvActivateFirstFmt, "https://portal.local").isNotBlank())
            assertTrue(String.format(locale, s.srvNoBrowserCopiedFmt, "https://portal.local").isNotBlank())
            assertTrue(String.format(locale, s.srvDeleteTitleFmt, "Portal").isNotBlank())
            assertTrue(String.format(locale, s.srvPortPrefixFmt, 8443, "portal.local").isNotBlank())
            assertTrue(String.format(locale, s.srvReqBytesFmt, 12, "4.2 KB").isNotBlank())
            assertTrue(String.format(locale, s.srvQrTitleFmt, "Portal").isNotBlank())

            assertTrue(String.format(locale, s.edRemoveHostDescFmt, "portal.local").isNotBlank())
            assertTrue(String.format(locale, s.edAutoSanBannerFmt, "portal.local").isNotBlank())
            assertTrue(String.format(locale, s.edActiveCnFmt, "portal.local").isNotBlank())

            assertTrue(String.format(locale, s.stSummaryCountsFmt, 5, 2).isNotBlank())
            assertTrue(String.format(locale, s.stTabJsonFmt, 5).isNotBlank())
            assertTrue(String.format(locale, s.stTabLoginsFmt, 2).isNotBlank())
            assertTrue(String.format(locale, s.stUpdatedAtFmt, "12:00").isNotBlank())
            assertTrue(String.format(locale, s.stCreatedAtFmt, "12:00").isNotBlank())
            assertTrue(String.format(locale, s.stLastLoginFmt, "12:00").isNotBlank())
            assertTrue(String.format(locale, s.stRecordServerPrefixFmt, "Portal").isNotBlank())
            assertTrue(String.format(locale, s.stAuthorPrefixFmt, "maria").isNotBlank())
            assertTrue(String.format(locale, s.stRevSharedFmt, 3L).isNotBlank())
            assertTrue(String.format(locale, s.stEditRecordTitleFmt, "notes", "k1").isNotBlank())
            assertTrue(String.format(locale, s.stCurrentRevFmt, "maria", 3L).isNotBlank())
            assertTrue(String.format(locale, s.stNewPassMinFmt, 6).isNotBlank())

            assertTrue(String.format(locale, s.certHttpStoppedFmt, 8080).isNotBlank())
            assertTrue(String.format(locale, s.certMdnsNoteFmt, "EPERM", "192.168.1.50").isNotBlank())
            assertTrue(String.format(locale, s.certIosGuideWithEndpointFmt, "http://192.168.1.50:8080/ca.crt").isNotBlank())
            assertTrue(String.format(locale, s.certImportP12TitleFmt, "Portal").isNotBlank())
            assertTrue(String.format(locale, s.certLastErrorFmt, "none").isNotBlank())
            assertTrue(String.format(locale, s.certAutoRenewInDaysFmt, 12).isNotBlank())
            assertTrue(String.format(locale, s.certAutoRenewRetryingFmt, 2, 5).isNotBlank())
            assertTrue(String.format(locale, s.certAutoRenewExhaustedFmt, 5, 5).isNotBlank())
            assertTrue(String.format(locale, s.acmeNotifSuccessBodyFmt, "babycare-silva.duckdns.org", "2026-12-31").isNotBlank())
            assertTrue(String.format(locale, s.acmeNotifFailedRetryTitleFmt, 2, 5).isNotBlank())
            assertTrue(String.format(locale, s.acmeNotifFailedRetryBodyFmt, "babycare-silva.duckdns.org", 2, 5, "DNS timeout").isNotBlank())
            assertTrue(String.format(locale, s.acmeNotifFailedFinalBodyFmt, "babycare-silva.duckdns.org", 5, "DNS timeout").isNotBlank())

            assertTrue(String.format(locale, s.setHeroActiveFmt, 2, "Obsidian").isNotBlank())
            assertTrue(String.format(locale, s.setHeroPermsFmt, 5, 5).isNotBlank())
            assertTrue(String.format(locale, s.setLangSystemResolvedFmt, "English").isNotBlank())
            assertTrue(String.format(locale, s.setPillRecoveriesFmt, 1).isNotBlank())
            assertTrue(String.format(locale, s.setLastBgCheckFmt, "12:34").isNotBlank())
            assertTrue(String.format(locale, s.setPermsWizardBtnFmt, 5, 5).isNotBlank())
            assertTrue(String.format(locale, s.setQuietPausedFmt, "23:00", "07:00", 2).isNotBlank())
            assertTrue(String.format(locale, s.setQuietInsideFmt, "23:00", "07:00").isNotBlank())
            assertTrue(String.format(locale, s.setQuietScheduledFmt, "23:00", "07:00").isNotBlank())
            assertTrue(String.format(locale, s.setQuietPausedBannerFmt, 2).isNotBlank())
            assertTrue(String.format(locale, s.setQuietResumeAutoFmt, "07:00").isNotBlank())
            assertTrue(String.format(locale, s.setLogsCountFmt, 250).isNotBlank())

            assertTrue(String.format(locale, s.bpTitleFmt, 4, 5).isNotBlank())
            assertTrue(String.format(locale, s.ccFolderTitleFmt, "portal").isNotBlank())

            assertTrue(String.format(locale, s.notifOnlineCountFmt, 1).isNotBlank())
            assertTrue(String.format(locale, s.notifActivePortsFmt, "8443", "192.168.1.50").isNotBlank())
            assertTrue(String.format(locale, s.notifThroughputFmt, "10.0 KB/s", 5).isNotBlank())
            assertTrue(String.format(locale, s.notifSentDataFmt, "1.0 MB", 12L, 2).isNotBlank())
            assertTrue(String.format(locale, s.notifConnectingPortsFmt, "8443").isNotBlank())

            assertTrue(String.format(locale, s.vmDemoCreatedFmt, "Portal", "8443", "portal.local").isNotBlank())
            assertTrue(String.format(locale, s.vmHttpCaReadyFmt, "192.168.1.50", 8080).isNotBlank())
            assertTrue(String.format(locale, s.vmQuietActiveFmt, "07:00").isNotBlank())
            assertTrue(String.format(locale, s.vmPushTestSummaryFmt, 1, "OK").isNotBlank())
            assertTrue(String.format(locale, s.vmPushTestErrorFmt, "timeout").isNotBlank())
            assertTrue(String.format(locale, s.vmCertRegeneratedFmt, "Portal").isNotBlank())
            assertTrue(String.format(locale, s.vmPkcs12ImportedFmt, "Portal").isNotBlank())
            assertTrue(String.format(locale, s.vmDuckDnsSavedWithIpFmt, "myhost.duckdns.org", "1.2.3.4").isNotBlank())
            assertTrue(String.format(locale, s.vmDuckDnsSavedDomainFmt, "myhost.duckdns.org").isNotBlank())
            assertTrue(String.format(locale, s.vmPublicCertActiveFmt, "myhost.duckdns.org", ":8443").isNotBlank())
            assertTrue(String.format(locale, s.vmAccountSavedFmt, "maria").isNotBlank())
            assertTrue(String.format(locale, s.vmAccountRemovedFmt, "maria").isNotBlank())
            assertTrue(String.format(locale, s.vmRecordSavedFmt, "notes", "k1").isNotBlank())
            assertTrue(String.format(locale, s.vmRecordDeletedFmt, "notes/k1").isNotBlank())
            assertTrue(String.format(locale, s.vmBfDataDeletedFmt, "familia").isNotBlank())
            assertTrue(String.format(locale, s.vmBfAccountRemovedFmt, "familia").isNotBlank())
            assertTrue(String.format(locale, s.vmBfPassUpdatedFmt, "familia").isNotBlank())
            assertTrue(String.format(locale, s.vmBfAccountCreatedFmt, "familia").isNotBlank())
            assertTrue(String.format(locale, s.vmPassUpdatedFmt, "maria").isNotBlank())
            assertTrue(String.format(locale, s.vmBfDataSavedFmt, "familia", 4L).isNotBlank())
            assertTrue(String.format(locale, s.vmBackupImportOkFmt, 2, 5).isNotBlank())
            assertTrue(String.format(locale, s.vmLogsExportOkFmt, 42).isNotBlank())
            assertTrue(String.format(locale, s.vmEdDefaultServerNameFmt, 1).isNotBlank())
            assertTrue(String.format(locale, s.vmEdStatusP12OkFmt, "cert.local").isNotBlank())
            assertTrue(String.format(locale, s.vmEdStatusPemOkFmt, "cert.local").isNotBlank())

            val summary = NotificationContentFormatter.format(
                activeServers = listOf(dummyServer),
                localIps = listOf("192.168.1.50"),
                showLinks = true,
                maxBackgroundPerformance = true,
                mdnsActive = true,
                bytesPerSec = 2048L,
                totalBytesSent = 4096L,
                totalRequests = 3L,
                activeConnections = 1,
                requestsPerSec = 2,
                showStats = true,
                strings = s
            )
            assertTrue(summary.title.contains("192.168.1.50"))
            assertTrue(summary.expandedText.contains(s.notifLinksOnlineHeader))
        }
    }

    @Test
    fun acmeDuckDnsAutoRenew7DaysWindowAnd5DayRetriesWithNotifications() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotif = Shadows.shadowOf(notifMgr)
        notifMgr.cancelAll()

        File(context.filesDir, "acme").deleteRecursively()
        val certManager = CertificateManager(context)
        val caBundle = certManager.getOrCreateLocalCa()

        var fixedNow = System.currentTimeMillis()
        val oneDayMs = 86_400_000L
        val mockIp = "192.168.1.88"
        var acmeShouldFail = false
        var certIssueCounter = 0

        val httpsServer = ServerInstance(
            id = "srv-auto-renew",
            name = "AutoRenew HTTPS",
            folderUri = context.filesDir.absolutePath,
            folderDisplayName = "files",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = 8443,
            hostnames = listOf("autorenew-test.duckdns.org"),
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            isEnabled = true
        )

        val fakeTransport = object : AcmeDuckDnsManager.AcmeHttpTransport {
            override fun execute(
                method: String,
                url: String,
                headers: Map<String, String>,
                body: ByteArray?
            ): AcmeDuckDnsManager.HttpResult {
                if (url.startsWith("https://duck.test/")) {
                    return AcmeDuckDnsManager.HttpResult(200, emptyMap(), "OK")
                }
                return when {
                    url.endsWith("/directory") -> AcmeDuckDnsManager.HttpResult(
                        200,
                        emptyMap(),
                        JSONObject()
                            .put("newNonce", "https://acme.test/new-nonce")
                            .put("newAccount", "https://acme.test/new-acct")
                            .put("newOrder", "https://acme.test/new-order")
                            .toString()
                    )
                    url.endsWith("/new-nonce") -> AcmeDuckDnsManager.HttpResult(
                        204,
                        mapOf("replay-nonce" to "nonce-1"),
                        ""
                    )
                    url.endsWith("/new-acct") -> AcmeDuckDnsManager.HttpResult(
                        201,
                        mapOf("location" to "https://acme.test/acct/1", "replay-nonce" to "nonce-2"),
                        JSONObject().put("status", "valid").toString()
                    )
                    url.endsWith("/new-order") -> {
                        if (acmeShouldFail) {
                            AcmeDuckDnsManager.HttpResult(
                                503,
                                mapOf("replay-nonce" to "nonce-err"),
                                JSONObject().put("detail", "ACME simulated outage").toString()
                            )
                        } else {
                            AcmeDuckDnsManager.HttpResult(
                                201,
                                mapOf("location" to "https://acme.test/order/1", "replay-nonce" to "nonce-3"),
                                JSONObject()
                                    .put("status", "valid")
                                    .put("authorizations", org.json.JSONArray())
                                    .put("finalize", "https://acme.test/finalize/1")
                                    .put("certificate", "https://acme.test/cert/1")
                                    .toString()
                            )
                        }
                    }
                    url.endsWith("/cert/1") -> {
                        certIssueCounter++
                        val leafBundle = X509SelfSignedGenerator.generateSignedByCa(
                            caPrivateKey = caBundle.privateKey,
                            caCertificate = caBundle.certificate,
                            commonName = "autorenew-test.duckdns.org",
                            dnsNames = listOf("autorenew-test.duckdns.org"),
                            ipAddresses = emptyList(),
                            validityDays = 90
                        )
                        fun toPem(c: X509Certificate): String {
                            val b64 = android.util.Base64.encodeToString(c.encoded, android.util.Base64.NO_WRAP)
                            return "-----BEGIN CERTIFICATE-----\n${b64.chunked(64).joinToString("\n")}\n-----END CERTIFICATE-----\n"
                        }
                        AcmeDuckDnsManager.HttpResult(
                            200,
                            mapOf("replay-nonce" to "nonce-4"),
                            toPem(leafBundle.certificate) + toPem(caBundle.certificate)
                        )
                    }
                    else -> AcmeDuckDnsManager.HttpResult(404, emptyMap(), "not found")
                }
            }
        }

        val outcomes = mutableListOf<AutoRenewalOutcome>()
        val manager = AcmeDuckDnsManager(
            context = context,
            certificateManager = certManager,
            duckDnsBaseUrl = "https://duck.test",
            acmeDirectoryUrl = "https://acme.test/directory",
            challengePropagationMs = 0L,
            pollIntervalMs = 5L,
            challengeTimeoutMs = 2_000L,
            httpTransport = fakeTransport,
            localIpProvider = { mockIp },
            clock = { fixedNow },
            onAutoRenewalOutcome = { outcome ->
                outcomes.add(outcome)
                AcmeRenewalNotifier.notifyOutcome(
                    context = context,
                    outcome = outcome,
                    language = com.example.data.settings.AppLanguage.PT
                )
            }
        )

        // 1. Default autoRenewEnabled is false and persists when toggled
        assertFalse(manager.state.value.autoRenewEnabled)
        manager.saveConfiguration(
            rawSubdomain = "autorenew-test",
            token = "token-secret-1234",
            tosAccepted = true,
            targetServerId = httpsServer.id,
            autoRenewEnabled = false
        ).getOrThrow()

        // Issue initial 90-day certificate manually
        assertTrue(manager.requestCertificateNow(httpsServer).isSuccess)
        val initialValidUntil = manager.state.value.certValidUntil
        assertTrue(initialValidUntil > fixedNow)
        assertEquals(1, certIssueCounter)

        // Advance to 5 days left while checkbox is OFF -> must NOT renew
        fixedNow = initialValidUntil - (5L * oneDayMs)
        assertFalse(
            "Disabled auto-renew must never renew automatically",
            manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true)
        )
        assertEquals(1, certIssueCounter)
        assertNull(AcmeRenewalNotifier.computeNextRenewalAlarmEpochMs(manager.state.value, fixedNow))

        // Enable checkbox while 10 days remain (> 7 days) -> must NOT renew yet
        fixedNow = initialValidUntil - (10L * oneDayMs)
        manager.setAutoRenewEnabled(true).getOrThrow()
        assertTrue(manager.state.value.autoRenewEnabled)
        assertFalse(
            "Must wait until <= 7 days remain before auto-renewing",
            manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true)
        )
        assertEquals(1, certIssueCounter)
        val scheduledBoundary = AcmeRenewalNotifier.computeNextRenewalAlarmEpochMs(manager.state.value, fixedNow)
        assertNotNull(scheduledBoundary)
        assertEquals(initialValidUntil - AcmeDuckDnsManager.RENEWAL_THRESHOLD_MS + 60_000L, scheduledBoundary)

        // Reload manager from disk -> autoRenewEnabled must persist as true
        val reloadedManager = AcmeDuckDnsManager(
            context = context,
            certificateManager = certManager,
            duckDnsBaseUrl = "https://duck.test",
            acmeDirectoryUrl = "https://acme.test/directory",
            challengePropagationMs = 0L,
            httpTransport = fakeTransport,
            localIpProvider = { mockIp },
            clock = { fixedNow }
        )
        assertTrue(reloadedManager.state.value.autoRenewEnabled)

        // 2. Enter 7-day window with failing ACME -> retries up to 5 days, 1x per 24h, notifying each failure
        acmeShouldFail = true
        fixedNow = initialValidUntil - (6L * oneDayMs) - (12L * 3_600_000L) // 6.5 days remaining

        for (dayAttempt in 1..5) {
            assertFalse(manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true))
            assertEquals(dayAttempt, manager.state.value.effectiveAutoRenewAttemptCount())
            assertEquals(dayAttempt, outcomes.size)
            val lastOutcome = outcomes.last() as AutoRenewalOutcome.Failure
            assertEquals(dayAttempt, lastOutcome.attempt)
            assertEquals(5, lastOutcome.maxAttempts)

            val posted = shadowNotif.getNotification(AcmeRenewalNotifier.NOTIFICATION_ID)
            assertNotNull("Failure notification must be posted on attempt $dayAttempt", posted)

            // Same day retry (e.g. 2h later) must be skipped
            assertFalse(manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true))
            assertEquals(dayAttempt, manager.state.value.effectiveAutoRenewAttemptCount())

            fixedNow += oneDayMs
        }

        // Day 6: attempts exhausted (5/5) -> no 6th attempt and alarm returns null
        assertFalse(manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true))
        assertEquals(5, outcomes.size)
        assertNull(AcmeRenewalNotifier.computeNextRenewalAlarmEpochMs(manager.state.value, fixedNow))

        // 3. Re-issue fresh cert manually -> resets retry counter for next cycle, then fail 1 day + succeed Day 2 -> notifies success!
        acmeShouldFail = false
        fixedNow = System.currentTimeMillis()
        assertTrue(manager.requestCertificateNow(httpsServer).isSuccess)
        assertEquals(0, manager.state.value.effectiveAutoRenewAttemptCount())
        val secondCertValidUntil = manager.state.value.certValidUntil

        outcomes.clear()
        notifMgr.cancelAll()

        // Enter 7-day window of second cert -> Day 1 fails
        acmeShouldFail = true
        fixedNow = secondCertValidUntil - (6L * oneDayMs)
        assertFalse(manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true))
        assertEquals(1, manager.state.value.effectiveAutoRenewAttemptCount())
        assertTrue(outcomes.last() is AutoRenewalOutcome.Failure)

        // Day 2 (+24h) -> ACME recovers and succeeds -> counter resets & success notification posted!
        acmeShouldFail = false
        fixedNow += oneDayMs
        assertTrue(manager.checkAndRenewIfNeeded(listOf(httpsServer), forceCheck = true))
        assertEquals(0, manager.state.value.effectiveAutoRenewAttemptCount())
        assertTrue("Expected Success outcome on recovery", outcomes.last() is AutoRenewalOutcome.Success)

        val successNotif = shadowNotif.getNotification(AcmeRenewalNotifier.NOTIFICATION_ID)
        assertNotNull("Success notification must be posted on renewal", successNotif)
        val extrasTitle = successNotif.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertEquals(com.example.ui.i18n.PtStrings.acmeNotifSuccessTitle, extrasTitle)
    }

    @Test
    fun pemChainWithBlankLinesPreservesFullChainAndRecoversFromAcmeFullchain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val certManager = CertificateManager(context)
        val ca = certManager.getOrCreateLocalCa()
        val leafBundle = X509SelfSignedGenerator.generateSignedByCa(
            caPrivateKey = ca.privateKey,
            caCertificate = ca.certificate,
            commonName = "babycare.example.org",
            dnsNames = listOf("babycare.example.org", "localhost"),
            ipAddresses = listOf("127.0.0.1"),
            validityDays = 90
        )

        fun toPem(cert: X509Certificate): String {
            val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n")
            return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----"
        }

        // Deliberately include blank lines between blocks (triggers Android Conscrypt truncation bugs)
        val pemChainWithBlanks = "${toPem(leafBundle.certificate)}\n\n\n${toPem(ca.certificate)}\n"
        val serverId = "srvPemChainTest"
        val stored = certManager.storePemChainAndPrivateKey(
            serverId = serverId,
            pemChain = pemChainWithBlanks,
            privateKey = leafBundle.privateKey
        )

        val sidecar = File(File(context.filesDir, "certs"), "$serverId.chain.pem")
        assertTrue("Expected sidecar chain PEM to be written", sidecar.exists())

        val dir = File(context.cacheDir, "site_pem_chain").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "index.html").writeText("<h1>Chain OK</h1>")
        val httpsPort = ServerSocket(0).use { it.localPort }

        val server = ServerInstance(
            id = serverId,
            name = "PEM Chain Test",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_pem_chain",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = listOf("babycare.example.org", "localhost"),
            sslEnabled = true,
            sslMode = SslMode.LETS_ENCRYPT,
            sslKeystorePath = stored.keystorePath,
            sslKeystorePassword = stored.password,
            isEnabled = true
        )

        val trustKs = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("ca", ca.certificate)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustKs) }
        val trustedSsl = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }

        val engine = HttpServerEngine(
            context = context,
            certificateManager = certManager,
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {}
        )

        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(250)

            // 1. Direct multi-block PEM chain served in full [leaf, ca]
            val conn1 = (URL("https://127.0.0.1:$httpsPort/").openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = trustedSsl.socketFactory
                setHostnameVerifier { _, _ -> true }
                connectTimeout = 4000
                readTimeout = 4000
            }
            assertEquals(200, conn1.responseCode)
            assertEquals("Expected full [leaf, ca] chain", 2, conn1.serverCertificates.size)
            conn1.disconnect()

            // 2. Simulate legacy leaf-only .p12 without sidecar, recovered automatically from acme/fullchain.pem
            val leafOnlyKs = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            leafOnlyKs.setKeyEntry(
                "server",
                leafBundle.privateKey,
                stored.password.toCharArray(),
                arrayOf(leafBundle.certificate)
            )
            File(stored.keystorePath).outputStream().use { out ->
                leafOnlyKs.store(out, stored.password.toCharArray())
            }
            assertTrue(sidecar.delete())

            val acmeDir = File(context.filesDir, "acme").apply { mkdirs() }
            val acmeFullChain = File(acmeDir, "fullchain.pem")
            acmeFullChain.writeText(pemChainWithBlanks, Charsets.UTF_8)

            assertTrue(engine.reloadPortSslContext(httpsPort, listOf(server)))
            val conn2 = (URL("https://127.0.0.1:$httpsPort/").openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = trustedSsl.socketFactory
                setHostnameVerifier { _, _ -> true }
                connectTimeout = 4000
                readTimeout = 4000
            }
            assertEquals(200, conn2.responseCode)
            assertEquals("Expected recovered [leaf, ca] chain from acme/fullchain.pem", 2, conn2.serverCertificates.size)
            assertTrue("Expected sidecar to be recreated on recovery", sidecar.exists())
            conn2.disconnect()
        } finally {
            engine.shutdownAll()
            certManager.deleteKeystore(serverId)
            File(File(context.filesDir, "acme"), "fullchain.pem").delete()
        }
    }

    @Test
    fun mimeTypesAndEngineServeWebmanifestAndJsonForPwa() {
        assertEquals(
            "application/manifest+json; charset=utf-8",
            com.example.server.MimeTypes.fromFilename("manifest.webmanifest")
        )
        assertEquals(
            "application/manifest+json; charset=utf-8",
            com.example.server.MimeTypes.knownForFilename("manifest.webmanifest")
        )
        assertEquals(
            "application/json; charset=utf-8",
            com.example.server.MimeTypes.fromFilename("manifest.json")
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "site_pwa_mime").apply {
            deleteRecursively()
            mkdirs()
        }
        val manifestBody = """{"name":"Baby Feed Care","display":"standalone"}"""
        File(dir, "manifest.webmanifest").writeText(manifestBody)
        File(dir, "manifest.json").writeText(manifestBody)

        val freePort = ServerSocket(0).use { it.localPort }
        val server = ServerInstance(
            id = "srvPwaMime",
            name = "PWA Mime Test",
            folderUri = dir.absolutePath,
            folderDisplayName = "site_pwa_mime",
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = freePort,
            hostnames = listOf("localhost"),
            sslEnabled = false,
            sslMode = SslMode.NONE,
            isEnabled = true
        )
        val engine = HttpServerEngine(
            context = context,
            certificateManager = CertificateManager(context),
            trafficMonitor = TrafficMonitor(),
            onPersistLog = {}
        )
        try {
            engine.syncActiveServers(listOf(server))
            Thread.sleep(200)

            val wm = fullHttpCall("http://127.0.0.1:$freePort/manifest.webmanifest", "GET")
            assertEquals(200, wm.code)
            assertTrue("Expected application/manifest+json, got ${wm.contentType}", wm.contentType.contains("application/manifest+json"))

            val mj = fullHttpCall("http://127.0.0.1:$freePort/manifest.json", "GET")
            assertEquals(200, mj.code)
            assertTrue("Expected application/json, got ${mj.contentType}", mj.contentType.contains("application/json"))
        } finally {
            engine.shutdownAll()
        }
    }
}




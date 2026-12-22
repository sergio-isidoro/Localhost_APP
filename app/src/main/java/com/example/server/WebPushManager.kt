package com.example.server

import android.content.Context
import android.util.Base64
import com.example.data.local.AppDatabase
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.ServerInstance
import com.example.data.model.TrafficLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.URL
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

/**
 * Web Push engine (RFC 8030 / RFC 8291 aes128gcm / RFC 8292 VAPID ES256)
 * storing each site's VAPID private key (`vapid.pem`) and push subscriptions/events (`state.json`)
 * inside `<site>/localhost-data/babycare/push/`, shared across instances serving the same folder.
 */
class WebPushManager(
    private val context: Context,
    private val database: AppDatabase,
    private val trafficMonitor: TrafficMonitor? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onScheduleUpdated: () -> Unit = {},
    private val siteStorage: SiteDataStorage = SiteDataStorage(context),
    private val serversProvider: () -> List<ServerInstance> = { emptyList() }
) {
    private val dao = database.babyFeedDao()
    private val random = SecureRandom()
    private val keyLock = Any()

    private val siteKeyPairs = ConcurrentHashMap<String, KeyPair>()
    private val knownSites = ConcurrentHashMap<String, ServerInstance>()

    @Volatile
    private var cachedLegacyKeyPair: KeyPair? = null

    @Volatile
    private var lastSiteKeyPair: KeyPair? = null

    data class PushSendOutcome(
        val endpoint: String,
        val username: String,
        val httpCode: Int,
        val responseBody: String,
        val removedDeadSub: Boolean = false
    )

    data class ScheduledEventInput(
        val id: String,
        val at: Long?,
        val title: String,
        val body: String,
        val silent: Boolean
    )

    val vapidDir: File
        get() = File(context.filesDir, "push").apply { mkdirs() }

    val publicKeyB64: String
        get() = base64UrlNoPad(ecPublicKeyToRaw65(getOrCreateVapidKeyPair().public as ECPublicKey))

    val vapidPublicKey: PublicKey
        get() = getOrCreateVapidKeyPair().public

    val vapidPrivateKey: PrivateKey
        get() = getOrCreateVapidKeyPair().private

    fun getPublicKeyB64(server: ServerInstance): String {
        return base64UrlNoPad(ecPublicKeyToRaw65(getOrCreateVapidKeyPair(server).public as ECPublicKey))
    }

    fun getOrCreateVapidKeyPair(server: ServerInstance): KeyPair {
        val folderKey = siteStorage.normalizeFolderKey(server.folderUri)
        if (folderKey.isBlank()) return getOrCreateVapidKeyPair()
        knownSites[folderKey] = server
        siteStorage.ensureBabyFeedMigrated(server, database)

        siteKeyPairs[folderKey]?.let { cached ->
            if (siteStorage.exists(server, "babycare", "push", "vapid.pem")) {
                lastSiteKeyPair = cached
                return cached
            }
            siteKeyPairs.remove(folderKey)
        }

        return siteStorage.withFolderLock(server.folderUri) {
            siteKeyPairs[folderKey]?.let { cached ->
                if (siteStorage.exists(server, "babycare", "push", "vapid.pem")) {
                    lastSiteKeyPair = cached
                    return@withFolderLock cached
                }
            }

            val existingPem = siteStorage.readTextAtomic(server, VAPID_PEM_PATH)
            if (!existingPem.isNullOrBlank()) {
                val loaded = runCatching { EcP256KeyCodec.loadKeyPairFromPkcs8Pem(existingPem) }.getOrNull()
                if (loaded != null) {
                    siteKeyPairs[folderKey] = loaded
                    lastSiteKeyPair = loaded
                    return@withFolderLock loaded
                }
            }

            // Generate fresh EC P-256 keypair and store PKCS#8 PEM inside site folder
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), random)
            val generated = kpg.generateKeyPair()
            val pem = EcP256KeyCodec.encodePrivateKeyPkcs8Pem(generated.private)
            siteStorage.writeTextAtomic(server, VAPID_PEM_PATH, pem, "application/x-pem-file")
            siteKeyPairs[folderKey] = generated
            lastSiteKeyPair = generated
            generated
        }
    }

    fun getOrCreateVapidKeyPair(): KeyPair {
        lastSiteKeyPair?.let { return it }
        cachedLegacyKeyPair?.let { return it }
        synchronized(keyLock) {
            lastSiteKeyPair?.let { return it }
            cachedLegacyKeyPair?.let { return it }
            val pk8File = File(vapidDir, "vapid.pk8")
            val pubFile = File(vapidDir, "vapid.pub")

            if (pk8File.exists()) {
                val loaded = runCatching {
                    val der = pk8File.readBytes()
                    if (pubFile.exists()) {
                        val kf = KeyFactory.getInstance("EC")
                        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(der))
                        val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                        KeyPair(pub, priv)
                    } else {
                        EcP256KeyCodec.loadKeyPairFromPkcs8Der(der)
                    }
                }.getOrNull()
                if (loaded != null) {
                    cachedLegacyKeyPair = loaded
                    return loaded
                }
            }

            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), random)
            val generated = kpg.generateKeyPair()
            pk8File.writeBytes(generated.private.encoded)
            pubFile.writeBytes(generated.public.encoded)
            cachedLegacyKeyPair = generated
            return generated
        }
    }

    fun clearCachedKeyForFolder(folderUri: String) {
        val key = siteStorage.normalizeFolderKey(folderUri)
        siteKeyPairs.remove(key)
    }

    // --- Site-scoped Push State (babycare/push/state.json) ---

    fun subscribe(
        server: ServerInstance,
        username: String,
        endpoint: String,
        p256dh: String,
        auth: String
    ): Boolean {
        if (!isValidSubscription(endpoint, p256dh, auth)) return false
        val folderKey = siteStorage.normalizeFolderKey(server.folderUri)
        if (folderKey.isBlank()) return subscribe(username, endpoint, p256dh, auth)
        knownSites[folderKey] = server
        siteStorage.ensureBabyFeedMigrated(server, database)

        val now = clock()
        siteStorage.withFolderLock(server.folderUri) {
            val state = readPushState(server)
            val subsObj = state.optJSONObject("subs") ?: JSONObject().also { state.put("subs", it) }

            // Ensure endpoint belongs exclusively to one account
            val userKeys = mutableListOf<String>()
            val iter = subsObj.keys()
            while (iter.hasNext()) userKeys.add(iter.next())
            for (u in userKeys) {
                val arr = subsObj.optJSONArray(u) ?: continue
                val filtered = JSONArray()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    if (item.optString("endpoint") != endpoint) {
                        filtered.put(item)
                    }
                }
                if (filtered.length() == 0) {
                    subsObj.remove(u)
                } else {
                    subsObj.put(u, filtered)
                }
            }

            val userArr = subsObj.optJSONArray(username) ?: JSONArray()
            val entry = JSONObject()
                .put("endpoint", endpoint)
                .put(
                    "keys",
                    JSONObject()
                        .put("p256dh", p256dh)
                        .put("auth", auth)
                )
                .put("added", now)
            userArr.put(entry)

            // Keep most recent MAX_SUBS_PER_USER
            val trimmedArr = if (userArr.length() > MAX_SUBS_PER_USER) {
                val list = mutableListOf<JSONObject>()
                for (i in 0 until userArr.length()) {
                    userArr.optJSONObject(i)?.let { list.add(it) }
                }
                val kept = list.sortedBy { it.optLong("added", 0L) }.takeLast(MAX_SUBS_PER_USER)
                JSONArray().apply { kept.forEach { put(it) } }
            } else {
                userArr
            }

            subsObj.put(username, trimmedArr)
            writePushState(server, state)
        }
        return true
    }

    fun unsubscribe(server: ServerInstance, username: String, endpoint: String) {
        if (endpoint.isBlank()) return
        val folderKey = siteStorage.normalizeFolderKey(server.folderUri)
        if (folderKey.isBlank()) {
            unsubscribe(username, endpoint)
            return
        }
        knownSites[folderKey] = server
        siteStorage.ensureBabyFeedMigrated(server, database)

        siteStorage.withFolderLock(server.folderUri) {
            val state = readPushState(server)
            val subsObj = state.optJSONObject("subs") ?: return@withFolderLock
            val arr = subsObj.optJSONArray(username) ?: return@withFolderLock
            val filtered = JSONArray()
            var removed = false
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (item.optString("endpoint") == endpoint) {
                    removed = true
                } else {
                    filtered.put(item)
                }
            }
            if (removed) {
                if (filtered.length() == 0) {
                    subsObj.remove(username)
                } else {
                    subsObj.put(username, filtered)
                }
                writePushState(server, state)
            }
        }
    }

    fun scheduleEvents(server: ServerInstance, username: String, events: List<ScheduledEventInput>) {
        val folderKey = siteStorage.normalizeFolderKey(server.folderUri)
        if (folderKey.isBlank()) {
            scheduleEvents(username, events)
            return
        }
        knownSites[folderKey] = server
        siteStorage.ensureBabyFeedMigrated(server, database)

        val limited = events.take(64)
        siteStorage.withFolderLock(server.folderUri) {
            val state = readPushState(server)
            val eventsObj = state.optJSONObject("events") ?: JSONObject().also { state.put("events", it) }
            val userEvents = eventsObj.optJSONObject(username) ?: JSONObject().also { eventsObj.put(username, it) }

            for (ev in limited) {
                val id = ev.id.trim().take(MAX_EVENT_ID_LENGTH)
                if (id.isEmpty()) continue
                if (ev.at == null || ev.at <= 0L) {
                    userEvents.remove(id)
                } else {
                    userEvents.put(
                        id,
                        JSONObject()
                            .put("at", ev.at)
                            .put("title", ev.title.take(MAX_TEXT_LENGTH))
                            .put("body", ev.body.take(MAX_TEXT_LENGTH))
                            .put("silent", ev.silent)
                    )
                }
            }

            // Enforce MAX_EVENTS_PER_USER keeping earliest upcoming `at` timestamps
            if (userEvents.length() > MAX_EVENTS_PER_USER) {
                val pairs = mutableListOf<Pair<String, Long>>()
                val iter = userEvents.keys()
                while (iter.hasNext()) {
                    val id = iter.next()
                    val at = userEvents.optJSONObject(id)?.optLong("at", Long.MAX_VALUE) ?: Long.MAX_VALUE
                    pairs.add(id to at)
                }
                val toDrop = pairs.sortedBy { it.second }.drop(MAX_EVENTS_PER_USER)
                toDrop.forEach { (id, _) -> userEvents.remove(id) }
            }

            if (userEvents.length() == 0) {
                eventsObj.remove(username)
            }
            writePushState(server, state)
        }
        onScheduleUpdated()
    }

    fun deleteUserPushState(server: ServerInstance, username: String) {
        val folderKey = siteStorage.normalizeFolderKey(server.folderUri)
        if (folderKey.isBlank()) return
        siteStorage.withFolderLock(server.folderUri) {
            if (!siteStorage.exists(server, "babycare", "push", "state.json")) return@withFolderLock
            val state = readPushState(server)
            var changed = false
            state.optJSONObject("subs")?.let { subs ->
                if (subs.has(username)) {
                    subs.remove(username)
                    changed = true
                }
            }
            state.optJSONObject("events")?.let { events ->
                if (events.has(username)) {
                    events.remove(username)
                    changed = true
                }
            }
            if (changed) {
                writePushState(server, state)
            }
        }
    }

    fun getPushSubs(server: ServerInstance, username: String? = null): List<BabyFeedPushSubscription> {
        val state = readPushState(server)
        return parseSubsFromState(state, username)
    }

    fun getPushEvents(server: ServerInstance, username: String? = null): List<BabyFeedPushEvent> {
        val state = readPushState(server)
        return parseEventsFromState(state, username)
    }

    fun getAllSitePushSubs(servers: List<ServerInstance> = collectDistinctSites()): List<BabyFeedPushSubscription> {
        val out = mutableListOf<BabyFeedPushSubscription>()
        val seenFolders = hashSetOf<String>()
        for (srv in servers) {
            val key = siteStorage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            out.addAll(runCatching { getPushSubs(srv) }.getOrDefault(emptyList()))
        }
        return out.sortedByDescending { it.added }
    }

    fun getAllSitePushEvents(servers: List<ServerInstance> = collectDistinctSites()): List<BabyFeedPushEvent> {
        val out = mutableListOf<BabyFeedPushEvent>()
        val seenFolders = hashSetOf<String>()
        for (srv in servers) {
            val key = siteStorage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            out.addAll(runCatching { getPushEvents(srv) }.getOrDefault(emptyList()))
        }
        return out.sortedBy { it.at }
    }

    // --- Legacy Room-backed overloads (for standalone unit tests without a ServerInstance) ---

    fun subscribe(username: String, endpoint: String, p256dh: String, auth: String): Boolean {
        if (!isValidSubscription(endpoint, p256dh, auth)) return false
        val now = clock()
        database.runInTransaction {
            dao.deletePushSub(endpoint)
            dao.upsertPushSub(
                BabyFeedPushSubscription(
                    endpoint = endpoint,
                    username = username,
                    p256dh = p256dh,
                    auth = auth,
                    added = now
                )
            )
            val subs = dao.getPushSubsForUser(username)
            if (subs.size > MAX_SUBS_PER_USER) {
                subs.take(subs.size - MAX_SUBS_PER_USER).forEach { old ->
                    dao.deletePushSub(old.endpoint)
                }
            }
        }
        return true
    }

    fun unsubscribe(username: String, endpoint: String) {
        if (endpoint.isBlank()) return
        database.runInTransaction {
            dao.deletePushSubForUser(endpoint, username)
        }
    }

    fun scheduleEvents(username: String, events: List<ScheduledEventInput>) {
        val limited = events.take(64)
        database.runInTransaction {
            for (ev in limited) {
                val id = ev.id.trim().take(MAX_EVENT_ID_LENGTH)
                if (id.isEmpty()) continue
                if (ev.at == null || ev.at <= 0L) {
                    dao.deletePushEvent(username, id)
                } else {
                    dao.upsertPushEvent(
                        BabyFeedPushEvent(
                            username = username,
                            id = id,
                            at = ev.at,
                            title = ev.title.take(MAX_TEXT_LENGTH),
                            body = ev.body.take(MAX_TEXT_LENGTH),
                            silent = if (ev.silent) 1 else 0
                        )
                    )
                }
            }
            val current = dao.getPushEventsForUser(username)
            if (current.size > MAX_EVENTS_PER_USER) {
                current.drop(MAX_EVENTS_PER_USER).forEach { overflow ->
                    dao.deletePushEvent(username, overflow.id)
                }
            }
        }
        onScheduleUpdated()
    }

    // --- Scheduler / Delivery ---

    fun getNextScheduledAt(): Long? {
        val now = clock()
        val sites = collectDistinctSites()
        if (sites.isEmpty()) {
            return dao.getNextPushEventAt(now)
        }
        var earliest: Long? = null
        for (site in sites) {
            val events = runCatching { getPushEvents(site) }.getOrDefault(emptyList())
            val nextForSite = events.filter { it.at >= now }.minOfOrNull { it.at }
            if (nextForSite != null && (earliest == null || nextForSite < earliest)) {
                earliest = nextForSite
            }
        }
        return earliest
    }

    fun processDueEvents(): Int {
        val now = clock()
        val sites = collectDistinctSites()
        if (sites.isEmpty()) {
            return processLegacyRoomDueEvents(now)
        }

        var processedCount = 0
        for (site in sites) {
            processedCount += runCatching { processDueEventsForSite(site, now) }.getOrDefault(0)
        }
        return processedCount
    }

    private fun processDueEventsForSite(server: ServerInstance, now: Long): Int {
        if (!siteStorage.exists(server, "babycare", "push", "state.json")) return 0
        val dueEvents = getPushEvents(server).filter { it.at <= now }
        if (dueEvents.isEmpty()) return 0

        val keyPair = runCatching { getOrCreateVapidKeyPair(server) }.getOrNull() ?: return 0
        var processedCount = 0

        for (event in dueEvents) {
            if (now - event.at > STALE_EVENT_CUTOFF_MS) {
                removeEventFromSiteState(server, event.username, event.id)
                processedCount++
                continue
            }

            val subs = getPushSubs(server, event.username)
            if (subs.isEmpty()) {
                removeEventFromSiteState(server, event.username, event.id)
                processedCount++
                continue
            }

            val tag = event.id.substringBefore(':')
            val payloadJson = JSONObject()
                .put("title", event.title)
                .put("body", event.body)
                .put("tag", tag)
                .put("silent", event.silent != 0)
                .toString()

            var anyHttpResponse = false
            for (sub in subs) {
                val outcome = sendToSubscription(
                    sub = sub,
                    payloadJson = payloadJson,
                    tagPath = "/push/${event.id}",
                    keyPair = keyPair,
                    onDeadSubscription = { deadEndpoint ->
                        removeEndpointFromSiteState(server, deadEndpoint)
                    }
                )
                if (outcome.httpCode > 0) {
                    anyHttpResponse = true
                }
            }
            if (anyHttpResponse) {
                removeEventFromSiteState(server, event.username, event.id)
                processedCount++
            }
        }
        return processedCount
    }

    private fun processLegacyRoomDueEvents(now: Long): Int {
        val dueEvents = dao.getDuePushEvents(now)
        if (dueEvents.isEmpty()) return 0

        var processedCount = 0
        for (event in dueEvents) {
            if (now - event.at > STALE_EVENT_CUTOFF_MS) {
                dao.deletePushEvent(event.username, event.id)
                processedCount++
                continue
            }

            val subs = dao.getPushSubsForUser(event.username)
            if (subs.isEmpty()) {
                dao.deletePushEvent(event.username, event.id)
                processedCount++
                continue
            }

            val tag = event.id.substringBefore(':')
            val payloadJson = JSONObject()
                .put("title", event.title)
                .put("body", event.body)
                .put("tag", tag)
                .put("silent", event.silent != 0)
                .toString()

            var anyHttpResponse = false
            for (sub in subs) {
                val outcome = sendToSubscription(sub, payloadJson, tagPath = "/push/${event.id}")
                if (outcome.httpCode > 0) {
                    anyHttpResponse = true
                }
            }
            if (anyHttpResponse) {
                dao.deletePushEvent(event.username, event.id)
                processedCount++
            }
        }
        return processedCount
    }

    fun sendTestToAllSubscriptions(): List<PushSendOutcome> {
        val sites = collectDistinctSites()
        val payloadJson = JSONObject()
            .put("title", "Baby Feed Care")
            .put("body", "Teste do LocalHost")
            .put("tag", "test")
            .put("silent", false)
            .toString()

        if (sites.isEmpty()) {
            val subs = dao.getAllPushSubs()
            if (subs.isEmpty()) return emptyList()
            return subs.map { sub ->
                sendToSubscription(sub, payloadJson, tagPath = "/push/test")
            }
        }

        val outcomes = mutableListOf<PushSendOutcome>()
        for (site in sites) {
            val subs = runCatching { getPushSubs(site) }.getOrDefault(emptyList())
            if (subs.isEmpty()) continue
            val keyPair = runCatching { getOrCreateVapidKeyPair(site) }.getOrNull() ?: continue
            for (sub in subs) {
                outcomes.add(
                    sendToSubscription(
                        sub = sub,
                        payloadJson = payloadJson,
                        tagPath = "/push/test",
                        keyPair = keyPair,
                        onDeadSubscription = { deadEndpoint ->
                            removeEndpointFromSiteState(site, deadEndpoint)
                        }
                    )
                )
            }
        }
        return outcomes
    }

    fun sendToSubscription(
        sub: BabyFeedPushSubscription,
        payloadJson: String,
        tagPath: String = "/push",
        keyPair: KeyPair = getOrCreateVapidKeyPair(),
        onDeadSubscription: (String) -> Unit = { dao.deletePushSub(it) }
    ): PushSendOutcome {
        val startNs = System.nanoTime()
        val payloadBytes = payloadJson.toByteArray(Charsets.UTF_8)
        val encryptedBody = runCatching {
            encryptAes128Gcm(
                payload = payloadBytes,
                uaPublicB64 = sub.p256dh,
                authB64 = sub.auth
            )
        }.getOrElse { err ->
            val msg = "Encrypt error: ${err.message ?: err.javaClass.simpleName}"
            recordPushTrafficLog(sub.endpoint, tagPath, 0, msg, startNs)
            return PushSendOutcome(sub.endpoint, sub.username, 0, msg)
        }

        val vapidAuth = runCatching {
            buildVapidAuthorizationHeader(sub.endpoint, keyPair = keyPair)
        }.getOrElse { err ->
            val msg = "VAPID error: ${err.message ?: err.javaClass.simpleName}"
            recordPushTrafficLog(sub.endpoint, tagPath, 0, msg, startNs)
            return PushSendOutcome(sub.endpoint, sub.username, 0, msg)
        }

        var conn: HttpsURLConnection? = null
        return try {
            val url = URL(sub.endpoint)
            conn = (url.openConnection() as? HttpsURLConnection)
                ?: throw IllegalStateException("Endpoint não suporta HTTPS")
            conn.requestMethod = "POST"
            conn.connectTimeout = HTTP_TIMEOUT_MS
            conn.readTimeout = HTTP_TIMEOUT_MS
            conn.doOutput = true
            conn.useCaches = false
            conn.setFixedLengthStreamingMode(encryptedBody.size)
            conn.setRequestProperty("Content-Encoding", "aes128gcm")
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setRequestProperty("TTL", "3600")
            conn.setRequestProperty("Urgency", "high")
            conn.setRequestProperty("Authorization", vapidAuth)
            conn.setRequestProperty("Content-Length", encryptedBody.size.toString())

            conn.outputStream.use { out ->
                out.write(encryptedBody)
                out.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = runCatching {
                stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            }.getOrDefault("")

            var removedDead = false
            if (code == 404 || code == 410) {
                runCatching { onDeadSubscription(sub.endpoint) }
                removedDead = true
            }
            if (code !in 200..299) {
                recordPushTrafficLog(
                    endpoint = sub.endpoint,
                    tagPath = tagPath,
                    statusCode = code,
                    detail = respText.take(240),
                    startNs = startNs
                )
            } else {
                recordPushTrafficLog(
                    endpoint = sub.endpoint,
                    tagPath = tagPath,
                    statusCode = code,
                    detail = "Push entregue (${sub.username})",
                    startNs = startNs
                )
            }
            PushSendOutcome(sub.endpoint, sub.username, code, respText, removedDead)
        } catch (err: Throwable) {
            val msg = err.message ?: err.javaClass.simpleName
            recordPushTrafficLog(sub.endpoint, tagPath, 0, msg.take(240), startNs)
            PushSendOutcome(sub.endpoint, sub.username, 0, msg)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun isValidSubscription(endpoint: String, p256dh: String, auth: String): Boolean {
        if (!endpoint.startsWith("https://") || endpoint.length > MAX_ENDPOINT_LENGTH) return false
        val p256Bytes = decodeBase64Url(p256dh) ?: return false
        val authBytes = decodeBase64Url(auth) ?: return false
        return p256Bytes.size == 65 && p256Bytes[0] == 0x04.toByte() && authBytes.size >= 16
    }

    private fun collectDistinctSites(): List<ServerInstance> {
        val merged = linkedMapOf<String, ServerInstance>()
        for (srv in serversProvider()) {
            val key = siteStorage.normalizeFolderKey(srv.folderUri)
            if (key.isNotBlank() && !merged.containsKey(key)) {
                merged[key] = srv
            }
        }
        for ((key, srv) in knownSites) {
            if (key.isNotBlank() && !merged.containsKey(key)) {
                merged[key] = srv
            }
        }
        return merged.values.toList()
    }

    private fun readPushState(server: ServerInstance): JSONObject {
        val raw = siteStorage.readTextAtomic(server, PUSH_STATE_PATH)
            ?: return JSONObject().put("subs", JSONObject()).put("events", JSONObject())
        val parsed = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        if (parsed.optJSONObject("subs") == null) parsed.put("subs", JSONObject())
        if (parsed.optJSONObject("events") == null) parsed.put("events", JSONObject())
        return parsed
    }

    private fun writePushState(server: ServerInstance, state: JSONObject) {
        siteStorage.writeTextAtomic(server, PUSH_STATE_PATH, state.toString(), "application/json")
        siteStorage.notifyChanged()
    }

    private fun removeEventFromSiteState(server: ServerInstance, username: String, eventId: String) {
        runCatching {
            siteStorage.withFolderLock(server.folderUri) {
                val state = readPushState(server)
                val eventsObj = state.optJSONObject("events") ?: return@withFolderLock
                val userEvents = eventsObj.optJSONObject(username) ?: return@withFolderLock
                if (userEvents.has(eventId)) {
                    userEvents.remove(eventId)
                    if (userEvents.length() == 0) {
                        eventsObj.remove(username)
                    }
                    writePushState(server, state)
                }
            }
        }
    }

    private fun removeEndpointFromSiteState(server: ServerInstance, endpoint: String) {
        runCatching {
            siteStorage.withFolderLock(server.folderUri) {
                val state = readPushState(server)
                val subsObj = state.optJSONObject("subs") ?: return@withFolderLock
                val users = mutableListOf<String>()
                val iter = subsObj.keys()
                while (iter.hasNext()) users.add(iter.next())
                var changed = false
                for (u in users) {
                    val arr = subsObj.optJSONArray(u) ?: continue
                    val filtered = JSONArray()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        if (item.optString("endpoint") == endpoint) {
                            changed = true
                        } else {
                            filtered.put(item)
                        }
                    }
                    if (filtered.length() == 0) {
                        subsObj.remove(u)
                    } else {
                        subsObj.put(u, filtered)
                    }
                }
                if (changed) {
                    writePushState(server, state)
                }
            }
        }
    }

    private fun parseSubsFromState(state: JSONObject, filterUser: String?): List<BabyFeedPushSubscription> {
        val subsObj = state.optJSONObject("subs") ?: return emptyList()
        val out = mutableListOf<BabyFeedPushSubscription>()
        val users = if (filterUser != null) listOf(filterUser) else buildList {
            val iter = subsObj.keys()
            while (iter.hasNext()) add(iter.next())
        }
        for (u in users) {
            val arr = subsObj.optJSONArray(u) ?: continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val endpoint = item.optString("endpoint")
                val keys = item.optJSONObject("keys")
                val p256dh = keys?.optString("p256dh") ?: ""
                val auth = keys?.optString("auth") ?: ""
                val added = item.optLong("added", 0L)
                if (endpoint.isNotBlank()) {
                    out.add(
                        BabyFeedPushSubscription(
                            endpoint = endpoint,
                            username = u,
                            p256dh = p256dh,
                            auth = auth,
                            added = added
                        )
                    )
                }
            }
        }
        return out.sortedBy { it.added }
    }

    private fun parseEventsFromState(state: JSONObject, filterUser: String?): List<BabyFeedPushEvent> {
        val eventsObj = state.optJSONObject("events") ?: return emptyList()
        val out = mutableListOf<BabyFeedPushEvent>()
        val users = if (filterUser != null) listOf(filterUser) else buildList {
            val iter = eventsObj.keys()
            while (iter.hasNext()) add(iter.next())
        }
        for (u in users) {
            val userMap = eventsObj.optJSONObject(u) ?: continue
            val iter = userMap.keys()
            while (iter.hasNext()) {
                val id = iter.next()
                val ev = userMap.optJSONObject(id) ?: continue
                out.add(
                    BabyFeedPushEvent(
                        username = u,
                        id = id,
                        at = ev.optLong("at", 0L),
                        title = ev.optString("title", ""),
                        body = ev.optString("body", ""),
                        silent = if (ev.optBoolean("silent", false)) 1 else 0
                    )
                )
            }
        }
        return out.sortedBy { it.at }
    }

    private fun recordPushTrafficLog(
        endpoint: String,
        tagPath: String,
        statusCode: Int,
        detail: String,
        startNs: Long
    ) {
        val host = runCatching { URL(endpoint).host }.getOrDefault("push-service")
        val durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        trafficMonitor?.recordRequest(
            TrafficLog(
                serverId = "web_push",
                serverName = "Web Push VAPID",
                method = "PUSH",
                host = host,
                path = tagPath,
                statusCode = statusCode,
                bytesSent = 0L,
                durationMs = durationMs,
                clientIp = "outbound",
                isHttps = true,
                userAgent = detail,
                mimeType = "application/octet-stream"
            )
        )
    }

    /**
     * RFC 8291 ("aes128gcm") encryption for Web Push payload.
     */
    fun encryptAes128Gcm(
        payload: ByteArray,
        uaPublicB64: String,
        authB64: String,
        explicitSalt: ByteArray? = null,
        explicitEphemeralKeyPair: KeyPair? = null
    ): ByteArray {
        val uaPublic = decodeBase64Url(uaPublicB64)
            ?: throw IllegalArgumentException("Invalid p256dh base64url")
        val authSecret = decodeBase64Url(authB64)
            ?: throw IllegalArgumentException("Invalid auth base64url")
        if (uaPublic.size != 65 || uaPublic[0] != 0x04.toByte()) {
            throw IllegalArgumentException("Invalid uaPublic point encoding")
        }

        val asKeyPair = explicitEphemeralKeyPair ?: run {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), random)
            kpg.generateKeyPair()
        }
        val asPublic = asKeyPair.public as ECPublicKey
        val asPublicRaw = ecPublicKeyToRaw65(asPublic)

        val uaX = BigInteger(1, uaPublic.copyOfRange(1, 33))
        val uaY = BigInteger(1, uaPublic.copyOfRange(33, 65))
        val ecSpec: ECParameterSpec = asPublic.params
        val uaPubKey = KeyFactory.getInstance("EC").generatePublic(
            ECPublicKeySpec(ECPoint(uaX, uaY), ecSpec)
        )

        val shared = KeyAgreement.getInstance("ECDH").apply {
            init(asKeyPair.private)
            doPhase(uaPubKey, true)
        }.generateSecret()

        val keyInfo = ByteArrayOutputStream().apply {
            write("WebPush: info".toByteArray(Charsets.UTF_8))
            write(0x00)
            write(uaPublic)
            write(asPublicRaw)
        }.toByteArray()
        val ikm = hkdfSha256(salt = authSecret, ikm = shared, info = keyInfo, length = 32)

        val salt = explicitSalt ?: ByteArray(16).also { random.nextBytes(it) }
        val cekInfo = "Content-Encoding: aes128gcm".toByteArray(Charsets.UTF_8) + byteArrayOf(0x00)
        val nonceInfo = "Content-Encoding: nonce".toByteArray(Charsets.UTF_8) + byteArrayOf(0x00)
        val cek = hkdfSha256(salt = salt, ikm = ikm, info = cekInfo, length = 16)
        val nonce = hkdfSha256(salt = salt, ikm = ikm, info = nonceInfo, length = 12)

        val paddedPlaintext = ByteArray(payload.size + 1)
        System.arraycopy(payload, 0, paddedPlaintext, 0, payload.size)
        paddedPlaintext[payload.size] = 0x02

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
        val ciphertext = cipher.doFinal(paddedPlaintext)

        return ByteArrayOutputStream().apply {
            write(salt) // 16 bytes
            write(byteArrayOf(0x00, 0x00, 0x10, 0x00)) // rs = 4096 uint32 BE
            write(0x41) // idlen = 65
            write(asPublicRaw) // 65 bytes
            write(ciphertext)
        }.toByteArray()
    }

    /**
     * RFC 8292 VAPID Authorization header (`vapid t=<jwt>.<sig>, k=<pub>`).
     */
    fun buildVapidAuthorizationHeader(
        endpoint: String,
        nowSeconds: Long = clock() / 1000L,
        keyPair: KeyPair = getOrCreateVapidKeyPair()
    ): String {
        val jwtAndSig = buildSignedVapidJwt(endpoint, nowSeconds, keyPair.private)
        val pubB64 = base64UrlNoPad(ecPublicKeyToRaw65(keyPair.public as ECPublicKey))
        return "vapid t=$jwtAndSig, k=$pubB64"
    }

    fun buildSignedVapidJwt(
        endpoint: String,
        nowSeconds: Long = clock() / 1000L,
        privateKey: PrivateKey = vapidPrivateKey
    ): String {
        val url = URL(endpoint)
        val portSuffix = if (url.port != -1) ":${url.port}" else ""
        val aud = "${url.protocol}://${url.host}$portSuffix"
        val headerB64 = base64UrlNoPad("""{"typ":"JWT","alg":"ES256"}""".toByteArray(Charsets.UTF_8))
        val claimsJson = JSONObject()
            .put("aud", aud)
            .put("exp", nowSeconds + VAPID_EXP_SECONDS)
            .put("sub", VAPID_SUBJECT)
            .toString()
        val claimsB64 = base64UrlNoPad(claimsJson.toByteArray(Charsets.UTF_8))
        val signingInput = "$headerB64.$claimsB64"

        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey, random)
            update(signingInput.toByteArray(Charsets.US_ASCII))
        }.sign()

        val raw64 = derEcdsaToRaw64(sig)
        val sigB64 = base64UrlNoPad(raw64)
        return "$signingInput.$sigB64"
    }

    companion object {
        private val VAPID_PEM_PATH = listOf("babycare", "push", "vapid.pem")
        private val PUSH_STATE_PATH = listOf("babycare", "push", "state.json")

        private const val MAX_ENDPOINT_LENGTH = 1000
        private const val MAX_SUBS_PER_USER = 10
        private const val MAX_EVENTS_PER_USER = 12
        private const val MAX_EVENT_ID_LENGTH = 64
        private const val MAX_TEXT_LENGTH = 200
        private const val STALE_EVENT_CUTOFF_MS = 3_600_000L
        private const val HTTP_TIMEOUT_MS = 10_000
        private const val VAPID_EXP_SECONDS = 43_200L
        private const val VAPID_SUBJECT = "mailto:babycare@example.com"

        fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
            val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
            val prk = hmacSha256(effectiveSalt, ikm)
            val tInput = ByteArray(info.size + 1)
            System.arraycopy(info, 0, tInput, 0, info.size)
            tInput[info.size] = 0x01
            val okm = hmacSha256(prk, tInput)
            return okm.copyOf(length)
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        fun ecPublicKeyToRaw65(publicKey: ECPublicKey): ByteArray {
            val point = publicKey.w
            val xBytes = toFixed32Bytes(point.affineX)
            val yBytes = toFixed32Bytes(point.affineY)
            return ByteArray(65).apply {
                this[0] = 0x04
                System.arraycopy(xBytes, 0, this, 1, 32)
                System.arraycopy(yBytes, 0, this, 33, 32)
            }
        }

        fun toFixed32Bytes(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val out = ByteArray(32)
            if (raw.size == 32) {
                System.arraycopy(raw, 0, out, 0, 32)
            } else if (raw.size > 32) {
                System.arraycopy(raw, raw.size - 32, out, 0, 32)
            } else {
                System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
            }
            return out
        }

        fun derEcdsaToRaw64(der: ByteArray): ByteArray {
            if (der.isEmpty() || der[0] != 0x30.toByte()) {
                throw IllegalArgumentException("Invalid DER ECDSA sequence")
            }
            var offset = 1
            val seqLenByte = der[offset++].toInt() and 0xFF
            if ((seqLenByte and 0x80) != 0) {
                val lenBytesCount = seqLenByte and 0x7F
                offset += lenBytesCount
            }
            if (der[offset++] != 0x02.toByte()) {
                throw IllegalArgumentException("Expected INTEGER for R")
            }
            val rLen = der[offset++].toInt() and 0xFF
            val rBytes = der.copyOfRange(offset, offset + rLen)
            offset += rLen

            if (der[offset++] != 0x02.toByte()) {
                throw IllegalArgumentException("Expected INTEGER for S")
            }
            val sLen = der[offset++].toInt() and 0xFF
            val sBytes = der.copyOfRange(offset, offset + sLen)

            val r32 = BigInteger(1, rBytes).let { toFixed32Bytes(it) }
            val s32 = BigInteger(1, sBytes).let { toFixed32Bytes(it) }
            return r32 + s32
        }

        fun raw64ToDerEcdsa(raw64: ByteArray): ByteArray {
            require(raw64.size == 64) { "Expected 64-byte R||S signature" }
            val r = BigInteger(1, raw64.copyOfRange(0, 32)).toByteArray()
            val s = BigInteger(1, raw64.copyOfRange(32, 64)).toByteArray()
            val totalInner = 2 + r.size + 2 + s.size
            return ByteArrayOutputStream().apply {
                write(0x30)
                if (totalInner >= 128) {
                    write(0x81)
                }
                write(totalInner)
                write(0x02); write(r.size); write(r)
                write(0x02); write(s.size); write(s)
            }.toByteArray()
        }

        fun base64UrlNoPad(bytes: ByteArray): String =
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        fun decodeBase64Url(value: String): ByteArray? {
            if (value.isBlank()) return null
            val trimmed = value.trim()
            val pad = (4 - (trimmed.length % 4)) % 4
            val padded = trimmed + "=".repeat(pad)
            return runCatching {
                Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP)
            }.getOrNull()
        }

        fun ecP256Params(): ECParameterSpec {
            val params = AlgorithmParameters.getInstance("EC")
            params.init(ECGenParameterSpec("secp256r1"))
            return params.getParameterSpec(ECParameterSpec::class.java)
        }
    }
}

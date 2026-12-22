package com.example.data.local

import android.content.Context
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import com.example.data.model.TrafficLog
import com.example.security.PasswordHasher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class BackupImportSummary(
    val hostedUsersImported: Int,
    val hostedRecordsImported: Int,
    val babyFeedUsersImported: Int,
    val babyFeedDataImported: Int
)

class ServerRepository(
    private val context: Context,
    private val serverDao: ServerDao,
    private val trafficLogDao: TrafficLogDao,
    private val backendDao: ServerBackendDao? = null,
    private val babyFeedDao: BabyFeedDao? = null
) {
    val servers: Flow<List<ServerInstance>> = serverDao.observeAll()
    val recentLogs: Flow<List<TrafficLog>> = trafficLogDao.observeRecentLogs()
    val allUsers: Flow<List<ServerUser>> = backendDao?.observeAllUsers() ?: flowOf(emptyList())
    val allRecords: Flow<List<ServerDataRecord>> = backendDao?.observeAllRecords() ?: flowOf(emptyList())
    val activeSessions: Flow<List<ServerSession>> = backendDao?.observeActiveSessions() ?: flowOf(emptyList())
    val babyFeedUsers: Flow<List<BabyFeedUser>> = babyFeedDao?.observeAllUsers() ?: flowOf(emptyList())
    val babyFeedData: Flow<List<BabyFeedData>> = babyFeedDao?.observeAllData() ?: flowOf(emptyList())
    val babyFeedSessions: Flow<List<BabyFeedSession>> = babyFeedDao?.observeAllSessions() ?: flowOf(emptyList())
    val babyFeedPushSubs: Flow<List<BabyFeedPushSubscription>> = babyFeedDao?.observeAllPushSubs() ?: flowOf(emptyList())
    val babyFeedPushEvents: Flow<List<BabyFeedPushEvent>> = babyFeedDao?.observeAllPushEvents() ?: flowOf(emptyList())

    suspend fun getAllServers(): List<ServerInstance> = serverDao.getAll()

    suspend fun getServerById(id: String): ServerInstance? = serverDao.getById(id)

    suspend fun saveServer(server: ServerInstance) {
        serverDao.upsert(server)
    }

    suspend fun setServerEnabled(id: String, enabled: Boolean) {
        serverDao.setEnabled(id, enabled)
    }

    suspend fun disableAllServers() {
        serverDao.disableAll()
    }

    suspend fun deleteServer(id: String) {
        serverDao.deleteById(id)
        backendDao?.deleteSessionsForServer(id)
        backendDao?.deleteUsersForServer(id)
        backendDao?.deleteRecordsForServer(id)
    }

    private val logsSincePrune = java.util.concurrent.atomic.AtomicInteger(0)

    suspend fun recordLog(log: TrafficLog) {
        trafficLogDao.insert(log)
        if (logsSincePrune.incrementAndGet() >= LOG_PRUNE_INTERVAL) {
            logsSincePrune.set(0)
            trafficLogDao.pruneOldLogs()
        }
    }

    suspend fun recordLogsBatch(logs: List<TrafficLog>) {
        if (logs.isEmpty()) return
        trafficLogDao.insertAll(logs)
        if (logsSincePrune.addAndGet(logs.size) >= LOG_PRUNE_INTERVAL) {
            logsSincePrune.set(0)
            trafficLogDao.pruneOldLogs()
        }
    }

    suspend fun clearLogs() {
        trafficLogDao.clearAll()
    }

    // --- Hosted Server Users / Logins ---

    suspend fun createOrRegisterUser(
        serverId: String,
        rawUsername: String,
        password: String,
        displayName: String = "",
        role: String = "user",
        overwriteIfExists: Boolean = false
    ): Result<ServerUser> {
        val dao = backendDao ?: return Result.failure(IllegalStateException("Backend storage indisponível."))
        val username = rawUsername.trim().lowercase(Locale.US)
        if (username.length < 2) {
            return Result.failure(IllegalArgumentException("O utilizador deve ter pelo menos 2 caracteres."))
        }
        if (password.length < 4) {
            return Result.failure(IllegalArgumentException("A palavra-passe deve ter pelo menos 4 caracteres."))
        }
        val existing = dao.getUser(serverId, username)
        if (existing != null && !overwriteIfExists) {
            return Result.failure(IllegalStateException("Utilizador '$username' já existe neste servidor."))
        }
        val salt = PasswordHasher.generateSalt()
        val hash = PasswordHasher.hashPassword(password, salt)
        val user = ServerUser(
            serverId = serverId,
            username = username,
            displayName = displayName.trim().ifBlank { username },
            role = role.trim().ifBlank { "user" },
            passwordSalt = salt,
            passwordHash = hash,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            lastLoginAt = existing?.lastLoginAt
        )
        dao.upsertUser(user)
        return Result.success(user)
    }

    suspend fun authenticateUser(
        serverId: String,
        rawUsername: String,
        password: String
    ): Result<Pair<ServerUser, ServerSession>> {
        val dao = backendDao ?: return Result.failure(IllegalStateException("Backend storage indisponível."))
        val username = rawUsername.trim().lowercase(Locale.US)
        val user = dao.getUser(serverId, username)
            ?: return Result.failure(IllegalArgumentException("Credenciais inválidas."))
        if (!PasswordHasher.verifyPassword(password, user.passwordSalt, user.passwordHash)) {
            return Result.failure(IllegalArgumentException("Credenciais inválidas."))
        }
        val now = System.currentTimeMillis()
        dao.updateLastLogin(serverId, username, now)
        dao.pruneExpiredSessions(now)
        val session = ServerSession(
            token = PasswordHasher.generateSessionToken(),
            serverId = serverId,
            username = user.username,
            displayName = user.displayName,
            role = user.role,
            createdAt = now,
            expiresAt = now + SESSION_TTL_MS
        )
        dao.upsertSession(session)
        return Result.success(user.copy(lastLoginAt = now) to session)
    }

    suspend fun resolveSession(serverId: String, token: String): ServerSession? {
        val dao = backendDao ?: return null
        if (token.isBlank()) return null
        val session = dao.getSession(serverId, token) ?: return null
        if (session.expiresAt <= System.currentTimeMillis()) {
            dao.deleteSession(token)
            return null
        }
        return session
    }

    suspend fun logoutSession(token: String) {
        if (token.isNotBlank()) {
            backendDao?.deleteSession(token)
        }
    }

    suspend fun deleteUser(serverId: String, username: String) {
        val clean = username.trim().lowercase(Locale.US)
        backendDao?.deleteSessionsForUser(serverId, clean)
        backendDao?.deleteUser(serverId, clean)
    }

    // --- Hosted Server Data Records ---

    suspend fun listCollections(serverId: String): List<Pair<String, Int>> {
        val dao = backendDao ?: return emptyList()
        return dao.getCollections(serverId).map { col ->
            col to dao.countCollectionRecords(serverId, col)
        }
    }

    suspend fun getRecords(serverId: String, collection: String): List<ServerDataRecord> {
        val dao = backendDao ?: return emptyList()
        return dao.getRecordsInCollection(serverId, normalizeCollection(collection))
    }

    suspend fun getRecord(serverId: String, collection: String, key: String): ServerDataRecord? {
        val dao = backendDao ?: return null
        return dao.getRecord(serverId, normalizeCollection(collection), key.trim())
    }

    suspend fun upsertRecord(
        serverId: String,
        collection: String,
        recordKey: String?,
        payloadJson: String,
        ownerUsername: String? = null
    ): ServerDataRecord {
        val dao = backendDao ?: throw IllegalStateException("Backend storage indisponível.")
        val cleanCollection = normalizeCollection(collection)
        val cleanKey = recordKey?.trim()?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString().take(12)
        val existing = dao.getRecord(serverId, cleanCollection, cleanKey)
        val now = System.currentTimeMillis()
        val record = ServerDataRecord(
            serverId = serverId,
            collection = cleanCollection,
            recordKey = cleanKey,
            ownerUsername = ownerUsername ?: existing?.ownerUsername,
            payloadJson = payloadJson,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        dao.upsertRecord(record)
        return record
    }

    suspend fun deleteRecord(serverId: String, collection: String, key: String): Boolean {
        val dao = backendDao ?: return false
        val cleanCollection = normalizeCollection(collection)
        val cleanKey = key.trim()
        val existing = dao.getRecord(serverId, cleanCollection, cleanKey) ?: return false
        dao.deleteRecord(serverId, cleanCollection, existing.recordKey)
        return true
    }

    suspend fun deleteCollection(serverId: String, collection: String) {
        backendDao?.deleteCollection(serverId, normalizeCollection(collection))
    }

    suspend fun deleteBabyFeedData(username: String) {
        babyFeedDao?.deleteData(username.trim().lowercase(Locale.US))
    }

    suspend fun deleteBabyFeedUser(username: String) {
        val clean = username.trim().lowercase(Locale.US)
        babyFeedDao?.deleteSessionsForUser(clean)
        babyFeedDao?.deletePushSubsForUser(clean)
        babyFeedDao?.deletePushEventsForUser(clean)
        babyFeedDao?.deleteData(clean)
        babyFeedDao?.deleteUser(clean)
    }

    suspend fun createOrUpdateBabyFeedUser(
        rawUsername: String,
        password: String,
        overwriteIfExists: Boolean = false
    ): Result<BabyFeedUser> {
        val dao = babyFeedDao ?: return Result.failure(IllegalStateException("Armazenamento /api indisponível."))
        val username = rawUsername.trim().lowercase(Locale.US)
        if (!BABYFEED_USERNAME_REGEX.matches(username)) {
            return Result.failure(IllegalArgumentException("Utilizador /api inválido (3–32 caracteres: a-z, 0-9, ., _, -)."))
        }
        if (password.length !in BABYFEED_PASSWORD_MIN..BABYFEED_PASSWORD_MAX) {
            return Result.failure(IllegalArgumentException("A palavra-passe /api deve ter entre 6 e 128 caracteres."))
        }
        val existing = dao.getUser(username)
        if (existing != null && !overwriteIfExists) {
            return Result.failure(IllegalStateException("A conta /api '@$username' já existe."))
        }
        val saltBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val spec = PBEKeySpec(password.toCharArray(), saltBytes, BABYFEED_PBKDF2_ITERATIONS, 32 * 8)
        val hashBytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        val user = BabyFeedUser(
            username = username,
            salt = saltBytes.joinToString("") { "%02x".format(it) },
            hash = hashBytes.joinToString("") { "%02x".format(it) },
            iterations = BABYFEED_PBKDF2_ITERATIONS,
            created = existing?.created ?: System.currentTimeMillis()
        )
        dao.upsertUser(user)
        return Result.success(user)
    }

    suspend fun updateBabyFeedData(username: String, rawJson: String): Result<BabyFeedData> {
        val dao = babyFeedDao ?: return Result.failure(IllegalStateException("Armazenamento /api indisponível."))
        val cleanUser = username.trim().lowercase(Locale.US)
        val trimmed = rawJson.trim()
        val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Os dados /api têm de ser um objeto JSON válido ({ ... })."))
        val existing = dao.getData(cleanUser)
        val updated = BabyFeedData(
            username = cleanUser,
            rev = (existing?.rev ?: 0) + 1,
            updated = System.currentTimeMillis(),
            json = parsed.toString()
        )
        dao.upsertData(updated)
        return Result.success(updated)
    }

    suspend fun exportBackupJson(): String {
        val serversList = serverDao.getAll()
        val serverNameMap = serversList.associate { it.id to it.name }
        val hostedUsers = backendDao?.getAllUsers().orEmpty()
        val hostedRecords = backendDao?.getAllRecords().orEmpty()
        val bfUsers = babyFeedDao?.getAllUsers().orEmpty()
        val bfData = babyFeedDao?.getAllData().orEmpty()

        val root = JSONObject()
            .put("format", "localhost_backup")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())

        val hostedUsersArr = JSONArray()
        hostedUsers.forEach { u ->
            hostedUsersArr.put(
                JSONObject()
                    .put("serverId", u.serverId)
                    .put("serverName", serverNameMap[u.serverId] ?: "")
                    .put("username", u.username)
                    .put("displayName", u.displayName)
                    .put("role", u.role)
                    .put("passwordSalt", u.passwordSalt)
                    .put("passwordHash", u.passwordHash)
                    .put("createdAt", u.createdAt)
                    .put("lastLoginAt", u.lastLoginAt ?: JSONObject.NULL)
            )
        }
        root.put("hostedUsers", hostedUsersArr)

        val hostedRecordsArr = JSONArray()
        hostedRecords.forEach { r ->
            hostedRecordsArr.put(
                JSONObject()
                    .put("serverId", r.serverId)
                    .put("serverName", serverNameMap[r.serverId] ?: "")
                    .put("collection", r.collection)
                    .put("recordKey", r.recordKey)
                    .put("ownerUsername", r.ownerUsername ?: JSONObject.NULL)
                    .put("payloadJson", r.payloadJson)
                    .put("createdAt", r.createdAt)
                    .put("updatedAt", r.updatedAt)
            )
        }
        root.put("hostedRecords", hostedRecordsArr)

        val bfUsersArr = JSONArray()
        bfUsers.forEach { u ->
            bfUsersArr.put(
                JSONObject()
                    .put("username", u.username)
                    .put("salt", u.salt)
                    .put("hash", u.hash)
                    .put("iterations", u.iterations)
                    .put("created", u.created)
                    .put("recoverySalt", u.recoverySalt)
                    .put("recoveryHash", u.recoveryHash)
                    .put("recoveryIterations", u.recoveryIterations)
            )
        }
        root.put("babyFeedUsers", bfUsersArr)

        val bfDataArr = JSONArray()
        bfData.forEach { d ->
            bfDataArr.put(
                JSONObject()
                    .put("username", d.username)
                    .put("rev", d.rev)
                    .put("updated", d.updated)
                    .put("json", d.json)
            )
        }
        root.put("babyFeedData", bfDataArr)

        return root.toString(2)
    }

    suspend fun importBackupJson(rawJson: String): Result<BackupImportSummary> = runCatching {
        val root = JSONObject(rawJson.trim())
        val serversList = serverDao.getAll()
        val serverIds = serversList.map { it.id }.toSet()
        val serverByName = serversList.associateBy { it.name.lowercase(Locale.US) }
        val fallbackServerId = serversList.firstOrNull()?.id

        fun resolveTargetServerId(rawId: String, rawName: String): String {
            if (rawId in serverIds) return rawId
            val byName = serverByName[rawName.trim().lowercase(Locale.US)]
            if (byName != null) return byName.id
            return fallbackServerId ?: rawId
        }

        var huCount = 0
        val hostedUsersArr = root.optJSONArray("hostedUsers")
        if (hostedUsersArr != null && backendDao != null) {
            for (i in 0 until hostedUsersArr.length()) {
                val obj = hostedUsersArr.optJSONObject(i) ?: continue
                val username = obj.optString("username").trim().lowercase(Locale.US)
                val salt = obj.optString("passwordSalt")
                val hash = obj.optString("passwordHash")
                if (username.isBlank() || salt.isBlank() || hash.isBlank()) continue
                val targetSrv = resolveTargetServerId(obj.optString("serverId"), obj.optString("serverName"))
                if (targetSrv.isBlank()) continue
                backendDao.upsertUser(
                    ServerUser(
                        serverId = targetSrv,
                        username = username,
                        displayName = obj.optString("displayName").ifBlank { username },
                        role = obj.optString("role").ifBlank { "user" },
                        passwordSalt = salt,
                        passwordHash = hash,
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                        lastLoginAt = if (obj.isNull("lastLoginAt")) null else obj.optLong("lastLoginAt")
                    )
                )
                huCount++
            }
        }

        var hrCount = 0
        val hostedRecordsArr = root.optJSONArray("hostedRecords")
        if (hostedRecordsArr != null && backendDao != null) {
            for (i in 0 until hostedRecordsArr.length()) {
                val obj = hostedRecordsArr.optJSONObject(i) ?: continue
                val collection = normalizeCollection(obj.optString("collection"))
                val recordKey = obj.optString("recordKey").trim()
                val payload = obj.optString("payloadJson")
                if (recordKey.isBlank() || payload.isBlank()) continue
                val targetSrv = resolveTargetServerId(obj.optString("serverId"), obj.optString("serverName"))
                if (targetSrv.isBlank()) continue
                backendDao.upsertRecord(
                    ServerDataRecord(
                        serverId = targetSrv,
                        collection = collection,
                        recordKey = recordKey,
                        ownerUsername = if (obj.isNull("ownerUsername")) null else obj.optString("ownerUsername").takeIf { it.isNotBlank() },
                        payloadJson = payload,
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
                hrCount++
            }
        }

        var bfuCount = 0
        val bfUsersArr = root.optJSONArray("babyFeedUsers")
        if (bfUsersArr != null && babyFeedDao != null) {
            for (i in 0 until bfUsersArr.length()) {
                val obj = bfUsersArr.optJSONObject(i) ?: continue
                val username = obj.optString("username").trim().lowercase(Locale.US)
                val salt = obj.optString("salt")
                val hash = obj.optString("hash")
                val iterations = obj.optInt("iterations", BABYFEED_PBKDF2_ITERATIONS)
                if (username.isBlank() || salt.isBlank() || hash.isBlank()) continue
                babyFeedDao.upsertUser(
                    BabyFeedUser(
                        username = username,
                        salt = salt,
                        hash = hash,
                        iterations = iterations,
                        created = obj.optLong("created", System.currentTimeMillis()),
                        recoverySalt = obj.optString("recoverySalt", ""),
                        recoveryHash = obj.optString("recoveryHash", ""),
                        recoveryIterations = obj.optInt("recoveryIterations", 0)
                    )
                )
                bfuCount++
            }
        }

        var bfdCount = 0
        val bfDataArr = root.optJSONArray("babyFeedData")
        if (bfDataArr != null && babyFeedDao != null) {
            for (i in 0 until bfDataArr.length()) {
                val obj = bfDataArr.optJSONObject(i) ?: continue
                val username = obj.optString("username").trim().lowercase(Locale.US)
                val dataJson = obj.optString("json")
                if (username.isBlank() || dataJson.isBlank()) continue
                babyFeedDao.upsertData(
                    BabyFeedData(
                        username = username,
                        rev = obj.optInt("rev", 1),
                        updated = obj.optLong("updated", System.currentTimeMillis()),
                        json = dataJson
                    )
                )
                bfdCount++
            }
        }

        BackupImportSummary(
            hostedUsersImported = huCount,
            hostedRecordsImported = hrCount,
            babyFeedUsersImported = bfuCount,
            babyFeedDataImported = bfdCount
        )
    }

    private fun normalizeCollection(raw: String): String {
        return raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]"), "_")
            .ifBlank { "default" }
    }

    fun provisionDemoFolder(folderSlug: String = "web_site", title: String = "Portal Web Local", hostHint: String = "web.local"): File {
        val dir = File(context.filesDir, "sites/$folderSlug").apply { mkdirs() }
        val assetsDir = File(dir, "assets").apply { mkdirs() }

        File(dir, "index.html").writeText(
            """
            <!DOCTYPE html>
            <html lang="pt">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$title</title>
              <link rel="stylesheet" href="/assets/style.css" />
            </head>
            <body>
              <main class="card">
                <span class="badge">SERVICO LOCAL ATIVO</span>
                <h1>$title</h1>
                <p>Servido do Android atraves de <code>$hostHint</code> com API integrada de <code>logins</code> e <code>dados</code>.</p>
                <div class="grid">
                  <div class="stat">
                    <span class="label">Estado</span>
                    <strong>Online via LocalHost</strong>
                  </div>
                  <div class="stat">
                    <span class="label">Endpoints</span>
                    <a href="/api-status.json">/api-status.json</a> &middot; <a href="/hello.py">/hello.py</a>
                  </div>
                </div>

                <section class="panel">
                  <h2>Autenticacao (/_api/auth)</h2>
                  <div id="authUser" class="muted">Sem sessao iniciada</div>
                  <div class="row">
                    <input id="user" placeholder="Utilizador (ex: maria)" />
                    <input id="pass" type="password" placeholder="Senha" />
                  </div>
                  <div class="row">
                    <button onclick="doAuth('register')">Registar</button>
                    <button class="secondary" onclick="doAuth('login')">Entrar</button>
                    <button class="ghost" onclick="doLogout()">Sair</button>
                  </div>
                </section>

                <section class="panel">
                  <h2>Guardar Dados (/_api/data/notes)</h2>
                  <div class="row">
                    <input id="noteTitle" placeholder="Titulo / Registo" />
                    <button onclick="saveNote()">Guardar</button>
                  </div>
                  <ul id="notesList" class="list"></ul>
                </section>
              </main>
              <script>
                let token = localStorage.getItem('lh_token') || '';
                async function api(path, opts = {}) {
                  const headers = { 'Content-Type': 'application/json', ...(opts.headers || {}) };
                  if (token) headers['Authorization'] = 'Bearer ' + token;
                  const r = await fetch(path, { ...opts, headers });
                  const data = await r.json().catch(() => ({}));
                  if (!r.ok) throw new Error(data.error || ('HTTP ' + r.status));
                  return data;
                }
                async function refreshAuth() {
                  const el = document.getElementById('authUser');
                  if (!token) { el.textContent = 'Sem sessao iniciada'; return; }
                  try {
                    const res = await api('/_api/auth/me');
                    el.textContent = 'Autenticado: ' + res.user.displayName + ' (@' + res.user.username + ')';
                  } catch { el.textContent = 'Sessao expirada'; token = ''; localStorage.removeItem('lh_token'); }
                }
                async function doAuth(mode) {
                  const username = document.getElementById('user').value.trim();
                  const password = document.getElementById('pass').value;
                  try {
                    const res = await api('/_api/auth/' + mode, {
                      method: 'POST',
                      body: JSON.stringify({ username, password, displayName: username })
                    });
                    token = res.token;
                    localStorage.setItem('lh_token', token);
                    await refreshAuth();
                  } catch (e) { alert(e.message); }
                }
                async function doLogout() {
                  try { await api('/_api/auth/logout', { method: 'POST' }); } catch {}
                  token = ''; localStorage.removeItem('lh_token');
                  await refreshAuth();
                }
                async function loadNotes() {
                  const ul = document.getElementById('notesList');
                  try {
                    const res = await api('/_api/data/notes');
                    ul.textContent = '';
                    const items = res.items || [];
                    if (!items.length) {
                      const li = document.createElement('li');
                      li.className = 'muted';
                      li.textContent = 'Sem registos guardados';
                      ul.appendChild(li);
                      return;
                    }
                    items.forEach(i => {
                      const li = document.createElement('li');
                      const span = document.createElement('span');
                      span.textContent = JSON.stringify(i.data);
                      const btn = document.createElement('button');
                      btn.className = 'ghost';
                      btn.textContent = 'x';
                      btn.addEventListener('click', () => delNote(i.key));
                      li.appendChild(span);
                      li.appendChild(btn);
                      ul.appendChild(li);
                    });
                  } catch {}
                }
                async function saveNote() {
                  const text = document.getElementById('noteTitle').value.trim();
                  if (!text) return;
                  await api('/_api/data/notes', { method: 'POST', body: JSON.stringify({ text }) });
                  document.getElementById('noteTitle').value = '';
                  await loadNotes();
                }
                async function delNote(key) {
                  await api('/_api/data/notes/' + encodeURIComponent(key), { method: 'DELETE' });
                  await loadNotes();
                }
                refreshAuth(); loadNotes();
              </script>
            </body>
            </html>
            """.trimIndent()
        )

        File(assetsDir, "style.css").writeText(
            """
            body {
              margin: 0;
              min-height: 100vh;
              display: grid;
              place-items: center;
              font-family: system-ui, -apple-system, sans-serif;
              background: #0b1117;
              color: #f1f5f9;
              padding: 16px;
            }
            .card {
              width: 100%;
              max-width: 560px;
              padding: 24px;
              border-radius: 16px;
              background: #111923;
              border: 1px solid #2b3a4e;
              box-shadow: 0 24px 48px rgba(0, 0, 0, 0.45);
            }
            .badge {
              display: inline-block;
              padding: 4px 10px;
              border-radius: 999px;
              background: #064e3b;
              color: #34d399;
              font-size: 11px;
              font-weight: 700;
              letter-spacing: 0.08em;
            }
            code, a { color: #22d3ee; }
            .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-top: 14px; }
            .stat { background: #182230; padding: 12px; border-radius: 10px; }
            .label { display: block; font-size: 11px; color: #94a3b8; margin-bottom: 4px; }
            .panel { margin-top: 16px; padding: 14px; border-radius: 12px; background: #151e2a; border: 1px solid #223042; }
            .panel h2 { margin: 0 0 8px; font-size: 14px; color: #34d399; }
            .row { display: flex; gap: 8px; margin-top: 8px; flex-wrap: wrap; }
            input { flex: 1; min-width: 120px; padding: 8px 10px; border-radius: 8px; border: 1px solid #2b3a4e; background: #0b1117; color: #f1f5f9; }
            button { padding: 8px 12px; border-radius: 8px; border: 0; background: #10b981; color: #052e20; font-weight: 700; cursor: pointer; }
            button.secondary { background: #22d3ee; color: #082f49; }
            button.ghost { background: transparent; border: 1px solid #334155; color: #cbd5e1; }
            .muted { font-size: 12px; color: #94a3b8; }
            .list { list-style: none; padding: 0; margin: 10px 0 0; display: grid; gap: 6px; }
            .list li { display: flex; justify-content: space-between; align-items: center; gap: 8px; background: #0b1117; padding: 8px 10px; border-radius: 8px; font-size: 12px; }
            """.trimIndent()
        )

        File(dir, "api-status.json").writeText(
            """
            {
              "service": "$title",
              "host": "$hostHint",
              "status": "healthy",
              "engine": "LocalHost Android HTTP/TLS",
              "api": {
                "auth": ["POST /_api/auth/register", "POST /_api/auth/login", "GET /_api/auth/me", "POST /_api/auth/logout"],
                "data": ["GET /_api/data", "GET|POST /_api/data/{collection}", "GET|PUT|PATCH|DELETE /_api/data/{collection}/{key}"]
              }
            }
            """.trimIndent()
        )

        File(dir, "hello.py").writeText(
            """
            from datetime import datetime
            import html
            import json

            def handle(req):
                nome = req["query"].get("nome", "Visitante")
                nome_safe = html.escape(str(nome))
                notas = db.list("notes") if "db" in globals() else []
                agora = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
                if req["query"].get("format") == "json":
                    return {
                        "status": 200,
                        "body": {
                            "ok": True,
                            "host": req["host"],
                            "mensagem": f"Olá do Python, {nome}!",
                            "hora": agora,
                            "total_notas": len(notas)
                        }
                    }
                return f'''<!DOCTYPE html>
            <html lang="pt"><head><meta charset="UTF-8"><title>Python Local</title>
            <link rel="stylesheet" href="/assets/style.css"></head>
            <body><main class="card">
              <span class="badge">PYTHON ATIVO</span>
              <h1>Olá, {nome_safe}!</h1>
              <p>Executado diretamente de <code>hello.py</code> em <strong>$hostHint</strong> às <code>{agora}</code>.</p>
              <p>Registos na coleção <code>notes</code>: <strong>{len(notas)}</strong></p>
              <p><a href="/hello.py?format=json">Ver resposta JSON</a> &middot; <a href="/">Voltar ao Portal</a></p>
            </main></body></html>'''
            """.trimIndent()
        )

        return dir
    }

    companion object {
        private const val SESSION_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        private const val LOG_PRUNE_INTERVAL = 200
        private val BABYFEED_USERNAME_REGEX = Regex("^[a-z0-9._-]{3,32}$")
        private const val BABYFEED_PASSWORD_MIN = 6
        private const val BABYFEED_PASSWORD_MAX = 128
        private const val BABYFEED_PBKDF2_ITERATIONS = 240_000
    }
}

package com.example.server

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.example.data.model.ServerInstance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.StandardSocketOptions
import java.util.concurrent.ConcurrentHashMap

data class MdnsStatus(
    val isResponderRunning: Boolean = false,
    val activeHosts: List<String> = emptyList(),
    val errorMessage: String? = null
)

/**
 * Advertises active server instances via Android NsdManager (DNS-SD) and
 * an RFC 6762 mDNS A-record responder on 224.0.0.251:5353 (and ff02::fb:5353) for custom *.local hostnames.
 */
class MdnsAdvertiser(private val context: Context) {

    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val registrations = ConcurrentHashMap<String, NsdManager.RegistrationListener>()
    private val activeLocalHosts = ConcurrentHashMap<String, Int>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(MdnsStatus())
    val status: StateFlow<MdnsStatus> = _status.asStateFlow()

    private var responderJob: Job? = null
    private var multicastSocket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val syncLock = Any()
    @Volatile
    private var forceRefreshRequested: Boolean = false
    @Volatile
    private var forceRebindSocketRequested: Boolean = false
    @Volatile
    private var announceNowRequested: Boolean = false
    @Volatile
    private var burstAnnounceRequested: Boolean = false
    @Volatile
    private var periodicAnnounceEnabled: Boolean = true

    internal data class MdnsQuestion(
        val name: String,
        val qType: Int,
        val qClass: Int,
        val unicastResponse: Boolean
    )

    internal data class ParsedMdnsQuery(
        val transactionId: Int,
        val questions: List<MdnsQuestion>
    )

    fun syncServers(activeServers: List<ServerInstance>) {
        synchronized(syncLock) {
            stopAllNsd()
            activeLocalHosts.clear()

            val mdnsServers = activeServers.filter { it.mdnsEnabled }
            if (mdnsServers.isEmpty()) {
                stopResponder()
                _status.value = MdnsStatus()
                return
            }

            mdnsServers.forEach { server ->
                server.hostnames.forEachIndexed { idx, rawHost ->
                    val host = rawHost.trim().lowercase().trimEnd('.')
                    if (host.isNotBlank()) {
                        activeLocalHosts[host] = server.port
                        registerNsd(server, host, idx)
                    }
                }
            }

            if (activeLocalHosts.isNotEmpty()) {
                announceNowRequested = true
                if (responderJob?.isActive != true) {
                    startResponder()
                } else {
                    _status.value = _status.value.copy(
                        activeHosts = activeLocalHosts.keys.sorted()
                    )
                }
            } else {
                stopResponder()
                _status.value = MdnsStatus()
            }
        }
    }

    fun onNetworkChanged() {
        synchronized(syncLock) {
            forceRefreshRequested = true
            announceNowRequested = true
            burstAnnounceRequested = true
            if (activeLocalHosts.isNotEmpty() && responderJob?.isActive != true) {
                startResponder()
            }
        }
    }

    fun setPeriodicAnnounceEnabled(enabled: Boolean) {
        periodicAnnounceEnabled = enabled
    }

    fun triggerReannounce() {
        onNetworkChanged()
    }

    fun rebindResponderSocket() {
        synchronized(syncLock) {
            if (activeLocalHosts.isEmpty()) return
            forceRebindSocketRequested = true
            forceRefreshRequested = true
            announceNowRequested = true
            burstAnnounceRequested = true
            val currentSock = multicastSocket
            if (responderJob?.isActive != true || currentSock == null || currentSock.isClosed) {
                startResponder()
            } else {
                scope.launch {
                    runCatching { currentSock.close() }
                }
            }
        }
    }

    fun ensureResponderAlive(forceRebind: Boolean = false) {
        if (forceRebind) {
            rebindResponderSocket()
            return
        }
        synchronized(syncLock) {
            if (activeLocalHosts.isNotEmpty()) {
                val socketClosed = multicastSocket?.isClosed == true
                if (responderJob?.isActive != true || socketClosed) {
                    startResponder()
                } else {
                    forceRefreshRequested = true
                    announceNowRequested = true
                }
            }
        }
    }

    fun shutdown() {
        synchronized(syncLock) {
            stopAllNsd()
            activeLocalHosts.clear()
            stopResponder()
            _status.value = MdnsStatus()
        }
    }

    private fun registerNsd(server: ServerInstance, hostname: String, idx: Int) {
        val mgr = nsdManager ?: return
        val label = hostname.removeSuffix(".local")
            .replace(Regex("[^a-zA-Z0-9-]"), "-")
            .take(40)
            .ifBlank { "localhost" }

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = if (server.port == 80 || server.port == 443) label else "$label-${server.port}"
            serviceType = if (server.sslEnabled) "_https._tcp." else "_http._tcp."
            port = server.port
            setAttribute("host", hostname)
            setAttribute("server", server.name)
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }

        val key = "${server.id}_${idx}_$hostname"
        runCatching {
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
            registrations[key] = listener
        }
    }

    private fun stopAllNsd() {
        val mgr = nsdManager ?: return
        val entries = registrations.entries.toList()
        registrations.clear()
        entries.forEach { (_, listener) ->
            runCatching { mgr.unregisterService(listener) }
        }
    }

    private fun startResponder() {
        responderJob?.cancel()
        responderJob = scope.launch {
            try {
                while (isActive && activeLocalHosts.isNotEmpty()) {
                    var activeSock: MulticastSocket? = null
                    val result = try {
                        val lock = wifiManager?.createMulticastLock("LocalHostMdnsLock")?.apply {
                            setReferenceCounted(false)
                            acquire()
                        }
                        multicastLock = lock
                        val groupV4 = InetAddress.getByName("224.0.0.251")
                        val groupV4Addr = InetSocketAddress(groupV4, 5353)
                        val groupV6 = runCatching { InetAddress.getByName("ff02::fb") }.getOrNull()
                        val groupV6Addr = groupV6?.let { InetSocketAddress(it, 5353) }

                        val sock = MulticastSocket(null).apply {
                            reuseAddress = true
                            enableReusePortSafely(this)
                            bind(InetSocketAddress(5353))
                            // RFC 6762 §11 requires TTL = 255 for mDNS packets
                            runCatching { timeToLive = 255 }
                            soTimeout = 1000
                        }
                        activeSock = sock
                        val joinedV4 = mutableMapOf<String, NetworkInterface>()
                        val joinedV6 = mutableMapOf<String, NetworkInterface>()
                        var activeIfaces = refreshMulticastInterfaces(sock, groupV4Addr, groupV4, joinedV4, groupV6Addr, joinedV6)
                        multicastSocket = sock

                        _status.value = MdnsStatus(
                            isResponderRunning = true,
                            activeHosts = activeLocalHosts.keys.sorted(),
                            errorMessage = null
                        )

                        val buf = ByteArray(2048)
                        var lastJoinRefreshMs = System.currentTimeMillis()
                        var lastAnnounceMs = 0L
                        announceNowRequested = true
                        burstAnnounceRequested = true

                        while (isActive && !sock.isClosed && activeLocalHosts.isNotEmpty()) {
                            if (forceRebindSocketRequested) {
                                break
                            }
                            val now = System.currentTimeMillis()
                            if (forceRefreshRequested || now - lastJoinRefreshMs > 25_000L) {
                                forceRefreshRequested = false
                                runCatching {
                                    if (multicastLock?.isHeld != true) {
                                        multicastLock?.acquire()
                                    }
                                }
                                activeIfaces = refreshMulticastInterfaces(sock, groupV4Addr, groupV4, joinedV4, groupV6Addr, joinedV6)
                                lastJoinRefreshMs = now
                            }

                            if (announceNowRequested || (periodicAnnounceEnabled && now - lastAnnounceMs > 18_000L)) {
                                val sendBurst = burstAnnounceRequested
                                announceNowRequested = false
                                burstAnnounceRequested = false
                                lastAnnounceMs = now
                                runCatching {
                                    if (multicastLock?.isHeld != true) {
                                        multicastLock?.acquire()
                                    }
                                }
                                sendUnsolicitedAnnouncements(sock, groupV4, activeIfaces)
                                if (sendBurst) {
                                    kotlinx.coroutines.delay(140L)
                                    if (isActive && !sock.isClosed && !forceRebindSocketRequested) {
                                        sendUnsolicitedAnnouncements(sock, groupV4, activeIfaces)
                                    }
                                }
                            }

                            val packet = DatagramPacket(buf, buf.size)
                            val received = runCatching {
                                sock.receive(packet)
                                true
                            }.getOrDefault(false)
                            if (!received) continue

                            val data = packet.data.copyOfRange(0, packet.length)
                            val query = parseMdnsQuery(data) ?: continue

                            val matchingQuestions = query.questions.filter { q ->
                                val normalized = q.name.lowercase().trimEnd('.')
                                (q.qType == QTYPE_A || q.qType == QTYPE_AAAA || q.qType == QTYPE_ANY) &&
                                    activeLocalHosts.containsKey(normalized)
                            }
                            if (matchingQuestions.isEmpty()) continue

                            val replyIpV4 = resolveReplyIpForSender(packet.address, activeIfaces)
                                ?: NetworkUtils.getPrimaryLocalIp().takeIf { it != "127.0.0.1" }
                            val replyIpV6 = resolveReplyIpv6ForSender(packet.address, activeIfaces)
                            if (replyIpV4 == null && replyIpV6 == null) continue

                            matchingQuestions.distinctBy { "${it.name.lowercase().trimEnd('.')}:${it.qType}" }.forEach { q ->
                                val normalized = q.name.lowercase().trimEnd('.')
                                val isLegacyUnicast = packet.port != 5353
                                val wantsA = (q.qType == QTYPE_A || q.qType == QTYPE_ANY) && replyIpV4 != null
                                val wantsAAAA = (q.qType == QTYPE_AAAA || q.qType == QTYPE_ANY) && replyIpV6 != null

                                if (wantsA) {
                                    val response = buildMdnsARecordResponse(
                                        transactionId = if (isLegacyUnicast) query.transactionId else 0,
                                        hostname = normalized,
                                        ipv4 = replyIpV4!!,
                                        includeQuestion = isLegacyUnicast
                                    )
                                    if (isLegacyUnicast || q.unicastResponse) {
                                        val unicastPacket = DatagramPacket(
                                            response,
                                            response.size,
                                            packet.address,
                                            packet.port
                                        )
                                        runCatching { sock.send(unicastPacket) }
                                    }
                                    if (!isLegacyUnicast) {
                                        val sentViaIfaces = sendMulticastOnInterfaces(
                                            sock = sock,
                                            group = groupV4,
                                            response = response,
                                            activeIfaces = activeIfaces
                                        )
                                        if (!sentViaIfaces) {
                                            runCatching {
                                                sock.send(DatagramPacket(response, response.size, groupV4, 5353))
                                            }
                                        }
                                    }
                                }

                                if (wantsAAAA) {
                                    val response6 = buildMdnsAAAARecordResponse(
                                        transactionId = if (isLegacyUnicast) query.transactionId else 0,
                                        hostname = normalized,
                                        ipv6 = replyIpV6!!,
                                        includeQuestion = isLegacyUnicast
                                    )
                                    if (isLegacyUnicast || q.unicastResponse) {
                                        val unicastPacket = DatagramPacket(
                                            response6,
                                            response6.size,
                                            packet.address,
                                            packet.port
                                        )
                                        runCatching { sock.send(unicastPacket) }
                                    }
                                    if (!isLegacyUnicast && groupV6 != null) {
                                        val sentV6 = sendMulticastOnInterfaces(
                                            sock = sock,
                                            group = groupV6,
                                            response = response6,
                                            activeIfaces = activeIfaces
                                        )
                                        if (!sentV6) {
                                            runCatching {
                                                sock.send(DatagramPacket(response6, response6.size, groupV6, 5353))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Result.success(Unit)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Result.failure(t)
                    } finally {
                        runCatching { activeSock?.close() }
                        if (multicastSocket === activeSock) {
                            multicastSocket = null
                        }
                    }

                    if (forceRebindSocketRequested && isActive && activeLocalHosts.isNotEmpty()) {
                        forceRebindSocketRequested = false
                        announceNowRequested = true
                        burstAnnounceRequested = true
                        runCatching {
                            if (multicastLock?.isHeld == true) {
                                multicastLock?.release()
                            }
                        }
                        multicastLock = null
                        kotlinx.coroutines.delay(100L)
                        continue
                    }
                    if (result.isFailure && isActive && activeLocalHosts.isNotEmpty()) {
                        val err = result.exceptionOrNull()
                        _status.value = MdnsStatus(
                            isResponderRunning = false,
                            activeHosts = activeLocalHosts.keys.sorted(),
                            errorMessage = err?.message ?: "A recuperar mDNS após alteração de rede..."
                        )
                        kotlinx.coroutines.delay(1500L)
                    } else {
                        break
                    }
                }
            } finally {
                runCatching { multicastSocket?.close() }
                multicastSocket = null
                runCatching {
                    if (multicastLock?.isHeld == true) {
                        multicastLock?.release()
                    }
                }
                multicastLock = null
            }
        }
    }

    private fun enableReusePortSafely(sock: MulticastSocket) {
        runCatching {
            val method = sock.javaClass.getMethod("setOption", java.net.SocketOption::class.java, Any::class.java)
            method.invoke(sock, StandardSocketOptions.SO_REUSEPORT, true)
        }
    }

    private fun sendUnsolicitedAnnouncements(
        sock: MulticastSocket,
        groupV4: InetAddress,
        activeIfaces: List<NetworkInterface>
    ) {
        val hosts = activeLocalHosts.keys.toList()
        if (hosts.isEmpty()) return
        val fallbackIp = NetworkUtils.getPrimaryLocalIp().takeIf { it != "127.0.0.1" }
        val sortedIfaces = activeIfaces.sortedByDescending { NetworkUtils.interfacePriority(it.name) }
        for (host in hosts) {
            var announcedAny = false
            for (iface in sortedIfaces) {
                val ifaceIp = pickPreferredIpv4(iface) ?: continue
                val response = buildMdnsARecordResponse(
                    transactionId = 0,
                    hostname = host,
                    ipv4 = ifaceIp,
                    includeQuestion = false
                )
                val ok = runCatching {
                    sock.networkInterface = iface
                    sock.send(DatagramPacket(response, response.size, groupV4, 5353))
                    true
                }.getOrDefault(false)
                if (ok) announcedAny = true
            }
            if (!announcedAny && fallbackIp != null) {
                val response = buildMdnsARecordResponse(
                    transactionId = 0,
                    hostname = host,
                    ipv4 = fallbackIp,
                    includeQuestion = false
                )
                runCatching {
                    sock.send(DatagramPacket(response, response.size, groupV4, 5353))
                }
            }
        }
    }

    private fun refreshMulticastInterfaces(
        sock: MulticastSocket,
        groupV4Addr: InetSocketAddress,
        groupV4: InetAddress,
        joinedV4: MutableMap<String, NetworkInterface>,
        groupV6Addr: InetSocketAddress?,
        joinedV6: MutableMap<String, NetworkInterface>
    ): List<NetworkInterface> {
        val allIfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }
            .getOrNull()
            .orEmpty()
            .sortedByDescending { NetworkUtils.interfacePriority(it.name) }

        val activeV4 = reconcileJoinedInterfaces(
            currentlyJoined = joinedV4,
            allInterfaces = allIfaces,
            isUsable = { iface ->
                runCatching {
                    iface.isUp && !iface.isLoopback && iface.supportsMulticast() &&
                        !NetworkUtils.isExcludedInterfaceName(iface.name) &&
                        iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
                }.getOrDefault(false)
            },
            ifaceName = { it.name },
            joinAction = { iface -> sock.joinGroup(groupV4Addr, iface) },
            leaveAction = { iface -> sock.leaveGroup(groupV4Addr, iface) },
            fallbackJoin = {
                @Suppress("DEPRECATION")
                sock.joinGroup(groupV4)
            }
        )

        if (groupV6Addr != null) {
            reconcileJoinedInterfaces(
                currentlyJoined = joinedV6,
                allInterfaces = allIfaces,
                isUsable = { iface ->
                    runCatching {
                        iface.isUp && !iface.isLoopback && iface.supportsMulticast() &&
                            !NetworkUtils.isExcludedInterfaceName(iface.name) &&
                            iface.inetAddresses.toList().any { it is Inet6Address && !it.isLoopbackAddress }
                    }.getOrDefault(false)
                },
                ifaceName = { it.name },
                joinAction = { iface -> sock.joinGroup(groupV6Addr, iface) },
                leaveAction = { iface -> sock.leaveGroup(groupV6Addr, iface) },
                fallbackJoin = {}
            )
        }

        return activeV4
    }

    internal fun <T> reconcileJoinedInterfaces(
        currentlyJoined: MutableMap<String, T>,
        allInterfaces: List<T>,
        isUsable: (T) -> Boolean,
        ifaceName: (T) -> String,
        joinAction: (T) -> Unit,
        leaveAction: (T) -> Unit,
        fallbackJoin: () -> Unit
    ): List<T> {
        val usableNow = allInterfaces.filter(isUsable)
        val usableNames = usableNow.map(ifaceName).toSet()
        val removedNames = currentlyJoined.keys.filter { it !in usableNames }
        for (name in removedNames) {
            currentlyJoined.remove(name)?.let { oldIface ->
                runCatching { leaveAction(oldIface) }
            }
        }
        for (iface in usableNow) {
            val name = ifaceName(iface)
            val alreadyJoined = currentlyJoined.containsKey(name)
            val joinedNow = runCatching {
                joinAction(iface)
                true
            }.getOrDefault(false)
            // Keep already-joined interfaces intact when joinGroup throws EADDRINUSE on refresh
            if (joinedNow || alreadyJoined) {
                currentlyJoined[name] = iface
            }
        }
        if (currentlyJoined.isEmpty()) {
            runCatching { fallbackJoin() }
        }
        return currentlyJoined.values.toList()
    }

    private fun resolveReplyIpForSender(
        sender: InetAddress?,
        ifaces: List<NetworkInterface>
    ): String? {
        val sortedIfaces = ifaces
            .filter { !NetworkUtils.isExcludedInterfaceName(it.name) }
            .sortedByDescending { NetworkUtils.interfacePriority(it.name) }

        val senderBytes = (sender as? Inet4Address)?.address
        if (senderBytes != null && senderBytes.size == 4) {
            for (iface in sortedIfaces) {
                for (ifaceAddr in iface.interfaceAddresses) {
                    val ip = ifaceAddr.address as? Inet4Address ?: continue
                    if (ip.isLoopbackAddress) continue
                    val prefix = ifaceAddr.networkPrefixLength.toInt().coerceIn(0, 32)
                    if (sameSubnet(senderBytes, ip.address, prefix)) {
                        return ip.hostAddress
                    }
                }
            }
        }
        return sortedIfaces.firstNotNullOfOrNull { iface ->
            pickPreferredIpv4(iface)
        }
    }

    private fun resolveReplyIpv6ForSender(
        sender: InetAddress?,
        ifaces: List<NetworkInterface>
    ): String? {
        val sortedIfaces = ifaces
            .filter { !NetworkUtils.isExcludedInterfaceName(it.name) }
            .sortedByDescending { NetworkUtils.interfacePriority(it.name) }

        val senderLinkLocal = (sender as? Inet6Address)?.isLinkLocalAddress == true
        for (iface in sortedIfaces) {
            val addrs = iface.inetAddresses.toList()
                .filterIsInstance<Inet6Address>()
                .filter { !it.isLoopbackAddress && !it.isAnyLocalAddress }
            val chosen = if (senderLinkLocal) {
                addrs.firstOrNull { it.isLinkLocalAddress } ?: addrs.firstOrNull()
            } else {
                addrs.firstOrNull { !it.isLinkLocalAddress } ?: addrs.firstOrNull { it.isLinkLocalAddress }
            }
            if (chosen != null) {
                return chosen.hostAddress?.substringBefore('%')
            }
        }
        return null
    }

    private fun pickPreferredIpv4(iface: NetworkInterface): String? {
        val addrs = iface.inetAddresses.toList()
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress }
        return addrs.firstOrNull { it.isSiteLocalAddress }?.hostAddress
            ?: addrs.firstOrNull { !it.isLinkLocalAddress }?.hostAddress
            ?: addrs.firstOrNull()?.hostAddress
    }

    private fun sameSubnet(a: ByteArray, b: ByteArray, prefixLen: Int): Boolean {
        if (prefixLen <= 0) return false
        val fullBytes = prefixLen / 8
        for (i in 0 until fullBytes) {
            if (a[i] != b[i]) return false
        }
        val remBits = prefixLen % 8
        if (remBits > 0 && fullBytes < 4) {
            val mask = (0xFF shl (8 - remBits)) and 0xFF
            if ((a[fullBytes].toInt() and mask) != (b[fullBytes].toInt() and mask)) return false
        }
        return true
    }

    private fun sendMulticastOnInterfaces(
        sock: MulticastSocket,
        group: InetAddress,
        response: ByteArray,
        activeIfaces: List<NetworkInterface>
    ): Boolean {
        var anySent = false
        for (iface in activeIfaces) {
            val ok = runCatching {
                sock.networkInterface = iface
                sock.send(DatagramPacket(response, response.size, group, 5353))
                true
            }.getOrDefault(false)
            if (ok) anySent = true
        }
        return anySent
    }

    private fun stopResponder() {
        responderJob?.cancel()
        responderJob = null
        runCatching { multicastSocket?.close() }
        multicastSocket = null
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
    }

    internal fun parseMdnsQuery(packet: ByteArray): ParsedMdnsQuery? {
        if (packet.size < 13) return null
        val txId = ((packet[0].toInt() and 0xFF) shl 8) or (packet[1].toInt() and 0xFF)
        val flags = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) return null
        val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
        if (qdCount < 1) return null

        var pos = 12
        val questions = mutableListOf<MdnsQuestion>()
        for (qIndex in 0 until qdCount.coerceAtMost(32)) {
            val decoded = readDnsName(packet, pos) ?: break
            val name = decoded.first
            pos = decoded.second
            if (pos + 4 > packet.size) break
            val qType = ((packet[pos].toInt() and 0xFF) shl 8) or (packet[pos + 1].toInt() and 0xFF)
            val rawClass = ((packet[pos + 2].toInt() and 0xFF) shl 8) or (packet[pos + 3].toInt() and 0xFF)
            pos += 4
            if (name.isNotBlank()) {
                questions.add(
                    MdnsQuestion(
                        name = name,
                        qType = qType,
                        qClass = rawClass and 0x7FFF,
                        unicastResponse = (rawClass and 0x8000) != 0
                    )
                )
            }
        }
        return if (questions.isEmpty()) null else ParsedMdnsQuery(txId, questions)
    }

    private fun readDnsName(packet: ByteArray, startPos: Int): Pair<String, Int>? {
        val labels = mutableListOf<String>()
        var pos = startPos
        var endPos = -1
        var jumps = 0

        while (pos < packet.size && jumps < 16) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) {
                if (endPos == -1) endPos = pos + 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                if (pos + 1 >= packet.size) return null
                if (endPos == -1) endPos = pos + 2
                val offset = ((len and 0x3F) shl 8) or (packet[pos + 1].toInt() and 0xFF)
                if (offset >= packet.size) return null
                pos = offset
                jumps++
                continue
            }
            if ((len and 0xC0) != 0) return null
            pos++
            if (pos + len > packet.size) return null
            labels.add(String(packet, pos, len, Charsets.UTF_8))
            pos += len
        }
        if (endPos == -1) return null
        return labels.joinToString(".") to endPos
    }

    internal fun buildMdnsARecordResponse(
        transactionId: Int = 0,
        hostname: String,
        ipv4: String,
        includeQuestion: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val idHi = (transactionId ushr 8) and 0xFF
        val idLo = transactionId and 0xFF
        val qdLo = if (includeQuestion) 0x01 else 0x00
        // Header: Flags=0x8400 (Response, Authoritative), QD=0/1, AN=1, NS=0, AR=0
        out.write(
            byteArrayOf(
                idHi.toByte(), idLo.toByte(),
                0x84.toByte(), 0x00,
                0x00, qdLo.toByte(),
                0x00, 0x01,
                0x00, 0x00,
                0x00, 0x00
            )
        )

        fun writeHostLabels() {
            hostname.split('.').filter { it.isNotEmpty() }.forEach { label ->
                val bytes = label.toByteArray(Charsets.UTF_8)
                out.write(bytes.size)
                out.write(bytes)
            }
            out.write(0x00)
        }

        if (includeQuestion) {
            writeHostLabels()
            // QTYPE=A (1), QCLASS=IN (1)
            out.write(byteArrayOf(0x00, 0x01, 0x00, 0x01))
        }

        // Answer Name
        writeHostLabels()
        // Type A (0x0001), Class IN + cache flush (0x8001), TTL=120s, RDLength=4
        val clsHi = if (includeQuestion) 0x00 else 0x80
        out.write(byteArrayOf(0x00, 0x01, clsHi.toByte(), 0x01, 0x00, 0x00, 0x00, 0x78, 0x00, 0x04))
        out.write(InetAddress.getByName(ipv4).address)
        return out.toByteArray()
    }

    internal fun buildMdnsAAAARecordResponse(
        transactionId: Int = 0,
        hostname: String,
        ipv6: String,
        includeQuestion: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val idHi = (transactionId ushr 8) and 0xFF
        val idLo = transactionId and 0xFF
        val qdLo = if (includeQuestion) 0x01 else 0x00
        // Header: Flags=0x8400 (Response, Authoritative), QD=0/1, AN=1, NS=0, AR=0
        out.write(
            byteArrayOf(
                idHi.toByte(), idLo.toByte(),
                0x84.toByte(), 0x00,
                0x00, qdLo.toByte(),
                0x00, 0x01,
                0x00, 0x00,
                0x00, 0x00
            )
        )

        fun writeHostLabels() {
            hostname.split('.').filter { it.isNotEmpty() }.forEach { label ->
                val bytes = label.toByteArray(Charsets.UTF_8)
                out.write(bytes.size)
                out.write(bytes)
            }
            out.write(0x00)
        }

        if (includeQuestion) {
            writeHostLabels()
            // QTYPE=AAAA (28), QCLASS=IN (1)
            out.write(byteArrayOf(0x00, 0x1C, 0x00, 0x01))
        }

        // Answer Name
        writeHostLabels()
        // Type AAAA (0x001C), Class IN + cache flush (0x8001), TTL=120s, RDLength=16
        val clsHi = if (includeQuestion) 0x00 else 0x80
        out.write(byteArrayOf(0x00, 0x1C, clsHi.toByte(), 0x01, 0x00, 0x00, 0x00, 0x78, 0x00, 0x10))
        val rawAddr = InetAddress.getByName(ipv6.substringBefore('%')).address
        out.write(if (rawAddr.size == 16) rawAddr else ByteArray(16))
        return out.toByteArray()
    }

    companion object {
        private const val QTYPE_A = 1
        private const val QTYPE_AAAA = 28
        private const val QTYPE_ANY = 255
    }
}

package com.example.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetworkUtils {

    data class Ipv4Candidate(
        val interfaceName: String,
        val ip: String,
        val isSiteLocal: Boolean,
        val isLinkLocal: Boolean
    )

    fun isExcludedInterfaceName(rawName: String): Boolean {
        val name = rawName.lowercase()
        return EXCLUDED_PREFIXES.any { name.startsWith(it) }
    }

    fun interfacePriority(rawName: String): Int {
        val name = rawName.lowercase()
        return when {
            name.startsWith("wlan") -> 4
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") -> 3
            name.startsWith("eth") || name.startsWith("en") || name.startsWith("usb") || name.startsWith("rndis") -> 2
            else -> 1
        }
    }

    internal fun rankIpv4Candidates(candidates: List<Ipv4Candidate>): List<String> {
        return candidates
            .asSequence()
            .filter { !isExcludedInterfaceName(it.interfaceName) }
            .sortedWith(
                compareByDescending<Ipv4Candidate> { it.isSiteLocal }
                    .thenBy { it.isLinkLocal }
                    .thenByDescending { interfacePriority(it.interfaceName) }
            )
            .map { it.ip }
            .distinct()
            .toList()
    }

    fun getLocalIpv4Addresses(): List<String> {
        val candidates = mutableListOf<Ipv4Candidate>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()
            for (iface in interfaces) {
                val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
                if (!up || isExcludedInterfaceName(iface.name)) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        candidates.add(
                            Ipv4Candidate(
                                interfaceName = iface.name,
                                ip = host,
                                isSiteLocal = addr.isSiteLocalAddress,
                                isLinkLocal = addr.isLinkLocalAddress
                            )
                        )
                    }
                }
            }
        }
        return rankIpv4Candidates(candidates)
    }

    fun getPrimaryLocalIp(): String {
        return getLocalIpv4Addresses().firstOrNull() ?: "127.0.0.1"
    }

    internal fun formatLittleEndianIpv4(intAddr: Int): String? {
        if (intAddr == 0) return null
        val b0 = intAddr and 0xFF
        val b1 = (intAddr ushr 8) and 0xFF
        val b2 = (intAddr ushr 16) and 0xFF
        val b3 = (intAddr ushr 24) and 0xFF
        return "$b0.$b1.$b2.$b3"
    }

    @Suppress("DEPRECATION")
    fun getWifiGatewayIpv4(context: Context): String? {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val allNets = cm.allNetworks.toList()
                val preferredNets = buildList {
                    cm.activeNetwork?.let { add(it) }
                    allNets.forEach { if (it !in this) add(it) }
                }
                for (net in preferredNets) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isLan) continue
                    val props = cm.getLinkProperties(net) ?: continue
                    val gw = props.routes
                        .firstOrNull { route ->
                            val g = route.gateway
                            g is Inet4Address && !g.isLoopbackAddress && !g.isAnyLocalAddress
                        }
                        ?.gateway
                        ?.hostAddress
                    if (!gw.isNullOrBlank()) return gw
                }
            }
        }

        return runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val gwInt = wm?.dhcpInfo?.gateway ?: 0
            formatLittleEndianIpv4(gwInt)
        }.getOrNull()
    }

    /**
     * Sends a 1-byte UDP keep-alive datagram to the LAN router gateway (discard port 9) to keep
     * the 802.11 MAC association, ARP cache, and hardware Wi-Fi RX/TX path active when screen-off.
     */
    fun sendLanGatewayKeepAlivePulse(context: Context): Boolean {
        val gatewayIp = getWifiGatewayIpv4(context) ?: return false
        return runCatching {
            DatagramSocket().use { sock ->
                sock.soTimeout = 250
                val addr = InetAddress.getByName(gatewayIp)
                val payload = byteArrayOf(0x4B) // 'K'
                sock.send(DatagramPacket(payload, payload.size, addr, 9))
            }
            true
        }.getOrDefault(false)
    }

    private val EXCLUDED_PREFIXES = listOf(
        "lo", "tun", "tap", "ppp", "pptp", "l2tp", "ipsec", "wg",
        "rmnet", "r_rmnet", "ccmni", "pdp", "dummy", "v4-", "clat",
        "sit", "ip6tnl", "gre"
    )
}


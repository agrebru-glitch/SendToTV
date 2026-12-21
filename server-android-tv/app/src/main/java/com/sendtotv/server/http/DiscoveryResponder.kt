package com.sendtotv.server.http

import android.os.Build
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets

/**
 * Отвечает на broadcast-запросы автопоиска клиентов.
 * Клиент шлёт "SENDTOTV_DISCOVER" на UDP 8571 (broadcast),
 * сервер отвечает "SENDTOTV_HERE|<name>|<ip>|<httpPort>|<version>".
 */
class DiscoveryResponder(
    private val httpPort: Int = 8570,
    private val discoveryPort: Int = 8571
) {
    @Volatile
    private var running = false
    private var thread: Thread? = null
    @Volatile private var socket: DatagramSocket? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread {
            var bound: DatagramSocket? = null
            try {
                val s = DatagramSocket(null)
                bound = s
                s.reuseAddress = true
                s.broadcast = true
                s.bind(java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), discoveryPort))
                socket = s
                val buf = ByteArray(1024)
                while (running) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(packet)
                    } catch (e: Exception) {
                        if (running) throw e else break
                    }
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()
                    if (msg == "SENDTOTV_DISCOVER") {
                        val ip = localIpAddress() ?: "unknown"
                        val name = com.sendtotv.server.Prefs.deviceName.replace("|", "/")
                        val reply = "SENDTOTV_HERE|$name|$ip|$httpPort|${com.sendtotv.server.BuildConfig.VERSION_NAME}"
                        val data = reply.toByteArray(StandardCharsets.UTF_8)
                        val out = DatagramPacket(data, data.size, packet.address, packet.port)
                        s.send(out)
                    }
                }
            } catch (e: Exception) {
                if (running) android.util.Log.w("SendToTV", "Discovery stopped, will retry", e)
            } finally {
                bound?.close()
                running = false  // чтобы повторный start() мог попробовать снова
            }
        }
        thread?.isDaemon = true
        thread?.start()
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (e: Exception) { }
        socket = null
    }

    companion object {
        /**
         * Адрес в локальной сети. Раньше брался первый попавшийся IPv4 — на ТВ с VPN,
         * Docker-мостом или p2p-интерфейсом это мог быть «не тот» адрес.
         * Приоритет: частный адрес на wlan/eth → любой частный → любой IPv4.
         */
        fun localIpAddress(): String? {
            try {
                val candidates = ArrayList<Pair<Int, String>>()
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (iface in ifaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val n = iface.name.lowercase()
                    if (n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("rmnet") ||
                        n.startsWith("docker") || n.startsWith("veth") || n.startsWith("p2p")) continue
                    for (addr in iface.inetAddresses) {
                        if (addr.isLoopbackAddress || addr !is java.net.Inet4Address) continue
                        val host = addr.hostAddress ?: continue
                        var score = 0
                        if (addr.isSiteLocalAddress) score += 10
                        if (n.startsWith("wlan") || n.startsWith("eth")) score += 5
                        candidates.add(score to host)
                    }
                }
                return candidates.maxByOrNull { it.first }?.second
            } catch (e: Exception) { }
            return null
        }
    }
}

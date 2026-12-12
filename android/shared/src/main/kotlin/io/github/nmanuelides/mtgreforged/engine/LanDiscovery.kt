package io.github.nmanuelides.mtgreforged.engine

import io.github.nmanuelides.mtgreforged.platform.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Finds games hosted on the same Wi-Fi without typing addresses: a host shouts a small UDP
 * broadcast every second ("MTGR1|name|format|port|seats"), and the join screen listens and
 * lists whoever it hears.
 */
object LanDiscovery {
    private const val TAG = "LanDiscovery"
    private const val PORT = 36744
    private const val MAGIC = "MTGR1"

    data class Game(val host: String, val format: String, val address: String, val openSeats: Int, val seen: Long)

    private val _games = MutableStateFlow<List<Game>>(emptyList())
    val games: StateFlow<List<Game>> = _games.asStateFlow()

    @Volatile private var announcer: Thread? = null
    @Volatile private var listener: Thread? = null
    @Volatile private var listenSocket: DatagramSocket? = null

    /** Host: keep announcing this game until [stopAnnouncing]. [info] is read on every shout. */
    fun announce(info: () -> Triple<String, String, Int>?, port: Int) {
        stopAnnouncing()
        announcer = Thread({
            val me = Thread.currentThread()
            runCatching {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    while (announcer === me) {
                        val (name, format, seats) = info() ?: break
                        val data = listOf(MAGIC, name.replace('|', ' '), format, port, seats).joinToString("|").toByteArray()
                        broadcastAddresses().forEach { target ->
                            runCatching { socket.send(DatagramPacket(data, data.size, target, PORT)) }
                        }
                        Thread.sleep(1000)
                    }
                }
            }.onFailure { if (it !is InterruptedException) Log.w(TAG, "announce stopped", it) }
        }, "lan-announce").apply { isDaemon = true; start() }
    }

    fun stopAnnouncing() {
        announcer?.interrupt()
        announcer = null
    }

    /** Join screen: listen for hosts until [stopListening]. */
    fun listen() {
        if (listener != null) return
        _games.value = emptyList()
        listener = Thread({
            val me = Thread.currentThread()
            runCatching {
                DatagramSocket(null).use { socket ->
                    socket.reuseAddress = true
                    socket.broadcast = true
                    socket.soTimeout = 1000
                    socket.bind(InetSocketAddress(PORT))
                    listenSocket = socket
                    val buf = ByteArray(512)
                    while (listener === me) {
                        try {
                            val packet = DatagramPacket(buf, buf.size)
                            socket.receive(packet)
                            heard(String(packet.data, 0, packet.length), packet.address.hostAddress.orEmpty())
                        } catch (_: SocketTimeoutException) {
                        }
                        val now = System.currentTimeMillis()
                        if (_games.value.any { now - it.seen > 4000 }) _games.value = _games.value.filter { now - it.seen <= 4000 }
                    }
                }
            }.onFailure { if (listener === me) Log.w(TAG, "listen stopped", it) }
        }, "lan-listen").apply { isDaemon = true; start() }
    }

    fun stopListening() {
        listener = null
        runCatching { listenSocket?.close() }
        listenSocket = null
        _games.value = emptyList()
    }

    private fun heard(text: String, from: String) {
        val parts = text.split('|')
        if (parts.size < 5 || parts[0] != MAGIC || from.isBlank()) return
        val port = parts[3].toIntOrNull() ?: return
        val game = Game(parts[1], parts[2], "$from:$port", parts[4].toIntOrNull() ?: 0, System.currentTimeMillis())
        _games.value = (_games.value.filter { it.address != game.address } + game).sortedBy { it.host.lowercase() }
    }

    private fun broadcastAddresses(): Set<InetAddress> {
        val out = linkedSetOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.interfaceAddresses }
                .mapNotNullTo(out) { it.broadcast }
        }
        return out
    }
}

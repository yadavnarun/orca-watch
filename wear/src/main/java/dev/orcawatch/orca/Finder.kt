package dev.orcawatch.orca

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

/**
 * Looks for the paired computer after the home router has given it another address. It only finds what
 * listens on Orca's port; whether that is the right computer shows from its key, before any secret is sent.
 */
object Finder {
    /** At most this much of a large network is searched, the part around the old address. */
    private const val WIDEST = 22
    private const val AT_ONCE = 20

    /**
     * Where to look from [own]'s network, nearest to the [old] address first: routers hand them out in order.
     * Empty when [old] is not of this network, so that nobody else's network is ever searched.
     */
    fun places(own: String, prefix: Int, old: String): List<String> {
        val me = number(own) ?: return emptyList()
        val was = number(old) ?: return emptyList()
        if (prefix !in 1..30 || isDisallowed(me) || isDisallowed(was)) return emptyList()
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val network = me and mask
        if ((was and mask) != network) return emptyList()
        val broadcast = network or (mask.inv() and 0xFFFFFFFFL)
        val hostStart = network + 1L
        val hostEnd = broadcast - 1L
        val maxHosts = (1L shl (32 - maxOf(prefix, WIDEST))) - 2L
        val windowSize = minOf(hostEnd - hostStart + 1L, maxHosts)
        val start = (was - windowSize / 2L).coerceIn(hostStart, hostEnd - windowSize + 1L)
        val end = start + windowSize - 1L
        // The first and last addresses stand for the network itself and for everyone on it.
        return (start..end).filter { it != me && !isDisallowed(it) }.sortedBy { kotlin.math.abs(it - was) }
            .map { "${it shr 24 and 255}.${it shr 16 and 255}.${it shr 8 and 255}.${it and 255}" }
    }

    /**
     * The first of [places] that takes a connection on [port], or null. Stops as soon as one answers
     * or [cancelled] returns true so closing the link never leaves sockets scanning in the background.
     */
    fun find(
        places: List<String>,
        port: Int,
        sockets: SocketFactory,
        waitMs: Int = 700,
        cancelled: () -> Boolean = { false },
    ): String? {
        if (places.isEmpty() || port !in 1..65535 || waitMs <= 0 || cancelled()) return null
        val found = AtomicReference<String>()
        val done = CountDownLatch(1)
        val remaining = AtomicInteger(places.size)
        val stopped = AtomicBoolean(false)
        val active = ConcurrentHashMap.newKeySet<Socket>()
        val workers = Executors.newFixedThreadPool(minOf(AT_ONCE, places.size)) { task ->
            Thread(task, "orca-finder").apply { isDaemon = true }
        }
        fun closeActive() {
            active.forEach { runCatching { it.close() } }
            active.clear()
        }
        try {
            for (place in places) workers.execute {
                if (stopped.get() || found.get() != null || cancelled()) {
                    if (cancelled()) {
                        stopped.set(true)
                        closeActive()
                        done.countDown()
                    } else if (remaining.decrementAndGet() == 0) {
                        done.countDown()
                    }
                    return@execute
                }
                var socket: Socket? = null
                try {
                    val address = resolveAddress(place) ?: return@execute
                    socket = sockets.createSocket()
                    active.add(socket)
                    if (stopped.get() || found.get() != null || cancelled()) {
                        if (cancelled()) {
                            stopped.set(true)
                            closeActive()
                            done.countDown()
                        }
                        return@execute
                    }
                    socket.connect(InetSocketAddress(address, port), waitMs)
                    if (found.compareAndSet(null, place)) {
                        stopped.set(true)
                        done.countDown()
                        closeActive()
                    }
                } catch (_: IOException) {
                    // Nobody there, or not Orca.
                } catch (_: RuntimeException) {
                    // Malformed host, restricted background network, or misbehaving SocketFactory.
                } finally {
                    if (socket != null) {
                        active.remove(socket)
                        runCatching { socket.close() }
                    }
                    if (remaining.decrementAndGet() == 0) done.countDown()
                }
            }
            val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
            while (!done.await(120, TimeUnit.MILLISECONDS)) {
                if (cancelled() || deadline - System.nanoTime() <= 0L) {
                    stopped.set(true)
                    closeActive()
                    break
                }
            }
        } finally {
            stopped.set(true)
            workers.shutdownNow()
            closeActive()
        }
        return if (cancelled()) null else found.get()
    }

    private fun resolveAddress(place: String): InetAddress? {
        val bytes = ipv4Bytes(place) ?: return null
        return InetAddress.getByAddress(bytes)
    }

    private fun isDisallowed(addr: Long): Boolean =
        (addr and 0xFF00_0000L) == 0x0000_0000L || // 0.0.0.0/8 unspecified
            (addr and 0xFFC0_0000L) == 0x6440_0000L || // 100.64.0.0/10 CGNAT
            (addr and 0xFF00_0000L) == 0x7F00_0000L || // 127.0.0.0/8 loopback
            (addr and 0xFFFF_0000L) == 0xA9FE_0000L || // 169.254.0.0/16 link-local
            (addr and 0xE000_0000L) == 0xE000_0000L // 224.0.0.0/3 multicast/reserved

    private fun ipv4Bytes(address: String): ByteArray? {
        val parts = address.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || !part.all { it in '0'..'9' }) return null
            val n = part.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            bytes[i] = n.toByte()
        }
        return bytes
    }

    /** Null for a name; only plain IPv4 addresses move about like this. */
    private fun number(address: String): Long? {
        val bytes = ipv4Bytes(address) ?: return null
        return bytes.fold(0L) { all, part -> all * 256 + (part.toInt() and 0xFF) }
    }
}

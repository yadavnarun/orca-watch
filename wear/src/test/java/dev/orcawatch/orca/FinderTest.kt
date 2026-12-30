package dev.orcawatch.orca

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinderTest {
    private class StubSocketFactory(private val onCreate: () -> Socket) : SocketFactory() {
        override fun createSocket(): Socket = onCreate()
        override fun createSocket(host: String?, port: Int): Socket = error("unused")
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = error("unused")
        override fun createSocket(host: InetAddress?, port: Int): Socket = error("unused")
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = error("unused")
    }

    private open class BlockingSocket(private val entered: CountDownLatch) : Socket() {
        val wasClosed = AtomicBoolean(false)
        private val closedLatch = CountDownLatch(1)

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            entered.countDown()
            closedLatch.await(5, TimeUnit.SECONDS)
            throw SocketException("closed")
        }

        override fun close() {
            wasClosed.set(true)
            closedLatch.countDown()
        }
    }

    @Test
    fun looksNearTheOldAddressFirstAndOnlyInItsOwnNetwork() {
        val places = Finder.places("192.168.68.54", 22, "192.168.68.51")
        assertEquals(setOf("192.168.68.50", "192.168.68.52"), places.subList(1, 3).toSet())
        assertEquals(1021, places.size)
        assertTrue("192.168.71.254" in places)
        for (never in listOf("192.168.68.54", "192.168.68.0", "192.168.71.255", "192.168.72.1")) assertFalse(never, never in places)
        assertEquals(1022, Finder.places("10.9.9.9", 8, "10.0.0.5").size)
        for ((own, prefix) in listOf("192.168.1.9" to 24, "10.0.0.4" to 8, "nowhere" to 24)) assertEquals(emptyList<String>(), Finder.places(own, prefix, "192.168.68.51"))
        assertEquals(emptyList<String>(), Finder.places("192.168.68.54", 22, "my-mac.local"))
    }

    @Test
    fun placesRejectsInvalidPrefixesOctetsAndOrdersByDistanceExcludingOwn() {
        for (prefix in listOf(-1, 0, 31, 32, 33)) {
            assertEquals("prefix=$prefix", emptyList<String>(), Finder.places("192.168.1.1", prefix, "192.168.1.2"))
        }
        for (bad in listOf("256.0.0.1", "-1.0.0.1", "192.168.1", "192.168.1.2.3", "", "192.168.1.a")) {
            assertEquals("own=$bad", emptyList<String>(), Finder.places(bad, 24, "192.168.1.2"))
            assertEquals("old=$bad", emptyList<String>(), Finder.places("192.168.1.1", 24, bad))
        }
        assertEquals(listOf("192.168.1.2"), Finder.places("192.168.1.1", 30, "192.168.1.1"))

        val ordered = Finder.places("192.168.1.1", 29, "192.168.1.4")
        assertEquals(5, ordered.size)
        assertFalse("192.168.1.1" in ordered)
        assertEquals("192.168.1.4", ordered.first())
        val distances = ordered.map { abs(it.substringAfterLast('.').toInt() - 4) }
        assertEquals(distances.sorted(), distances)
    }

    @Test
    fun findsWhoListens() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { orca ->
            val sockets = SocketFactory.getDefault()
            assertEquals("127.0.0.1", Finder.find(listOf("127.0.0.2", "127.0.0.1"), orca.localPort, sockets, waitMs = 300))
            assertNull(Finder.find(listOf("127.0.0.2", "127.0.0.3"), orca.localPort, sockets, waitMs = 300))
            assertNull(Finder.find(listOf("127.0.0.1"), orca.localPort, sockets, waitMs = 300, cancelled = { true }))
        }
    }

    @Test
    fun findRejectsEmptyListInvalidPortsAndNegativeWaitWithoutCreatingSockets() {
        val factory = StubSocketFactory { throw AssertionError("createSocket must not be called") }
        assertNull(Finder.find(emptyList(), 6768, factory))
        for (port in listOf(-1, 0, 65536, 100000)) {
            assertNull("port=$port", Finder.find(listOf("127.0.0.1"), port, factory))
        }
        assertNull(Finder.find(listOf("127.0.0.1"), 6768, factory, waitMs = -1))
    }

    @Test
    fun findUsesDaemonThreadsAndStopsOnMidScanCancellation() {
        val cancel = AtomicBoolean(false)
        val allDaemon = AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val created = CopyOnWriteArrayList<BlockingSocket>()
        val factory = StubSocketFactory {
            if (!Thread.currentThread().isDaemon) allDaemon.set(false)
            object : BlockingSocket(entered) {
                override fun connect(endpoint: SocketAddress?, timeout: Int) {
                    cancel.set(true)
                    super.connect(endpoint, timeout)
                }
            }.also { created.add(it) }
        }
        val result = Finder.find(
            listOf("127.0.0.1", "127.0.0.2", "127.0.0.3"),
            6768,
            factory,
            waitMs = 500,
            cancelled = { cancel.get() },
        )
        assertNull(result)
        assertTrue(allDaemon.get())
        assertTrue(created.isNotEmpty())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!created.all { it.wasClosed.get() } && System.nanoTime() < deadline) Thread.onSpinWait()
        assertTrue(created.all { it.wasClosed.get() })
    }

    @Test
    fun findHandlesSecurityExceptionAndIOExceptionWithoutCrashing() {
        val factory = StubSocketFactory {
            object : Socket() {
                override fun connect(endpoint: SocketAddress?, timeout: Int) {
                    val host = (endpoint as InetSocketAddress).address.hostAddress
                    when (host) {
                        "127.0.0.2" -> throw SecurityException("restricted")
                        "127.0.0.3" -> throw IOException("refused")
                    }
                }
            }
        }
        assertEquals("127.0.0.1", Finder.find(listOf("127.0.0.2", "127.0.0.3", "127.0.0.1"), 6768, factory, waitMs = 300))

        val denyOnCreate = StubSocketFactory { throw SecurityException("no sockets") }
        assertNull(Finder.find(listOf("127.0.0.1", "127.0.0.2"), 6768, denyOnCreate, waitMs = 300))

        val denyOnConnect = StubSocketFactory {
            object : Socket() {
                override fun connect(endpoint: SocketAddress?, timeout: Int) {
                    throw SecurityException("blocked")
                }
            }
        }
        assertNull(Finder.find(listOf("127.0.0.1", "127.0.0.2"), 6768, denyOnConnect, waitMs = 300))
    }

    @Test
    fun findCleansUpAndClosesInFlightSocketsOnCallerInterruption() {
        val entered = CountDownLatch(2)
        val created = CopyOnWriteArrayList<BlockingSocket>()
        val factory = StubSocketFactory { BlockingSocket(entered).also { created.add(it) } }
        val thrown = AtomicReference<Throwable>()
        val thread = Thread {
            try {
                Finder.find(listOf("127.0.0.1", "127.0.0.2"), 6768, factory, waitMs = 5_000)
            } catch (t: Throwable) {
                thrown.set(t)
            }
        }
        thread.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        thread.interrupt()
        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertTrue("Expected InterruptedException, got ${thrown.get()}", thrown.get() is InterruptedException)
        assertEquals(2, created.size)
        assertTrue(created.all { it.wasClosed.get() })
    }

    @Test
    fun placesRejectsDisallowedRanges() {
        val disallowed = listOf(
            Triple("100.64.0.1", 10, "100.64.0.2"),
            Triple("169.254.1.1", 16, "169.254.1.2"),
            Triple("127.0.0.1", 8, "127.0.0.2"),
            Triple("0.0.0.1", 8, "0.0.0.2"),
            Triple("224.0.0.1", 24, "224.0.0.2"),
        )
        for ((own, prefix, old) in disallowed) {
            assertEquals("$own/$prefix -> $old", emptyList<String>(), Finder.places(own, prefix, old))
        }
    }

    @Test
    fun placesCentersSlash16WindowAcrossSubnetBoundaryAndCapsAt1022() {
        val places = Finder.places("192.168.3.254", 16, "192.168.3.254")
        assertTrue("Expected <= 1022 addresses, got ${places.size}", places.size <= 1022)
        assertEquals(1021, places.size)
        assertTrue("192.168.4.0" in places)
        assertTrue("192.168.4.1" in places)
        assertFalse("192.168.3.254" in places)
    }

    @Test
    fun findCatchesRuntimeExceptionFromCustomSocketFactory() {
        val throwsOnCreate = StubSocketFactory { throw IllegalStateException("factory boom") }
        assertNull(Finder.find(listOf("127.0.0.1", "127.0.0.2"), 6768, throwsOnCreate, waitMs = 300))

        val throwsOnFirstConnect = StubSocketFactory {
            object : Socket() {
                override fun connect(endpoint: SocketAddress?, timeout: Int) {
                    val host = (endpoint as InetSocketAddress).address.hostAddress
                    if (host == "127.0.0.2") throw IllegalArgumentException("connect boom")
                }
            }
        }
        assertEquals(
            "127.0.0.1",
            Finder.find(listOf("127.0.0.2", "127.0.0.1"), 6768, throwsOnFirstConnect, waitMs = 300),
        )
    }

    @Test
    fun findRejectsNonIpPlacesPromptlyWithoutCreatingSockets() {
        val factory = StubSocketFactory { throw AssertionError("createSocket must not be called") }
        val start = System.nanoTime()
        val result = Finder.find(listOf("not-an-ip", "also bad"), 9999, factory)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertNull(result)
        assertTrue("Expected prompt return, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }
}

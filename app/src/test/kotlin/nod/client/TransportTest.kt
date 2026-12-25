package nod.client

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import nod.client.net.BodySource
import nod.client.net.HttpRequest
import nod.client.net.NetCall
import nod.client.net.TlsProxyTransport
import nod.client.net.TransportException
import nod.client.net.Tunnels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The way to Nod against a small proxy on this machine, without the encryption in between. */
class TransportTest {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val asked = CopyOnWriteArrayList<String>()
    private val opened = AtomicInteger()
    private var connectAnswer = "HTTP/1.1 200 OK\r\n\r\n"
    private var serve: (Socket, BufferedInputStream) -> Unit = { socket, input ->
        while (request(input)) socket.getOutputStream().write(ok("fine"))
    }
    private var now = 0L

    private fun ok(body: String, more: String = "") = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n$more\r\n$body".toByteArray()

    private fun line(input: InputStream): String? {
        val out = StringBuilder()
        while (true) {
            val next = input.read()
            if (next == -1) return null
            if (next == '\n'.code) return out.toString().trimEnd('\r')
            out.append(next.toChar())
        }
    }

    private fun request(input: InputStream): Boolean {
        val first = line(input) ?: return false
        while (true) if ((line(input) ?: return false).isEmpty()) break
        asked += first
        return true
    }

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                sockets += socket
                opened.incrementAndGet()
                thread(isDaemon = true) {
                    runCatching {
                        val input = BufferedInputStream(socket.getInputStream())
                        do { val next = line(input) } while (!next.isNullOrEmpty())
                        socket.getOutputStream().write(connectAnswer.toByteArray())
                        serve(socket, input)
                    }
                    runCatching { socket.close() }
                }
            }
        }
    }

    @After
    fun stop() {
        server.close()
        sockets.forEach { runCatching { it.close() } }
    }

    private fun transport(tunnels: Tunnels = Tunnels(clock = { now }), writeMs: Long = 5_000) =
        TlsProxyTransport("nod.example.ts.net", server.localPort, "secret", 5_000, writeMs, tunnels) { raw, _ -> raw }

    private fun ask(path: String = "/a", method: String = "GET") = HttpRequest(method, path, emptyMap())

    @Test
    fun severalQuestionsShareOneTunnel() {
        val way = transport()
        repeat(3) { assertEquals("fine", way.execute(ask("/$it")).body) }
        assertEquals(1, opened.get())
        assertEquals(listOf("GET /0 HTTP/1.1", "GET /1 HTTP/1.1", "GET /2 HTTP/1.1"), asked.toList())
    }

    @Test
    fun whatChangesSomethingAlwaysGetsATunnelOfItsOwn() {
        val way = transport()
        way.execute(ask())
        way.execute(ask("/b", "POST"))
        assertEquals("a request that cannot be repeated must not meet a dead tunnel", 2, opened.get())
    }

    private fun gzip(text: ByteArray) = java.io.ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use { it.write(text) } }.toByteArray()

    private fun packed(body: ByteArray) =
        "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body

    @Test
    fun aPackedAnswerIsUnpackedAndTheTunnelStaysOpen() {
        val text = "Grüße ".repeat(2_000)
        serve = { socket, input -> while (request(input)) socket.getOutputStream().write(packed(gzip(text.toByteArray()))) }
        val way = transport()
        repeat(2) { assertEquals(text, way.execute(ask()).body) }
        assertEquals(1, opened.get())
    }

    @Test
    fun aSmallAnswerThatUnpacksToTooMuchIsRefused() {
        val bomb = gzip(ByteArray(33 * 1024 * 1024))
        serve = { socket, input -> while (request(input)) socket.getOutputStream().write(packed(bomb)) }
        assertTrue(runCatching { transport().execute(ask()) }.exceptionOrNull() is TransportException)
        serve = { socket, input -> while (request(input)) socket.getOutputStream().write(packed("no gzip".toByteArray())) }
        assertTrue(runCatching { transport().execute(ask()) }.exceptionOrNull() is TransportException)
    }

    @Test
    fun aKeptTunnelThatDiedIsReplacedOnce() {
        serve = { socket, input -> if (request(input)) socket.getOutputStream().write(ok("fine")) }
        val way = transport()
        assertEquals("fine", way.execute(ask()).body)
        Thread.sleep(50)
        assertEquals("fine", way.execute(ask("/b")).body)
        assertEquals(2, opened.get())
    }

    @Test
    fun aTunnelThatWaitedTooLongIsNotUsed() {
        val way = transport()
        way.execute(ask())
        now += 15_000
        way.execute(ask())
        assertEquals(2, opened.get())
    }

    @Test
    fun anAnswerThatEndsTheConnectionIsNotKept() {
        serve = { socket, input -> while (request(input)) socket.getOutputStream().write(ok("fine", "Connection: close\r\n")) }
        val way = transport()
        way.execute(ask())
        way.execute(ask())
        assertEquals(2, opened.get())
    }

    @Test
    fun anEmptyAnswerDoesNotWaitForMore() {
        serve = { socket, input -> while (request(input)) socket.getOutputStream().write("HTTP/1.1 204 No Content\r\n\r\n".toByteArray()) }
        val began = System.nanoTime()
        assertEquals(204, transport().execute(ask("/unpair", "POST")).status)
        assertTrue(System.nanoTime() - began < 3_000_000_000)
    }

    @Test
    fun aTaskThatEndsClosesItsConnection() {
        val arrived = CountDownLatch(1)
        serve = { _, input ->
            request(input)
            arrived.countDown()
            input.read()
        }
        val call = NetCall()
        val ended = CountDownLatch(1)
        val way = transport()
        thread {
            NetCall.current.set(call)
            runCatching { way.execute(ask()) }
            ended.countDown()
        }
        assertTrue(arrived.await(3, TimeUnit.SECONDS))
        call.cancel()
        assertTrue("the read ends at once and not after its time limit", ended.await(2, TimeUnit.SECONDS))
        NetCall.current.set(call)
        try {
            assertTrue(runCatching { way.execute(ask()) }.exceptionOrNull() is TransportException)
        } finally {
            NetCall.current.remove()
        }
    }

    @Test
    fun thereAreNeverMoreTunnelsThanTheProxyAllows() {
        val hold = CountDownLatch(1)
        val busy = CountDownLatch(2)
        serve = { socket, input ->
            request(input)
            busy.countDown()
            hold.await()
            socket.getOutputStream().write(ok("fine"))
        }
        val way = transport(Tunnels(working = 2, patienceMs = 200))
        val others = List(2) { thread { runCatching { way.execute(ask()) } } }
        assertTrue(busy.await(3, TimeUnit.SECONDS))
        assertTrue(runCatching { way.execute(ask()) }.exceptionOrNull() is TransportException)
        assertEquals(2, opened.get())
        hold.countDown()
        others.forEach { it.join(3_000) }
        assertEquals("fine", way.execute(ask()).body)
    }

    @Test
    fun anUploadNobodyTakesEnds() {
        val hold = CountDownLatch(1)
        serve = { _, _ -> hold.await() }
        val endless = object : BodySource {
            override val length = 64L * 1024 * 1024
            override fun open(): InputStream = ByteArrayInputStream(ByteArray(length.toInt()))
        }
        val request = HttpRequest("POST", "/api/uploads", emptyMap(), bodySource = endless)
        val began = System.nanoTime()
        assertTrue(runCatching { transport(writeMs = 400).execute(request) }.isFailure)
        assertTrue(System.nanoTime() - began < 4_000_000_000)
        hold.countDown()
    }

    @Test
    fun aRefusedTunnelIsToldFromAMissingOne() {
        connectAnswer = "HTTP/1.1 403 Forbidden\r\n\r\n"
        assertEquals(true, (runCatching { transport().execute(ask()) }.exceptionOrNull() as TransportException).refused)
        connectAnswer = "HTTP/1.1 503 Down\r\n\r\n"
        assertEquals(false, (runCatching { transport().execute(ask()) }.exceptionOrNull() as TransportException).refused)
    }
}

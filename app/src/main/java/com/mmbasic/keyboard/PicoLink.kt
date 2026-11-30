package com.mmbasic.keyboard

import android.net.Network
import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Wi-Fi link to the Pico 2 W bridge. Every keystroke is delivered exactly once, in order.
 *
 *  - Bytes go in numbered frames: seq (1 to 255), then length, then the data. *  - The Pico writes the data to its UART, then replies with the same seq byte.
 *  - One frame is in flight at a time. No reply within 2 s, or a dropped connection,
 *    means reconnect and re-send the same frame with the same seq.
 *  - The Pico remembers the last seq it wrote, so a re-sent frame is never typed twice.
 *  - Each connection starts with a hello (seq 0) carrying a random session id, so a
 *    fresh app launch is never mistaken for a duplicate.
 */
class PicoLink(
    host: String,
    port: Int,
    private val wifiNetwork: () -> Network?,
    private val onStatus: (Status) -> Unit,
) {
    sealed class Status {
        object Connecting : Status()
        object Connected : Status()
        data class Offline(val reason: String) : Status()
    }

    private class Frame(val seq: Int, val data: ByteArray) {
        var sentAt = 0L
    }

    private val lock = Object()
    private val pending = ArrayDeque<Byte>()
    private var inFlight: Frame? = null
    private var nextSeq = 1
    private val session = ByteArray(4).also { Random().nextBytes(it) }

    @Volatile private var host = host
    @Volatile private var port = port
    @Volatile private var running = false
    @Volatile private var restartNow = false
    @Volatile private var socket: Socket? = null

    private val maxFrame = 200
    private val ackTimeoutMs = 2000L

    fun start() {
        if (running) return
        running = true
        thread(name = "PicoLink", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        closeSocket()
        synchronized(lock) { lock.notifyAll() }
    }

    /** Queue bytes for delivery. Safe from any thread. */
    fun send(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(lock) {
            bytes.forEach { pending.addLast(it) }
            lock.notifyAll()
        }
    }

    /** Bytes typed but not yet confirmed by the Pico. */
    fun unconfirmed(): Int = synchronized(lock) { pending.size + (inFlight?.data?.size ?: 0) }

    fun update(newHost: String, newPort: Int) {
        host = newHost
        port = newPort
        reconnect()
    }

    fun reconnect() {
        restartNow = true
        closeSocket()
        synchronized(lock) { lock.notifyAll() }
    }

    // ---- connection loop (background thread) ----

    private fun loop() {
        while (running) {
            try {
                runSession()
            } catch (e: Exception) {
                if (running) onStatus(Status.Offline(describe(e)))
            } finally {
                closeSocket()
            }
            if (!running) break
            if (restartNow) restartNow = false else sleepQuietly(1000)
        }
    }

    private fun runSession() {
        onStatus(Status.Connecting)
        // Bind to the Wi-Fi network: it has no internet, so Android might otherwise use mobile data.
        val s = wifiNetwork()?.socketFactory?.createSocket() ?: Socket()
        socket = s
        s.tcpNoDelay = true
        s.keepAlive = true
        s.connect(InetSocketAddress(host, port), 3000)
        val out = s.getOutputStream()
        val input = s.getInputStream()
        onStatus(Status.Connected)

        val alive = AtomicBoolean(true)
        thread(name = "PicoLink-rx", isDaemon = true) {
            try {
                while (true) {
                    val b = input.read()
                    if (b < 0) break
                    synchronized(lock) {
                        val f = inFlight
                        if (b != 0 && f != null && f.seq == b) {    // 0 = hello acknowledged
                            inFlight = null
                            lock.notifyAll()
                        }
                    }
                }
            } catch (ignored: IOException) {
            }
            alive.set(false)
            synchronized(lock) { lock.notifyAll() }
        }

        out.write(byteArrayOf(0, session.size.toByte()) + session)
        out.flush()

        synchronized(lock) {
            inFlight?.let { writeFrame(out, it) }            // re-send; the Pico drops it if already typed
            while (alive.get() && running && !restartNow) {
                val f = inFlight
                if (f == null && pending.isNotEmpty()) {
                    val n = minOf(maxFrame, pending.size)
                    val data = ByteArray(n) { pending.removeFirst() }
                    val frame = Frame(nextSeq, data)
                    nextSeq = if (nextSeq == 255) 1 else nextSeq + 1
                    inFlight = frame
                    writeFrame(out, frame)
                    continue
                }
                if (f != null) {
                    val wait = ackTimeoutMs - (System.currentTimeMillis() - f.sentAt)
                    if (wait <= 0) throw IOException("No reply from Pico")
                    lock.wait(wait)
                } else {
                    lock.wait(1000)
                }
            }
        }
        if (!alive.get() && running && !restartNow) throw IOException("Connection closed")
    }

    private fun writeFrame(out: OutputStream, f: Frame) {
        out.write(byteArrayOf(f.seq.toByte(), f.data.size.toByte()) + f.data)
        out.flush()
        f.sentAt = System.currentTimeMillis()
    }

    private fun closeSocket() {
        try { socket?.close() } catch (ignored: IOException) {}
        socket = null
    }

    private fun sleepQuietly(ms: Long) {
        try { Thread.sleep(ms) } catch (ignored: InterruptedException) {}
    }

    private fun describe(e: Exception): String = when (e) {
        is ConnectException -> "Bridge not listening"
        is NoRouteToHostException -> "Not on Pico Wi-Fi"
        is SocketTimeoutException -> "Not on Pico Wi-Fi"
        else -> e.message?.takeIf { it.length < 40 } ?: "Not connected"
    }
}

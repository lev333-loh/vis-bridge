package dev.visbridge

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class LocalWsServer(
    private val port: Int = 18765,
    private val onClientsChanged: (Int) -> Unit = {},
    private val onMessage: (String) -> Unit = {}
) {
    private class Client(val socket: Socket, val out: OutputStream) {
        val writeLock = Any()
    }

    private val running = AtomicBoolean(false)
    private val clients = CopyOnWriteArrayList<Client>()
    private val pendingText = AtomicReference<String?>(null)
    private val lastText = AtomicReference<String>("[0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]")
    private val sendLock = Object()

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var senderThread: Thread? = null

    val clientCount: Int
        get() = clients.size

    fun start() {
        if (!running.compareAndSet(false, true)) return

        senderThread = Thread({
            while (running.get()) {
                val text = synchronized(sendLock) {
                    while (running.get() && pendingText.get() == null) {
                        try {
                            sendLock.wait()
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    pendingText.getAndSet(null)
                } ?: continue

                if (clients.isEmpty()) continue
                val payload = text.toByteArray(Charsets.UTF_8)
                for (c in clients) {
                    try {
                        sendFrame(c, 0x81, payload)
                    } catch (_: Exception) {
                        removeClient(c)
                    }
                }
            }
        }, "ws-sender").apply {
            isDaemon = true
            start()
        }

        acceptThread = Thread({
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                serverSocket = ss
                while (running.get()) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    Thread({ handleClient(sock) }, "ws-client").apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (_: Exception) {
            } finally {
                stop()
            }
        }, "ws-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        synchronized(sendLock) {
            sendLock.notifyAll()
        }
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        for (c in clients) {
            closeClient(c)
        }
        clients.clear()
        onClientsChanged(0)
    }

    fun broadcast(text: String) {
        lastText.set(text)
        if (!running.get() || clients.isEmpty()) return
        pendingText.set(text)
        synchronized(sendLock) {
            sendLock.notifyAll()
        }
    }

    private fun handleClient(sock: Socket) {
        var client: Client? = null
        try {
            sock.tcpNoDelay = true
            val input = sock.getInputStream()
            val out = sock.getOutputStream()
            val headers = readHttpHeaders(input) ?: run {
                sock.close()
                return
            }
            val key = headers.lineSequence()
                .firstOrNull { it.startsWith("sec-websocket-key:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?: run {
                    sock.close()
                    return
                }

            val accept = Base64.encodeToString(
                MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
                Base64.NO_WRAP
            )
            val resp = buildString {
                append("HTTP/1.1 101 Switching Protocols\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Accept: ").append(accept).append("\r\n\r\n")
            }
            out.write(resp.toByteArray(Charsets.US_ASCII))
            out.flush()

            val c = Client(sock, out)
            client = c
            clients.add(c)
            onClientsChanged(clients.size)

            sendFrame(c, 0x81, lastText.get().toByteArray(Charsets.UTF_8))
            readClientFrames(input, c)
        } catch (_: Exception) {
        } finally {
            if (client != null) {
                removeClient(client)
            } else {
                try {
                    sock.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun readHttpHeaders(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 8192) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return buf.toString(Charsets.US_ASCII.name())
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }

    private fun readClientFrames(input: InputStream, client: Client) {
        while (running.get()) {
            val b1 = input.read()
            if (b1 < 0) break
            val b2 = input.read()
            if (b2 < 0) break

            val opcode = b1 and 0x0F
            val masked = (b2 and 0x80) != 0
            var len = (b2 and 0x7F).toLong()
            if (len == 126L) {
                val h = input.read()
                val l = input.read()
                if (h < 0 || l < 0) break
                len = ((h shl 8) or l).toLong()
            } else if (len == 127L) {
                var ext = 0L
                for (i in 0 until 8) {
                    val v = input.read()
                    if (v < 0) throw EOFException()
                    ext = (ext shl 8) or v.toLong()
                }
                len = ext
            }

            if (len > 65536L) break
            val mask = ByteArray(4)
            if (masked) {
                readExact(input, mask, 4)
            }
            val payload = ByteArray(len.toInt())
            if (payload.isNotEmpty()) {
                readExact(input, payload, payload.size)
                if (masked) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                    }
                }
            }

            when (opcode) {
                0x1 -> { // Text frame
                    try {
                        onMessage(String(payload, Charsets.UTF_8))
                    } catch (_: Exception) {
                    }
                }
                0x8 -> { // Close
                    try {
                        sendFrame(client, 0x88, ByteArray(0))
                    } catch (_: Exception) {
                    }
                    break
                }
                0x9 -> { // Ping -> Pong
                    sendFrame(client, 0x8A, payload)
                }
            }
        }
    }

    private fun readExact(input: InputStream, buf: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
    }

    private fun sendFrame(client: Client, firstByte: Int, payload: ByteArray) {
        synchronized(client.writeLock) {
            val out = client.out
            out.write(firstByte)
            when {
                payload.size < 126 -> out.write(payload.size)
                payload.size <= 65535 -> {
                    out.write(126)
                    out.write((payload.size ushr 8) and 0xFF)
                    out.write(payload.size and 0xFF)
                }
                else -> return
            }
            if (payload.isNotEmpty()) {
                out.write(payload)
            }
            out.flush()
        }
    }

    private fun removeClient(client: Client) {
        if (clients.remove(client)) {
            closeClient(client)
            onClientsChanged(clients.size)
        }
    }

    private fun closeClient(client: Client) {
        try {
            client.socket.close()
        } catch (_: Exception) {
        }
    }
}

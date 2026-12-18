package dev.koga.hopi.connect

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Path
import kotlin.concurrent.thread

/**
 * [BridgeClient] reads a [Socket] with a read timeout, which a Unix domain channel cannot provide.
 * The relay carries the bridge's bytes between the channel and a loopback socket pair made in this
 * process; the pair's far end is checked to be the socket this process just connected, so no other
 * local process can take its place. One relay per connection; its port is ephemeral (port 0) and
 * closes with the connection.
 */
internal object UnixRelay {
    fun open(path: Path, timeoutMs: Int): Socket {
        val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            channel.connect(UnixDomainSocketAddress.of(path))
            ServerSocket(0, 1, BridgeClient.LOOPBACK).use { server ->
                server.soTimeout = timeoutMs
                val client = Socket()
                try {
                    client.connect(InetSocketAddress(BridgeClient.LOOPBACK, server.localPort), timeoutMs)
                    val near = server.accept()
                    if (near.port != client.localPort || near.inetAddress != BridgeClient.LOOPBACK) {
                        near.close()
                        throw IOException("the relay's loopback peer is not this process")
                    }
                    pump(channel, near)
                    return client
                } catch (e: IOException) {
                    client.close()
                    throw e
                }
            }
        } catch (e: IOException) {
            channel.close()
            throw e
        }
    }

    private fun pump(channel: SocketChannel, near: Socket) {
        fun end() {
            runCatching { channel.close() }
            runCatching { near.close() }
        }
        thread(isDaemon = true, name = "hopi-unix-relay-in") {
            val buffer = ByteBuffer.allocate(16 * 1024)
            try {
                val out = near.getOutputStream()
                while (true) {
                    buffer.clear()
                    if (channel.read(buffer) < 0) break
                    out.write(buffer.array(), 0, buffer.position())
                    out.flush()
                }
            } catch (_: IOException) {
                // Either side closed.
            } finally {
                end()
            }
        }
        thread(isDaemon = true, name = "hopi-unix-relay-out") {
            val bytes = ByteArray(16 * 1024)
            try {
                val input = near.getInputStream()
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    val buffer = ByteBuffer.wrap(bytes, 0, n)
                    while (buffer.hasRemaining()) channel.write(buffer)
                }
            } catch (_: IOException) {
                // Either side closed.
            } finally {
                end()
            }
        }
    }
}

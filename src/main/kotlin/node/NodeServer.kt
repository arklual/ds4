package ru.arklual.node

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class NodeServer(
    private val config: NodeServerConfig,
    private val requestHandler: NodeRequestHandler,
) {

    private val running = AtomicBoolean(false)
    private val clientExecutor: ExecutorService = Executors.newCachedThreadPool()
    private val log = NodeLog(config.nodeId)

    @Volatile
    private var serverSocket: ServerSocket? = null

    fun startBlocking() {
        if (!running.compareAndSet(false, true)) {
            return
        }

        try {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(config.host, config.port))
                serverSocket = socket

                log.info("NodeServer started: address=${config.host}:${config.port}")

                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (e: SocketException) {
                        if (running.get()) {
                            log.warn("accept error", e)
                        }
                        break
                    }
                    if (log.isDebugEnabled()) {
                        log.debug("accepted connection: remote=${client.remoteSocketAddress}")
                    }
                    clientExecutor.submit { handleClient(client) }
                }
            }
        } finally {
            running.set(false)
            shutdownExecutor()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) {
            return
        }

        try {
            serverSocket?.close()
        } catch (e: Exception) {
            log.warn("NodeServer stop error", e)
        }
        shutdownExecutor()
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                val reader = client.getInputStream().bufferedReader()
                val writer = client.getOutputStream().bufferedWriter()

                while (true) {
                    val line = reader.readLine() ?: break
                    val response = try {
                        requestHandler.handle(line)
                    } catch (e: Exception) {
                        "ERROR INTERNAL ${e.message ?: "handler failure"}"
                    }

                    writer.write(response)
                    writer.newLine()
                    writer.flush()
                }
            } catch (e: Exception) {
                log.warn("NodeServer client error: remote=${client.remoteSocketAddress}", e)
            }
        }
    }

    private fun shutdownExecutor() {
        clientExecutor.shutdownNow()
        if (!clientExecutor.awaitTermination(1, TimeUnit.SECONDS)) {
            log.warn("NodeServer warning: clients did not stop in time")
        }
    }
}

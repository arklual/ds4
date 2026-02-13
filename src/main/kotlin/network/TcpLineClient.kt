package ru.arklual.network

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import java.net.InetSocketAddress
import java.net.Socket

object TcpLineClient {
    fun sendAndReadLine(
        host: String,
        port: Int,
        requestLine: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): String {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs

            val writer = socket.getOutputStream().bufferedWriter()
            val reader = socket.getInputStream().bufferedReader()

            writer.write(requestLine)
            writer.newLine()
            writer.flush()

            return reader.readLine()
                ?: throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "empty response")
        }
    }
}

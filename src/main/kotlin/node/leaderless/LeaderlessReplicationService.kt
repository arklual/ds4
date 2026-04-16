package ru.arklual.node.leaderless

import ru.arklual.cluster.ClusterNode
import ru.arklual.network.TcpLineClient
import ru.arklual.node.NodeLog
import ru.arklual.protocol.WireFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class QuorumWriteResult(
    val ackedNodeIds: Set<String>,
    val success: Boolean,
)

data class ReadResponseEntry(
    val fromNodeId: String,
    val found: Boolean,
    val value: String,
    val lamport: Long,
    val versionNodeId: String,
    val operationId: String,
)

class LeaderlessReplicationService(private val selfNodeId: String) {
    companion object {
        private const val CONNECT_TIMEOUT_MS = 500
        private const val READ_TIMEOUT_MS = 2000
    }

    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "leaderless-repl-$selfNodeId").apply {
            isDaemon = true
        }
    }
    private val log = NodeLog(selfNodeId)

    fun writeToReplicas(
        targets: List<ClusterNode>,
        key: String,
        value: String,
        lamport: Long,
        versionNodeId: String,
        operationId: String,
        requiredAcks: Int,
        timeoutMs: Int,
        intendedHomeNodeId: String? = null,
    ): QuorumWriteResult {
        val ackedNodes = ConcurrentHashMap.newKeySet<String>()
        val latch = CountDownLatch(requiredAcks.coerceAtMost(targets.size))

        val futures = targets.map { target ->
            executor.submit {
                val acked = sendReplWrite(target, key, value, lamport, versionNodeId, operationId, intendedHomeNodeId)
                if (acked) {
                    ackedNodes.add(target.nodeId)
                    latch.countDown()
                }
            }
        }

        latch.await(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        futures.forEach { it.cancel(true) }

        return QuorumWriteResult(
            ackedNodeIds = ackedNodes.toSet(),
            success = ackedNodes.size >= requiredAcks,
        )
    }

    fun writeToReplicasAsync(
        targets: List<ClusterNode>,
        key: String,
        value: String,
        lamport: Long,
        versionNodeId: String,
        operationId: String,
    ) {
        targets.forEach { target ->
            executor.submit {
                sendReplWrite(target, key, value, lamport, versionNodeId, operationId, null)
            }
        }
    }

    fun readFromReplicas(
        targets: List<ClusterNode>,
        key: String,
        requestId: String,
        requiredResponses: Int,
        timeoutMs: Int,
    ): List<ReadResponseEntry> {
        val responses = java.util.Collections.synchronizedList(mutableListOf<ReadResponseEntry>())
        val latch = CountDownLatch(requiredResponses.coerceAtMost(targets.size))

        val futures = targets.map { target ->
            executor.submit {
                val entry = sendReadQuery(target, key, requestId)
                if (entry != null) {
                    responses.add(entry)
                    latch.countDown()
                }
            }
        }

        latch.await(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        futures.forEach { it.cancel(true) }

        return responses.toList()
    }

    private fun sendReplWrite(
        target: ClusterNode,
        key: String,
        value: String,
        lamport: Long,
        versionNodeId: String,
        operationId: String,
        intendedHomeNodeId: String?,
    ): Boolean {
        val fields = linkedMapOf<String, Any?>(
            "type" to "REPL_WRITE",
            "operationId" to operationId,
            "key" to key,
            "value" to value,
            "version" to linkedMapOf(
                "lamport" to lamport,
                "nodeId" to versionNodeId,
            ),
        )
        if (intendedHomeNodeId != null) {
            fields["intendedHomeNodeId"] = intendedHomeNodeId
        }

        return try {
            val responseRaw = TcpLineClient.sendAndReadLine(
                host = target.host,
                port = target.port,
                requestLine = WireFormat.encode(fields),
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val msg = WireFormat.decode(responseRaw)
            val type = WireFormat.getString(msg, "type") ?: ""
            val status = WireFormat.getString(msg, "status") ?: ""
            type == "REPL_WRITE_ACK" && status == "OK"
        } catch (_: Exception) {
            false
        }
    }

    private fun sendReadQuery(
        target: ClusterNode,
        key: String,
        requestId: String,
    ): ReadResponseEntry? {
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "READ_QUERY",
                "requestId" to requestId,
                "key" to key,
            ),
        )

        return try {
            val responseRaw = TcpLineClient.sendAndReadLine(
                host = target.host,
                port = target.port,
                requestLine = request,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val msg = WireFormat.decode(responseRaw)
            val type = WireFormat.getString(msg, "type") ?: ""
            if (type != "READ_RESPONSE") return null

            val found = WireFormat.getString(msg, "found") == "true"
            ReadResponseEntry(
                fromNodeId = WireFormat.getString(msg, "fromNodeId") ?: "",
                found = found,
                value = if (found) WireFormat.getString(msg, "value") ?: "" else "",
                lamport = if (found) WireFormat.getLong(msg, "lamport") ?: 0L else 0L,
                versionNodeId = if (found) WireFormat.getString(msg, "versionNodeId") ?: "" else "",
                operationId = if (found) WireFormat.getString(msg, "operationId") ?: "" else "",
            )
        } catch (_: Exception) {
            null
        }
    }
}

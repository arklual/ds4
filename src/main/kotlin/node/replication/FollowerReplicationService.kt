package ru.arklual.node.replication

import ru.arklual.cluster.ClusterNode
import ru.arklual.network.TcpLineClient
import ru.arklual.node.NodeLog
import ru.arklual.protocol.WireFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class BlockingReplicationResult(
    val ackedFollowerIds: Set<String>,
)

class FollowerReplicationService(private val selfNodeId: String) {
    companion object {
        private const val CONNECT_TIMEOUT_MS = 500
        private const val READ_TIMEOUT_MS = 1000
        private const val BLOCKING_RETRY_ATTEMPTS = 3
        private const val BLOCKING_RETRY_BACKOFF_MS = 100L
        private const val BLOCKING_RETRY_MAX_BACKOFF_MS = 1000L
        private const val BACKGROUND_RETRY_ATTEMPTS = 10
        private const val BACKGROUND_RETRY_BASE_BACKOFF_MS = 200L
        private const val BACKGROUND_RETRY_MAX_BACKOFF_MS = 5000L
    }

    private val replicationExecutor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "repl-worker-$selfNodeId").apply {
            isDaemon = true
        }
    }
    private val log = NodeLog(selfNodeId)

    fun replicateBlocking(
        followers: List<ClusterNode>,
        operation: ReplicationOperation,
        requiredAcks: Int,
        timeoutMs: Int,
    ): BlockingReplicationResult {
        if (requiredAcks <= 0) {
            return BlockingReplicationResult(ackedFollowerIds = emptySet())
        }

        if (log.isDebugEnabled()) {
            log.debug(
                "replicateBlocking: opId=${operation.operationId} followers=${followers.size} " +
                    "requiredAcks=$requiredAcks timeoutMs=$timeoutMs",
            )
        }

        val ackedFollowers = ConcurrentHashMap.newKeySet<String>()
        val latch = CountDownLatch(requiredAcks.coerceAtMost(followers.size))

        val futures = followers.map { follower ->
            replicationExecutor.submit {
                val success = replicateWithRetry(
                    follower = follower,
                    operation = operation,
                    maxAttempts = BLOCKING_RETRY_ATTEMPTS,
                    baseBackoffMs = BLOCKING_RETRY_BACKOFF_MS,
                    maxBackoffMs = BLOCKING_RETRY_MAX_BACKOFF_MS,
                    timeoutBudgetMs = timeoutMs.toLong(),
                )
                if (success) {
                    ackedFollowers.add(follower.nodeId)
                    latch.countDown()
                }
            }
        }

        latch.await(timeoutMs.toLong(), TimeUnit.MILLISECONDS)

        futures.forEach { it.cancel(true) }

        if (log.isDebugEnabled()) {
            log.debug(
                "replicateBlocking done: opId=${operation.operationId} acked=${ackedFollowers.size}/$requiredAcks",
            )
        }
        return BlockingReplicationResult(ackedFollowerIds = ackedFollowers.toSet())
    }

    fun replicateInBackground(
        followers: List<ClusterNode>,
        operation: ReplicationOperation,
    ) {
        followers.forEach { follower ->
            replicationExecutor.submit {
                val success = replicateWithRetry(
                    follower = follower,
                    operation = operation,
                    maxAttempts = BACKGROUND_RETRY_ATTEMPTS,
                    baseBackoffMs = BACKGROUND_RETRY_BASE_BACKOFF_MS,
                    maxBackoffMs = BACKGROUND_RETRY_MAX_BACKOFF_MS,
                    timeoutBudgetMs = Long.MAX_VALUE,
                )
                if (!success) {
                    log.warn(
                        "background replication failed: follower=${follower.nodeId} " +
                            "address=${follower.host}:${follower.port} opId=${operation.operationId} " +
                            "attempts=$BACKGROUND_RETRY_ATTEMPTS",
                    )
                }
            }
        }
    }

    private fun replicateWithRetry(
        follower: ClusterNode,
        operation: ReplicationOperation,
        maxAttempts: Int,
        baseBackoffMs: Long,
        maxBackoffMs: Long,
        timeoutBudgetMs: Long,
    ): Boolean {
        val startMs = System.currentTimeMillis()
        var attempt = 0

        while (attempt < maxAttempts) {
            val elapsedMs = System.currentTimeMillis() - startMs
            if (elapsedMs >= timeoutBudgetMs) {
                return false
            }

            val success = sendReplica(follower, operation)
            if (success) {
                return true
            }

            attempt += 1
            if (attempt < maxAttempts) {
                val backoff = (baseBackoffMs * (1L shl (attempt - 1).coerceAtMost(5)))
                    .coerceAtMost(maxBackoffMs)
                try {
                    Thread.sleep(backoff)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }

        return false
    }

    private fun sendReplica(
        follower: ClusterNode,
        operation: ReplicationOperation,
    ): Boolean {
        val fields = linkedMapOf<String, Any?>(
            "type" to "REPL_PUT",
            "operationId" to operation.operationId,
            "originNodeId" to operation.originNodeId,
            "sourceNodeId" to selfNodeId,
            "operationType" to "PUT",
            "key" to operation.key,
            "value" to operation.value,
        )

        if (operation.lamport > 0 && operation.versionNodeId.isNotBlank()) {
            fields["version"] = linkedMapOf(
                "lamport" to operation.lamport,
                "nodeId" to operation.versionNodeId,
            )
        }

        val request = WireFormat.encode(fields)

        return try {
            val responseRaw = TcpLineClient.sendAndReadLine(
                host = follower.host,
                port = follower.port,
                requestLine = request,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )

            val msg = WireFormat.decode(responseRaw)
            val type = WireFormat.getString(msg, "type") ?: ""
            val operationId = WireFormat.getString(msg, "operationId") ?: ""
            val status = WireFormat.getString(msg, "status") ?: ""
            (type == "ACK" || type == "REPL_ACK") && operationId == operation.operationId && status == "OK"
        } catch (_: Exception) {
            false
        }
    }
}

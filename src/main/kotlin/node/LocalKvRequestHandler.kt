package ru.arklual.node

import ru.arklual.cluster.ClusterNode
import ru.arklual.cluster.ReplicationMode
import ru.arklual.node.replication.FollowerReplicationService
import ru.arklual.node.replication.ReplicationContext
import ru.arklual.node.replication.ReplicationOperation
import ru.arklual.node.replication.ReplicationStrategyProvider
import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.protocol.WireFormat
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

private data class RuntimeClusterState(
    val nodes: Map<String, ClusterNode>,
    val leaderNodeId: String?,
    val replicationMode: ReplicationMode,
    val replicationFactor: Int,
    val semiSyncAcks: Int,
    val minReplicationDelayMs: Int,
    val maxReplicationDelayMs: Int,
)

class LocalKvRequestHandler(config: NodeServerConfig) : NodeRequestHandler {
    companion object {
        private const val SEEN_OPERATION_TTL_MS = 5 * 60 * 1000L
        private const val HOT_PATH_TIMEOUT_MS = 1500
    }

    private val selfNode = ClusterNode(
        nodeId = config.nodeId,
        host = config.host,
        port = config.port,
    )
    private val log = NodeLog(selfNode.nodeId)
    private val storage = ConcurrentHashMap<String, String>()
    private val seenOperationIds = ConcurrentHashMap<String, Long>()
    private val followerReplicationService = FollowerReplicationService(selfNode.nodeId)
    private val seenOperationCleanupExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "seen-op-cleaner-${selfNode.nodeId}").apply {
            isDaemon = true
        }
    }

    @Volatile
    private var clusterState = RuntimeClusterState(
        nodes = mapOf(selfNode.nodeId to selfNode),
        leaderNodeId = selfNode.nodeId,
        replicationMode = ReplicationMode.ASYNC,
        replicationFactor = 1,
        semiSyncAcks = 1,
        minReplicationDelayMs = 0,
        maxReplicationDelayMs = 0,
    )

    init {
        seenOperationCleanupExecutor.scheduleAtFixedRate(
            { cleanupSeenOperationIds(System.currentTimeMillis()) },
            1,
            1,
            TimeUnit.MINUTES,
        )
    }

    override fun handle(requestLine: String): String {
        val line = requestLine.trim()
        if (line.isEmpty()) {
            log.warn("empty request line")
            return errorResponse("-", "BAD_REQUEST", "empty request")
        }

        val msg = try {
            WireFormat.decode(line)
        } catch (_: Exception) {
            log.warn("invalid JSON frame")
            return errorResponse("-", "BAD_REQUEST", "invalid JSON frame")
        }

        val type = WireFormat.getString(msg, "type") ?: ""

        return when (type) {
            "CLIENT_PUT" -> handleClientPut(msg)
            "CLIENT_GET" -> handleClientGet(msg)
            "CLIENT_DUMP" -> handleClientDump(msg)
            "CLUSTER_UPDATE" -> handleClusterUpdate(msg)
            "REPL_PUT" -> handleReplicaPut(msg)
            "PING" -> ackResponse("ping", "OK", "PONG nodeId=${selfNode.nodeId}")
            else -> errorResponse("-", "BAD_REQUEST", "unknown type: $type")
        }
    }

    private fun handleClientPut(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val key = WireFormat.getString(msg, "key")
        val value = WireFormat.getString(msg, "value")

        if (key.isNullOrBlank()) {
            return errorResponse(requestId, "BAD_REQUEST", "key must not be blank")
        }
        if (value == null) {
            return errorResponse(requestId, "BAD_REQUEST", "value is required")
        }

        val currentState = clusterState
        if (currentState.leaderNodeId != selfNode.nodeId) {
            log.warn(
                "CLIENT_PUT not leader: requestId=$requestId key=$key " +
                    "leader=${currentState.leaderNodeId ?: "unknown"}",
            )
            return errorResponse(
                requestId = requestId,
                errorCode = "NOT_LEADER",
                message = "leaderNodeId=${currentState.leaderNodeId ?: "unknown"}",
            )
        }

        storage[key] = value

        val followers = currentState.nodes.values
            .filter { node -> node.nodeId != selfNode.nodeId }
            .sortedBy { node -> node.nodeId }
        val operation = ReplicationOperation(
            operationId = UUID.randomUUID().toString(),
            key = key,
            value = value,
        )
        val strategy = ReplicationStrategyProvider.provide(currentState.replicationMode)
        val replicationContext = ReplicationContext(
            followers = followers,
            replicationFactor = currentState.replicationFactor,
            semiSyncAcks = currentState.semiSyncAcks,
            hotPathTimeoutMs = HOT_PATH_TIMEOUT_MS,
            operation = operation,
        )
        val replicationOutcome = strategy.replicate(
            context = replicationContext,
            followerReplicationService = followerReplicationService,
        )

        return if (replicationOutcome.success) {
            if (log.isDebugEnabled()) {
                log.debug(
                    "CLIENT_PUT ok: requestId=$requestId key=$key opId=${operation.operationId} " +
                        "mode=${currentState.replicationMode.wireValue} rf=${currentState.replicationFactor} " +
                        "k=${currentState.semiSyncAcks} outcome=${replicationOutcome.message}",
                )
            }
            okResponse(
                requestId = requestId,
                message = "nodeId=${selfNode.nodeId} operationId=${operation.operationId} ${replicationOutcome.message}",
            )
        } else {
            log.warn(
                "CLIENT_PUT replication failed: requestId=$requestId key=$key opId=${operation.operationId} " +
                    "mode=${currentState.replicationMode.wireValue} rf=${currentState.replicationFactor} " +
                    "k=${currentState.semiSyncAcks} errorCode=${replicationOutcome.errorCode ?: "-"} " +
                    "outcome=${replicationOutcome.message}",
            )
            errorResponse(
                requestId = requestId,
                errorCode = replicationOutcome.errorCode ?: "INTERNAL_ERROR",
                message = replicationOutcome.message,
            )
        }
    }

    private fun handleClientGet(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val key = WireFormat.getString(msg, "key")

        if (key.isNullOrBlank()) {
            return errorResponse(requestId, "BAD_REQUEST", "key must not be blank")
        }

        val value = storage[key] ?: return okResponse(requestId, "NOT_FOUND")
        return okResponse(requestId, "value=$value")
    }

    private fun handleClientDump(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val currentState = clusterState
        val dump = storage.entries
            .sortedBy { it.key }
            .joinToString(separator = ";") { "${it.key}=${it.value}" }

        return okResponse(
            requestId = requestId,
            message = "nodeId=${selfNode.nodeId} leader=${currentState.leaderNodeId ?: "-"} " +
                "mode=${currentState.replicationMode.wireValue} rf=${currentState.replicationFactor} " +
                "k=${currentState.semiSyncAcks} entries={$dump}",
        )
    }

    private fun handleClusterUpdate(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val leaderNodeId = WireFormat.getString(msg, "leaderNodeId")?.ifBlank { null }
        val replicationModeRaw = WireFormat.getString(msg, "replicationMode") ?: ""
        val replicationMode = ReplicationMode.fromWireValue(replicationModeRaw)
            ?: return errorResponse(requestId, "BAD_REQUEST", "unknown replication mode: $replicationModeRaw")
        val replicationFactor = WireFormat.getInt(msg, "replicationFactor")
            ?: return errorResponse(requestId, "BAD_REQUEST", "replicationFactor must be integer")
        val semiSyncAcks = WireFormat.getInt(msg, "semiSyncAcks")
            ?: return errorResponse(requestId, "BAD_REQUEST", "semiSyncAcks must be integer")
        val minDelayMs = WireFormat.getInt(msg, "minReplicationDelayMs")
            ?: return errorResponse(requestId, "BAD_REQUEST", "minReplicationDelayMs must be integer")
        val maxDelayMs = WireFormat.getInt(msg, "maxReplicationDelayMs")
            ?: return errorResponse(requestId, "BAD_REQUEST", "maxReplicationDelayMs must be integer")

        val parsedNodes = try {
            parseNodesFromJson(msg)
        } catch (_: Exception) {
            return errorResponse(requestId, "BAD_REQUEST", "invalid nodes payload")
        }

        val newState = RuntimeClusterState(
            nodes = parsedNodes,
            leaderNodeId = leaderNodeId,
            replicationMode = replicationMode,
            replicationFactor = replicationFactor,
            semiSyncAcks = semiSyncAcks,
            minReplicationDelayMs = minDelayMs,
            maxReplicationDelayMs = maxDelayMs,
        )
        val validationError = validateClusterState(newState)
        if (validationError != null) {
            log.warn("CLUSTER_UPDATE rejected: requestId=$requestId error=$validationError")
            return errorResponse(requestId, "BAD_REQUEST", validationError)
        }

        clusterState = newState
        log.info(
            "CLUSTER_UPDATE applied: leader=${leaderNodeId ?: "-"} mode=${replicationMode.wireValue} " +
                "rf=$replicationFactor k=$semiSyncAcks delay=${minDelayMs}..${maxDelayMs} nodes=${parsedNodes.size}",
        )
        return okResponse(
            requestId = requestId,
            message = "cluster update applied on ${selfNode.nodeId}",
        )
    }

    private fun handleReplicaPut(msg: Map<String, Any?>): String {
        val operationId = WireFormat.getString(msg, "operationId") ?: "-"
        val originNodeId = WireFormat.getString(msg, "originNodeId") ?: "-"
        val key = WireFormat.getString(msg, "key")
        val value = WireFormat.getString(msg, "value")

        if (key.isNullOrBlank()) {
            log.warn("REPL_PUT bad request: operationId=$operationId originNodeId=$originNodeId key is blank")
            return ackResponse(operationId, "ERROR", "key must not be blank")
        }
        if (value == null) {
            log.warn("REPL_PUT bad request: operationId=$operationId originNodeId=$originNodeId value is missing")
            return ackResponse(operationId, "ERROR", "value is required")
        }

        applyReplicationDelayIfNeeded()

        val nowMs = System.currentTimeMillis()
        cleanupSeenOperationIds(nowMs)

        val existingTimestamp = seenOperationIds[operationId]
        if (existingTimestamp != null && nowMs - existingTimestamp <= SEEN_OPERATION_TTL_MS) {
            if (log.isDebugEnabled()) {
                log.debug("REPL_PUT duplicate: operationId=$operationId originNodeId=$originNodeId key=$key")
            }
            return ackResponse(operationId, "OK", "duplicate")
        }

        storage[key] = value
        seenOperationIds[operationId] = nowMs

        if (log.isDebugEnabled()) {
            log.debug("REPL_PUT applied: operationId=$operationId originNodeId=$originNodeId key=$key")
        }
        return ackResponse(operationId, "OK", "applied")
    }

    private fun validateClusterState(state: RuntimeClusterState): String? {
        if (state.nodes.isEmpty()) {
            return "cluster must contain at least one node"
        }
        if (state.leaderNodeId != null && !state.nodes.containsKey(state.leaderNodeId)) {
            return "leader `${state.leaderNodeId}` is not part of cluster"
        }
        if (state.replicationFactor < 1) {
            return "replication factor must be >= 1"
        }
        if (state.replicationFactor > state.nodes.size) {
            return "replication factor must be <= cluster size"
        }
        if (state.minReplicationDelayMs < 0 || state.maxReplicationDelayMs < 0) {
            return "replication delay must be non-negative"
        }
        if (state.minReplicationDelayMs > state.maxReplicationDelayMs) {
            return "min delay must be <= max delay"
        }
        if (state.replicationMode == ReplicationMode.SEMI_SYNC) {
            if (state.replicationFactor <= 1) {
                return "semi-sync requires replication factor >= 2"
            }
            if (state.semiSyncAcks < 1 || state.semiSyncAcks > state.replicationFactor - 1) {
                return "semi-sync requires 1 <= K <= RF-1"
            }
        }
        return null
    }

    private fun parseNodesFromJson(msg: Map<String, Any?>): Map<String, ClusterNode> {
        val nodesList = WireFormat.getNodesList(msg)
        if (nodesList.isEmpty()) {
            return emptyMap()
        }

        val nodes = linkedMapOf<String, ClusterNode>()
        for (nodeMap in nodesList) {
            val nodeId = WireFormat.requireString(nodeMap, "nodeId").trim()
            val host = WireFormat.requireString(nodeMap, "host").trim()
            val port = WireFormat.requireInt(nodeMap, "port")
            if (nodeId.isBlank() || host.isBlank()) {
                throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "nodeId/host must not be blank")
            }
            if (nodes.containsKey(nodeId)) {
                throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "duplicate nodeId: $nodeId")
            }
            nodes[nodeId] = ClusterNode(nodeId = nodeId, host = host, port = port)
        }
        return nodes
    }

    private fun applyReplicationDelayIfNeeded() {
        val stateSnapshot = clusterState
        if (stateSnapshot.maxReplicationDelayMs <= 0) {
            return
        }

        val delayMs = if (stateSnapshot.minReplicationDelayMs == stateSnapshot.maxReplicationDelayMs) {
            stateSnapshot.minReplicationDelayMs
        } else {
            ThreadLocalRandom.current().nextInt(
                stateSnapshot.minReplicationDelayMs,
                stateSnapshot.maxReplicationDelayMs + 1,
            )
        }

        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs.toLong())
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun cleanupSeenOperationIds(nowMs: Long) {
        seenOperationIds.entries.removeIf { entry ->
            nowMs - entry.value > SEEN_OPERATION_TTL_MS
        }
    }

    private fun okResponse(requestId: String, message: String): String {
        return WireFormat.encode(
            linkedMapOf(
                "type" to "RESPONSE",
                "requestId" to requestId,
                "status" to "OK",
                "message" to message,
            ),
        )
    }

    private fun errorResponse(requestId: String, errorCode: String, message: String): String {
        return WireFormat.encode(
            linkedMapOf(
                "type" to "RESPONSE",
                "requestId" to requestId,
                "status" to "ERROR",
                "errorCode" to errorCode,
                "message" to message,
            ),
        )
    }

    private fun ackResponse(operationId: String, status: String, message: String): String {
        return WireFormat.encode(
            linkedMapOf(
                "type" to "ACK",
                "operationId" to operationId,
                "status" to status,
                "message" to message,
            ),
        )
    }
}

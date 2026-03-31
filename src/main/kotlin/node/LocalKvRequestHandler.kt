package ru.arklual.node

import ru.arklual.cluster.ClusterMode
import ru.arklual.cluster.ClusterNode
import ru.arklual.cluster.ReplicationMode
import ru.arklual.cluster.Topology
import ru.arklual.node.topology.MeshTopologyStrategy
import ru.arklual.node.topology.RingTopologyStrategy
import ru.arklual.node.topology.StarTopologyStrategy
import ru.arklual.node.topology.TopologyStrategy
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
import java.util.concurrent.atomic.AtomicLong

internal data class RuntimeClusterState(
    val nodes: Map<String, ClusterNode>,
    val leaderNodeId: String?,
    val leaderNodeIds: Set<String>,
    val mode: ClusterMode,
    val topology: Topology,
    val starCenterId: String?,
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
    private val storage = ConcurrentHashMap<String, VersionedValue>()
    private val seenOperationIds = ConcurrentHashMap<String, Long>()
    private val followerReplicationService = FollowerReplicationService(selfNode.nodeId)
    private val lamportCounter = AtomicLong(0)
    private val seenOperationCleanupExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "seen-op-cleaner-${selfNode.nodeId}").apply {
            isDaemon = true
        }
    }

    @Volatile
    private var clusterState = RuntimeClusterState(
        nodes = mapOf(selfNode.nodeId to selfNode),
        leaderNodeId = selfNode.nodeId,
        leaderNodeIds = emptySet(),
        mode = ClusterMode.SINGLE,
        topology = Topology.MESH,
        starCenterId = null,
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

        if (currentState.mode == ClusterMode.MULTI) {
            return handleMultiLeaderPut(requestId, key, value, currentState)
        }

        return handleSingleLeaderPut(requestId, key, value, currentState)
    }

    private fun handleSingleLeaderPut(
        requestId: String,
        key: String,
        value: String,
        currentState: RuntimeClusterState,
    ): String {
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

        val newLamport = lamportCounter.incrementAndGet()
        val version = VersionedValue(value = value, lamport = newLamport, nodeId = selfNode.nodeId)
        storage[key] = version

        val followers = currentState.nodes.values
            .filter { node -> node.nodeId != selfNode.nodeId }
            .sortedBy { node -> node.nodeId }
        val operation = ReplicationOperation(
            operationId = UUID.randomUUID().toString(),
            originNodeId = selfNode.nodeId,
            key = key,
            value = value,
            lamport = newLamport,
            versionNodeId = selfNode.nodeId,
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

    private fun handleMultiLeaderPut(
        requestId: String,
        key: String,
        value: String,
        currentState: RuntimeClusterState,
    ): String {
        if (!currentState.leaderNodeIds.contains(selfNode.nodeId)) {
            val suggestedLeader = currentState.leaderNodeIds.firstOrNull() ?: "unknown"
            log.warn("CLIENT_PUT not leader for write: requestId=$requestId key=$key")
            return errorResponse(
                requestId = requestId,
                errorCode = "NOT_LEADER_FOR_WRITE",
                message = "leaderNodeId=$suggestedLeader",
            )
        }

        val newLamport = lamportCounter.incrementAndGet()
        val version = VersionedValue(value = value, lamport = newLamport, nodeId = selfNode.nodeId)
        storage[key] = version

        val operationId = UUID.randomUUID().toString()
        seenOperationIds[operationId] = System.currentTimeMillis()

        val targets = getTopologyTargets(
            currentState = currentState,
            sourceNodeId = selfNode.nodeId,
            isLocalPut = true,
        )

        val operation = ReplicationOperation(
            operationId = operationId,
            originNodeId = selfNode.nodeId,
            key = key,
            value = value,
            lamport = newLamport,
            versionNodeId = selfNode.nodeId,
        )

        followerReplicationService.replicateInBackground(
            followers = targets,
            operation = operation,
        )

        if (log.isDebugEnabled()) {
            log.debug(
                "CLIENT_PUT multi ok: requestId=$requestId key=$key opId=$operationId " +
                    "lamport=$newLamport targets=${targets.size} topology=${currentState.topology.wireValue}",
            )
        }

        return okResponse(
            requestId = requestId,
            message = "nodeId=${selfNode.nodeId} operationId=$operationId lamport=$newLamport",
        )
    }

    private fun handleClientGet(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val key = WireFormat.getString(msg, "key")

        if (key.isNullOrBlank()) {
            return errorResponse(requestId, "BAD_REQUEST", "key must not be blank")
        }

        val versioned = storage[key] ?: return okResponse(requestId, "NOT_FOUND")
        return okResponse(
            requestId,
            "value=${versioned.value} lamport=${versioned.lamport} versionNodeId=${versioned.nodeId}",
        )
    }

    private fun handleClientDump(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val currentState = clusterState
        val dump = storage.entries
            .sortedBy { it.key }
            .joinToString(separator = ";") { "${it.key}=${it.value.value}@(${it.value.lamport},${it.value.nodeId})" }

        val modeInfo = if (currentState.mode == ClusterMode.MULTI) {
            "mode=multi topology=${currentState.topology.wireValue} " +
                "leaders=[${currentState.leaderNodeIds.joinToString(",")}]"
        } else {
            "mode=single leader=${currentState.leaderNodeId ?: "-"} " +
                "replMode=${currentState.replicationMode.wireValue} rf=${currentState.replicationFactor} " +
                "k=${currentState.semiSyncAcks}"
        }

        return okResponse(
            requestId = requestId,
            message = "nodeId=${selfNode.nodeId} $modeInfo entries={$dump}",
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

        val modeRaw = WireFormat.getString(msg, "mode") ?: "single"
        val mode = ClusterMode.fromWireValue(modeRaw) ?: ClusterMode.SINGLE
        val topologyRaw = WireFormat.getString(msg, "topology") ?: "mesh"
        val topology = Topology.fromWireValue(topologyRaw) ?: Topology.MESH
        val leaderNodeIds = WireFormat.getStringList(msg, "leaderNodeIds").toSet()
        val starCenterId = WireFormat.getString(msg, "starCenterId")?.ifBlank { null }

        val parsedNodes = try {
            parseNodesFromJson(msg)
        } catch (_: Exception) {
            return errorResponse(requestId, "BAD_REQUEST", "invalid nodes payload")
        }

        val newState = RuntimeClusterState(
            nodes = parsedNodes,
            leaderNodeId = leaderNodeId,
            leaderNodeIds = leaderNodeIds,
            mode = mode,
            topology = topology,
            starCenterId = starCenterId,
            replicationMode = replicationMode,
            replicationFactor = replicationFactor,
            semiSyncAcks = semiSyncAcks,
            minReplicationDelayMs = minDelayMs,
            maxReplicationDelayMs = maxDelayMs,
        )
        val validationError = ClusterStateValidator.validate(newState)
        if (validationError != null) {
            log.warn("CLUSTER_UPDATE rejected: requestId=$requestId error=$validationError")
            return errorResponse(requestId, "BAD_REQUEST", validationError)
        }

        clusterState = newState
        log.info(
            "CLUSTER_UPDATE applied: mode=${mode.wireValue} topology=${topology.wireValue} " +
                "leader=${leaderNodeId ?: "-"} leaders=${leaderNodeIds} " +
                "starCenter=${starCenterId ?: "-"} " +
                "replMode=${replicationMode.wireValue} rf=$replicationFactor k=$semiSyncAcks " +
                "delay=${minDelayMs}..${maxDelayMs} nodes=${parsedNodes.size}",
        )
        return okResponse(
            requestId = requestId,
            message = "cluster update applied on ${selfNode.nodeId}",
        )
    }

    private fun handleReplicaPut(msg: Map<String, Any?>): String {
        val operationId = WireFormat.getString(msg, "operationId") ?: "-"
        val originNodeId = WireFormat.getString(msg, "originNodeId") ?: "-"
        val sourceNodeId = WireFormat.getString(msg, "sourceNodeId") ?: originNodeId
        val key = WireFormat.getString(msg, "key")
        val value = WireFormat.getString(msg, "value")

        if (key.isNullOrBlank()) {
            log.warn("REPL_PUT bad request: operationId=$operationId key is blank")
            return ackResponse(operationId, "ERROR", "key must not be blank")
        }
        if (value == null) {
            log.warn("REPL_PUT bad request: operationId=$operationId value is missing")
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

        seenOperationIds[operationId] = nowMs

        val currentState = clusterState

        val versionObj = WireFormat.getObject(msg, "version")
        if (versionObj != null && currentState.mode == ClusterMode.MULTI) {
            val remoteLamport = WireFormat.getLong(versionObj, "lamport") ?: 0L
            val remoteNodeId = WireFormat.getString(versionObj, "nodeId") ?: originNodeId

            updateLamportOnReceive(remoteLamport)

            val incoming = VersionedValue(value = value, lamport = remoteLamport, nodeId = remoteNodeId)
            val existing = storage[key]
            if (existing == null || incoming.isNewerThan(existing)) {
                storage[key] = incoming
                if (log.isDebugEnabled()) {
                    log.debug(
                        "REPL_PUT applied LWW: opId=$operationId key=$key " +
                            "version=($remoteLamport,$remoteNodeId) origin=$originNodeId",
                    )
                }
            } else {
                if (log.isDebugEnabled()) {
                    log.debug(
                        "REPL_PUT skipped LWW: opId=$operationId key=$key " +
                            "incoming=($remoteLamport,$remoteNodeId) existing=(${existing.lamport},${existing.nodeId})",
                    )
                }
            }

            forwardIfNeeded(currentState, operationId, originNodeId, sourceNodeId, key, value, remoteLamport, remoteNodeId)
        } else {
            val newLamport = lamportCounter.incrementAndGet()
            storage[key] = VersionedValue(value = value, lamport = newLamport, nodeId = originNodeId)
            if (log.isDebugEnabled()) {
                log.debug("REPL_PUT applied: operationId=$operationId originNodeId=$originNodeId key=$key")
            }
        }

        return ackResponse(operationId, "OK", "applied")
    }

    private fun updateLamportOnReceive(remoteLamport: Long) {
        while (true) {
            val current = lamportCounter.get()
            val newValue = maxOf(current, remoteLamport) + 1
            if (lamportCounter.compareAndSet(current, newValue)) {
                break
            }
        }
    }

    private fun forwardIfNeeded(
        currentState: RuntimeClusterState,
        operationId: String,
        originNodeId: String,
        sourceNodeId: String,
        key: String,
        value: String,
        lamport: Long,
        versionNodeId: String,
    ) {
        if (!currentState.leaderNodeIds.contains(selfNode.nodeId)) {
            return
        }

        val targets = getTopologyTargets(
            currentState = currentState,
            sourceNodeId = sourceNodeId,
            isLocalPut = false,
        )

        if (targets.isEmpty()) {
            return
        }

        val operation = ReplicationOperation(
            operationId = operationId,
            originNodeId = originNodeId,
            key = key,
            value = value,
            lamport = lamport,
            versionNodeId = versionNodeId,
        )

        followerReplicationService.replicateInBackground(
            followers = targets,
            operation = operation,
        )

        if (log.isDebugEnabled()) {
            log.debug(
                "REPL_PUT forwarded: opId=$operationId targets=${targets.map { it.nodeId }} " +
                    "topology=${currentState.topology.wireValue}",
            )
        }
    }

    private fun resolveTopologyStrategy(currentState: RuntimeClusterState): TopologyStrategy {
        return when (currentState.topology) {
            Topology.MESH -> MeshTopologyStrategy()
            Topology.RING -> RingTopologyStrategy()
            Topology.STAR -> StarTopologyStrategy(currentState.starCenterId ?: "")
        }
    }

    private fun getTopologyTargets(
        currentState: RuntimeClusterState,
        sourceNodeId: String,
        isLocalPut: Boolean,
    ): List<ClusterNode> {
        val strategy = resolveTopologyStrategy(currentState)
        val leaderNodes = currentState.nodes.filterKeys { it in currentState.leaderNodeIds }
        val topologyTargets = strategy.getTargets(selfNode.nodeId, leaderNodes, sourceNodeId, isLocalPut)

        if (isLocalPut) {
            val followers = currentState.nodes.values
                .filter { it.nodeId != selfNode.nodeId && it.nodeId !in currentState.leaderNodeIds }
            return (topologyTargets + followers).distinctBy { it.nodeId }.sortedBy { it.nodeId }
        }

        return topologyTargets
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
                "type" to "REPL_ACK",
                "operationId" to operationId,
                "fromNodeId" to selfNode.nodeId,
                "status" to status,
                "message" to message,
            ),
        )
    }
}

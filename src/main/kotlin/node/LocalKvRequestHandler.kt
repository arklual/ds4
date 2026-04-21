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
import ru.arklual.node.leaderless.HintStore
import ru.arklual.node.leaderless.LeaderlessMetrics
import ru.arklual.node.leaderless.LeaderlessReadCoordinator
import ru.arklual.node.leaderless.LeaderlessReplicationService
import ru.arklual.node.leaderless.LeaderlessWriteCoordinator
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
    val homeReplicaIds: Set<String> = emptySet(),
    val spareNodeIds: Set<String> = emptySet(),
    val writeQuorum: Int = 3,
    val readQuorum: Int = 3,
    val writeQuorumMode: String = "strict",
)

class LocalKvRequestHandler(config: NodeServerConfig) : NodeRequestHandler {
    companion object {
        private const val SEEN_OPERATION_TTL_MS = 5 * 60 * 1000L
        private const val HOT_PATH_TIMEOUT_MS = 10000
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
    private val leaderlessMetrics = LeaderlessMetrics()
    private val hintStore = HintStore()
    private val leaderlessReplicationService = LeaderlessReplicationService(selfNode.nodeId)
    private val leaderlessWriteCoordinator = LeaderlessWriteCoordinator(
        selfNode = selfNode,
        storage = storage,
        lamportCounter = lamportCounter,
        seenOperationIds = seenOperationIds,
        replicationService = leaderlessReplicationService,
        log = log,
        metrics = leaderlessMetrics,
    )
    private val leaderlessReadCoordinator = LeaderlessReadCoordinator(
        selfNode = selfNode,
        storage = storage,
        replicationService = leaderlessReplicationService,
        log = log,
        metrics = leaderlessMetrics,
    )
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
            "CLIENT_LOCAL_GET" -> handleClientLocalGet(msg)
            "CLIENT_DUMP" -> handleClientDump(msg)
            "CLUSTER_UPDATE" -> handleClusterUpdate(msg)
            "REPL_PUT" -> handleReplicaPut(msg)
            "REPL_WRITE" -> handleReplWrite(msg)
            "READ_QUERY" -> handleReadQuery(msg)
            "CLIENT_DUMP_HINTS" -> handleClientDumpHints(msg)
            "HINTED_HANDOFF_TRIGGER" -> handleHintedHandoffTrigger(msg)
            "HINTED_HANDOFF_TRANSFER" -> handleHintedHandoffTransfer(msg)
            "MERKLE_ROOT_REQUEST" -> handleMerkleRootRequest(msg)
            "MERKLE_DIFF_REQUEST" -> handleMerkleDiffRequest(msg)
            "MERKLE_RECORDS_TRANSFER" -> handleMerkleRecordsTransfer(msg)
            "WIPE_NODE_DATA" -> handleWipeNodeData(msg)
            "METRICS_REQUEST" -> handleMetricsRequest(msg)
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

        if (currentState.mode == ClusterMode.LEADERLESS) {
            return leaderlessWriteCoordinator.coordinateWrite(key, value, requestId, currentState)
        }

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

        val currentState = clusterState
        if (currentState.mode == ClusterMode.LEADERLESS) {
            return leaderlessReadCoordinator.coordinateRead(key, requestId, currentState)
        }

        val versioned = storage[key] ?: return okResponse(requestId, "NOT_FOUND")
        return okResponse(
            requestId,
            "value=${versioned.value} lamport=${versioned.lamport} versionNodeId=${versioned.nodeId}",
        )
    }

    private fun handleClientLocalGet(msg: Map<String, Any?>): String {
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

        val modeInfo = when (currentState.mode) {
            ClusterMode.LEADERLESS -> {
                "mode=leaderless W=${currentState.writeQuorum} R=${currentState.readQuorum} " +
                    "quorumMode=${currentState.writeQuorumMode} " +
                    "home=[${currentState.homeReplicaIds.joinToString(",")}] " +
                    "spare=[${currentState.spareNodeIds.joinToString(",")}] " +
                    "hints=${hintStore.allHints().values.sumOf { it.size }}"
            }
            ClusterMode.MULTI -> {
                "mode=multi topology=${currentState.topology.wireValue} " +
                    "leaders=[${currentState.leaderNodeIds.joinToString(",")}]"
            }
            ClusterMode.SINGLE -> {
                "mode=single leader=${currentState.leaderNodeId ?: "-"} " +
                    "replMode=${currentState.replicationMode.wireValue} rf=${currentState.replicationFactor} " +
                    "k=${currentState.semiSyncAcks}"
            }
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
        val homeReplicaIds = WireFormat.getStringList(msg, "homeReplicaIds").toSet()
        val spareNodeIds = WireFormat.getStringList(msg, "spareNodeIds").toSet()
        val writeQuorum = WireFormat.getInt(msg, "writeQuorum") ?: 3
        val readQuorum = WireFormat.getInt(msg, "readQuorum") ?: 3
        val writeQuorumMode = WireFormat.getString(msg, "writeQuorumMode") ?: "strict"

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
            homeReplicaIds = homeReplicaIds,
            spareNodeIds = spareNodeIds,
            writeQuorum = writeQuorum,
            readQuorum = readQuorum,
            writeQuorumMode = writeQuorumMode,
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

    private fun handleReplWrite(msg: Map<String, Any?>): String {
        val operationId = WireFormat.getString(msg, "operationId") ?: "-"
        val key = WireFormat.getString(msg, "key")
        val value = WireFormat.getString(msg, "value")

        if (key.isNullOrBlank() || value == null) {
            return replWriteAck(operationId, "ERROR", "bad request")
        }

        applyReplicationDelayIfNeeded()

        val nowMs = System.currentTimeMillis()
        val existingTimestamp = seenOperationIds[operationId]
        if (existingTimestamp != null && nowMs - existingTimestamp <= SEEN_OPERATION_TTL_MS) {
            return replWriteAck(operationId, "OK", "duplicate")
        }
        seenOperationIds[operationId] = nowMs

        val versionObj = WireFormat.getObject(msg, "version")
        val remoteLamport = if (versionObj != null) WireFormat.getLong(versionObj, "lamport") ?: 0L else 0L
        val remoteNodeId = if (versionObj != null) WireFormat.getString(versionObj, "nodeId") ?: "" else ""

        updateLamportOnReceive(remoteLamport)

        val currentState = clusterState
        val intendedHomeNodeId = WireFormat.getString(msg, "intendedHomeNodeId")
        val isSelfSpare = currentState.spareNodeIds.contains(selfNode.nodeId)

        if (isSelfSpare && !intendedHomeNodeId.isNullOrBlank()) {
            hintStore.addHint(
                ru.arklual.node.leaderless.HintRecord(
                    key = key,
                    value = value,
                    lamport = remoteLamport,
                    versionNodeId = remoteNodeId,
                    operationId = operationId,
                    intendedHomeNodeId = intendedHomeNodeId,
                ),
            )
            return replWriteAck(operationId, "OK", "hint stored")
        }

        val incoming = VersionedValue(
            value = value,
            lamport = remoteLamport,
            nodeId = remoteNodeId,
            operationId = operationId,
        )
        storage.compute(key) { _, existing ->
            if (existing == null || incoming.isNewerThan(existing)) incoming else existing
        }

        return replWriteAck(operationId, "OK", "applied")
    }

    private fun handleReadQuery(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val key = WireFormat.getString(msg, "key")

        if (key.isNullOrBlank()) {
            return WireFormat.encode(
                linkedMapOf(
                    "type" to "READ_RESPONSE",
                    "requestId" to requestId,
                    "fromNodeId" to selfNode.nodeId,
                    "found" to "false",
                ),
            )
        }

        val versioned = storage[key]
        if (versioned == null) {
            return WireFormat.encode(
                linkedMapOf(
                    "type" to "READ_RESPONSE",
                    "requestId" to requestId,
                    "fromNodeId" to selfNode.nodeId,
                    "found" to "false",
                ),
            )
        }

        return WireFormat.encode(
            linkedMapOf(
                "type" to "READ_RESPONSE",
                "requestId" to requestId,
                "fromNodeId" to selfNode.nodeId,
                "found" to "true",
                "value" to versioned.value,
                "lamport" to versioned.lamport,
                "versionNodeId" to versioned.nodeId,
                "operationId" to versioned.operationId,
            ),
        )
    }

    private fun handleClientDumpHints(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val allHints = hintStore.allHints()
        val parts = mutableListOf<String>()
        for ((homeId, hints) in allHints) {
            for (h in hints) {
                parts.add("${h.key}=${h.value}@(${h.lamport},${h.versionNodeId})->$homeId")
            }
        }
        val hintsStr = parts.joinToString(";")
        return okResponse(requestId, "nodeId=${selfNode.nodeId} hints={$hintsStr}")
    }

    private fun handleHintedHandoffTrigger(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val currentState = clusterState
        val allHints = hintStore.allHints()
        var delivered = 0
        var failed = 0

        for ((homeId, hints) in allHints) {
            val homeNode = currentState.nodes[homeId] ?: continue
            val deliveredHints = mutableListOf<ru.arklual.node.leaderless.HintRecord>()

            for (hint in hints) {
                val transferMsg = WireFormat.encode(
                    linkedMapOf(
                        "type" to "HINTED_HANDOFF_TRANSFER",
                        "operationId" to hint.operationId,
                        "key" to hint.key,
                        "value" to hint.value,
                        "version" to linkedMapOf(
                            "lamport" to hint.lamport,
                            "nodeId" to hint.versionNodeId,
                        ),
                        "intendedHomeNodeId" to hint.intendedHomeNodeId,
                    ),
                )

                try {
                    val responseRaw = ru.arklual.network.TcpLineClient.sendAndReadLine(
                        host = homeNode.host,
                        port = homeNode.port,
                        requestLine = transferMsg,
                        connectTimeoutMs = 500,
                        readTimeoutMs = 2000,
                    )
                    val resp = WireFormat.decode(responseRaw)
                    if (WireFormat.getString(resp, "status") == "OK") {
                        deliveredHints.add(hint)
                        delivered++
                    } else {
                        failed++
                    }
                } catch (_: Exception) {
                    failed++
                }
            }

            for (h in deliveredHints) {
                hintStore.removeHint(homeId, h)
            }
        }

        leaderlessMetrics.hintsDelivered.addAndGet(delivered.toLong())
        return okResponse(requestId, "nodeId=${selfNode.nodeId} delivered=$delivered failed=$failed")
    }

    private fun handleHintedHandoffTransfer(msg: Map<String, Any?>): String {
        val operationId = WireFormat.getString(msg, "operationId") ?: "-"
        val key = WireFormat.getString(msg, "key")
        val value = WireFormat.getString(msg, "value")

        if (key.isNullOrBlank() || value == null) {
            return replWriteAck(operationId, "ERROR", "bad request")
        }

        val nowMs = System.currentTimeMillis()
        val existingTimestamp = seenOperationIds[operationId]
        if (existingTimestamp != null && nowMs - existingTimestamp <= SEEN_OPERATION_TTL_MS) {
            return WireFormat.encode(
                linkedMapOf(
                    "type" to "HINTED_HANDOFF_ACK",
                    "operationId" to operationId,
                    "fromNodeId" to selfNode.nodeId,
                    "status" to "OK",
                    "message" to "duplicate",
                ),
            )
        }
        seenOperationIds[operationId] = nowMs

        val versionObj = WireFormat.getObject(msg, "version")
        val remoteLamport = if (versionObj != null) WireFormat.getLong(versionObj, "lamport") ?: 0L else 0L
        val remoteNodeId = if (versionObj != null) WireFormat.getString(versionObj, "nodeId") ?: "" else ""

        updateLamportOnReceive(remoteLamport)

        val incoming = VersionedValue(
            value = value,
            lamport = remoteLamport,
            nodeId = remoteNodeId,
            operationId = operationId,
        )
        storage.compute(key) { _, existing ->
            if (existing == null || incoming.isNewerThan(existing)) incoming else existing
        }

        return WireFormat.encode(
            linkedMapOf(
                "type" to "HINTED_HANDOFF_ACK",
                "operationId" to operationId,
                "fromNodeId" to selfNode.nodeId,
                "status" to "OK",
                "message" to "applied",
            ),
        )
    }

    private fun handleMerkleRootRequest(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val tree = ru.arklual.node.leaderless.MerkleTree.buildFromStore(storage)
        return WireFormat.encode(
            linkedMapOf(
                "type" to "MERKLE_ROOT_RESPONSE",
                "requestId" to requestId,
                "fromNodeId" to selfNode.nodeId,
                "rootHash" to tree.rootHash(),
                "leafHashes" to tree.leafHashes(),
            ),
        )
    }

    private fun handleMerkleDiffRequest(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        val remoteLeafHashes = WireFormat.getStringList(msg, "remoteLeafHashes")

        val localTree = ru.arklual.node.leaderless.MerkleTree.buildFromStore(storage)
        val diffBuckets = localTree.diffBuckets(remoteLeafHashes)

        val records = mutableListOf<Map<String, Any?>>()
        for (entry in storage) {
            val bucket = Math.abs(entry.key.hashCode()) % 16
            if (bucket in diffBuckets) {
                records.add(
                    linkedMapOf(
                        "key" to entry.key,
                        "value" to entry.value.value,
                        "lamport" to entry.value.lamport,
                        "nodeId" to entry.value.nodeId,
                        "operationId" to entry.value.operationId,
                    ),
                )
            }
        }

        return WireFormat.encode(
            linkedMapOf(
                "type" to "MERKLE_DIFF_RESPONSE",
                "requestId" to requestId,
                "fromNodeId" to selfNode.nodeId,
                "records" to records,
            ),
        )
    }

    private fun handleMerkleRecordsTransfer(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"

        @Suppress("UNCHECKED_CAST")
        val records = (msg["records"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()

        var applied = 0
        for (record in records) {
            val key = WireFormat.getString(record, "key") ?: continue
            val value = WireFormat.getString(record, "value") ?: continue
            val lamport = WireFormat.getLong(record, "lamport") ?: continue
            val nodeId = WireFormat.getString(record, "nodeId") ?: continue
            val operationId = WireFormat.getString(record, "operationId") ?: ""

            val nowMs = System.currentTimeMillis()
            seenOperationIds[operationId] = nowMs
            updateLamportOnReceive(lamport)

            val incoming = VersionedValue(
                value = value,
                lamport = lamport,
                nodeId = nodeId,
                operationId = operationId,
            )
            storage.compute(key) { _, existing ->
                if (existing == null || incoming.isNewerThan(existing)) {
                    applied++
                    incoming
                } else {
                    existing
                }
            }
        }

        return WireFormat.encode(
            linkedMapOf(
                "type" to "MERKLE_RECORDS_ACK",
                "requestId" to requestId,
                "fromNodeId" to selfNode.nodeId,
                "status" to "OK",
                "message" to "applied=$applied",
            ),
        )
    }

    private fun handleWipeNodeData(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        storage.clear()
        hintStore.clear()
        seenOperationIds.clear()
        lamportCounter.set(0)
        leaderlessMetrics.reset()
        return okResponse(requestId, "nodeId=${selfNode.nodeId} wiped")
    }

    private fun handleMetricsRequest(msg: Map<String, Any?>): String {
        val requestId = WireFormat.getString(msg, "requestId") ?: "-"
        return WireFormat.encode(
            linkedMapOf(
                "type" to "RESPONSE",
                "requestId" to requestId,
                "status" to "OK",
                "message" to "nodeId=${selfNode.nodeId}" +
                    " staleReadCount=${leaderlessMetrics.staleReadCount.get()}" +
                    " readRepairCount=${leaderlessMetrics.readRepairCount.get()}" +
                    " hintsCreated=${leaderlessMetrics.hintsCreated.get()}" +
                    " hintsDelivered=${leaderlessMetrics.hintsDelivered.get()}" +
                    " antiEntropyRuns=${leaderlessMetrics.antiEntropyRuns.get()}" +
                    " antiEntropyRecoveredKeys=${leaderlessMetrics.antiEntropyRecoveredKeys.get()}",
            ),
        )
    }

    private fun replWriteAck(operationId: String, status: String, message: String): String {
        return WireFormat.encode(
            linkedMapOf(
                "type" to "REPL_WRITE_ACK",
                "operationId" to operationId,
                "fromNodeId" to selfNode.nodeId,
                "status" to status,
                "message" to message,
            ),
        )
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

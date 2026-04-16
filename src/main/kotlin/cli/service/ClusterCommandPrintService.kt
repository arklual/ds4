package ru.arklual.cli.service

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cluster.ClusterMode
import ru.arklual.cluster.ClusterNode
import ru.arklual.cluster.ReplicationMode
import ru.arklual.cluster.Topology

data class ClusterBenchmarkConfigSnapshot(
    val replicationMode: ReplicationMode,
    val replicationFactor: Int,
    val semiSyncAcks: Int,
    val mode: ClusterMode,
    val topology: Topology,
    val writeQuorum: Int = 3,
    val readQuorum: Int = 3,
    val writeQuorumMode: String = "strict",
)

object ClusterCommandPrintService {
    private val stateLock = Any()
    private val nodes = linkedMapOf<String, ClusterNode>()

    @Volatile
    private var leaderNodeId: String? = null

    @Volatile
    private var replicationMode: ReplicationMode = ReplicationMode.ASYNC

    @Volatile
    private var replicationFactor: Int = 1

    @Volatile
    private var semiSyncAcks: Int = 1

    @Volatile
    private var minReplicationDelayMs: Int = 0

    @Volatile
    private var maxReplicationDelayMs: Int = 0

    @Volatile
    private var clusterMode: ClusterMode = ClusterMode.SINGLE

    @Volatile
    private var topology: Topology = Topology.MESH

    private val leaderNodeIds = linkedSetOf<String>()

    @Volatile
    private var starCenterId: String? = null

    private val homeReplicaIds = linkedSetOf<String>()
    private val spareNodeIds = linkedSetOf<String>()

    @Volatile
    private var writeQuorum: Int = 3

    @Volatile
    private var readQuorum: Int = 3

    @Volatile
    private var writeQuorumMode: String = "strict"

    private const val DEFAULT_MULTI_LEADER_COUNT = 4

    fun addNode(nodeId: String, host: String, port: Int) {
        requireNodeIdentity(nodeId, host, port)
        val snapshot = synchronized(stateLock) {
            if (nodes.containsKey(nodeId)) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "node `$nodeId` already exists")
            }

            nodes[nodeId] = ClusterNode(nodeId = nodeId, host = host, port = port)
            if (leaderNodeId == null) {
                leaderNodeId = nodeId
            }
            if (replicationFactor > nodes.size) {
                replicationFactor = nodes.size
            }
            normalizeSemiSyncUnsafe()
            if (clusterMode == ClusterMode.MULTI) {
                recalcLeaderRolesUnsafe()
            }
            snapshotUnsafe()
        }

        println("addNode: nodeId=$nodeId host=$host port=$port")
        broadcastClusterUpdate(snapshot)
    }

    fun removeNode(nodeId: String) {
        val snapshot = synchronized(stateLock) {
            val removed = nodes.remove(nodeId)
                ?: throw BusinessLogicException.of(ExceptionCode.UNKNOWN_NODE, nodeId)
            if (leaderNodeId == removed.nodeId) {
                leaderNodeId = nodes.keys.firstOrNull()
            }
            if (nodes.isEmpty()) {
                replicationFactor = 1
                semiSyncAcks = 1
                replicationMode = ReplicationMode.ASYNC
            } else if (replicationFactor > nodes.size) {
                replicationFactor = nodes.size
            }
            normalizeSemiSyncUnsafe()
            leaderNodeIds.remove(nodeId)
            if (starCenterId == nodeId) {
                starCenterId = null
            }
            if (clusterMode == ClusterMode.MULTI) {
                recalcLeaderRolesUnsafe()
            }
            snapshotUnsafe()
        }

        println("removeNode: nodeId=$nodeId")
        broadcastClusterUpdate(snapshot)
    }

    fun listNodes() {
        synchronized(stateLock) {
            if (clusterMode == ClusterMode.LEADERLESS) {
                println(
                    "cluster: mode=leaderless " +
                        "homeReplicas=[${homeReplicaIds.joinToString(",")}] " +
                        "spareNodes=[${spareNodeIds.joinToString(",")}] " +
                        "W=$writeQuorum R=$readQuorum quorumMode=$writeQuorumMode " +
                        "delayMs=$minReplicationDelayMs..$maxReplicationDelayMs",
                )
            } else {
                println(
                    "cluster: mode=${clusterMode.wireValue} topology=${topology.wireValue} " +
                        "leader=${leaderNodeId ?: "-"} leaders=[${leaderNodeIds.joinToString(",")}] " +
                        "starCenter=${starCenterId ?: "-"} " +
                        "replMode=${replicationMode.wireValue} rf=$replicationFactor k=$semiSyncAcks " +
                        "delayMs=$minReplicationDelayMs..$maxReplicationDelayMs",
                )
            }
            if (nodes.isEmpty()) {
                println("nodes: <empty>")
                return
            }
            nodes.values.sortedBy { it.nodeId }.forEach { node ->
                val role = when (clusterMode) {
                    ClusterMode.LEADERLESS -> when {
                        homeReplicaIds.contains(node.nodeId) -> "home"
                        spareNodeIds.contains(node.nodeId) -> "spare"
                        else -> "unassigned"
                    }
                    ClusterMode.MULTI -> if (leaderNodeIds.contains(node.nodeId)) "leader" else "follower"
                    ClusterMode.SINGLE -> if (node.nodeId == leaderNodeId) "leader" else "follower"
                }
                println("node: id=${node.nodeId} address=${node.host}:${node.port} role=$role")
            }
        }
    }

    fun setLeader(nodeId: String) {
        val snapshot = synchronized(stateLock) {
            if (!nodes.containsKey(nodeId)) {
                throw BusinessLogicException.of(ExceptionCode.UNKNOWN_NODE, nodeId)
            }
            leaderNodeId = nodeId
            snapshotUnsafe()
        }

        println("setLeader: nodeId=$nodeId")
        broadcastClusterUpdate(snapshot)
    }

    fun setMode(modeRaw: String) {
        val parsedMode = ClusterMode.fromWireValue(modeRaw)
            ?: throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "unknown mode `$modeRaw`")

        val snapshot = synchronized(stateLock) {
            clusterMode = parsedMode
            if (parsedMode == ClusterMode.MULTI) {
                recalcLeaderRolesUnsafe()
            } else {
                leaderNodeIds.clear()
            }
            snapshotUnsafe()
        }

        println("setMode: mode=${parsedMode.wireValue}")
        broadcastClusterUpdate(snapshot)
    }

    fun setTopology(topologyRaw: String) {
        val parsedTopology = Topology.fromWireValue(topologyRaw)
            ?: throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "unknown topology `$topologyRaw`")

        val snapshot = synchronized(stateLock) {
            topology = parsedTopology
            snapshotUnsafe()
        }

        println("setTopology: topology=${parsedTopology.wireValue}")
        broadcastClusterUpdate(snapshot)
    }

    fun setStarCenter(nodeId: String) {
        val snapshot = synchronized(stateLock) {
            if (!nodes.containsKey(nodeId)) {
                throw BusinessLogicException.of(ExceptionCode.UNKNOWN_NODE, nodeId)
            }
            starCenterId = nodeId
            snapshotUnsafe()
        }

        println("setStarCenter: nodeId=$nodeId")
        broadcastClusterUpdate(snapshot)
    }

    fun setReplication(mode: String) {
        val parsedMode = ReplicationMode.fromWireValue(mode)
            ?: throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "unknown mode `$mode`")

        val snapshot = synchronized(stateLock) {
            replicationMode = parsedMode
            validateStateUnsafe()
            snapshotUnsafe()
        }

        println("setReplication: mode=${parsedMode.wireValue}")
        broadcastClusterUpdate(snapshot)
    }

    fun setRF(replicationFactor: Int) {
        val snapshot = synchronized(stateLock) {
            if (nodes.isEmpty()) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "cannot set RF for empty cluster")
            }
            if (replicationFactor < 1 || replicationFactor > nodes.size) {
                throw BusinessLogicException.of(
                    ExceptionCode.CONFIG_ERROR,
                    "RF must be in range 1..${nodes.size}",
                )
            }
            this.replicationFactor = replicationFactor
            validateStateUnsafe()
            snapshotUnsafe()
        }

        println("setRF: replicationFactor=$replicationFactor")
        broadcastClusterUpdate(snapshot)
    }

    fun setSemiSyncAcks(semiSyncAcks: Int) {
        val snapshot = synchronized(stateLock) {
            if (replicationMode != ReplicationMode.SEMI_SYNC) {
                throw BusinessLogicException.of(
                    ExceptionCode.CONFIG_ERROR,
                    "setSemiSyncAcks is allowed only in semi-sync mode",
                )
            }
            if (semiSyncAcks < 1 || semiSyncAcks > replicationFactor - 1) {
                throw BusinessLogicException.of(
                    ExceptionCode.CONFIG_ERROR,
                    "K must be in range 1..${replicationFactor - 1}",
                )
            }
            this.semiSyncAcks = semiSyncAcks
            validateStateUnsafe()
            snapshotUnsafe()
        }

        println("setSemiSyncAcks: K=$semiSyncAcks")
        broadcastClusterUpdate(snapshot)
    }

    fun setHomeReplicas(ids: List<String>) {
        val snapshot = synchronized(stateLock) {
            if (ids.size != 5) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "exactly 5 home replica IDs required")
            }
            for (id in ids) {
                if (!nodes.containsKey(id)) {
                    throw BusinessLogicException.of(ExceptionCode.UNKNOWN_NODE, id)
                }
            }
            val overlap = ids.toSet().intersect(spareNodeIds)
            if (overlap.isNotEmpty()) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "nodes cannot be both home and spare: $overlap")
            }
            homeReplicaIds.clear()
            homeReplicaIds.addAll(ids)
            snapshotUnsafe()
        }

        println("setHomeReplicas: [${ids.joinToString(",")}]")
        broadcastClusterUpdate(snapshot)
    }

    fun setSpareNodes(ids: List<String>) {
        val snapshot = synchronized(stateLock) {
            if (ids.size != 2) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "exactly 2 spare node IDs required")
            }
            for (id in ids) {
                if (!nodes.containsKey(id)) {
                    throw BusinessLogicException.of(ExceptionCode.UNKNOWN_NODE, id)
                }
            }
            val overlap = ids.toSet().intersect(homeReplicaIds)
            if (overlap.isNotEmpty()) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "nodes cannot be both home and spare: $overlap")
            }
            spareNodeIds.clear()
            spareNodeIds.addAll(ids)
            snapshotUnsafe()
        }

        println("setSpareNodes: [${ids.joinToString(",")}]")
        broadcastClusterUpdate(snapshot)
    }

    fun setQuorum(w: Int, r: Int) {
        val snapshot = synchronized(stateLock) {
            if (w < 1 || w > 5) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "W must be in range 1..5")
            }
            if (r < 1 || r > 5) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "R must be in range 1..5")
            }
            if (w + r <= 5) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "W + R must be > 5 (N=5)")
            }
            writeQuorum = w
            readQuorum = r
            snapshotUnsafe()
        }

        println("setQuorum: W=$w R=$r")
        broadcastClusterUpdate(snapshot)
    }

    fun setWriteQuorumMode(mode: String) {
        val normalized = mode.lowercase()
        val snapshot = synchronized(stateLock) {
            if (normalized != "strict" && normalized != "sloppy") {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "writeQuorumMode must be 'strict' or 'sloppy'")
            }
            writeQuorumMode = normalized
            snapshotUnsafe()
        }

        println("setWriteQuorumMode: $normalized")
        broadcastClusterUpdate(snapshot)
    }

    fun setReplicationDelayMs(minDelayMs: Int, maxDelayMs: Int) {
        val snapshot = synchronized(stateLock) {
            if (minDelayMs < 0 || maxDelayMs < 0 || minDelayMs > maxDelayMs) {
                throw BusinessLogicException.of(
                    ExceptionCode.CONFIG_ERROR,
                    "delay must satisfy 0 <= min <= max",
                )
            }
            minReplicationDelayMs = minDelayMs
            maxReplicationDelayMs = maxDelayMs
            snapshotUnsafe()
        }

        println("setReplicationDelayMs: min=$minDelayMs max=$maxDelayMs")
        broadcastClusterUpdate(snapshot)
    }

    fun resolveTarget(raw: String?): NodeTarget {
        return synchronized(stateLock) {
            if (raw.isNullOrBlank()) {
                val leaderNode = leaderNodeId?.let { nodes[it] }
                if (leaderNode != null) {
                    return@synchronized NodeTarget(host = leaderNode.host, port = leaderNode.port)
                }
                return@synchronized NodeTarget.default()
            }

            if (raw.contains(':')) {
                return@synchronized parseHostPortTarget(raw)
            }

            val node = nodes[raw] ?: throw BusinessLogicException.of(ExceptionCode.UNKNOWN_NODE, raw)
            NodeTarget(host = node.host, port = node.port)
        }
    }

    fun allNodeTargets(): List<Pair<String, NodeTarget>> {
        return synchronized(stateLock) {
            nodes.values.sortedBy { it.nodeId }.map { node ->
                node.nodeId to NodeTarget(host = node.host, port = node.port)
            }
        }
    }

    fun leaderTargets(): List<Pair<String, NodeTarget>> {
        return synchronized(stateLock) {
            if (clusterMode == ClusterMode.MULTI) {
                nodes.values
                    .filter { leaderNodeIds.contains(it.nodeId) }
                    .sortedBy { it.nodeId }
                    .map { it.nodeId to NodeTarget(host = it.host, port = it.port) }
            } else {
                val leader = leaderNodeId?.let { nodes[it] }
                if (leader != null) {
                    listOf(leader.nodeId to NodeTarget(host = leader.host, port = leader.port))
                } else {
                    emptyList()
                }
            }
        }
    }

    fun homeReplicaTargets(): List<Pair<String, NodeTarget>> {
        return synchronized(stateLock) {
            homeReplicaIds.mapNotNull { id ->
                val node = nodes[id] ?: return@mapNotNull null
                id to NodeTarget(host = node.host, port = node.port)
            }
        }
    }

    fun benchmarkConfigSnapshot(): ClusterBenchmarkConfigSnapshot {
        return synchronized(stateLock) {
            ClusterBenchmarkConfigSnapshot(
                replicationMode = replicationMode,
                replicationFactor = replicationFactor,
                semiSyncAcks = semiSyncAcks,
                mode = clusterMode,
                topology = topology,
                writeQuorum = writeQuorum,
                readQuorum = readQuorum,
                writeQuorumMode = writeQuorumMode,
            )
        }
    }

    private fun recalcLeaderRolesUnsafe() {
        leaderNodeIds.clear()
        val sorted = nodes.keys.sorted()
        val leaderCount = DEFAULT_MULTI_LEADER_COUNT.coerceAtMost(sorted.size)
        sorted.take(leaderCount).forEach { leaderNodeIds.add(it) }
    }

    private fun requireNodeIdentity(nodeId: String, host: String, port: Int) {
        if (nodeId.isBlank()) {
            throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "nodeId must not be blank")
        }
        if (host.isBlank()) {
            throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "host must not be blank")
        }
        if (port <= 0) {
            throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "port must be positive")
        }
    }

    private fun parseHostPortTarget(raw: String): NodeTarget {
        val host = raw.substringBefore(':', missingDelimiterValue = "")
        val portRaw = raw.substringAfter(':', missingDelimiterValue = "")
        if (host.isBlank() || portRaw.isBlank()) {
            throw BusinessLogicException.of(ExceptionCode.INVALID_TARGET_FORMAT, raw)
        }
        val port = portRaw.toIntOrNull()
            ?: throw BusinessLogicException.of(ExceptionCode.INVALID_TARGET_FORMAT, raw)
        return NodeTarget(host = host, port = port)
    }

    private fun normalizeSemiSyncUnsafe() {
        if (replicationMode != ReplicationMode.SEMI_SYNC) {
            return
        }
        val maxAcks = replicationFactor - 1
        if (maxAcks <= 0) {
            replicationMode = ReplicationMode.ASYNC
            semiSyncAcks = 1
            return
        }
        if (semiSyncAcks < 1) {
            semiSyncAcks = 1
        }
        if (semiSyncAcks > maxAcks) {
            semiSyncAcks = maxAcks
        }
    }

    private fun validateStateUnsafe() {
        if (nodes.isEmpty()) {
            return
        }
        if (replicationFactor > nodes.size) {
            throw BusinessLogicException.of(
                ExceptionCode.CONFIG_ERROR,
                "RF must be <= cluster size (${nodes.size})",
            )
        }
        if (replicationMode == ReplicationMode.SEMI_SYNC) {
            if (replicationFactor <= 1) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "semi-sync requires RF >= 2")
            }
            if (semiSyncAcks < 1 || semiSyncAcks > replicationFactor - 1) {
                throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "semi-sync requires 1 <= K <= RF-1")
            }
        }
    }

    private fun snapshotUnsafe(): ClusterUpdatePayload {
        return ClusterUpdatePayload(
            nodes = nodes.values.sortedBy { it.nodeId },
            leaderNodeId = leaderNodeId,
            replicationMode = replicationMode,
            replicationFactor = replicationFactor,
            semiSyncAcks = semiSyncAcks,
            minReplicationDelayMs = minReplicationDelayMs,
            maxReplicationDelayMs = maxReplicationDelayMs,
            mode = clusterMode,
            topology = topology,
            leaderNodeIds = leaderNodeIds.toList(),
            starCenterId = starCenterId,
            homeReplicaIds = homeReplicaIds.toList(),
            spareNodeIds = spareNodeIds.toList(),
            writeQuorum = writeQuorum,
            readQuorum = readQuorum,
            writeQuorumMode = writeQuorumMode,
        )
    }

    private fun broadcastClusterUpdate(payload: ClusterUpdatePayload) {
        if (payload.nodes.isEmpty()) {
            return
        }

        val errors = mutableListOf<String>()
        payload.nodes.forEach { node ->
            val target = NodeTarget(host = node.host, port = node.port)
            try {
                val response = NodeClientCommandService.pushClusterUpdate(target, payload)
                if (response.status != "OK") {
                    errors += "${node.nodeId}: ${response.errorCode} ${response.message}"
                }
            } catch (e: BusinessLogicException) {
                errors += "${node.nodeId}: ${e.message}"
            }
        }

        if (errors.isEmpty()) {
            println("cluster update sent to ${payload.nodes.size} nodes")
        } else {
            println("cluster update partial failure: ${errors.joinToString("; ")}")
        }
    }
}

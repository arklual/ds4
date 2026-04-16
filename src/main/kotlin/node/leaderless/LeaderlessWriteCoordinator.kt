package ru.arklual.node.leaderless

import ru.arklual.cluster.ClusterNode
import ru.arklual.node.NodeLog
import ru.arklual.node.RuntimeClusterState
import ru.arklual.node.VersionedValue
import ru.arklual.protocol.WireFormat
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class LeaderlessWriteCoordinator(
    private val selfNode: ClusterNode,
    private val storage: ConcurrentHashMap<String, VersionedValue>,
    private val lamportCounter: AtomicLong,
    private val seenOperationIds: ConcurrentHashMap<String, Long>,
    private val replicationService: LeaderlessReplicationService,
    private val log: NodeLog,
    private val metrics: LeaderlessMetrics,
) {
    companion object {
        private const val QUORUM_TIMEOUT_MS = 10000
        }

    fun coordinateWrite(
        key: String,
        value: String,
        requestId: String,
        state: RuntimeClusterState,
    ): String {
        val newLamport = lamportCounter.incrementAndGet()
        val operationId = UUID.randomUUID().toString()
        val versionNodeId = selfNode.nodeId

        seenOperationIds[operationId] = System.currentTimeMillis()

        val versioned = VersionedValue(
            value = value,
            lamport = newLamport,
            nodeId = versionNodeId,
            operationId = operationId,
        )

        val isSelfHome = state.homeReplicaIds.contains(selfNode.nodeId)
        if (isSelfHome) {
            applyToLocalStore(key, versioned)
        }

        val homeNodes = state.homeReplicaIds
            .filter { it != selfNode.nodeId }
            .mapNotNull { state.nodes[it] }

        val selfAck = if (isSelfHome) 1 else 0
        val requiredFromRemotes = state.writeQuorum - selfAck

        if (requiredFromRemotes <= 0) {
            return okResponse(requestId, operationId, newLamport)
        }

        val result = replicationService.writeToReplicas(
            targets = homeNodes,
            key = key,
            value = value,
            lamport = newLamport,
            versionNodeId = versionNodeId,
            operationId = operationId,
            requiredAcks = requiredFromRemotes,
            timeoutMs = QUORUM_TIMEOUT_MS,
        )

        val totalAcks = result.ackedNodeIds.size + selfAck

        if (totalAcks >= state.writeQuorum) {
            return okResponse(requestId, operationId, newLamport)
        }

        if (state.writeQuorumMode == "sloppy") {
            return handleSloppyFallback(
                key, value, newLamport, versionNodeId, operationId,
                requestId, state, totalAcks, result.ackedNodeIds,
            )
        }

        return errorResponse(requestId, "NOT_ENOUGH_REPLICAS",
            "acks=$totalAcks required=${state.writeQuorum}")
    }

    private fun handleSloppyFallback(
        key: String,
        value: String,
        lamport: Long,
        versionNodeId: String,
        operationId: String,
        requestId: String,
        state: RuntimeClusterState,
        currentAcks: Int,
        alreadyAcked: Set<String>,
    ): String {
        val spareNodes = state.spareNodeIds.mapNotNull { state.nodes[it] }
        if (spareNodes.isEmpty()) {
            return errorResponse(requestId, "NOT_ENOUGH_REPLICAS",
                "acks=$currentAcks required=${state.writeQuorum} noSpares")
        }

        val unreachableHomeIds = state.homeReplicaIds
            .filter { it != selfNode.nodeId && it !in alreadyAcked }

        val neededFromSpares = state.writeQuorum - currentAcks

        val sloppyResult = replicationService.writeToReplicas(
            targets = spareNodes,
            key = key,
            value = value,
            lamport = lamport,
            versionNodeId = versionNodeId,
            operationId = operationId,
            requiredAcks = neededFromSpares,
            timeoutMs = QUORUM_TIMEOUT_MS,
            intendedHomeNodeId = unreachableHomeIds.firstOrNull() ?: "",
        )

        metrics.hintsCreated.addAndGet(sloppyResult.ackedNodeIds.size.toLong())

        val totalAcks = currentAcks + sloppyResult.ackedNodeIds.size

        if (totalAcks >= state.writeQuorum) {
            return okResponse(requestId, operationId, lamport)
        }

        return errorResponse(requestId, "NOT_ENOUGH_REPLICAS",
            "acks=$totalAcks required=${state.writeQuorum}")
    }

    private fun applyToLocalStore(key: String, incoming: VersionedValue) {
        storage.compute(key) { _, existing ->
            if (existing == null || incoming.isNewerThan(existing)) incoming else existing
        }
    }

    private fun okResponse(requestId: String, operationId: String, lamport: Long): String {
        return WireFormat.encode(
            linkedMapOf(
                "type" to "RESPONSE",
                "requestId" to requestId,
                "status" to "OK",
                "message" to "nodeId=${selfNode.nodeId} operationId=$operationId lamport=$lamport",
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
}

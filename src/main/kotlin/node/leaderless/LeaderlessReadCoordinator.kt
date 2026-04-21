package ru.arklual.node.leaderless

import ru.arklual.cluster.ClusterNode
import ru.arklual.node.NodeLog
import ru.arklual.node.RuntimeClusterState
import ru.arklual.node.VersionedValue
import ru.arklual.protocol.WireFormat
import java.util.concurrent.ConcurrentHashMap

internal class LeaderlessReadCoordinator(
    private val selfNode: ClusterNode,
    private val storage: ConcurrentHashMap<String, VersionedValue>,
    private val replicationService: LeaderlessReplicationService,
    private val log: NodeLog,
    private val metrics: LeaderlessMetrics,
) {
    companion object {
        private const val READ_TIMEOUT_MS = 3000
    }

    fun coordinateRead(
        key: String,
        requestId: String,
        state: RuntimeClusterState,
    ): String {
        val homeNodes = state.homeReplicaIds.mapNotNull { state.nodes[it] }

        val responses = replicationService.readFromReplicas(
            targets = homeNodes,
            key = key,
            requestId = requestId,
            requiredResponses = state.readQuorum,
            timeoutMs = READ_TIMEOUT_MS,
        )

        if (responses.size < state.readQuorum) {
            return errorResponse(requestId, "NOT_ENOUGH_REPLICAS",
                "responses=${responses.size} required=${state.readQuorum}")
        }

        val foundResponses = responses.filter { it.found }
        if (foundResponses.isEmpty()) {
            scheduleReadRepair(key, state, responses, null)
            return okResponse(requestId, "NOT_FOUND")
        }

        val newest = foundResponses.maxWith(Comparator { a, b ->
            if (a.lamport != b.lamport) a.lamport.compareTo(b.lamport)
            else a.versionNodeId.compareTo(b.versionNodeId)
        })

        scheduleReadRepair(key, state, responses, newest)

        return okResponse(requestId,
            "value=${newest.value} lamport=${newest.lamport} versionNodeId=${newest.versionNodeId}")
    }

    private fun scheduleReadRepair(
        key: String,
        state: RuntimeClusterState,
        responses: List<ReadResponseEntry>,
        newest: ReadResponseEntry?,
    ) {
        if (newest == null) return

        val staleNodes = responses.filter { resp ->
            !resp.found ||
                resp.lamport < newest.lamport ||
                (resp.lamport == newest.lamport && resp.versionNodeId < newest.versionNodeId)
        }

        if (staleNodes.isEmpty()) return

        metrics.staleReadCount.addAndGet(staleNodes.size.toLong())
        metrics.readRepairCount.incrementAndGet()

        val staleClusterNodes = staleNodes.mapNotNull { resp ->
            state.nodes[resp.fromNodeId]
        }

        if (staleClusterNodes.isNotEmpty()) {
            replicationService.writeToReplicasAsync(
                targets = staleClusterNodes,
                key = key,
                value = newest.value,
                lamport = newest.lamport,
                versionNodeId = newest.versionNodeId,
                operationId = newest.operationId,
            )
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
}

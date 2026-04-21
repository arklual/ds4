package ru.arklual.node

import ru.arklual.cluster.ClusterMode
import ru.arklual.cluster.ReplicationMode

internal object ClusterStateValidator {

    fun validate(state: RuntimeClusterState): String? {
        if (state.nodes.isEmpty()) {
            return "cluster must contain at least one node"
        }
        if (state.mode == ClusterMode.LEADERLESS) {
            return validateLeaderless(state)
        }
        if (state.mode == ClusterMode.SINGLE) {
            if (state.leaderNodeId != null && !state.nodes.containsKey(state.leaderNodeId)) {
                return "leader `${state.leaderNodeId}` is not part of cluster"
            }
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

    private fun validateLeaderless(state: RuntimeClusterState): String? {
        if (state.minReplicationDelayMs < 0 || state.maxReplicationDelayMs < 0) {
            return "replication delay must be non-negative"
        }
        if (state.minReplicationDelayMs > state.maxReplicationDelayMs) {
            return "min delay must be <= max delay"
        }
        if (state.homeReplicaIds.isEmpty() && state.spareNodeIds.isEmpty()) {
            return null
        }
        if (state.homeReplicaIds.isNotEmpty() && state.homeReplicaIds.size != 5) {
            return "leaderless mode requires exactly 5 home replicas"
        }
        if (state.spareNodeIds.isNotEmpty() && state.spareNodeIds.size != 2) {
            return "leaderless mode requires exactly 2 spare nodes"
        }
        for (id in state.homeReplicaIds) {
            if (!state.nodes.containsKey(id)) {
                return "home replica `$id` is not part of cluster"
            }
        }
        for (id in state.spareNodeIds) {
            if (!state.nodes.containsKey(id)) {
                return "spare node `$id` is not part of cluster"
            }
        }
        val overlap = state.homeReplicaIds.intersect(state.spareNodeIds)
        if (overlap.isNotEmpty()) {
            return "nodes cannot be both home and spare: $overlap"
        }
        if (state.writeQuorum < 1 || state.writeQuorum > 5) {
            return "W must be in range 1..5"
        }
        if (state.readQuorum < 1 || state.readQuorum > 5) {
            return "R must be in range 1..5"
        }
        if (state.writeQuorum + state.readQuorum <= 5) {
            return "W + R must be > 5 (N=5)"
        }
        if (state.writeQuorumMode != "strict" && state.writeQuorumMode != "sloppy") {
            return "writeQuorumMode must be 'strict' or 'sloppy'"
        }
        return null
    }
}

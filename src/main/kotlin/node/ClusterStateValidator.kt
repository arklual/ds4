package ru.arklual.node

import ru.arklual.cluster.ClusterMode
import ru.arklual.cluster.ReplicationMode

internal object ClusterStateValidator {

    fun validate(state: RuntimeClusterState): String? {
        if (state.nodes.isEmpty()) {
            return "cluster must contain at least one node"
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
}

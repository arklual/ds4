package ru.arklual.node.topology

import ru.arklual.cluster.ClusterNode

interface TopologyStrategy {
    fun getTargets(
        selfNodeId: String,
        allNodes: Map<String, ClusterNode>,
        sourceNodeId: String,
        isLocalPut: Boolean,
    ): List<ClusterNode>
}

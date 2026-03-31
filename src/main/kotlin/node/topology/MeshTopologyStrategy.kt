package ru.arklual.node.topology

import ru.arklual.cluster.ClusterNode

class MeshTopologyStrategy : TopologyStrategy {
    override fun getTargets(
        selfNodeId: String,
        allNodes: Map<String, ClusterNode>,
        sourceNodeId: String,
        isLocalPut: Boolean,
    ): List<ClusterNode> {
        if (isLocalPut) {
            return allNodes.values.filter { it.nodeId != selfNodeId }.sortedBy { it.nodeId }
        }
        return emptyList()
    }
}

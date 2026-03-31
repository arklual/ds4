package ru.arklual.node.topology

import ru.arklual.cluster.ClusterNode

class StarTopologyStrategy(private val starCenterId: String) : TopologyStrategy {
    override fun getTargets(
        selfNodeId: String,
        allNodes: Map<String, ClusterNode>,
        sourceNodeId: String,
        isLocalPut: Boolean,
    ): List<ClusterNode> {
        if (selfNodeId == starCenterId) {
            return allNodes.values
                .filter { it.nodeId != selfNodeId && it.nodeId != sourceNodeId }
                .sortedBy { it.nodeId }
        }

        if (isLocalPut) {
            val center = allNodes[starCenterId] ?: return emptyList()
            return listOf(center)
        }

        return emptyList()
    }
}

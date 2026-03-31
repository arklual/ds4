package ru.arklual.node.topology

import ru.arklual.cluster.ClusterNode

class RingTopologyStrategy : TopologyStrategy {
    override fun getTargets(
        selfNodeId: String,
        allNodes: Map<String, ClusterNode>,
        sourceNodeId: String,
        isLocalPut: Boolean,
    ): List<ClusterNode> {
        val sortedIds = allNodes.keys.sorted()
        if (sortedIds.size <= 1) {
            return emptyList()
        }
        val myIndex = sortedIds.indexOf(selfNodeId)
        if (myIndex < 0) {
            return emptyList()
        }
        val nextIndex = (myIndex + 1) % sortedIds.size
        val nextNodeId = sortedIds[nextIndex]
        val nextNode = allNodes[nextNodeId] ?: return emptyList()
        return listOf(nextNode)
    }
}

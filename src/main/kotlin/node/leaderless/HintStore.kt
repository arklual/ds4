package ru.arklual.node.leaderless

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class HintRecord(
    val key: String,
    val value: String,
    val lamport: Long,
    val versionNodeId: String,
    val operationId: String,
    val intendedHomeNodeId: String,
)

class HintStore {
    private val hints = ConcurrentHashMap<String, MutableList<HintRecord>>()

    fun addHint(record: HintRecord) {
        hints.computeIfAbsent(record.intendedHomeNodeId) {
            Collections.synchronizedList(mutableListOf())
        }.add(record)
    }

    fun allHints(): Map<String, List<HintRecord>> {
        return hints.mapValues { (_, list) -> synchronized(list) { list.toList() } }
    }

    fun removeHint(homeNodeId: String, record: HintRecord) {
        val list = hints[homeNodeId] ?: return
        synchronized(list) {
            list.removeAll { it.operationId == record.operationId && it.key == record.key }
        }
        if (list.isEmpty()) {
            hints.remove(homeNodeId)
        }
    }

    fun clear() {
        hints.clear()
    }
}

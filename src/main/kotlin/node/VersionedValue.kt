package ru.arklual.node

data class VersionedValue(
    val value: String,
    val lamport: Long,
    val nodeId: String,
    val operationId: String = "",
) {
    fun isNewerThan(other: VersionedValue): Boolean {
        if (lamport != other.lamport) {
            return lamport > other.lamport
        }
        return nodeId > other.nodeId
    }
}

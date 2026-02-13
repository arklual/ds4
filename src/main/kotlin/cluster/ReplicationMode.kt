package ru.arklual.cluster

enum class ReplicationMode(val wireValue: String) {
    ASYNC("async"),
    SEMI_SYNC("semi-sync"),
    SYNC("sync"),
    ;

    companion object {
        fun fromWireValue(raw: String): ReplicationMode? {
            return entries.firstOrNull { it.wireValue == raw.lowercase() }
        }
    }
}

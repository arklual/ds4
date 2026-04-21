package ru.arklual.cluster

enum class ClusterMode(val wireValue: String) {
    SINGLE("single"),
    MULTI("multi"),
    LEADERLESS("leaderless"),
    ;

    companion object {
        fun fromWireValue(raw: String): ClusterMode? {
            return entries.firstOrNull { it.wireValue == raw.lowercase() }
        }
    }
}

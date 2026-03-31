package ru.arklual.cluster

enum class ClusterMode(val wireValue: String) {
    SINGLE("single"),
    MULTI("multi"),
    ;

    companion object {
        fun fromWireValue(raw: String): ClusterMode? {
            return entries.firstOrNull { it.wireValue == raw.lowercase() }
        }
    }
}

package ru.arklual.cluster

enum class Topology(val wireValue: String) {
    MESH("mesh"),
    RING("ring"),
    STAR("star"),
    ;

    companion object {
        fun fromWireValue(raw: String): Topology? {
            return entries.firstOrNull { it.wireValue == raw.lowercase() }
        }
    }
}

package ru.arklual.cli.service

data class NodeTarget(
    val host: String,
    val port: Int,
) {

    companion object {
        @Volatile
        private var defaultTarget = NodeTarget(host = "127.0.0.1", port = 9101)

        fun default(): NodeTarget = defaultTarget

        fun setDefault(target: NodeTarget) {
            defaultTarget = target
        }
    }
}

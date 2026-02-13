package ru.arklual.node

import java.time.Instant

enum class NodeLogLevel(val priority: Int) {
    ERROR(0),
    WARN(1),
    INFO(2),
    DEBUG(3),
    ;

    companion object {
        fun parse(raw: String?): NodeLogLevel {
            return when (raw?.trim()?.uppercase()) {
                "ERROR" -> ERROR
                "WARN", "WARNING" -> WARN
                "INFO" -> INFO
                "DEBUG" -> DEBUG
                null, "" -> INFO
                else -> INFO
            }
        }
    }
}

class NodeLog(private val nodeId: String) {
    companion object {
        private const val ENV_ENABLED = "NODE_LOG_ENABLED"
        private const val ENV_LEVEL = "NODE_LOG_LEVEL"
    }

    private val enabled: Boolean = parseEnabled(System.getenv(ENV_ENABLED))
    private val level: NodeLogLevel = NodeLogLevel.parse(System.getenv(ENV_LEVEL))

    fun isEnabledFor(level: NodeLogLevel): Boolean {
        if (!enabled) {
            return false
        }
        return level.priority <= this.level.priority
    }

    fun isDebugEnabled(): Boolean {
        return isEnabledFor(NodeLogLevel.DEBUG)
    }

    fun debug(message: String, throwable: Throwable? = null) {
        log(NodeLogLevel.DEBUG, message, throwable)
    }

    fun info(message: String, throwable: Throwable? = null) {
        log(NodeLogLevel.INFO, message, throwable)
    }

    fun warn(message: String, throwable: Throwable? = null) {
        log(NodeLogLevel.WARN, message, throwable)
    }

    fun error(message: String, throwable: Throwable? = null) {
        log(NodeLogLevel.ERROR, message, throwable)
    }

    private fun log(level: NodeLogLevel, message: String, throwable: Throwable?) {
        if (!enabled) {
            return
        }
        if (level.priority > this.level.priority) {
            return
        }

        val timestamp = Instant.now().toString()
        val threadName = Thread.currentThread().name
        val base = "$timestamp [$level] nodeId=$nodeId thread=$threadName $message"
        if (throwable == null) {
            System.err.println(base)
            return
        }

        val details = "${throwable.javaClass.simpleName}: ${throwable.message ?: "-"}"
        System.err.println("$base ($details)")
    }

    private fun parseEnabled(raw: String?): Boolean {
        return when (raw?.trim()?.lowercase()) {
            null, "" -> true
            "1", "true", "yes", "y", "on" -> true
            "0", "false", "no", "n", "off" -> false
            else -> true
        }
    }
}


package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetReplicationDelayMsCommand(
    private val minDelayMs: Int,
    private val maxDelayMs: Int,
) : Command {
    override fun execute() {
        ClusterCommandPrintService.setReplicationDelayMs(minDelayMs, maxDelayMs)
    }

    companion object : CommandDefinition {
        override val name = "setReplicationDelayMs"
        override val usage = "setReplicationDelayMs <min> <max>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 2)
            return SetReplicationDelayMsCommand(args[0].toInt(), args[1].toInt())
        }
    }
}

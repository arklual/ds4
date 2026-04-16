package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetWriteQuorumModeCommand(private val mode: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.setWriteQuorumMode(mode)
    }

    companion object : CommandDefinition {
        override val name = "setWriteQuorumMode"
        override val usage = "setWriteQuorumMode strict|sloppy"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetWriteQuorumModeCommand(args[0])
        }
    }
}

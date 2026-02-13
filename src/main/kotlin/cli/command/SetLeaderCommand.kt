package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetLeaderCommand(private val nodeId: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.setLeader(nodeId)
    }

    companion object : CommandDefinition {
        override val name = "setLeader"
        override val usage = "setLeader <nodeId>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetLeaderCommand(args[0])
        }
    }
}

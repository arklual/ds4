package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetStarCenterCommand(private val nodeId: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.setStarCenter(nodeId)
    }

    companion object : CommandDefinition {
        override val name = "setStarCenter"
        override val usage = "setStarCenter <nodeId>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetStarCenterCommand(args[0])
        }
    }
}

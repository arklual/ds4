package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class RemoveNodeCommand(private val nodeId: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.removeNode(nodeId)
    }

    companion object : CommandDefinition {
        override val name = "removeNode"
        override val usage = "removeNode <nodeId>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return RemoveNodeCommand(args[0])
        }
    }
}

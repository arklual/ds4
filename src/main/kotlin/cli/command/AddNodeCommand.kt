package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class AddNodeCommand(
    private val nodeId: String,
    private val host: String,
    private val port: Int,
) : Command {
    override fun execute() {
        ClusterCommandPrintService.addNode(nodeId, host, port)
    }

    companion object : CommandDefinition {
        override val name = "addNode"
        override val usage = "addNode <nodeId> <host> <port>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 3)
            return AddNodeCommand(args[0], args[1], args[2].toInt())
        }
    }
}

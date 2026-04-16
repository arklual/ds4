package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService
import ru.arklual.cli.service.NodeClientCommandService

class ShowMerkleRootCommand(private val nodeId: String) : Command {
    override fun execute() {
        val target = ClusterCommandPrintService.resolveTarget(nodeId)
        NodeClientCommandService.sendAndPrint(target, "MERKLE_ROOT_REQUEST")
    }

    companion object : CommandDefinition {
        override val name = "showMerkleRoot"
        override val usage = "showMerkleRoot <nodeId>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return ShowMerkleRootCommand(args[0])
        }
    }
}

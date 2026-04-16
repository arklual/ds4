package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService
import ru.arklual.cli.service.NodeClientCommandService

class WipeNodeDataCommand(private val nodeId: String) : Command {
    override fun execute() {
        val target = ClusterCommandPrintService.resolveTarget(nodeId)
        NodeClientCommandService.sendAndPrint(target, "WIPE_NODE_DATA")
    }

    companion object : CommandDefinition {
        override val name = "wipeNodeData"
        override val usage = "wipeNodeData <nodeId>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return WipeNodeDataCommand(args[0])
        }
    }
}

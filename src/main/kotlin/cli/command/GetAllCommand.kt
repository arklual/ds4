package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.cli.service.ClusterCommandPrintService
import ru.arklual.cli.service.NodeClientCommandService

class GetAllCommand(private val key: String) : Command {
    override fun execute() {
        val allTargets = ClusterCommandPrintService.allNodeTargets()
        if (allTargets.isEmpty()) {
            println("no nodes in cluster")
            return
        }

        println("getAll key=$key")
        allTargets.forEach { (nodeId, target) ->
            try {
                val response = NodeClientCommandService.localGetAndReturn(target, key, "cli")
                if (response.status == "OK") {
                    println("  $nodeId: ${response.message}")
                } else {
                    println("  $nodeId: ERROR ${response.errorCode} ${response.message}")
                }
            } catch (e: BusinessLogicException) {
                println("  $nodeId: UNREACHABLE ${e.message}")
            }
        }
    }

    companion object : CommandDefinition {
        override val name = "getAll"
        override val usage = "getAll <key>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return GetAllCommand(args[0])
        }
    }
}

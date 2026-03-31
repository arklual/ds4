package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.ClusterCommandPrintService
import ru.arklual.cli.service.NodeClientCommandService

class ClusterDumpCommand : Command {
    override fun execute() {
        val allTargets = ClusterCommandPrintService.allNodeTargets()
        if (allTargets.isEmpty()) {
            println("no nodes in cluster")
            return
        }

        println("clusterDump:")
        allTargets.forEach { (nodeId, target) ->
            try {
                val response = NodeClientCommandService.dumpAndReturn(target)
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
        override val name = "clusterDump"
        override val usage = "clusterDump"

        override fun create(args: List<String>): Command {
            if (args.isNotEmpty()) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }
            return ClusterDumpCommand()
        }
    }
}

package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.ClusterCommandPrintService

class ListNodesCommand : Command {
    override fun execute() {
        ClusterCommandPrintService.listNodes()
    }

    companion object : CommandDefinition {
        override val name = "listNodes"
        override val usage = "listNodes"

        override fun create(args: List<String>): Command {
            if (args.isNotEmpty()) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }
            return ListNodesCommand()
        }
    }
}

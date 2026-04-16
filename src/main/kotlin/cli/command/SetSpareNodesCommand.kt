package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetSpareNodesCommand(private val ids: List<String>) : Command {
    override fun execute() {
        ClusterCommandPrintService.setSpareNodes(ids)
    }

    companion object : CommandDefinition {
        override val name = "setSpareNodes"
        override val usage = "setSpareNodes <id1> <id2>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 2)
            return SetSpareNodesCommand(args.take(2))
        }
    }
}

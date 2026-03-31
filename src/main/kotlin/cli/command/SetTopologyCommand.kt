package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetTopologyCommand(private val topology: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.setTopology(topology)
    }

    companion object : CommandDefinition {
        override val name = "setTopology"
        override val usage = "setTopology mesh|ring|star"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetTopologyCommand(args[0])
        }
    }
}

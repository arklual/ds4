package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetReplicationCommand(private val mode: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.setReplication(mode)
    }

    companion object : CommandDefinition {
        override val name = "setReplication"
        override val usage = "setReplication async|semi-sync|sync"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetReplicationCommand(args[0])
        }
    }
}

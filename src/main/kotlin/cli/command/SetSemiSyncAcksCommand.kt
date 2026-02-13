package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetSemiSyncAcksCommand(private val semiSyncAcks: Int) : Command {
    override fun execute() {
        ClusterCommandPrintService.setSemiSyncAcks(semiSyncAcks)
    }

    companion object : CommandDefinition {
        override val name = "setSemiSyncAcks"
        override val usage = "setSemiSyncAcks <int>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetSemiSyncAcksCommand(args[0].toInt())
        }
    }
}

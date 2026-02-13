package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetRFCommand(private val replicationFactor: Int) : Command {
    override fun execute() {
        ClusterCommandPrintService.setRF(replicationFactor)
    }

    companion object : CommandDefinition {
        override val name = "setRF"
        override val usage = "setRF <int>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetRFCommand(args[0].toInt())
        }
    }
}

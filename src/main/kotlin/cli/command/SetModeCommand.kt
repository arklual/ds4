package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetModeCommand(private val mode: String) : Command {
    override fun execute() {
        ClusterCommandPrintService.setMode(mode)
    }

    companion object : CommandDefinition {
        override val name = "setMode"
        override val usage = "setMode single|multi"

        override fun create(args: List<String>): Command {
            requireArgs(args, 1)
            return SetModeCommand(args[0])
        }
    }
}

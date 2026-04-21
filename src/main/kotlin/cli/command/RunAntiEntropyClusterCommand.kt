package ru.arklual.cli.command

import ru.arklual.cli.service.AntiEntropyCommandService

class RunAntiEntropyClusterCommand : Command {
    override fun execute() {
        AntiEntropyCommandService.runClusterWide()
    }

    companion object : CommandDefinition {
        override val name = "runAntiEntropyCluster"
        override val usage = "runAntiEntropyCluster"

        override fun create(args: List<String>): Command {
            return RunAntiEntropyClusterCommand()
        }
    }
}

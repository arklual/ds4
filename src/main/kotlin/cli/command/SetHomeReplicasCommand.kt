package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetHomeReplicasCommand(private val ids: List<String>) : Command {
    override fun execute() {
        ClusterCommandPrintService.setHomeReplicas(ids)
    }

    companion object : CommandDefinition {
        override val name = "setHomeReplicas"
        override val usage = "setHomeReplicas <id1> <id2> <id3> <id4> <id5>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 5)
            return SetHomeReplicasCommand(args.take(5))
        }
    }
}

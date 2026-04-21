package ru.arklual.cli.command

import ru.arklual.cli.service.ClusterCommandPrintService

class SetQuorumCommand(private val w: Int, private val r: Int) : Command {
    override fun execute() {
        ClusterCommandPrintService.setQuorum(w, r)
    }

    companion object : CommandDefinition {
        override val name = "setQuorum"
        override val usage = "setQuorum <W> <R>"

        override fun create(args: List<String>): Command {
            requireArgs(args, 2)
            return SetQuorumCommand(args[0].toInt(), args[1].toInt())
        }
    }
}

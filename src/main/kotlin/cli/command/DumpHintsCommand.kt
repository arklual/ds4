package ru.arklual.cli.command

import ru.arklual.cli.service.NodeClientCommandService
import ru.arklual.cli.service.NodeTarget

class DumpHintsCommand(private val target: NodeTarget) : Command {
    override fun execute() {
        NodeClientCommandService.sendAndPrint(target, "CLIENT_DUMP_HINTS")
    }

    companion object : CommandDefinition {
        override val name = "dumpHints"
        override val usage = "dumpHints [--target <nodeId|host:port>]"

        override fun create(args: List<String>): Command {
            val parsed = TargetOptionParser.parse(args, usage)
            return DumpHintsCommand(target = parsed.target)
        }
    }
}

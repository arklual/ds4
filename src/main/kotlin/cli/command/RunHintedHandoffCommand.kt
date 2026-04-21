package ru.arklual.cli.command

import ru.arklual.cli.service.NodeClientCommandService
import ru.arklual.cli.service.NodeTarget

class RunHintedHandoffCommand(private val target: NodeTarget) : Command {
    override fun execute() {
        NodeClientCommandService.sendAndPrint(target, "HINTED_HANDOFF_TRIGGER")
    }

    companion object : CommandDefinition {
        override val name = "runHintedHandoff"
        override val usage = "runHintedHandoff [--target <nodeId|host:port>]"

        override fun create(args: List<String>): Command {
            val parsed = TargetOptionParser.parse(args, usage)
            return RunHintedHandoffCommand(target = parsed.target)
        }
    }
}

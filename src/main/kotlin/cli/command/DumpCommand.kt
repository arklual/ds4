package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.NodeClientCommandService
import ru.arklual.cli.service.NodeTarget

class DumpCommand(private val target: NodeTarget) : Command {
    override fun execute() {
        NodeClientCommandService.dump(target)
    }

    companion object : CommandDefinition {
        override val name = "dump"
        override val usage = "dump [--target <nodeId|host:port>]"

        override fun create(args: List<String>): Command {
            val parsed = TargetOptionParser.parse(args, usage)
            if (parsed.payloadArgs.isNotEmpty()) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            return DumpCommand(target = parsed.target)
        }
    }
}

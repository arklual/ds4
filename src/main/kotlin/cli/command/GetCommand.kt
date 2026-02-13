package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.NodeClientCommandService
import ru.arklual.cli.service.NodeTarget

class GetCommand(
    private val target: NodeTarget,
    private val key: String,
    private val clientId: String,
) : Command {
    override fun execute() {
        NodeClientCommandService.get(target, key, clientId)
    }

    companion object : CommandDefinition {
        override val name = "get"
        override val usage = "get <key> [--target <nodeId|host:port>] [--client <clientId>]"

        override fun create(args: List<String>): Command {
            val parsed = TargetOptionParser.parse(args, usage)
            if (areIncorrectArgs(parsed)) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            val key = parsed.payloadArgs.first()
            if (key.isBlank()) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            return GetCommand(
                target = parsed.target,
                key = key,
                clientId = parsed.clientId,
            )
        }

        private fun areIncorrectArgs(parsed: ParsedTargetArgs): Boolean {
            return parsed.payloadArgs.isEmpty() || parsed.payloadArgs.size > 1
        }
    }
}

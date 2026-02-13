package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.NodeClientCommandService
import ru.arklual.cli.service.NodeTarget

class PutCommand(
    private val target: NodeTarget,
    private val key: String,
    private val value: String,
    private val clientId: String,
) : Command {
    override fun execute() {
        NodeClientCommandService.put(target, key, value, clientId)
    }

    companion object : CommandDefinition {
        override val name = "put"
        override val usage = "put <key> <value> [--target <nodeId|host:port>] [--client <clientId>]"

        override fun create(args: List<String>): Command {
            val parsed = TargetOptionParser.parse(args, usage)
            if (parsed.payloadArgs.size < 2) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            val key = parsed.payloadArgs.first()
            if (key.isBlank()) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            val value = parsed.payloadArgs.drop(1).joinToString(" ")
            return PutCommand(
                target = parsed.target,
                key = key,
                value = value,
                clientId = parsed.clientId,
            )
        }
    }
}

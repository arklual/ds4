package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.NodeTarget
import ru.arklual.cli.service.ClusterCommandPrintService

data class ParsedTargetArgs(
    val payloadArgs: List<String>,
    val target: NodeTarget,
    val clientId: String,
)

object TargetOptionParser {

    private const val TARGET_OPTION = "--target"
    private const val CLIENT_OPTION = "--client"

    fun parse(args: List<String>, usage: String): ParsedTargetArgs {
        val payload = mutableListOf<String>()
        var rawTarget: String? = null
        var target = ClusterCommandPrintService.resolveTarget(rawTarget)
        var clientId = "cli"
        var targetSeen = false
        var clientSeen = false

        var index = 0
        while (index < args.size) {
            val current = args[index]
            if (current == TARGET_OPTION) {
                if (targetSeen) {
                    throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
                }
                if (index + 1 >= args.size) {
                    throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
                }
                rawTarget = args[index + 1]
                target = ClusterCommandPrintService.resolveTarget(rawTarget)
                targetSeen = true
                index += 2
                continue
            }

            if (current == CLIENT_OPTION) {
                if (clientSeen || index + 1 >= args.size) {
                    throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
                }
                val rawClientId = args[index + 1].trim()
                if (rawClientId.isBlank()) {
                    throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
                }
                clientId = rawClientId
                clientSeen = true
                index += 2
                continue
            }

            if (current.startsWith("--")) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            payload += current
            index += 1
        }

        return ParsedTargetArgs(
            payloadArgs = payload,
            target = target,
            clientId = clientId,
        )
    }
}

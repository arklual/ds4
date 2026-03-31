package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.BenchmarkCommandService
import ru.arklual.cli.service.NodeTarget

class BenchmarkCommand(
    private val target: NodeTarget,
    private val totalOps: Int,
    private val threads: Int,
    private val putRatio: Double,
    private val clientId: String,
    private val keySpace: Int,
) : Command {
    override fun execute() {
        BenchmarkCommandService.run(
            target = target,
            totalOps = totalOps,
            threads = threads,
            putRatio = putRatio,
            clientIdPrefix = clientId,
            keySpace = keySpace,
        )
    }

    companion object : CommandDefinition {
        override val name = "benchmark"
        override val usage = "benchmark <totalOps> <threads> <putRatio0to1> [<keySpace>] [--target <nodeId|host:port>] [--client <clientId>]"

        override fun create(args: List<String>): Command {
            val parsed = TargetOptionParser.parse(args, usage)
            if (parsed.payloadArgs.size < 3 || parsed.payloadArgs.size > 4) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
            }

            val totalOps = parsed.payloadArgs[0].toInt()
            val threads = parsed.payloadArgs[1].toInt()
            val putRatio = parsed.payloadArgs[2].toDouble()
            val keySpace = if (parsed.payloadArgs.size >= 4) parsed.payloadArgs[3].toInt() else 10_000

            return BenchmarkCommand(
                target = parsed.target,
                totalOps = totalOps,
                threads = threads,
                putRatio = putRatio,
                clientId = parsed.clientId,
                keySpace = keySpace,
            )
        }
    }
}

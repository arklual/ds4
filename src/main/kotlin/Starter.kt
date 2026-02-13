package ru.arklual

import ru.arklual.starter_strategies.StarterStrategyProvider

private const val USAGE = "cli [--config <file.yaml>] [<command> ...] | node <nodeId> <host> <port> | node --config <file.yaml>"

fun main(args: Array<String>) {
    try {
        if (args.isEmpty()) {
            throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, USAGE)
        }

        val mode = args[0]
        val modeArgs = args.drop(1)
        parseArg(mode, modeArgs)
    } catch (e: BusinessLogicException) {
        println("Ошибка ${e.exceptionCode.code}: ${e.message}")
    }
}


fun parseArg(modeName: String, modeArgs: List<String> = emptyList()) {
    val strategy = StarterStrategyProvider.provide(modeName)
    if (strategy == null) {
        println("Неизвестный режим: $modeName")
        return
    }
    strategy.start(modeArgs)
}

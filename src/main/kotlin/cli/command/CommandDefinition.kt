package ru.arklual.cli.command

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode

interface CommandDefinition {
    val name: String

    val usage: String

    fun create(args: List<String>): Command

    fun requireArgs(args: List<String>, expected: Int) {
        if (args.size < expected) {
            throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, usage)
        }
    }
}

package ru.arklual.starter_strategies

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.CommandProvider
import ru.arklual.cli.service.NodeTarget
import ru.arklual.config.YamlConfigLoader
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

class CliStrategy : AbstractStarterStrategy() {

    companion object {
        private const val CONFIG_OPTION = "--config"
        private const val USAGE = "cli [--config <file.yaml>] [<command> ...]"
    }

    private val consoleReader = BufferedReader(
        InputStreamReader(
            System.`in`,
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE),
        ),
    )

    override fun start(args: List<String>) {
        val commandArgs = applyConfigIfNeeded(args)

        if (commandArgs.isNotEmpty()) {
            runOneShot(commandArgs.joinToString(" "))
            return
        }

        while (true) {
            print("$ ")
            val input = consoleReader.readLine() ?: break
            if (input.isBlank()) continue
            if (input.trim().lowercase() == "exit") break

            try {
                val command = CommandProvider.provide(input)
                command.execute()
            } catch (e: BusinessLogicException) {
                println("Ошибка ${e.exceptionCode.code}: ${e.message}")
            }
        }
    }

    private fun runOneShot(input: String) {
        try {
            val command = CommandProvider.provide(input)
            command.execute()
        } catch (e: BusinessLogicException) {
            println("Ошибка ${e.exceptionCode.code}: ${e.message}")
        }
    }

    private fun applyConfigIfNeeded(args: List<String>): List<String> {
        if (args.isEmpty() || args[0] != CONFIG_OPTION) {
            return args
        }

        if (args.size < 2) {
            throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, USAGE)
        }

        val loaded = YamlConfigLoader.loadCliConfig(args[1])
        val defaultTarget = loaded.defaultTarget
        if (defaultTarget != null) {
            NodeTarget.setDefault(defaultTarget)
            println("Загружен CLI-конфиг: ${defaultTarget.host}:${defaultTarget.port}")
        } else {
            println("Дефолты щас, тк конфига нет")
        }

        return args.drop(2)
    }
}

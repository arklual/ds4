package ru.arklual.starter_strategies

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.config.YamlConfigLoader
import ru.arklual.node.LocalKvRequestHandler
import ru.arklual.node.NodeServer
import ru.arklual.node.NodeServerConfig

class NodeStrategy : AbstractStarterStrategy() {

    companion object {
        private const val USAGE = "node <nodeId> <host> <port> | node --config <file.yaml>"
        private const val CONFIG_OPTION = "--config"
    }

    override fun start(args: List<String>) {
        val config = parseConfig(args)

        val server = NodeServer(
            config = config,
            requestHandler = LocalKvRequestHandler(config),
        )

        server.startBlocking()
    }

    private fun parseConfig(args: List<String>): NodeServerConfig {
        if (args.isEmpty()) {
            throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, USAGE)
        }

        if (args[0] == CONFIG_OPTION) {
            if (args.size != 2) {
                throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, USAGE)
            }

            return YamlConfigLoader.loadNodeServerConfig(args[1])
        }

        if (args.size != 3) {
            throw BusinessLogicException.of(ExceptionCode.INCORRECT_ARGS, USAGE)
        }

        val nodeId = args[0]
        val host = args[1]
        val port = args[2].toIntOrNull() ?: throw BusinessLogicException.of(ExceptionCode.INVALID_NUMBER_FORMAT, args[2])

        return NodeServerConfig(
            nodeId = nodeId,
            host = host,
            port = port,
        )
    }
}

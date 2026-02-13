package ru.arklual.config

import org.yaml.snakeyaml.Yaml
import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.service.NodeTarget
import ru.arklual.node.NodeServerConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

data class CliYamlConfig(
    val defaultTarget: NodeTarget?,
)

object YamlConfigLoader {

    fun loadNodeServerConfig(pathRaw: String): NodeServerConfig {
        val root = loadRoot(pathRaw)
        val section = rootSection(root, "node", pathRaw)

        val nodeId = readRequiredString(section, "nodeId", pathRaw)
        val host = readRequiredString(section, "host", pathRaw)
        val port = readRequiredInt(section, "port", pathRaw)

        return NodeServerConfig(
            nodeId = nodeId,
            host = host,
            port = port,
        )
    }

    fun loadCliConfig(pathRaw: String): CliYamlConfig {
        val root = loadRoot(pathRaw)
        val section = rootSection(root, "cli", pathRaw)

        val defaultTargetValue = section["defaultTarget"] ?: return CliYamlConfig(defaultTarget = null)
        val defaultTargetMap = asStringKeyMap(defaultTargetValue, "defaultTarget", pathRaw)

        val host = readRequiredString(defaultTargetMap, "host", pathRaw)
        val port = readRequiredInt(defaultTargetMap, "port", pathRaw)

        return CliYamlConfig(defaultTarget = NodeTarget(host = host, port = port))
    }

    private fun loadRoot(pathRaw: String): Map<String, Any?> {
        val path = toPath(pathRaw)
        val yaml = Yaml()

        val loaded = try {
            Files.newInputStream(path).use { input -> yaml.load<Any?>(input) }
        } catch (e: Exception) {
            throw configError("не удалось прочитать YAML `${path.toAbsolutePath()}`: ${e.message ?: "unknown error"}")
        }

        return asStringKeyMap(loaded ?: emptyMap<String, Any?>(), "root", pathRaw)
    }

    private fun rootSection(root: Map<String, Any?>, sectionName: String, pathRaw: String): Map<String, Any?> {
        val sectionValue = root[sectionName] ?: return root
        return asStringKeyMap(sectionValue, sectionName, pathRaw)
    }

    private fun readRequiredString(map: Map<String, Any?>, key: String, pathRaw: String): String {
        val value = map[key] ?: throw configError("отсутствует ключ `$key` в `$pathRaw`")
        if (value !is String || value.isBlank()) {
            throw configError("ключ `$key` в `$pathRaw` должен быть непустой строкой")
        }
        return value
    }

    private fun readRequiredInt(map: Map<String, Any?>, key: String, pathRaw: String): Int {
        val value = map[key] ?: throw configError("отсутствует ключ `$key` в `$pathRaw`")
        return when (value) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull()
            else -> null
        } ?: throw configError("ключ `$key` в `$pathRaw` должен быть числом")
    }

    private fun asStringKeyMap(value: Any?, sectionName: String, pathRaw: String): Map<String, Any?> {
        if (value !is Map<*, *>) {
            throw configError("секция `$sectionName` в `$pathRaw` должна быть объектом")
        }

        return value.entries.associate { (k, v) ->
            val key = k as? String ?: throw configError("в `$pathRaw` ключ в `$sectionName` должен быть строкой")
            key to v
        }
    }

    private fun toPath(pathRaw: String): Path {
        val path = try {
            Paths.get(pathRaw)
        } catch (_: Exception) {
            throw configError("некорректный путь к конфигу: `$pathRaw`")
        }

        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            throw configError("файл конфига не найден: `${path.toAbsolutePath()}`")
        }
        return path
    }

    private fun configError(message: String): BusinessLogicException {
        return BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, message)
    }
}

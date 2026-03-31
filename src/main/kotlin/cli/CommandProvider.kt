package ru.arklual.cli

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cli.command.AddNodeCommand
import ru.arklual.cli.command.BenchmarkCommand
import ru.arklual.cli.command.ClusterDumpCommand
import ru.arklual.cli.command.CommandDefinition
import ru.arklual.cli.command.Command
import ru.arklual.cli.command.DumpCommand
import ru.arklual.cli.command.GetAllCommand
import ru.arklual.cli.command.GetCommand
import ru.arklual.cli.command.ListNodesCommand
import ru.arklual.cli.command.PutCommand
import ru.arklual.cli.command.RemoveNodeCommand
import ru.arklual.cli.command.SetLeaderCommand
import ru.arklual.cli.command.SetModeCommand
import ru.arklual.cli.command.SetRFCommand
import ru.arklual.cli.command.SetReplicationCommand
import ru.arklual.cli.command.SetReplicationDelayMsCommand
import ru.arklual.cli.command.SetSemiSyncAcksCommand
import ru.arklual.cli.command.SetStarCenterCommand
import ru.arklual.cli.command.SetTopologyCommand

object CommandProvider {

    private val definitions: Map<String, CommandDefinition> = listOf(
        AddNodeCommand,
        RemoveNodeCommand,
        ListNodesCommand,
        SetLeaderCommand,
        SetModeCommand,
        SetTopologyCommand,
        SetStarCenterCommand,
        SetReplicationCommand,
        SetRFCommand,
        SetSemiSyncAcksCommand,
        SetReplicationDelayMsCommand,
        PutCommand,
        GetCommand,
        GetAllCommand,
        DumpCommand,
        ClusterDumpCommand,
        BenchmarkCommand,
    ).associateBy { it.name.lowercase() }

    fun provide(input: String): Command {
        val parts = input.trim().split("\\s+".toRegex())
        if (parts.isEmpty() || parts[0].isBlank()) {
            throw BusinessLogicException.of(ExceptionCode.EMPTY_INPUT)
        }

        val definition = definitions[parts[0].lowercase()]
            ?: throw BusinessLogicException.of(ExceptionCode.UNKNOWN_COMMAND, parts[0])

        try {
            return definition.create(parts.drop(1))
        } catch (e: NumberFormatException) {
            throw BusinessLogicException.of(ExceptionCode.INVALID_NUMBER_FORMAT, e.message ?: "null")
        }
    }

}

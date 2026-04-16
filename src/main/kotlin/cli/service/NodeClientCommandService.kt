package ru.arklual.cli.service

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cluster.ClusterMode
import ru.arklual.cluster.ClusterNode
import ru.arklual.cluster.ReplicationMode
import ru.arklual.cluster.Topology
import ru.arklual.network.TcpLineClient
import ru.arklual.protocol.WireFormat
import java.util.UUID

data class ClusterUpdatePayload(
    val nodes: List<ClusterNode>,
    val leaderNodeId: String?,
    val replicationMode: ReplicationMode,
    val replicationFactor: Int,
    val semiSyncAcks: Int,
    val minReplicationDelayMs: Int,
    val maxReplicationDelayMs: Int,
    val mode: ClusterMode,
    val topology: Topology,
    val leaderNodeIds: List<String>,
    val starCenterId: String?,
    val homeReplicaIds: List<String> = emptyList(),
    val spareNodeIds: List<String> = emptyList(),
    val writeQuorum: Int = 3,
    val readQuorum: Int = 3,
    val writeQuorumMode: String = "strict",
)

data class DecodedNodeResponse(
    val requestId: String,
    val status: String,
    val errorCode: String,
    val message: String,
)

object NodeClientCommandService {
    private const val CONNECT_TIMEOUT_MS = 1000
    private const val READ_TIMEOUT_MS = 5000

    fun put(target: NodeTarget, key: String, value: String, clientId: String) {
        val requestId = UUID.randomUUID().toString()
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "CLIENT_PUT",
                "requestId" to requestId,
                "clientId" to clientId,
                "key" to key,
                "value" to value,
            ),
        )
        val response = sendAndDecodeResponse(target, request)
        printResponse(response)
    }

    fun get(target: NodeTarget, key: String, clientId: String) {
        val requestId = UUID.randomUUID().toString()
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "CLIENT_GET",
                "requestId" to requestId,
                "clientId" to clientId,
                "key" to key,
            ),
        )
        val response = sendAndDecodeResponse(target, request)
        printResponse(response)
    }

    fun getAndReturn(target: NodeTarget, key: String, clientId: String): DecodedNodeResponse {
        val requestId = UUID.randomUUID().toString()
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "CLIENT_GET",
                "requestId" to requestId,
                "clientId" to clientId,
                "key" to key,
            ),
        )
        return sendAndDecodeResponse(target, request)
    }

    fun localGetAndReturn(target: NodeTarget, key: String, clientId: String): DecodedNodeResponse {
        val requestId = UUID.randomUUID().toString()
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "CLIENT_LOCAL_GET",
                "requestId" to requestId,
                "clientId" to clientId,
                "key" to key,
            ),
        )
        return sendAndDecodeResponse(target, request)
    }

    fun dumpAndReturn(target: NodeTarget): DecodedNodeResponse {
        val requestId = UUID.randomUUID().toString()
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "CLIENT_DUMP",
                "requestId" to requestId,
                "clientId" to "cli",
            ),
        )
        return sendAndDecodeResponse(target, request)
    }

    fun dump(target: NodeTarget) {
        val response = dumpAndReturn(target)
        printResponse(response)
    }

    fun pushClusterUpdate(target: NodeTarget, payload: ClusterUpdatePayload): DecodedNodeResponse {
        val requestId = UUID.randomUUID().toString()
        val nodesJson = payload.nodes.map { node ->
            linkedMapOf<String, Any?>(
                "nodeId" to node.nodeId,
                "host" to node.host,
                "port" to node.port,
            )
        }
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to "CLUSTER_UPDATE",
                "requestId" to requestId,
                "clientId" to "cluster-controller",
                "leaderNodeId" to (payload.leaderNodeId ?: ""),
                "replicationMode" to payload.replicationMode.wireValue,
                "replicationFactor" to payload.replicationFactor,
                "semiSyncAcks" to payload.semiSyncAcks,
                "minReplicationDelayMs" to payload.minReplicationDelayMs,
                "maxReplicationDelayMs" to payload.maxReplicationDelayMs,
                "mode" to payload.mode.wireValue,
                "topology" to payload.topology.wireValue,
                "leaderNodeIds" to payload.leaderNodeIds,
                "starCenterId" to (payload.starCenterId ?: ""),
                "homeReplicaIds" to payload.homeReplicaIds,
                "spareNodeIds" to payload.spareNodeIds,
                "writeQuorum" to payload.writeQuorum,
                "readQuorum" to payload.readQuorum,
                "writeQuorumMode" to payload.writeQuorumMode,
                "nodes" to nodesJson,
            ),
        )
        return sendAndDecodeResponse(target, request)
    }

    fun sendAndPrint(target: NodeTarget, messageType: String) {
        val requestId = UUID.randomUUID().toString()
        val request = WireFormat.encode(
            linkedMapOf(
                "type" to messageType,
                "requestId" to requestId,
                "clientId" to "cli",
            ),
        )
        val rawResponse = TcpLineClient.sendAndReadLine(
            host = target.host,
            port = target.port,
            requestLine = request,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = 5000,
        )
        val msg = WireFormat.decode(rawResponse)
        val status = WireFormat.getString(msg, "status") ?: ""
        val message = WireFormat.getString(msg, "message") ?: ""
        val rootHash = WireFormat.getString(msg, "rootHash")
        if (rootHash != null) {
            println("OK rootHash=$rootHash")
        } else if (status == "OK") {
            println("OK $message")
        } else {
            val errorCode = WireFormat.getString(msg, "errorCode") ?: ""
            println("ERROR $errorCode $message")
        }
    }

    fun sendRawAndReturn(target: NodeTarget, requestLine: String): Map<String, Any?> {
        val rawResponse = TcpLineClient.sendAndReadLine(
            host = target.host,
            port = target.port,
            requestLine = requestLine,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = 10000,
        )
        return WireFormat.decode(rawResponse)
    }

    fun sendBenchmarkRequest(target: NodeTarget, requestLine: String): Boolean {
        return try {
            val rawResponse = TcpLineClient.sendAndReadLine(
                host = target.host,
                port = target.port,
                requestLine = requestLine,
                connectTimeoutMs = 800,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val msg = WireFormat.decode(rawResponse)
            WireFormat.getString(msg, "type") == "RESPONSE" && WireFormat.getString(msg, "status") == "OK"
        } catch (_: Exception) {
            false
        }
    }

    private fun sendAndDecodeResponse(
        target: NodeTarget,
        request: String,
    ): DecodedNodeResponse {
        try {
            val rawResponse = TcpLineClient.sendAndReadLine(
                host = target.host,
                port = target.port,
                requestLine = request,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val msg = WireFormat.decode(rawResponse)
            val type = WireFormat.getString(msg, "type") ?: ""
            if (type != "RESPONSE") {
                throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "unexpected response type: $type")
            }
            return DecodedNodeResponse(
                requestId = WireFormat.getString(msg, "requestId") ?: "-",
                status = WireFormat.getString(msg, "status") ?: "ERROR",
                errorCode = WireFormat.getString(msg, "errorCode") ?: "-",
                message = WireFormat.getString(msg, "message") ?: "",
            )
        } catch (e: Exception) {
            throw BusinessLogicException.of(
                ExceptionCode.NETWORK_ERROR,
                e.message ?: "cannot connect to ${target.host}:${target.port}",
            )
        }
    }

    private fun printResponse(response: DecodedNodeResponse) {
        if (response.status == "OK") {
            println("OK ${response.message}")
            return
        }
        println("ERROR ${response.errorCode} ${response.message}")
    }
}

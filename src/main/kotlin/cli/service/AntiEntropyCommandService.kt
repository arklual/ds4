package ru.arklual.cli.service

import ru.arklual.network.TcpLineClient
import ru.arklual.protocol.WireFormat
import java.util.UUID

object AntiEntropyCommandService {
    private const val CONNECT_TIMEOUT_MS = 1000
    private const val READ_TIMEOUT_MS = 10000

    fun runClusterWide() {
        val homeTargets = ClusterCommandPrintService.homeReplicaTargets()
        if (homeTargets.isEmpty()) {
            println("no home replicas configured")
            return
        }

        println("anti-entropy: collecting Merkle roots from ${homeTargets.size} home replicas...")

        val roots = mutableMapOf<String, RootInfo>()
        for ((nodeId, target) in homeTargets) {
            try {
                val requestId = UUID.randomUUID().toString()
                val request = WireFormat.encode(
                    linkedMapOf(
                        "type" to "MERKLE_ROOT_REQUEST",
                        "requestId" to requestId,
                        "clientId" to "cli",
                    ),
                )
                val rawResponse = TcpLineClient.sendAndReadLine(
                    host = target.host,
                    port = target.port,
                    requestLine = request,
                    connectTimeoutMs = CONNECT_TIMEOUT_MS,
                    readTimeoutMs = READ_TIMEOUT_MS,
                )
                val msg = WireFormat.decode(rawResponse)
                val rootHash = WireFormat.getString(msg, "rootHash") ?: ""
                val leafHashes = WireFormat.getStringList(msg, "leafHashes")
                roots[nodeId] = RootInfo(rootHash, leafHashes, target)
                println("  $nodeId: rootHash=${rootHash.take(16)}...")
            } catch (e: Exception) {
                println("  $nodeId: UNREACHABLE ${e.message}")
            }
        }

        if (roots.size < 2) {
            println("anti-entropy: not enough reachable home replicas (need >= 2)")
            return
        }

        val allSame = roots.values.map { it.rootHash }.distinct().size == 1
        if (allSame) {
            println("anti-entropy: all home replicas have the same Merkle root. No sync needed.")
            return
        }

        val nodeIds = roots.keys.sorted()
        val referenceId = nodeIds.first()
        val reference = roots[referenceId]!!
        var totalSynced = 0

        for (otherId in nodeIds.drop(1)) {
            val other = roots[otherId]!!
            if (reference.rootHash == other.rootHash) {
                continue
            }

            println("anti-entropy: syncing $referenceId <-> $otherId ...")

            val refRecords = fetchDiffRecords(reference.target, other.leafHashes)
            val otherRecords = fetchDiffRecords(other.target, reference.leafHashes)

            if (refRecords == null || otherRecords == null) {
                println("  FAILED to fetch diff records")
                continue
            }

            val merged = mergeRecords(refRecords, otherRecords)

            val forRef = recordsMissingOrStaleOn(reference.target, referenceId, merged, refRecords)
            val forOther = recordsMissingOrStaleOn(other.target, otherId, merged, otherRecords)

            if (forRef.isNotEmpty()) {
                val applied = sendRecords(reference.target, forRef)
                println("  -> sent ${forRef.size} records to $referenceId (applied=$applied)")
                totalSynced += applied
            }
            if (forOther.isNotEmpty()) {
                val applied = sendRecords(other.target, forOther)
                println("  -> sent ${forOther.size} records to $otherId (applied=$applied)")
                totalSynced += applied
            }
        }

        println("anti-entropy: completed. Total records synced: $totalSynced")
    }

    private fun fetchDiffRecords(
        target: NodeTarget,
        remoteLeafHashes: List<String>,
    ): List<RecordEntry>? {
        return try {
            val requestId = UUID.randomUUID().toString()
            val request = WireFormat.encode(
                linkedMapOf(
                    "type" to "MERKLE_DIFF_REQUEST",
                    "requestId" to requestId,
                    "remoteLeafHashes" to remoteLeafHashes,
                ),
            )
            val rawResponse = TcpLineClient.sendAndReadLine(
                host = target.host,
                port = target.port,
                requestLine = request,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val msg = WireFormat.decode(rawResponse)
            @Suppress("UNCHECKED_CAST")
            val records = (msg["records"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
            records.mapNotNull { record ->
                val key = WireFormat.getString(record, "key") ?: return@mapNotNull null
                val value = WireFormat.getString(record, "value") ?: return@mapNotNull null
                val lamport = WireFormat.getLong(record, "lamport") ?: return@mapNotNull null
                val nodeId = WireFormat.getString(record, "nodeId") ?: return@mapNotNull null
                val operationId = WireFormat.getString(record, "operationId") ?: ""
                RecordEntry(key, value, lamport, nodeId, operationId)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun mergeRecords(
        aRecords: List<RecordEntry>,
        bRecords: List<RecordEntry>,
    ): Map<String, RecordEntry> {
        val merged = linkedMapOf<String, RecordEntry>()
        for (record in aRecords) {
            val existing = merged[record.key]
            if (existing == null || record.isNewerThan(existing)) {
                merged[record.key] = record
            }
        }
        for (record in bRecords) {
            val existing = merged[record.key]
            if (existing == null || record.isNewerThan(existing)) {
                merged[record.key] = record
            }
        }
        return merged
    }

    private fun recordsMissingOrStaleOn(
        target: NodeTarget,
        nodeId: String,
        merged: Map<String, RecordEntry>,
        nodeRecords: List<RecordEntry>,
    ): List<RecordEntry> {
        val nodeMap = nodeRecords.associateBy { it.key }
        return merged.values.filter { mergedRecord ->
            val nodeRecord = nodeMap[mergedRecord.key]
            nodeRecord == null || mergedRecord.isNewerThan(nodeRecord)
        }
    }

    private fun sendRecords(target: NodeTarget, records: List<RecordEntry>): Int {
        return try {
            val requestId = UUID.randomUUID().toString()
            val recordMaps = records.map { record ->
                linkedMapOf<String, Any?>(
                    "key" to record.key,
                    "value" to record.value,
                    "lamport" to record.lamport,
                    "nodeId" to record.nodeId,
                    "operationId" to record.operationId,
                )
            }
            val request = WireFormat.encode(
                linkedMapOf(
                    "type" to "MERKLE_RECORDS_TRANSFER",
                    "requestId" to requestId,
                    "records" to recordMaps,
                ),
            )
            val rawResponse = TcpLineClient.sendAndReadLine(
                host = target.host,
                port = target.port,
                requestLine = request,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val msg = WireFormat.decode(rawResponse)
            val message = WireFormat.getString(msg, "message") ?: ""
            val appliedMatch = Regex("applied=(\\d+)").find(message)
            appliedMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private data class RootInfo(
        val rootHash: String,
        val leafHashes: List<String>,
        val target: NodeTarget,
    )

    private data class RecordEntry(
        val key: String,
        val value: String,
        val lamport: Long,
        val nodeId: String,
        val operationId: String,
    ) {
        fun isNewerThan(other: RecordEntry): Boolean {
            if (lamport != other.lamport) return lamport > other.lamport
            return nodeId > other.nodeId
        }
    }
}

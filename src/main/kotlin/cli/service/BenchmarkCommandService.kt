package ru.arklual.cli.service

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode
import ru.arklual.cluster.ClusterMode
import ru.arklual.protocol.WireFormat
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object BenchmarkCommandService {
    private const val RESULT_FILE_PATH = "benchmarks/results.csv"

    fun run(
        target: NodeTarget,
        totalOps: Int,
        threads: Int,
        putRatio: Double,
        clientIdPrefix: String,
        keySpace: Int = 10_000,
    ) {
        validateInput(totalOps, threads, putRatio)

        val configSnapshot = ClusterCommandPrintService.benchmarkConfigSnapshot()

        val leaderTargets = when (configSnapshot.mode) {
            ClusterMode.MULTI -> ClusterCommandPrintService.leaderTargets()
            ClusterMode.LEADERLESS -> ClusterCommandPrintService.allNodeTargets()
            else -> emptyList()
        }

        val putLatenciesMs = Collections.synchronizedList(mutableListOf<Double>())
        val getLatenciesMs = Collections.synchronizedList(mutableListOf<Double>())
        val operationCounter = AtomicInteger(0)
        val errorCounter = AtomicInteger(0)
        val executor = Executors.newFixedThreadPool(threads)

        val startNs = System.nanoTime()
        repeat(threads) { threadIndex ->
            executor.submit {
                val random = ThreadLocalRandom.current()
                while (true) {
                    val operationIndex = operationCounter.getAndIncrement()
                    if (operationIndex >= totalOps) {
                        break
                    }

                    val benchRequest = buildRequest(
                        operationIndex = operationIndex,
                        putRatio = putRatio,
                        random = random,
                        clientId = "$clientIdPrefix-$threadIndex",
                        keySpace = keySpace,
                    )

                    val effectiveTarget = if (configSnapshot.mode == ClusterMode.LEADERLESS && leaderTargets.isNotEmpty()) {
                        leaderTargets[random.nextInt(leaderTargets.size)].second
                    } else if (benchRequest.isPut && leaderTargets.isNotEmpty()) {
                        leaderTargets[random.nextInt(leaderTargets.size)].second
                    } else if (!benchRequest.isPut && configSnapshot.mode == ClusterMode.MULTI) {
                        val allTargets = ClusterCommandPrintService.allNodeTargets()
                        if (allTargets.isNotEmpty()) {
                            allTargets[random.nextInt(allTargets.size)].second
                        } else {
                            target
                        }
                    } else {
                        target
                    }

                    val operationStartNs = System.nanoTime()
                    val requestFailed = !NodeClientCommandService.sendBenchmarkRequest(effectiveTarget, benchRequest.requestLine)
                    val operationLatencyMs = (System.nanoTime() - operationStartNs) / 1_000_000.0

                    if (benchRequest.isPut) {
                        putLatenciesMs += operationLatencyMs
                    } else {
                        getLatenciesMs += operationLatencyMs
                    }
                    if (requestFailed) {
                        errorCounter.incrementAndGet()
                    }
                }
            }
        }

        executor.shutdown()
        val completed = executor.awaitTermination(15, TimeUnit.MINUTES)
        if (!completed) {
            executor.shutdownNow()
        }
        val elapsedNs = System.nanoTime() - startNs

        val putStats = computeStats(putLatenciesMs)
        val getStats = computeStats(getLatenciesMs)
        val allLatencies = mutableListOf<Double>()
        allLatencies.addAll(putLatenciesMs)
        allLatencies.addAll(getLatenciesMs)
        val allStats = computeStats(allLatencies)

        val throughput = if (elapsedNs <= 0) {
            0.0
        } else {
            totalOps / (elapsedNs / 1_000_000_000.0)
        }

        val putThroughput = if (elapsedNs <= 0) {
            0.0
        } else {
            putLatenciesMs.size / (elapsedNs / 1_000_000_000.0)
        }

        val getThroughput = if (elapsedNs <= 0) {
            0.0
        } else {
            getLatenciesMs.size / (elapsedNs / 1_000_000_000.0)
        }

        appendResultCsv(configSnapshot, threads, putRatio, totalOps, keySpace, "ALL", throughput, allStats)
        if (putLatenciesMs.isNotEmpty()) {
            appendResultCsv(configSnapshot, threads, putRatio, putLatenciesMs.size, keySpace, "PUT", putThroughput, putStats)
        }
        if (getLatenciesMs.isNotEmpty()) {
            appendResultCsv(configSnapshot, threads, putRatio, getLatenciesMs.size, keySpace, "GET", getThroughput, getStats)
        }

        println(
            "benchmark done: mode=${configSnapshot.mode.wireValue} " +
                "topology=${configSnapshot.topology.wireValue} " +
                "replMode=${configSnapshot.replicationMode.wireValue} " +
                "rf=${configSnapshot.replicationFactor} k=${configSnapshot.semiSyncAcks} " +
                "keySpace=$keySpace " +
                "ops=$totalOps errors=${errorCounter.get()} throughput=${formatDouble(throughput)} ops/sec",
        )
        println(
            "ALL  latency ms: avg=${formatDouble(allStats.avgMs)} p50=${formatDouble(allStats.p50Ms)} " +
                "p75=${formatDouble(allStats.p75Ms)} p95=${formatDouble(allStats.p95Ms)} p99=${formatDouble(allStats.p99Ms)}",
        )
        println(
            "PUT  latency ms: avg=${formatDouble(putStats.avgMs)} p50=${formatDouble(putStats.p50Ms)} " +
                "p75=${formatDouble(putStats.p75Ms)} p95=${formatDouble(putStats.p95Ms)} p99=${formatDouble(putStats.p99Ms)} " +
                "count=${putLatenciesMs.size}",
        )
        println(
            "GET  latency ms: avg=${formatDouble(getStats.avgMs)} p50=${formatDouble(getStats.p50Ms)} " +
                "p75=${formatDouble(getStats.p75Ms)} p95=${formatDouble(getStats.p95Ms)} p99=${formatDouble(getStats.p99Ms)} " +
                "count=${getLatenciesMs.size}",
        )
    }

    private fun validateInput(totalOps: Int, threads: Int, putRatio: Double) {
        if (totalOps <= 0) {
            throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "totalOps must be > 0")
        }
        if (threads <= 0) {
            throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "threads must be > 0")
        }
        if (putRatio !in 0.0..1.0) {
            throw BusinessLogicException.of(ExceptionCode.CONFIG_ERROR, "putRatio must be in range [0,1]")
        }
    }

    private fun buildRequest(
        operationIndex: Int,
        putRatio: Double,
        random: ThreadLocalRandom,
        clientId: String,
        keySpace: Int,
    ): BenchmarkRequest {
        val key = "bench-key-${random.nextInt(keySpace)}"
        val requestId = UUID.randomUUID().toString()

        val isPut = random.nextDouble() < putRatio

        val requestLine = if (isPut) {
            val value = "v-$operationIndex"
            WireFormat.encode(
                linkedMapOf(
                    "type" to "CLIENT_PUT",
                    "requestId" to requestId,
                    "clientId" to clientId,
                    "key" to key,
                    "value" to value,
                ),
            )
        } else {
            WireFormat.encode(
                linkedMapOf(
                    "type" to "CLIENT_GET",
                    "requestId" to requestId,
                    "clientId" to clientId,
                    "key" to key,
                ),
            )
        }

        return BenchmarkRequest(requestLine = requestLine, isPut = isPut)
    }

    private fun appendResultCsv(
        configSnapshot: ClusterBenchmarkConfigSnapshot,
        threads: Int,
        putRatio: Double,
        totalOps: Int,
        keySpace: Int,
        operationType: String,
        throughput: Double,
        stats: LatencyStats,
    ) {
        val path = Paths.get(RESULT_FILE_PATH)
        val parent = path.parent
        if (parent != null) {
            Files.createDirectories(parent)
        }

        if (!Files.exists(path) || Files.size(path) == 0L) {
            val header = "mode,topology,replicationMode,rf,k,W,R,quorumMode,threads,putRatio,keySpace,totalOps,operationType,throughputOpsSec,avgMs,p50Ms,p75Ms,p95Ms,p99Ms"
            Files.write(
                path,
                listOf(header),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
            )
        }

        val row = listOf(
            configSnapshot.mode.wireValue,
            configSnapshot.topology.wireValue,
            configSnapshot.replicationMode.wireValue,
            configSnapshot.replicationFactor.toString(),
            configSnapshot.semiSyncAcks.toString(),
            configSnapshot.writeQuorum.toString(),
            configSnapshot.readQuorum.toString(),
            configSnapshot.writeQuorumMode,
            threads.toString(),
            formatDouble(putRatio),
            keySpace.toString(),
            totalOps.toString(),
            operationType,
            formatDouble(throughput),
            formatDouble(stats.avgMs),
            formatDouble(stats.p50Ms),
            formatDouble(stats.p75Ms),
            formatDouble(stats.p95Ms),
            formatDouble(stats.p99Ms),
        ).joinToString(",")

        Files.write(
            path,
            listOf(row),
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    private fun computeStats(valuesMs: List<Double>): LatencyStats {
        if (valuesMs.isEmpty()) {
            return LatencyStats(0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val sorted = valuesMs.sorted()
        val average = sorted.average()
        return LatencyStats(
            avgMs = average,
            p50Ms = percentile(sorted, 0.50),
            p75Ms = percentile(sorted, 0.75),
            p95Ms = percentile(sorted, 0.95),
            p99Ms = percentile(sorted, 0.99),
        )
    }

    private fun percentile(sortedValues: List<Double>, quantile: Double): Double {
        if (sortedValues.isEmpty()) {
            return 0.0
        }
        val index = ((sortedValues.size - 1) * quantile).toInt().coerceIn(0, sortedValues.size - 1)
        return sortedValues[index]
    }

    private fun formatDouble(value: Double): String {
        return String.format(Locale.US, "%.3f", value)
    }
}

private data class BenchmarkRequest(
    val requestLine: String,
    val isPut: Boolean,
)

private data class LatencyStats(
    val avgMs: Double,
    val p50Ms: Double,
    val p75Ms: Double,
    val p95Ms: Double,
    val p99Ms: Double,
)

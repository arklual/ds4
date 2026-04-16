package ru.arklual.node.leaderless

import java.util.concurrent.atomic.AtomicLong

class LeaderlessMetrics {
    val staleReadCount = AtomicLong(0)
    val readRepairCount = AtomicLong(0)
    val hintsCreated = AtomicLong(0)
    val hintsDelivered = AtomicLong(0)
    val antiEntropyRuns = AtomicLong(0)
    val antiEntropyRecoveredKeys = AtomicLong(0)

    fun reset() {
        staleReadCount.set(0)
        readRepairCount.set(0)
        hintsCreated.set(0)
        hintsDelivered.set(0)
        antiEntropyRuns.set(0)
        antiEntropyRecoveredKeys.set(0)
    }
}

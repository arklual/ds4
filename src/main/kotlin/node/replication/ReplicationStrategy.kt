package ru.arklual.node.replication

import ru.arklual.cluster.ClusterNode
import ru.arklual.cluster.ReplicationMode

data class ReplicationOperation(
    val operationId: String,
    val originNodeId: String,
    val key: String,
    val value: String,
    val lamport: Long = 0,
    val versionNodeId: String = "",
)

data class ReplicationContext(
    val followers: List<ClusterNode>,
    val replicationFactor: Int,
    val semiSyncAcks: Int,
    val hotPathTimeoutMs: Int,
    val operation: ReplicationOperation,
)

data class ReplicationOutcome(
    val success: Boolean,
    val errorCode: String?,
    val message: String,
    val followerAcks: Int,
)

interface ReplicationStrategy {
    fun replicate(
        context: ReplicationContext,
        followerReplicationService: FollowerReplicationService,
    ): ReplicationOutcome
}

private object AsyncReplicationStrategy : ReplicationStrategy {
    override fun replicate(
        context: ReplicationContext,
        followerReplicationService: FollowerReplicationService,
    ): ReplicationOutcome {
        followerReplicationService.replicateInBackground(
            followers = context.followers,
            operation = context.operation,
        )
        return ReplicationOutcome(
            success = true,
            errorCode = null,
            message = "async accepted",
            followerAcks = 0,
        )
    }
}

private object SyncReplicationStrategy : ReplicationStrategy {
    override fun replicate(
        context: ReplicationContext,
        followerReplicationService: FollowerReplicationService,
    ): ReplicationOutcome {
        val requiredFollowerAcks = (context.replicationFactor - 1).coerceAtLeast(0)
        if (requiredFollowerAcks == 0) {
            return ReplicationOutcome(
                success = true,
                errorCode = null,
                message = "rf=1",
                followerAcks = 0,
            )
        }

        val result = followerReplicationService.replicateBlocking(
            followers = context.followers,
            operation = context.operation,
            requiredAcks = requiredFollowerAcks,
            timeoutMs = context.hotPathTimeoutMs,
        )

        return if (result.ackedFollowerIds.size >= requiredFollowerAcks) {
            ReplicationOutcome(
                success = true,
                errorCode = null,
                message = "sync acks=${result.ackedFollowerIds.size}/$requiredFollowerAcks",
                followerAcks = result.ackedFollowerIds.size,
            )
        } else {
            ReplicationOutcome(
                success = false,
                errorCode = "NOT_ENOUGH_REPLICAS",
                message = "sync acks=${result.ackedFollowerIds.size}/$requiredFollowerAcks",
                followerAcks = result.ackedFollowerIds.size,
            )
        }
    }
}

private object SemiSyncReplicationStrategy : ReplicationStrategy {
    override fun replicate(
        context: ReplicationContext,
        followerReplicationService: FollowerReplicationService,
    ): ReplicationOutcome {
        val fastPathRequiredAcks = context.semiSyncAcks
        if (fastPathRequiredAcks <= 0) {
            return ReplicationOutcome(
                success = true,
                errorCode = null,
                message = "k=0",
                followerAcks = 0,
            )
        }

        val fastPathResult = followerReplicationService.replicateBlocking(
            followers = context.followers,
            operation = context.operation,
            requiredAcks = fastPathRequiredAcks,
            timeoutMs = context.hotPathTimeoutMs,
        )

        if (fastPathResult.ackedFollowerIds.size < fastPathRequiredAcks) {
            return ReplicationOutcome(
                success = false,
                errorCode = "NOT_ENOUGH_REPLICAS",
                message = "semi-sync acks=${fastPathResult.ackedFollowerIds.size}/$fastPathRequiredAcks",
                followerAcks = fastPathResult.ackedFollowerIds.size,
            )
        }

        val durabilityTarget = (context.replicationFactor - 1).coerceAtLeast(0)
        if (fastPathResult.ackedFollowerIds.size < durabilityTarget) {
            val pendingFollowers = context.followers.filter { follower ->
                follower.nodeId !in fastPathResult.ackedFollowerIds
            }
            followerReplicationService.replicateInBackground(
                followers = pendingFollowers,
                operation = context.operation,
            )
        }

        return ReplicationOutcome(
            success = true,
            errorCode = null,
            message = "semi-sync acks=${fastPathResult.ackedFollowerIds.size}/$fastPathRequiredAcks",
            followerAcks = fastPathResult.ackedFollowerIds.size,
        )
    }
}

object ReplicationStrategyProvider {
    fun provide(mode: ReplicationMode): ReplicationStrategy {
        return when (mode) {
            ReplicationMode.ASYNC -> AsyncReplicationStrategy
            ReplicationMode.SEMI_SYNC -> SemiSyncReplicationStrategy
            ReplicationMode.SYNC -> SyncReplicationStrategy
        }
    }
}

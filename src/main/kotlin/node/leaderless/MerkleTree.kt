package ru.arklual.node.leaderless

import ru.arklual.node.VersionedValue
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class MerkleTree private constructor(
    private val leafHashes: List<String>,
    private val root: String,
) {
    companion object {
        private const val BUCKET_COUNT = 16

        fun buildFromStore(storage: ConcurrentHashMap<String, VersionedValue>): MerkleTree {
            val buckets = Array(BUCKET_COUNT) { mutableListOf<Pair<String, VersionedValue>>() }

            for ((key, value) in storage) {
                val bucket = Math.abs(key.hashCode()) % BUCKET_COUNT
                buckets[bucket].add(key to value)
            }

            val leafHashes = buckets.map { bucket ->
                if (bucket.isEmpty()) {
                    sha256hex("")
                } else {
                    bucket.sortBy { it.first }
                    val concat = bucket.joinToString("") { (key, vv) ->
                        "$key|${vv.value}|${vv.lamport}|${vv.nodeId}|${vv.operationId}"
                    }
                    sha256hex(concat)
                }
            }

            val root = buildTree(leafHashes)
            return MerkleTree(leafHashes, root)
        }

        private fun buildTree(leaves: List<String>): String {
            var level = leaves.toMutableList()
            while (level.size > 1) {
                val nextLevel = mutableListOf<String>()
                var i = 0
                while (i < level.size) {
                    val left = level[i]
                    val right = if (i + 1 < level.size) level[i + 1] else left
                    nextLevel.add(sha256hex(left + right))
                    i += 2
                }
                level = nextLevel
            }
            return level.first()
        }

        private fun sha256hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val hash = digest.digest(input.toByteArray(Charsets.UTF_8))
            return hash.joinToString("") { "%02x".format(it) }
        }
    }

    fun rootHash(): String = root

    fun leafHashes(): List<String> = leafHashes.toList()

    fun diffBuckets(remoteLeafHashes: List<String>): Set<Int> {
        val diffs = mutableSetOf<Int>()
        for (i in 0 until BUCKET_COUNT) {
            val remote = remoteLeafHashes.getOrElse(i) { "" }
            if (leafHashes[i] != remote) {
                diffs.add(i)
            }
        }
        return diffs
    }
}

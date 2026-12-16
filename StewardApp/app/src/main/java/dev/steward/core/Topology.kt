package dev.steward.core

import java.security.MessageDigest
import java.util.PriorityQueue

data class Edge(
    val from: String,
    val to: String,
    val actionJson: String,
    val avgMs: Double,
    val successCount: Int = 1,
    val intentLabel: String = "",
)

object Topology {
    /** Keep anchors in traversal order and omit dynamic user-visible content. */
    fun fingerprint(packageName: String, activityName: String, topAnchorIds: List<String>): String {
        val input = "$packageName|$activityName|${topAnchorIds.joinToString(",")}"
        val hash = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(hash.size * 2) {
            for (byte in hash) {
                append(hex[(byte.toInt() ushr 4) and 15])
                append(hex[byte.toInt() and 15])
            }
        }
    }

    private data class Visit(val state: String, val ms: Double)

    /** Dijkstra over successful directed transitions. Null means a planner is needed. */
    fun shortestPath(from: String, to: String, edges: List<Edge>): List<Edge>? {
        if (from == to) return emptyList()
        val outgoing = edges.asSequence()
            .filter { it.successCount > 0 && it.avgMs.isFinite() && it.avgMs >= 0 }
            .groupBy { it.from }
        val costs = mutableMapOf(from to 0.0)
        val incoming = mutableMapOf<String, Edge>()
        val queue = PriorityQueue(compareBy<Visit> { it.ms }.thenBy { it.state })
        queue.add(Visit(from, 0.0))
        while (queue.isNotEmpty()) {
            val (state, cost) = queue.remove()
            if (cost != costs[state]) continue
            if (state == to) {
                val result = mutableListOf<Edge>()
                var cursor = to
                while (cursor != from) {
                    val step = incoming.getValue(cursor)
                    result.add(step)
                    cursor = step.from
                }
                result.reverse()
                return result
            }
            for (edge in outgoing[state].orEmpty()) {
                val candidate = cost + edge.avgMs
                if (candidate < (costs[edge.to] ?: Double.POSITIVE_INFINITY)) {
                    costs[edge.to] = candidate
                    incoming[edge.to] = edge
                    queue.add(Visit(edge.to, candidate))
                }
            }
        }
        return null
    }
}

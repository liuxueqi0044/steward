package dev.steward.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TopologyTest {
    @Test fun fingerprintUsesUtf8Sha256AndOrderedAnchors() {
        val hash = Topology.fingerprint("app", "Chat", listOf("back", "send"))
        assertEquals("f179a6f3d016453f4304e1fa562912576d0fac9589df69748d097469b2a2219a", hash)
        assertNotEquals(hash, Topology.fingerprint("app", "Chat", listOf("send", "back")))
        assertNotEquals(hash, Topology.fingerprint("other", "Chat", listOf("back", "send")))
    }

    @Test fun fasterMultiStepRouteWinsOverDirectTransitionAndCycles() {
        val fastOne = Edge("A", "B", "open", 5.0)
        val fastTwo = Edge("B", "C", "edit", 8.0)
        val graph = listOf(
            Edge("A", "C", "slow", 15.0), Edge("A", "B", "slow", 14.0),
            fastOne, fastTwo, Edge("B", "A", "back", 0.0), Edge("A", "A", "self", 0.0)
        )
        assertEquals(listOf(fastOne, fastTwo), Topology.shortestPath("A", "C", graph))
        assertNull(Topology.shortestPath("C", "A", graph))
        assertEquals(emptyList<Edge>(), Topology.shortestPath("A", "A", graph))
    }

    @Test fun ignoresUnsuccessfulAndInvalidTransitions() {
        val graph = listOf(
            Edge("A", "B", "untested", 1.0, successCount = 0),
            Edge("A", "B", "invalid", Double.NaN),
            Edge("A", "B", "invalid", Double.POSITIVE_INFINITY),
            Edge("A", "B", "invalid", -1.0),
        )
        assertNull(Topology.shortestPath("A", "B", graph))
    }
}

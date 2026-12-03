package io.github.zzzyyylllty.chotenfun.power

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PowerNetworkManagerTest {
    private val world = "test-world"

    @Test
    fun `node keys use world and coordinates`() {
        assertEquals(
            PowerNodeKey(world, 1, 2, 3),
            PowerNodeKey(world, 1, 2, 3)
        )
        assertFalse(PowerNodeKey(world, 1, 2, 3) == PowerNodeKey("other", 1, 2, 3))
    }

    @Test
    fun `distance policy includes boundary and rejects other worlds`() {
        val first = node(0, PowerNodeType.HUB, 5)
        val boundary = node(3, PowerNodeType.BASIC_CONNECTOR, 5, 4)
        val otherWorld = boundary.copy(key=boundary.key.copy(worldId="other"))

        assertTrue(EuclideanPowerEdgePolicy.connects(first, boundary))
        assertFalse(EuclideanPowerEdgePolicy.connects(first, otherWorld))
    }

    @Test
    fun `components merge and split with hub status`() {
        val manager = PowerNetworkManager()
        val hub = node(0, PowerNodeType.HUB, 2)
        val connector = node(2, PowerNodeType.BASIC_CONNECTOR, 2)
        val secondHub = node(20, PowerNodeType.HUB, 2)

        manager.register(hub)
        manager.register(connector)
        manager.register(secondHub)
        apply(manager)

        assertEquals(PowerNetworkStatus.ACTIVE, manager.network(hub.key)?.status)
        assertEquals(PowerNetworkStatus.ACTIVE, manager.network(secondHub.key)?.status)

        val bridge = (4..18 step 2).map { node(it, PowerNodeType.BASIC_CONNECTOR, 2) }
        bridge.forEach(manager::register)
        apply(manager)
        assertEquals(PowerNetworkStatus.HUB_CONFLICT, manager.network(hub.key)?.status)

        bridge.forEach { manager.unregister(it.key) }
        apply(manager)
        assertEquals(PowerNetworkStatus.ACTIVE, manager.network(hub.key)?.status)
        assertEquals(PowerNetworkStatus.ACTIVE, manager.network(secondHub.key)?.status)
    }

    @Test
    fun `component without hub is unavailable`() {
        val manager = PowerNetworkManager()
        val connector = node(0, PowerNodeType.BASIC_CONNECTOR, 2)
        manager.register(connector)
        apply(manager)
        assertEquals(PowerNetworkStatus.MISSING_HUB, manager.network(connector.key)?.status)
        assertFalse(manager.network(connector.key)!!.isUsable)
    }

    @Test
    fun `stale results are rejected and registration is idempotent`() {
        val manager = PowerNetworkManager()
        val hub = node(0, PowerNodeType.HUB, 2)
        manager.register(hub)
        val snapshot = manager.snapshotIfDirty()!!
        val result = manager.calculate(snapshot)
        manager.register(hub)
        assertTrue(manager.apply(result))

        val changed = hub.copy(powerDistance=4)
        manager.register(changed)
        assertFalse(manager.apply(result))
        assertNotNull(manager.node(hub.key))

        manager.unregister(hub.key)
        manager.unregister(hub.key)
        assertNull(manager.node(hub.key))
    }

    @Test
    fun `network identity is stable across recomputes`() {
        val manager = PowerNetworkManager()
        val hub = node(0, PowerNodeType.HUB, 2)
        val connector = node(2, PowerNodeType.BASIC_CONNECTOR, 2)
        manager.register(hub)
        manager.register(connector)
        apply(manager)
        val first = manager.network(hub.key)!!
        assertEquals(hub.key.toString(), first.identity)

        // Moving the connector does not change which node anchors the identity.
        manager.unregister(connector.key)
        val connector2 = node(1, PowerNodeType.BASIC_CONNECTOR, 2)
        manager.register(connector2)
        apply(manager)
        assertEquals(first.identity, manager.network(hub.key)!!.identity)

        // A different network gets a different identity.
        val hub2 = node(50, PowerNodeType.HUB, 2)
        manager.register(hub2)
        apply(manager)
        assertNotEquals(first.identity, manager.network(hub2.key)!!.identity)
    }

    @Test
    fun `spatial bucketing keeps cross-bucket neighbors connected`() {
        val manager = PowerNetworkManager()
        // distance 5 with cells of size 5: (4,4) and (5,5) live in adjacent buckets.
        val a = PowerNode(PowerNodeKey(world, 4, 0, 4), PowerNodeType.HUB, 5)
        val b = PowerNode(PowerNodeKey(world, 5, 3, 5), PowerNodeType.BASIC_CONNECTOR, 5)
        val far = PowerNode(PowerNodeKey(world, 100, 0, 100), PowerNodeType.BASIC_CONNECTOR, 5)
        manager.register(a)
        manager.register(b)
        manager.register(far)
        apply(manager)
        assertEquals(PowerNetworkStatus.ACTIVE, manager.network(a.key)?.status)
        assertEquals(manager.network(a.key), manager.network(b.key))
        assertNotEquals(manager.network(a.key), manager.network(far.key))
    }

    @Test
    fun `resolver nodes bypass distance pruning and tolerate zero max distance`() {
        // Regression: resolver-driven types (matrix/remote) have edge semantics
        // beyond powerDistance, so the spatial prune must not cut their
        // candidates - and distance-0 node sets must not divide by zero.
        PowerConnectionResolvers.register(PowerNodeType.REMOTE_CONNECTOR) { node, candidates ->
            candidates.filter { it !== node }.map { it.key }.toSet()
        }
        try {
            val manager = PowerNetworkManager()
            val a = node(0, PowerNodeType.REMOTE_CONNECTOR, 0)
            val far = PowerNode(PowerNodeKey(world, 500, 0, 500), PowerNodeType.REMOTE_CONNECTOR, 0)
            manager.register(a)
            manager.register(far)
            apply(manager)
            assertEquals(manager.network(a.key), manager.network(far.key))
        } finally {
            PowerConnectionResolvers.unregister(PowerNodeType.REMOTE_CONNECTOR)
        }
    }

    private fun apply(manager: PowerNetworkManager) {
        val snapshot = manager.snapshotIfDirty() ?: return
        assertTrue(manager.apply(manager.calculate(snapshot)))
    }

    private fun node(
        x: Int,
        type: PowerNodeType,
        distance: Int,
        z: Int = 0
    ) = PowerNode(PowerNodeKey(world, x, 0, z), type, distance)
}

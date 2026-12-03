package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.power.PowerGridEnergyManager
import io.github.zzzyyylllty.chotenfun.power.PowerNetworkSnapshot
import io.github.zzzyyylllty.chotenfun.power.PowerNetworkStatus
import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PowerGridEnergyTest {

    private fun network(
        identity: String,
        generation: Long,
        capacity: Long,
        status: PowerNetworkStatus = PowerNetworkStatus.ACTIVE
    ) = PowerNetworkSnapshot(
        id = 1L,
        nodes = setOf(PowerNodeKey("w", 0, 0, 0)),
        hubCount = 1,
        status = status,
        revision = 1L,
        identity = identity,
        generationPerTick = generation,
        capacitorCapacity = capacity,
    )

    private fun tick(grid: PowerGridEnergyManager, vararg networks: PowerNetworkSnapshot) {
        grid.tick(networks.toList())
    }

    @Test
    fun `pool charges up to capacity with generation`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 10L, capacity = 100L))
        assertEquals(10L, grid.stored("net"))
        tick(grid, network("net", generation = 10L, capacity = 100L))
        assertEquals(20L, grid.stored("net"))
        repeat(100) { tick(grid, network("net", generation = 10L, capacity = 100L)) }
        assertEquals(100L, grid.stored("net"))
    }

    @Test
    fun `draw subtracts and never overdrafts`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 30L, capacity = 100L))
        assertEquals(30L, grid.draw("net", 50L))
        assertEquals(0L, grid.stored("net"))
        assertEquals(0L, grid.draw("net", 1L))
    }

    @Test
    fun `inactive network freezes pool`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 10L, capacity = 100L))
        assertEquals(10L, grid.stored("net"))
        // 中枢丢失 -> 冻结 (不再充能也不清零)
        tick(grid, network("net", generation = 10L, capacity = 100L, status = PowerNetworkStatus.MISSING_HUB))
        assertEquals(10L, grid.stored("net"))
        // 恢复 -> 继续充能
        tick(grid, network("net", generation = 10L, capacity = 100L))
        assertEquals(20L, grid.stored("net"))
    }

    @Test
    fun `vanished network pool is dropped`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 10L, capacity = 100L))
        tick(grid)
        assertEquals(0L, grid.stored("net"))
        assertTrue(grid.pool("net") == null)
    }

    @Test
    fun `orphaned energy is frozen instead of moving to an unrelated grid`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 50L, capacity = 100L))
        // 原网络整片卸载, 同时另一个无关网络 (节点不重叠) 在跑
        val other = PowerNetworkSnapshot(
            id = 2L, nodes = setOf(PowerNodeKey("w", 99, 0, 0)), hubCount = 1,
            status = PowerNetworkStatus.ACTIVE, revision = 1L, identity = "other",
            generationPerTick = 0L, capacitorCapacity = 100L,
        )
        tick(grid, other)
        assertEquals(0L, grid.stored("other"), "孤儿能量不得流入无关电网")
        // 原节点重新组网 -> 冻结能量归还
        tick(grid, network("net", generation = 0L, capacity = 100L), other)
        assertEquals(50L, grid.stored("net"))
    }

    @Test
    fun `generation does not scale with recompute period`() {
        val fast = PowerGridEnergyManager()
        repeat(20) { fast.tick(listOf(network("net", generation = 10L, capacity = 1_000L)), elapsedTicks = 1L) }
        val slow = PowerGridEnergyManager()
        slow.tick(listOf(network("net", generation = 10L, capacity = 1_000L)), elapsedTicks = 20L)
        assertEquals(slow.stored("net"), fast.stored("net"))
    }

    @Test
    fun `capacity shrink clamps stored`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 100L, capacity = 100L))
        tick(grid, network("net", generation = 100L, capacity = 100L))
        assertEquals(100L, grid.stored("net"))
        // 电容被拆 -> 容量收缩, 存量被夹紧
        val pool = grid.pool("net")!!
        assertEquals(100L, pool.capacity)
        tick(grid, network("net", generation = 100L, capacity = 10L))
        assertEquals(10L, grid.stored("net"))
    }

    @Test
    fun `zero draw is a no-op`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 5L, capacity = 100L))
        assertEquals(0L, grid.draw("net", 0L))
        assertEquals(0L, grid.draw("net", -1L))
        assertEquals(5L, grid.stored("net"))
    }

    @Test
    fun `draw and deposit return 0 for inactive grids`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 50L, capacity = 100L))
        assertEquals(50L, grid.stored("net"))
        // 冻结后: 抽电/充电都拒绝, 存量不动
        tick(grid, network("net", generation = 50L, capacity = 100L, status = PowerNetworkStatus.MISSING_HUB))
        assertEquals(0L, grid.draw("net", 10L))
        assertEquals(0L, grid.deposit("net", 10L))
        assertEquals(50L, grid.stored("net"))
        // 恢复活跃后重新放行
        tick(grid, network("net", generation = 0L, capacity = 100L))
        assertEquals(10L, grid.draw("net", 10L))
    }

    @Test
    fun `orphaned energy is credited once when a network splits`() {
        val grid = PowerGridEnergyManager()
        // 一个满电网
        tick(grid, network("net", generation = 100L, capacity = 100L))
        tick(grid, network("net", generation = 0L, capacity = 100L))
        assertEquals(100L, grid.stored("net"))
        // 拆分成两个全新 identity 的网络: 孤儿存量只能结算一次, 不得复制
        tick(
            grid,
            network("a-net", generation = 0L, capacity = 60L),
            network("b-net", generation = 0L, capacity = 60L)
        )
        val total = grid.stored("a-net") + grid.stored("b-net")
        assertEquals(100L, total, "拆分后总能量必须守恒 (不得按拆分数量复制): 实际 $total")
        // 按 identity 排序: a-net 先得 60, 余 40 进 b-net
        assertEquals(60L, grid.stored("a-net"))
        assertEquals(40L, grid.stored("b-net"))
    }

    @Test
    fun `pool reports last generation per tick`() {
        val grid = PowerGridEnergyManager()
        tick(grid, network("net", generation = 7L, capacity = 100L))
        assertEquals(7L, grid.pool("net")!!.generationPerTick)
        tick(grid, network("net", generation = 3L, capacity = 100L))
        assertEquals(3L, grid.pool("net")!!.generationPerTick)
    }
}

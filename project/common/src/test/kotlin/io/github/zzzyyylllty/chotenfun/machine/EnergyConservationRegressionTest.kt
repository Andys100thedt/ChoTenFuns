package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.power.PowerGridEnergyManager
import io.github.zzzyyylllty.chotenfun.power.PowerNetworkSnapshot
import io.github.zzzyyylllty.chotenfun.power.PowerNetworkStatus
import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 回归测试: 能量/资源守恒类缺陷。
 *
 *  - 机器内部缓存越过 energyCapacity (reload 调小容量后 UI/比较器算出 >100%)
 *  - 电网合并时一侧池存量被 retainAll 直接删除 (能量凭空消失)
 */
class EnergyConservationRegressionTest {

    private class MemAccess : MachineAccess {
        val items = HashMap<Int, Pair<String, Int>>()
        override fun itemKey(index: Int): String? = items[index]?.first
        override fun itemAmount(index: Int): Int = items[index]?.second ?: 0
        override fun consume(index: Int, amount: Int): Boolean {
            val cur = items[index] ?: return false
            if (cur.second < amount) return false
            val left = cur.second - amount
            if (left <= 0) items.remove(index) else items[index] = cur.first to left
            return true
        }
        override fun insert(index: Int, key: String, amount: Int): Int {
            var remaining = amount
            val cur = items[index]
            if (cur == null) {
                val put = minOf(64, remaining); items[index] = key to put; remaining -= put
            } else if (MachineSlot.normalizeKey(cur.first) == MachineSlot.normalizeKey(key)) {
                val put = minOf(64 - cur.second, remaining)
                if (put > 0) items[index] = cur.first to cur.second + put
                remaining -= put
            }
            return remaining
        }
        override fun signature(slotIndexes: List<Int>): Long = 0L
    }

    private class Env(var available: Long) : MachineEnvironment {
        override fun drawFromGrid(key: PowerNodeKey, amount: Long): Long {
            val taken = minOf(available, amount)
            available -= taken
            return taken
        }
        override fun isRedstonePowered(key: PowerNodeKey): Boolean? = null
    }

    @BeforeTest
    fun setup() {
        MachineDefinitionRegistry.clear()
        MachineRecipeManager.clear()
    }

    @AfterTest
    fun cleanup() {
        MachineDefinitionRegistry.clear()
        MachineRecipeManager.clear()
    }

    private fun registerMachine(capacity: Long) = MachineDefinitionRegistry.register(
        MachineDefinition(
            id = "m", name = "m",
            energyCapacity = capacity,
            maxDrawPerTick = 10_000L,
            idleDrain = 0L, idleTimeout = 0L,
            slots = listOf(MachineSlot(0, SlotRole.INPUT)),
            ui = MachineUiConfig(rows = 1, layout = listOf("#I#######"), rowOffset = 0),
        )
    )

    /**
     * 定义容量被调小 (reload 改配置) 后, 缓存必须在下一轮被夹回新上限。
     * 不夹紧会让 UI 能量条算出 >100%, 比较器恒满。
     */
    @Test
    fun `stored energy is clamped to capacity after capacity shrinks`() {
        registerMachine(capacity = 100_000L)
        val access = MemAccess()
        val env = Env(1_000_000L)
        val m = MachineInstance(PowerNodeKey("w", 0, 0, 0), "m", access, env)

        // 充满旧上限
        repeat(50) { MachineProcessor.step(m, it.toLong()) }
        assertEquals(100_000L, m.state.storedEnergy, "应先充满旧容量")

        // 模拟 reload: 同 id 重新注册为更小的容量
        registerMachine(capacity = 500L)
        env.available = 1_000_000L
        MachineProcessor.step(m, 100L)

        assertTrue(
            m.state.storedEnergy <= 500L,
            "容量调小后缓存必须被夹紧到新上限, 实际 ${m.state.storedEnergy}"
        )
    }

    /** 电网合并: 两个已充电的池合并后, 能量不得凭空消失。 */
    @Test
    fun `energy is conserved when two charged grids merge`() {
        val grid = PowerGridEnergyManager()
        val a = snapshot("A", stored = 0L, capacity = 1_000L, gen = 1_000L, nodes = setOf(nodeA))
        val b = snapshot("B", stored = 0L, capacity = 1_000L, gen = 1_000L, nodes = setOf(nodeB))

        // 各自充满
        repeat(5) { grid.tick(listOf(a, b)) }
        assertEquals(1_000L, grid.stored("A"))
        assertEquals(1_000L, grid.stored("B"))
        val before = grid.stored("A") + grid.stored("B")

        // 合并: identity 取字典序最小 -> "A", 池 B 会被 retainAll 删除
        val merged = snapshot("A", stored = 0L, capacity = 2_000L, gen = 0L, nodes = setOf(nodeA, nodeB))
        grid.tick(listOf(merged))

        val after = grid.stored("A")
        assertEquals(
            before, after,
            "合并后总能量必须守恒 (不得丢池): 合并前=$before 合并后=$after"
        )
    }

    private val nodeA = io.github.zzzyyylllty.chotenfun.power.PowerNodeKey("w", 0, 0, 0)
    private val nodeB = io.github.zzzyyylllty.chotenfun.power.PowerNodeKey("w", 1, 0, 0)

    private fun snapshot(
        id: String,
        stored: Long,
        capacity: Long,
        gen: Long,
        nodes: Set<io.github.zzzyyylllty.chotenfun.power.PowerNodeKey> = emptySet(),
    ) =
        PowerNetworkSnapshot(
            id = 1L,
            nodes = nodes,
            hubCount = 1,
            status = PowerNetworkStatus.ACTIVE,
            revision = 1L,
            identity = id,
            generationPerTick = gen,
            capacitorCapacity = capacity,
        )
}

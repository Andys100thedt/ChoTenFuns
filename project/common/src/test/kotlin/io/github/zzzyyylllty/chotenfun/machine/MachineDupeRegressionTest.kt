package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 复现/回归测试: 产物滞留 (pendingOutput / pendingByproduct) 的入槽与重复产出。
 *
 * 这些用例针对"刷物品"类缺陷: 完工产物在槽位放不下时滞留, 若入槽/覆盖逻辑
 * 有误, 同一份产物可能被重复计入 (复制) 或凭空消失 (丢失)。
 */
class MachineDupeRegressionTest {

    /** 内存库存: 单格堆叠上限可配置 (模拟低堆叠物品)。 */
    private class MemAccess(private val maxStack: Int = 64) : MachineAccess {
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
                val put = minOf(maxStack, remaining)
                items[index] = key to put
                remaining -= put
            } else if (MachineSlot.normalizeKey(cur.first) == MachineSlot.normalizeKey(key)) {
                val put = minOf(maxStack - cur.second, remaining)
                if (put > 0) items[index] = cur.first to cur.second + put
                remaining -= put
            }
            return remaining
        }

        override fun maxStackOf(key: String): Int = maxStack

        override fun signature(slotIndexes: List<Int>): Long {
            var hash = 7L
            for (i in slotIndexes) {
                hash = hash * 31 + (items[i]?.first?.hashCode() ?: 0)
                hash = hash * 31 + (items[i]?.second ?: 0)
            }
            return hash
        }
    }

    private class NoEnv : MachineEnvironment {
        override fun drawFromGrid(key: PowerNodeKey, amount: Long): Long = 0L
        override fun isRedstonePowered(key: PowerNodeKey): Boolean? = null
    }

    @BeforeTest
    fun setup() {
        MachineRecipeManager.clear()
        MachineDefinitionRegistry.clear()
    }

    @AfterTest
    fun cleanup() {
        MachineRecipeManager.clear()
        MachineDefinitionRegistry.clear()
        MachineProcessor.autoOutputHook = null
    }

    private fun registerMachine(outputSlots: List<Int>, inputSlots: List<Int> = listOf(0)) {
        MachineDefinitionRegistry.register(
            MachineDefinition(
                id = "press",
                name = "冲压机",
                energyCapacity = 1000L,
                maxDrawPerTick = 100L,
                idleDrain = 0L,
                idleTimeout = 0L,
                slots = buildList {
                    inputSlots.forEach { add(MachineSlot(it, SlotRole.INPUT)) }
                    outputSlots.forEach { add(MachineSlot(it, SlotRole.OUTPUT)) }
                },
                ui = MachineUiConfig(rows = 1, layout = listOf("IO"), rowOffset = 0),
            )
        )
    }

    private fun registerRecipe(outputAmount: Int = 1, duration: Long = 2L) {
        MachineRecipeManager.register(
            MachineRecipe(
                id = "make",
                machineType = "press",
                inputs = listOf(RecipeItem("material:iron_ingot", 1)),
                output = "material:iron_plate",
                outputAmount = outputAmount,
                durationTicks = duration,
                energyCost = 0L,
            )
        )
    }

    private fun machine(access: MemAccess) =
        MachineInstance(PowerNodeKey("w", 1, 2, 3), "press", access, NoEnv())

    /**
     * 产出总量守恒: 不论槽位多满、产出多少件, 库存 + 滞留 的总数必须等于
     * 已消耗原料对应的产出总量。任何"多出来"的数量都是刷物品。
     */
    @Test
    fun `output total is conserved across full output slot`() {
        registerMachine(outputSlots = listOf(1))
        registerRecipe(outputAmount = 3, duration = 1L)
        val access = MemAccess()
        access.items[0] = "material:iron_ingot" to 5
        val m = machine(access)

        // 先开工, 途中只留 2 格空间 -> 完工时 3 件产物只能放下 2 件, 滞留 1 件
        MachineProcessor.step(m, 0)
        access.items[1] = "material:stone" to 62
        repeat(6) { tick -> MachineProcessor.step(m, (tick + 1).toLong()) }

        val inSlot = access.items[1]?.takeIf { it.first == "material:iron_plate" }?.second ?: 0
        val pending = m.state.pendingOutput?.amount ?: 0
        val consumed = 5 - (access.items[0]?.second ?: 0)
        val produced = consumed * 3
        assertEquals(
            produced, inSlot + pending,
            "产物必须守恒 (不能刷物品也不能丢): 产出=$produced 槽内=$inSlot 滞留=$pending"
        )
        assertTrue(inSlot <= 2, "输出槽只应放下 2 件, 实际 $inSlot")
    }

    /**
     * 滞留产物在槽位腾空后必须只入槽一次, 不能因为多次 deliver 而被重复计入。
     *
     * 注意: 机器有"产物预检"(hasRoom), 槽一开始就满时不会开工。因此这里先让
     * 任务开工, 再在加工途中把输出槽塞满, 制造真实的"完工时放不下"场景。
     */
    @Test
    fun `pending output is not duplicated when delivered twice`() {
        registerMachine(outputSlots = listOf(1))
        registerRecipe(outputAmount = 1, duration = 3L)
        val access = MemAccess()
        access.items[0] = "material:iron_ingot" to 1
        val m = machine(access)

        val started = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.RUNNING, started.current, "槽位有空时应能开工")
        // 加工途中把输出槽占满 (模拟玩家/物流在此期间塞满输出槽)
        access.items[1] = "material:stone" to 64
        repeat(3) { tick -> MachineProcessor.step(m, (tick + 1).toLong()) }
        assertEquals(1, m.state.pendingOutput?.amount, "完工时槽满, 应滞留 1 件")

        // 连续推进多轮: 槽仍满, 滞留不应增长, 也不应消失
        repeat(20) { tick -> MachineProcessor.step(m, (tick + 10).toLong()) }
        assertEquals(1, m.state.pendingOutput?.amount, "槽满期间滞留数量必须稳定, 实际 ${m.state.pendingOutput?.amount}")
        assertEquals("material:stone" to 64, access.items[1], "输出槽不应被覆盖")

        // 腾空输出槽 -> 滞留产物应恰好入槽一次 (总量守恒, 不复制)
        access.items.remove(1)
        repeat(3) { tick -> MachineProcessor.step(m, (tick + 100).toLong()) }
        assertEquals(null, m.state.pendingOutput, "腾空后滞留应清空")
        assertEquals(
            "material:iron_plate" to 1, access.items[1],
            "滞留产物入槽且只入一次, 实际 ${access.items[1]}"
        )
    }

    /**
     * 自动输出钩子: 滞留产物被送出后, 不得同时留在 pendingOutput 中 (否则复制)。
     */
    @Test
    fun `auto output hook removes delivered amount from pending`() {
        registerMachine(outputSlots = listOf(1))
        registerRecipe(outputAmount = 4, duration = 3L)
        val access = MemAccess()
        access.items[0] = "material:iron_ingot" to 1
        val m = machine(access)
        m.state.autoOutput = true

        var sent = 0
        MachineProcessor.autoOutputHook = { _, item ->
            sent += item.amount
            null // 全部送出
        }

        // 先开工, 途中占满输出槽, 使 4 件产物在完工时全部滞留
        MachineProcessor.step(m, 0)
        access.items[1] = "material:stone" to 64
        repeat(4) { tick -> MachineProcessor.step(m, (tick + 1).toLong()) }
        assertEquals(4, sent, "自动输出应送出全部 4 件")
        assertEquals(null, m.state.pendingOutput, "已送出的产物不得继续滞留在机器内 (否则刷物品)")

        // 后续 tick 不应重复送出同一份产物
        repeat(10) { tick -> MachineProcessor.step(m, (tick + 10).toLong()) }
        assertEquals(4, sent, "同一份产物不得被重复送出, 实际共送出 $sent")
    }

    /**
     * 副产物与成品共用输出槽时, 总量必须守恒 (不得互相覆盖导致丢失/复制)。
     */
    @Test
    fun `byproduct and output totals are conserved when sharing slots`() {
        MachineRecipeManager.register(
            MachineRecipe(
                id = "make2",
                machineType = "press",
                inputs = listOf(RecipeItem("material:iron_ingot", 1)),
                output = "material:iron_plate",
                outputAmount = 1,
                byproduct = "material:slag",
                byproductAmount = 1,
                durationTicks = 1L,
                energyCost = 0L,
            )
        )
        registerMachine(outputSlots = listOf(1))
        val access = MemAccess()
        access.items[0] = "material:iron_ingot" to 3
        val m = machine(access)

        repeat(30) { tick -> MachineProcessor.step(m, tick.toLong()) }

        val slotKey = access.items[1]?.first
        val slotAmt = access.items[1]?.second ?: 0
        val pendingOut = m.state.pendingOutput?.amount ?: 0
        val pendingBy = m.state.pendingByproduct?.amount ?: 0
        val consumed = 3 - (access.items[0]?.second ?: 0)
        val totalProduced = consumed * 2 // 每份原料产出成品 1 + 副产物 1

        assertEquals(
            totalProduced, slotAmt + pendingOut + pendingBy,
            "成品+副产物总量必须守恒: 产出=$totalProduced 槽内($slotKey)=$slotAmt 滞留成品=$pendingOut 滞留副产=$pendingBy"
        )
    }
}

package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 进程系统状态机测试 (内存 access/environment, 不触 Bukkit)。
 */
class MachineProcessorTest {

    /** 内存库存表 (open 供 maxStackOf 覆盖测试) */
    private open class FakeAccess : MachineAccess {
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
                val put = minOf(64, remaining)
                items[index] = key to put
                remaining -= put
            } else if (MachineSlot.normalizeKey(cur.first) == MachineSlot.normalizeKey(key)) {
                val room = 64 - cur.second
                val put = minOf(room, remaining)
                items[index] = cur.first to cur.second + put
                remaining -= put
            }
            return remaining
        }

        override fun signature(slotIndexes: List<Int>): Long {
            var hash = 7L
            for (i in slotIndexes) {
                hash = hash * 31 + (items[i]?.first?.hashCode() ?: 0)
                hash = hash * 31 + (items[i]?.second ?: 0)
            }
            return hash
        }
    }

    private class FakeEnv : MachineEnvironment {
        var gridAvailable: Long = 0L
        var redstone: Boolean? = null
        var drawnTotal: Long = 0L
        var depositedTotal: Long = 0L
        /** 电网容量上限 (null = 无限); 用于验证注入被容量夹紧。 */
        var gridRoom: Long? = null
        /** 太阳能照系数; null = 环境不支持 (太阳 handler 应当 BLOCKED)。 */
        var solar: Double? = null

        override fun drawFromGrid(key: PowerNodeKey, amount: Long): Long {
            val taken = minOf(gridAvailable, amount)
            gridAvailable -= taken
            drawnTotal += taken
            return taken
        }

        override fun isRedstonePowered(key: PowerNodeKey): Boolean? = redstone

        override fun generateToGrid(key: PowerNodeKey, amount: Long): Long {
            if (amount <= 0L) return 0L
            val room = gridRoom
            val added = if (room == null) amount else minOf(room, amount)
            if (added <= 0L) return 0L
            gridRoom = room?.minus(added)
            gridAvailable += added
            depositedTotal += added
            return added
        }

        override fun solarFactor(key: PowerNodeKey): Double? = solar
    }

    private val registry = MachineDefinitionRegistry

    @BeforeTest
    fun setup() {
        MachineRecipeManager.clear()
        registry.clear()
    }

    @AfterTest
    fun cleanup() {
        MachineRecipeManager.clear()
        registry.clear()
    }

    private fun registerFurnace(idleTimeout: Long = 0L): MachineDefinition {
        val def = MachineDefinition(
            id = "furnace",
            name = "电炉",
            energyCapacity = 1000L,
            maxDrawPerTick = 10L,
            idleDrain = 1L,
            idleTimeout = idleTimeout,
            slots = listOf(
                MachineSlot(0, SlotRole.INPUT),
                MachineSlot(1, SlotRole.OUTPUT),
            ),
            ui = MachineUiConfig(rows = 1, layout = listOf("IO"), rowOffset = 0),
        )
        registry.register(def)
        return def
    }

    private fun registerRecipe(energyPerTick: Long = 1L, duration: Long = 10L) {
        MachineRecipeManager.register(
            MachineRecipe(
                id = "smelt", machineType = "furnace",
                inputs = listOf(RecipeItem("material:iron_ore", 1)),
                output = "material:iron_ingot",
                durationTicks = duration,
                energyCost = energyPerTick * duration,
            )
        )
    }

    private fun machine(access: FakeAccess, env: FakeEnv): MachineInstance =
        MachineInstance(PowerNodeKey("w", 0, 0, 0), "furnace", access, env)

    @Test
    fun `empty machine with grid power goes idle`() {
        registerFurnace()
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 100L
        val m = machine(access, env)
        val r1 = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.IDLE, r1.current)
        // 输入槽有料但无匹配配方 -> 缺输入
        access.items[0] = "material:unknown_junk" to 1
        m.state.idleTicks = 0
        val r2 = MachineProcessor.step(m, 1)
        assertEquals(MachineStatus.NO_INPUT, r2.current)
    }

    @Test
    fun `idle drain unpaid reports no power`() {
        registerFurnace()
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 0L
        val m = machine(access, env)
        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.NO_POWER, r.current)
    }

    /**
     * 回归: max-draw = 0 时旧实现会跳过"补电"分支却照样扣 idleDrain,
     * 导致 storedEnergy 无下限地负增长。现在必须夹在 0 且报缺电。
     */
    @Test
    fun `idle drain never drives stored energy negative`() {
        val def = MachineDefinition(
            id = "furnace",
            name = "电炉",
            energyCapacity = 1000L,
            maxDrawPerTick = 0L,
            idleDrain = 5L,
            idleTimeout = 0L,
            slots = listOf(
                MachineSlot(0, SlotRole.INPUT),
                MachineSlot(1, SlotRole.OUTPUT),
            ),
            ui = MachineUiConfig(rows = 1, layout = listOf("IO"), rowOffset = 0),
        )
        registry.register(def)
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 1000L
        val m = machine(access, env)
        // 打满缓存也无法抽取 (max-draw = 0), 连续多 tick 不应把能量扣成负数
        m.state.storedEnergy = 0L
        repeat(10) { MachineProcessor.step(m, it.toLong()) }
        assertEquals(0L, m.state.storedEnergy, "storedEnergy must never go negative")
        assertEquals(MachineStatus.NO_POWER, m.state.status)
    }

    /** 回归: 缓存充足时必须正常扣除待机消耗。 */
    @Test
    fun `idle drain consumes cache when sufficient`() {
        registerFurnace()
        val access = FakeAccess()
        val env = FakeEnv()
        val m = machine(access, env)
        m.state.storedEnergy = 10L
        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.IDLE, r.current)
        assertEquals(9L, m.state.storedEnergy, "one idleDrain (1) should be consumed")
    }

    @Test
    fun `job starts consumes input and completes to output`() {
        registerFurnace()
        registerRecipe(energyPerTick = 2L, duration = 5L)
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        env.gridAvailable = 20L
        val m = machine(access, env)
        // T0: 缓存快充 10 + 开工
        val start = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.RUNNING, start.current)
        assertTrue(start.jobStarted)
        assertEquals(0, access.itemAmount(0)) // 原料已扣
        assertEquals(10L, m.state.storedEnergy) // 快充 10 (受 max-draw)
        assertNotNull(m.state.job)
        // T1-T5: 推进到完工 (每 tick 消耗 2)
        repeat(5) { MachineProcessor.step(m, it + 1L) }
        assertNull(m.state.job)
        assertEquals("material:iron_ingot", m.state.pendingOutput?.key)
        // T6: 待输出入槽
        MachineProcessor.step(m, 6)
        assertEquals(1, access.itemAmount(1))
        assertNull(m.state.pendingOutput)
    }

    @Test
    fun `no power pauses job with progress kept`() {
        registerFurnace()
        registerRecipe(energyPerTick = 5L, duration = 10L)
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        env.gridAvailable = 5L // 快充只能拿到 5 (正好 1 tick)
        val m = machine(access, env)
        MachineProcessor.step(m, 0)
        assertEquals(5L, m.state.storedEnergy)
        MachineProcessor.step(m, 1) // 消耗 5 -> 0, 进度 1
        assertEquals(1L, m.state.job?.progress)
        // 电网已空 -> NO_POWER
        val blocked = MachineProcessor.step(m, 2)
        assertEquals(MachineStatus.NO_POWER, blocked.current)
        assertEquals(1L, m.state.job?.progress) // 进度保留
    }

    @Test
    fun `output full blocks new jobs and delivers when freed`() {
        registerFurnace()
        registerRecipe(energyPerTick = 0L, duration = 2L)
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 3
        access.items[1] = "material:iron_ingot" to 64
        val env = FakeEnv()
        val m = machine(access, env)
        // 输出满 -> 无法开工
        val blocked = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.OUTPUT_FULL, blocked.current)
        assertNull(m.state.job)
        // 腾出空间 -> 正常开工
        access.items[1] = "material:iron_ingot" to 63
        val ok = MachineProcessor.step(m, 1)
        assertEquals(MachineStatus.RUNNING, ok.current)
        assertNotNull(m.state.job)
    }

    @Test
    fun `pause freezes machine`() {
        registerFurnace()
        registerRecipe()
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        env.gridAvailable = 100L
        val m = machine(access, env)
        m.state.paused = true
        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.IDLE, r.current)
        assertNull(m.state.job) // 不会开工
    }

    @Test
    fun `redstone mode blocks when signal mismatched`() {
        registerFurnace()
        registerRecipe()
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        env.redstone = false
        val m = machine(access, env)
        m.state.redstoneMode = RedstoneMode.ON
        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.BLOCKED, r.current)
        assertNull(m.state.job)
    }

    @Test
    fun `idle timeout shuts machine down and wake revives`() {
        registerFurnace(idleTimeout = 3L)
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 100L
        val m = machine(access, env)
        repeat(3) { MachineProcessor.step(m, it.toLong()) }
        assertTrue(m.state.off)
        // 休眠中跳过全部逻辑 (状态不变)
        val asleep = MachineProcessor.step(m, 10)
        assertEquals(MachineStatus.IDLE, asleep.current)
        assertEquals(asleep.previous, asleep.current)
        // 唤醒后重新计数
        MachineProcessor.wake(m)
        assertFalse(m.state.off)
        assertEquals(0L, m.state.idleTicks)
    }

    @Test
    fun `missing definition errors without losing items`() {
        registerFurnace()
        registerRecipe()
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        val m = machine(access, env)
        registry.clear() // 定义被删
        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.ERROR, r.current)
        assertEquals(1, access.itemAmount(0)) // 物品保留
    }

    @Test
    fun `idle drain pulls from grid when buffer empty`() {
        registerFurnace() // idle-drain = 1, max-draw = 10
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 100L
        val m = machine(access, env)
        MachineProcessor.step(m, 0)
        // 快充吃满本 tick 预算 10 -> 缓冲 10 -> 待机消耗从缓冲扣 1 -> 剩 9
        assertEquals(9L, m.state.storedEnergy)
        assertEquals(10L, env.drawnTotal)
    }

    @Test
    fun `max draw budget is shared across charge job and idle`() {
        registerFurnace() // capacity 1000, max-draw 10, idle-drain 1
        val access = FakeAccess()
        registerRecipe(energyPerTick = 6L, duration = 5L)
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        env.gridAvailable = 100L
        val m = machine(access, env)
        MachineProcessor.step(m, 0)
        // 开工 tick: 预算 10 全部进快充 (能耗从下一 tick 开始扣)
        assertEquals(10L, env.drawnTotal)
        assertEquals(10L, m.state.storedEnergy)
        assertNotNull(m.state.job)
        MachineProcessor.step(m, 1)
        // 下一 tick: 预算 10 快充 +10; 任务扣 6 -> 缓冲 14, 总抽取 20 (不超抽)
        assertEquals(20L, env.drawnTotal)
        assertEquals(14L, m.state.storedEnergy)
    }

    @Test
    fun `no power when grid empty and drain unpaid`() {
        registerFurnace() // idle-drain = 1
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 0L
        val m = machine(access, env)
        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.NO_POWER, r.current)
    }

    @Test
    fun `missing definition keeps job frozen until restored`() {
        registerFurnace()
        registerRecipe(energyPerTick = 0L, duration = 3L)
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        val m = machine(access, env)
        MachineProcessor.step(m, 0) // 开工 (进度 0, 能耗从下一 tick 起扣)
        assertEquals(0L, m.state.job?.progress)
        registry.clear()
        val err = MachineProcessor.step(m, 1)
        assertEquals(MachineStatus.ERROR, err.current)
        // 任务冻结保留 (定义恢复后可继续), 不丢进度/产物承诺
        assertNotNull(m.state.job)
        assertEquals(0L, m.state.job?.progress)
        // 原料在开工时已扣 (0), 产出由 recipeOutput 快照保证
        assertEquals(0, access.itemAmount(0))
        // 定义恢复 -> 任务继续完成并产出
        registerFurnace()
        MachineProcessor.step(m, 2) // 进度 1
        MachineProcessor.step(m, 3) // 进度 2
        MachineProcessor.step(m, 4) // 进度 3 = 完工
        assertNull(m.state.job)
        assertEquals("material:iron_ingot", m.state.pendingOutput?.key)
    }

    @Test
    fun `codec persists job output snapshot round trip`() {
        registerFurnace()
        registerRecipe(energyPerTick = 0L, duration = 2L)
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val m = machine(access, FakeEnv())
        MachineProcessor.step(m, 0) // 开工 -> recipeOutput 记录
        val data = MachineCodec.serialize(m.state)
        val restored = MachineState()
        MachineCodec.deserialize(data, restored)
        assertEquals("material:iron_ingot", restored.recipeOutput?.key)
        assertEquals(1, restored.recipeOutput?.amount)
        // 模拟旧存档 (无快照): 完工时按配方回查兜底
        val legacy = MachineState()
        MachineCodec.deserialize(
            data.filterKeys { it != "job" } + ("job" to mapOf(
                "recipe" to "smelt", "progress" to 1L, "total" to 2L, "per-tick" to 0L
            )),
            legacy
        )
        assertNull(legacy.recipeOutput)
        val legacyAccess = FakeAccess()
        val legacyMachine = MachineInstance(PowerNodeKey("w", 1, 0, 0), "furnace", legacyAccess, FakeEnv())
        legacyMachine.state.job = legacy.job
        MachineProcessor.step(legacyMachine, 9) // 完工 tick -> 回查配方产出
        assertEquals("material:iron_ingot", legacyMachine.state.pendingOutput?.key)
    }

    @Test
    fun `hasRoom respects maxStackOf override`() {
        registerFurnace()
        val access = object : FakeAccess() {
            override fun maxStackOf(key: String): Int = 16
        }
        access.items[1] = "material:pearl" to 10
        val m = machine(access, FakeEnv())
        // 单格上限 16: 已有 10 -> 余 6
        assertTrue(MachineProcessor.hasRoom(m, m.slotMap.byRole(SlotRole.OUTPUT), "material:pearl", 6))
        assertFalse(MachineProcessor.hasRoom(m, m.slotMap.byRole(SlotRole.OUTPUT), "material:pearl", 7))
    }

    @Test
    fun `consume and room helpers across slots`() {
        registerFurnace()
        val access = FakeAccess()
        access.items[0] = "material:x" to 40
        access.items[1] = "material:x" to 30
        val m = machine(access, FakeEnv())
        val allSlots = m.slotMap.byRole(SlotRole.INPUT) + m.slotMap.byRole(SlotRole.OUTPUT)
        assertTrue(MachineProcessor.consumeFromSlots(m, allSlots, "material:x", 50))
        // 槽 0 被扣空移除, 槽 1 剩 20
        assertEquals(0, access.itemAmount(0))
        assertEquals(20, access.itemAmount(1))
        assertFalse(MachineProcessor.consumeFromSlots(m, allSlots, "material:x", 30))
        // room: 输出槽 60/64 -> 余 4
        access.items[1] = "material:x" to 60
        assertTrue(MachineProcessor.hasRoom(m, m.slotMap.byRole(SlotRole.OUTPUT), "material:x", 4))
        assertFalse(MachineProcessor.hasRoom(m, m.slotMap.byRole(SlotRole.OUTPUT), "material:x", 5))
    }

    @Test
    fun `insertIntoSlots returns leftover across full slots`() {
        registerFurnace()
        val access = FakeAccess()
        access.items[1] = "material:x" to 60
        val m = machine(access, FakeEnv())
        val leftover = MachineProcessor.insertIntoSlots(
            m, m.slotMap.byRole(SlotRole.OUTPUT), PendingItem("material:x", 10)
        )
        assertEquals(6, leftover)
        assertEquals(64, access.itemAmount(1))
    }

    // ------------------------------------------------------------------
    // 发电机 / 太阳能 (plan/电力机器.md)
    // ------------------------------------------------------------------

    /** 注册一台"标准发电机": 燃料槽 0, 输出槽 1, 副产物槽 2。 */
    private fun registerGenerator(
        id: String = "generator",
        type: MachineType = MachineType.FUEL,
        generation: Long = 5L,
        fuels: List<MachineFuel> = listOf(MachineFuel("material:coal", burnTicks = 4L)),
    ): MachineDefinition {
        val def = MachineDefinition(
            id = id,
            name = "发电机",
            type = type,
            generationPerTick = generation,
            fuels = fuels,
            energyCapacity = 1000L,
            slots = listOf(
                MachineSlot(0, SlotRole.FUEL),
                MachineSlot(1, SlotRole.OUTPUT),
                MachineSlot(2, SlotRole.BYPRODUCT),
            ),
            ui = MachineUiConfig(rows = 1, layout = listOf("FOP"), rowOffset = 0),
        )
        registry.register(def)
        return def
    }

    private fun generatorMachine(access: FakeAccess, env: FakeEnv, id: String = "generator") =
        MachineInstance(PowerNodeKey("w", 0, 0, 0), id, access, env)

    @Test
    fun `generator ignites fuel and injects generation into the grid`() {
        registerGenerator()
        val access = FakeAccess()
        access.items[0] = "material:coal" to 2
        val env = FakeEnv()
        val m = generatorMachine(access, env)

        // 第一 tick: 点火 (消耗 1 个燃料), 尚未发电
        val r1 = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.RUNNING, r1.current)
        assertEquals(1, access.itemAmount(0))
        assertNotNull(m.state.burn)
        assertEquals(4L, m.state.burn!!.remainingTicks)

        // 后续 tick: 每 tick 注入 5 点
        val r2 = MachineProcessor.step(m, 1)
        assertEquals(MachineStatus.RUNNING, r2.current)
        assertEquals(5L, r2.gridGained)
        assertEquals(5L, env.depositedTotal)

        val r3 = MachineProcessor.step(m, 2)
        assertEquals(10L, env.depositedTotal)
        assertEquals(5L, r3.gridGained)
    }

    @Test
    fun `generator emits output and byproduct when fuel burns out`() {
        registerGenerator(
            fuels = listOf(
                MachineFuel(
                    "material:coal", burnTicks = 2L, generationPerTick = 3L,
                    output = "material:ash", outputAmount = 1,
                    byproduct = "material:sulfur", byproductAmount = 2,
                )
            )
        )
        val access = FakeAccess()
        access.items[0] = "material:coal" to 1
        val env = FakeEnv()
        val m = generatorMachine(access, env)

        MachineProcessor.step(m, 0)              // 点火
        assertEquals(3L, MachineProcessor.step(m, 1).gridGained)   // 第 1 tick 燃烧
        val last = MachineProcessor.step(m, 2)   // 第 2 tick 燃烧 -> 燃尽
        assertEquals(3L, last.gridGained)
        assertNull(m.state.burn)

        // 燃尽产出先进入待输出, 下一个 tick 落槽
        MachineProcessor.step(m, 3)
        assertEquals("material:ash", access.itemKey(1))
        assertEquals(1, access.itemAmount(1))
        assertEquals("material:sulfur", access.itemKey(2))
        assertEquals(2, access.itemAmount(2))
    }

    @Test
    fun `generator without fuel goes idle and with unusable fuel reports no input`() {
        registerGenerator(fuels = listOf(MachineFuel("material:coal", burnTicks = 4L)))
        val access = FakeAccess()
        val env = FakeEnv()
        val m = generatorMachine(access, env)

        // 燃料槽空 -> IDLE, 不发电
        assertEquals(MachineStatus.IDLE, MachineProcessor.step(m, 0).current)
        assertEquals(0L, env.depositedTotal)

        // 槽里有东西但不是燃料 -> NO_INPUT
        access.items[0] = "material:dirt" to 3
        m.state.idleTicks = 0
        assertEquals(MachineStatus.NO_INPUT, MachineProcessor.step(m, 1).current)
        assertEquals(0L, env.depositedTotal)
    }

    @Test
    fun `generator without a fuel slot is blocked`() {
        val def = MachineDefinition(
            id = "generator", name = "发电机",
            type = MachineType.FUEL, generationPerTick = 5L,
            fuels = listOf(MachineFuel("material:coal", burnTicks = 4L)),
            slots = listOf(MachineSlot(1, SlotRole.OUTPUT)),
            ui = MachineUiConfig(rows = 1, layout = listOf("O##"), rowOffset = 0),
        )
        registry.register(def)
        val m = generatorMachine(FakeAccess(), FakeEnv())
        assertEquals(MachineStatus.BLOCKED, MachineProcessor.step(m, 0).current)
    }

    @Test
    fun `variable fuel generator uses per fuel generation over the default`() {
        registerGenerator(
            type = MachineType.DYNAMIC_FUEL,
            generation = 5L,
            fuels = listOf(
                MachineFuel("material:coal", burnTicks = 2L, generationPerTick = 20L),
                MachineFuel("material:lava_bucket", burnTicks = 4L, generationPerTick = 50L),
            ),
        )
        val access = FakeAccess()
        access.items[0] = "material:coal" to 1
        val env = FakeEnv()
        val m = generatorMachine(access, env)

        MachineProcessor.step(m, 0)  // 点火
        assertEquals(20L, MachineProcessor.step(m, 1).gridGained)
    }

    @Test
    fun `generator injection is clamped by grid capacity`() {
        registerGenerator(fuels = listOf(MachineFuel("material:coal", burnTicks = 4L)))
        val access = FakeAccess()
        access.items[0] = "material:coal" to 1
        val env = FakeEnv()
        env.gridRoom = 3L   // 电网只剩 3 的空间, 但本 tick 想注入 5
        val m = generatorMachine(access, env)

        MachineProcessor.step(m, 0)
        // 机器侧报告的是"本 tick 发电量"(燃烧速率), 与电网是否吃得下无关;
        // 实际入池量由电网按容量夹紧 (FakeEnv 模拟: 只收 3)。
        val r = MachineProcessor.step(m, 1)
        assertEquals(5L, r.gridGained, "machine reports its nominal generation rate")
        assertEquals(3L, env.depositedTotal, "the grid clamps what it actually accepts")
    }

    @Test
    fun `solar generator scales output by solar factor and world config`() {
        val def = MachineDefinition(
            id = "solar", name = "太阳能发电机",
            type = MachineType.SOLAR,
            generationPerTick = 10L,
            solar = SolarConfig(base = 10L, nightFactor = 0.0, worldFactors = mapOf("w" to 2.0)),
            energyCapacity = 1000L,
            slots = listOf(MachineSlot(1, SlotRole.OUTPUT)),
            ui = MachineUiConfig(rows = 1, layout = listOf("O##"), rowOffset = 0),
        )
        registry.register(def)
        val env = FakeEnv()
        val m = MachineInstance(PowerNodeKey("w", 0, 0, 0), "solar", FakeAccess(), env)

        // 正午: 系数 1.0, 世界倍率 2.0 -> 10 * 2.0 * 1.0 = 20
        env.solar = 1.0
        val r = MachineProcessor.step(m, 0)
        assertEquals(20L, r.gridGained)
        assertEquals(20L, env.depositedTotal)

        // 半日照: 系数 0.5 -> 10 * 2.0 * 0.5 = 10
        env.solar = 0.5
        assertEquals(10L, MachineProcessor.step(m, 1).gridGained)
    }

    @Test
    fun `solar generator without sunlight generates nothing and reports blocked`() {
        val def = MachineDefinition(
            id = "solar", name = "太阳能发电机",
            type = MachineType.SOLAR,
            generationPerTick = 10L,
            solar = SolarConfig(base = 10L),
            slots = listOf(MachineSlot(1, SlotRole.OUTPUT)),
            ui = MachineUiConfig(rows = 1, layout = listOf("O##"), rowOffset = 0),
        )
        registry.register(def)
        val env = FakeEnv()
        env.solar = 0.0
        val m = MachineInstance(PowerNodeKey("w", 0, 0, 0), "solar", FakeAccess(), env)

        val r = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.BLOCKED, r.current)
        assertEquals(0L, env.depositedTotal)
    }

    @Test
    fun `solar generator is a generator but never consumes grid power`() {
        val def = MachineDefinition(
            id = "solar", name = "太阳能发电机",
            type = MachineType.SOLAR,
            generationPerTick = 10L,
            solar = SolarConfig(base = 10L),
            energyCapacity = 500L,
            slots = listOf(MachineSlot(1, SlotRole.OUTPUT)),
            ui = MachineUiConfig(rows = 1, layout = listOf("O##"), rowOffset = 0),
        )
        registry.register(def)
        val env = FakeEnv()
        env.solar = 1.0
        env.gridAvailable = 1000L
        val m = MachineInstance(PowerNodeKey("w", 0, 0, 0), "solar", FakeAccess(), env)

        MachineProcessor.step(m, 0)
        // 发电机不从电网抽电 (defaultMaxDrawPerTick = 0)
        assertEquals(0L, env.drawnTotal)
        assertEquals(0L, m.state.storedEnergy)
    }

    @Test
    fun `material generator runs a recipe with no inputs`() {
        val def = MachineDefinition(
            id = "material", name = "材料生成器",
            type = MachineType.MATERIAL_GENERATOR,
            energyCapacity = 1000L,
            maxDrawPerTick = 20L,
            slots = listOf(
                MachineSlot(0, SlotRole.INPUT),
                MachineSlot(1, SlotRole.OUTPUT),
            ),
            ui = MachineUiConfig(rows = 1, layout = listOf("IO"), rowOffset = 0),
        )
        registry.register(def)
        MachineRecipeManager.register(
            MachineRecipe(
                id = "grow", machineType = "material",
                inputs = emptyList(),
                output = "material:stone",
                durationTicks = 2L,
                energyCost = 2L,
            )
        )
        val access = FakeAccess()
        val env = FakeEnv()
        env.gridAvailable = 1000L
        val m = MachineInstance(PowerNodeKey("w", 0, 0, 0), "material", access, env)

        // 无输入也应当能匹配到配方并开工 (recipeOptional)
        val r1 = MachineProcessor.step(m, 0)
        assertEquals(MachineStatus.RUNNING, r1.current)
        assertNotNull(m.state.job)

        MachineProcessor.step(m, 1)
        MachineProcessor.step(m, 2)   // 完工 -> 待输出
        MachineProcessor.step(m, 3)   // 落槽
        assertEquals("material:stone", access.itemKey(1))
    }

    @Test
    fun `standard machine is unaffected by the type refactor`() {
        registerFurnace()
        registerRecipe(energyPerTick = 1L, duration = 3L)
        val access = FakeAccess()
        access.items[0] = "material:iron_ore" to 1
        val env = FakeEnv()
        env.gridAvailable = 1000L
        val m = machine(access, env)

        assertEquals(MachineStatus.RUNNING, MachineProcessor.step(m, 0).current)
        assertEquals(0, access.itemAmount(0))   // 原料已扣
        MachineProcessor.step(m, 1)
        MachineProcessor.step(m, 2)
        val done = MachineProcessor.step(m, 3)
        assertTrue(done.jobCompleted)
        MachineProcessor.step(m, 4)
        assertEquals("material:iron_ingot", access.itemKey(1))
    }

    // ------------------------------------------------------------------
    // 燃料表 (MachineFuel.parse 走原生 Map)
    //
    // 注意: 不在这里构造 taboolib 的 Configuration —— 它的 nightconfig
    // 实现是 shades 进插件包的 (build.gradle.kts 里是 `taboo` 依赖),
    // 测试运行时 classpath 上没有, 会 NoClassDefFoundError。
    // 直接喂 Map 覆盖同一套解析逻辑。
    // ------------------------------------------------------------------

    @Test
    fun `fuel table parses burn ticks generation and outputs`() {
        val coal = MachineFuel.parse(mapOf("item" to "material:coal", "burn-ticks" to 160))
        assertNotNull(coal)
        assertEquals("material:coal", coal.normalized)
        assertEquals(160L, coal.burnTicks)
        // 没写 generation -> -1 表示"用定义默认值"
        assertEquals(-1L, coal.generationPerTick)
        assertEquals(20L, coal.generationOr(20L))
        assertNull(coal.output)
        assertNull(coal.byproduct)

        // 简化写法: `物品: 时长` 解析成 {item, burn}
        val shorthand = MachineFuel.parse(mapOf("item" to "material:coal", "burn" to 80))
        assertNotNull(shorthand)
        assertEquals(80L, shorthand.burnTicks)

        // 没有物品 key 或没有燃烧时长 -> 解析失败
        assertNull(MachineFuel.parse(mapOf("burn-ticks" to 160)), "no item key")
        assertNull(MachineFuel.parse(mapOf("item" to "material:coal", "burn-ticks" to 0)), "zero burn")

        val blaze = MachineFuel.parse(
            mapOf(
                "item" to "material:blaze_rod",
                "burn-ticks" to 240,
                "generation" to 40,
                "byproduct" to "material:blaze_powder",
                "byproduct-amount" to 2,
            )
        )
        assertNotNull(blaze)
        assertEquals(240L, blaze.burnTicks)
        assertEquals(40L, blaze.generationPerTick)
        assertEquals(40L, blaze.generationOr(20L), "per-fuel generation wins over the default")
        assertEquals("material:blaze_powder", blaze.byproduct)
        assertEquals(2, blaze.byproductAmount)

        val lava = MachineFuel.parse(mapOf("item" to "material:lava_bucket", "burn-ticks" to 2000, "output" to "material:bucket"))
        assertNotNull(lava)
        assertEquals("material:bucket", lava.output)
        assertEquals(1, lava.outputAmount)
        assertEquals("material:lava_bucket", lava.normalized)
    }

    @Test
    fun `solar config resolves per world factors with fallback`() {
        val solar = SolarConfig(
            base = 8L,
            nightFactor = 0.0,
            worldFactors = mapOf(
                "world" to 1.0,
                "world_the_end" to 0.5,
                "world_nether" to 0.0,
            ),
        )
        assertEquals(8L, solar.baseFor("world", 0L))
        assertEquals(1.0, solar.worldFactor("world"), 1e-9)
        assertEquals(0.5, solar.worldFactor("world_the_end"), 1e-9)
        assertEquals(0.0, solar.worldFactor("world_nether"), 1e-9)
        // 未配置的世界回退默认倍率 1.0
        assertEquals(1.0, solar.worldFactor("custom_world"), 1e-9)
        // 兼容命名空间写法 (minecraft:world_the_end) 与 "*" 通配
        assertEquals(0.5, solar.worldFactor("minecraft:world_the_end"), 1e-9)
        assertEquals(0.25, SolarConfig(worldFactors = mapOf("*" to 0.25)).worldFactor("anything"), 1e-9)
        // base 未配置 (-1) 时回退到调用方给的默认值
        assertEquals(32L, SolarConfig().baseFor("world", 32L))
    }

    @Test
    fun `machine type registry falls back to standard for unknown ids`() {
        val unknown = MachineTypeRegistry.resolve("not_a_real_type", "test")
        assertEquals(MachineType.DEFAULT.id, unknown.id)
        assertTrue(unknown.isConsumer)

        // 已知类型正常解析
        assertTrue(MachineTypeRegistry.resolve("fuel", "test").isGenerator)
        assertTrue(MachineTypeRegistry.resolve("solar", "test").isSolar)
        assertTrue(MachineTypeRegistry.resolve("material_generator", "test").recipeOptional)
    }
}

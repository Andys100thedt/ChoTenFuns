package io.github.zzzyyylllty.chotenfun.machine

/**
 * 机器配方条目: 一份被匹配物品及其数量。
 *
 * @param key 物品描述 (chotenfuns:xxx / material:XXX), 空 = 任意 (占位)
 */
data class RecipeItem(
    val key: String,
    val amount: Int,
) {
    init {
        require(amount >= 1) { "recipe item amount must be >= 1" }
    }

    /** 规范化结果构造时缓存 (match 热路径反复读取, 不必每次重算)。 */
    val normalized: String = MachineSlot.normalizeKey(key)

    companion object {
        fun parse(raw: String, defAmount: Int = 1): RecipeItem {
            val s = raw.trim()
            if (s.isEmpty()) throw IllegalArgumentException("empty recipe item")
            // "material:iron_ingot*2" / "chotenfuns:ruby*4"
            val star = s.lastIndexOf('*')
            return if (star > 0) {
                val amount = s.substring(star + 1).trim().toIntOrNull()?.coerceAtLeast(1) ?: defAmount
                RecipeItem(s.substring(0, star).trim(), amount)
            } else {
                RecipeItem(s, defAmount)
            }
        }

        /** 便捷构造: `item("material:iron_ore", 2)`。 */
        fun of(key: String, amount: Int = 1): RecipeItem = RecipeItem(key.trim(), amount)

        /** 便捷构造: 从 `key to amount` 列表批量构造。 */
        fun of(vararg entries: Pair<String, Int>): List<RecipeItem> =
            entries.map { RecipeItem(it.first.trim(), it.second) }
    }
}

/**
 * 电力机器配方。
 *
 * @property id 配方 ID (全局唯一)
 * @property machineType 适用的机器类型 ID (机器定义 id)
 * @property inputs 输入物品 (与机器输入槽匹配, 无序)
 * @property catalyst 催化剂 (可选; 不被消耗)
 * @property output 主产物
 * @property outputAmount 主产物数量
 * @property byproduct 副产物 (可选)
 * @property byproductAmount 副产物数量
 * @property durationTicks 加工总时长 (tick)
 * @property energyCost 总能量消耗 (B), 分摊到每 tick
 * @property priority 同输入多配方时的优先级 (大者优先)
 * @property productionPerTick 每 tick 生产速率 (物品/tick)。1 = 每 tick 一个进度;
 *   材料生成器 / 可变耗能机器可用小数速率, 由 [productionBuffer] 累积。
 * @property energyPerTickOverride 每 tick 能量消耗的显式覆盖 (可变耗能机器);
 *   null = 用 [energyPerTick] (energyCost 分摊)
 * @property generator 是否是"配方即发电"的发电机配方 (无输入, 只声明发电)
 */
data class MachineRecipe(
    val id: String,
    val machineType: String,
    val inputs: List<RecipeItem>,
    val catalyst: RecipeItem? = null,
    val output: String,
    val outputAmount: Int = 1,
    val byproduct: String? = null,
    val byproductAmount: Int = 1,
    val durationTicks: Long = 100L,
    val energyCost: Long = 0L,
    val priority: Int = 0,
    val productionPerTick: Double = 1.0,
    val energyPerTickOverride: Long? = null,
    val generator: Boolean = false,
) {
    init {
        require(durationTicks >= 1) { "durationTicks must be >= 1" }
        require(energyCost >= 0) { "energyCost must be >= 0" }
        require(outputAmount >= 1) { "outputAmount must be >= 1" }
        require(byproductAmount >= 1) { "byproductAmount must be >= 1" }
        require(productionPerTick > 0.0) { "productionPerTick must be > 0" }
    }

    /** 每 tick 能量消耗 (向上取整, 保证总消耗不低于 energyCost)。 */
    val energyPerTick: Long
        get() = energyPerTickOverride?.coerceAtLeast(0L)
            ?: if (energyCost <= 0) 0L else (energyCost + durationTicks - 1) / durationTicks

    /**
     * 每 tick 生产预算的整数部分 (>0)。
     * 小数速率 (如 0.5 个/tick) 由 [MachineState.productionBuffer] 在运行时凑整,
     * 任务快照里只保留整数基数以免持久化浮点。
     */
    val productionBase: Int
        get() = productionPerTick.toInt().coerceAtLeast(0)

    /** 是否需要生产缓冲 (速率非整数或 < 1)。 */
    val needsProductionBuffer: Boolean
        get() = productionPerTick < 1.0 || productionPerTick != productionPerTick.toInt().toDouble()

    /** 无输入的配方 (材料生成器 / 燃料发电配方)。 */
    val isInputFree: Boolean get() = inputs.isEmpty()

    /** 输入签名: 排序后的 "key:amount" 串, 用于输入变化检测。 */
    val inputSignature: String
        get() = inputs.map { "${it.normalized}:${it.amount}" }.sorted().joinToString(",")

    /** 催化剂签名。 */
    val catalystSignature: String
        get() = catalyst?.let { "${it.normalized}:${it.amount}" } ?: ""
}

/**
 * 机器配方注册表。按机器类型索引, 全部主线程/读锁访问。
 *
 * 配方由代码通过 [register] 注册 (内置配方见
 * `io.github.zzzyyylllty.chotenfun.content.ChoTenContent`);
 * 同 id 重复注册为覆盖语义, 因此 reload 时重复调用是幂等的。
 */
object MachineRecipeManager {

    private val lock = Any()
    private val recipes = LinkedHashMap<String, MachineRecipe>()

    /** 机器类型 -> 配方候选 (不可变; 注册时写时替换, 读侧无锁免拷贝)。 */
    @Volatile
    private var byMachine: Map<String, List<MachineRecipe>> = emptyMap()

    val all: List<MachineRecipe>
        get() = synchronized(lock) { recipes.values.toList() }

    val size: Int get() = synchronized(lock) { recipes.size }

    fun byMachine(machineType: String): List<MachineRecipe> =
        byMachine[machineType] ?: emptyList()

    fun byId(id: String): MachineRecipe? = synchronized(lock) { recipes[id] }

    fun register(recipe: MachineRecipe) {
        synchronized(lock) {
            recipes[recipe.id] = recipe
            // 同 id 覆盖时替换 byMachine 里的旧条目 (API 重复注册会让列表无限增长,
            // 且被覆盖的旧配方残留继续匹配)。
            val list = ArrayList(byMachine[recipe.machineType].orEmpty())
            list.removeAll { it.id == recipe.id }
            list.add(recipe)
            byMachine = byMachine + (recipe.machineType to java.util.List.copyOf(list))
        }
    }

    fun clear() = synchronized(lock) {
        recipes.clear()
        byMachine = emptyMap()
    }

    /**
     * 注销一条配方 (如文件注册的内容在 reload 时被删除);
     * 不存在时返回 false。
     */
    fun unregister(id: String): Boolean = synchronized(lock) {
        val removed = recipes.remove(id) ?: return@synchronized false
        val list = ArrayList(byMachine[removed.machineType].orEmpty())
        list.removeAll { it.id == id }
        byMachine = if (list.isEmpty()) {
            byMachine - removed.machineType
        } else {
            byMachine + (removed.machineType to java.util.List.copyOf(list))
        }
        true
    }

    /**
     * 为当前机器库存匹配一个配方。
     *
     * @param getInput 按槽位读物品 key (null=空)
     * @param getAmount 按槽位读数量
     * @param inputSlots 输入槽位
     * @param catalystSlots 催化剂槽位
     *
     * 纯读操作, 调度器可在异步线程调用 (回调内不得修改库存)。
     */
    fun match(
        machineType: String,
        inputSlots: List<MachineSlot>,
        catalystSlots: List<MachineSlot>,
        getInput: (Int) -> String?,
        getAmount: (Int) -> Int,
        allowInputFree: Boolean = false,
    ): MachineRecipe? {
        // 汇总当前输入: key -> 总量
        val available = HashMap<String, Int>()
        for (slot in inputSlots) {
            val key = getInput(slot.index) ?: continue
            val amount = getAmount(slot.index)
            if (amount > 0) available.merge(MachineSlot.normalizeKey(key), amount, Int::plus)
        }
        // 只有类型允许"无配方开工"时才放行无输入配方 (材料生成器 / 发电机)
        if (available.isEmpty() && !allowInputFree) return null
        // 催化剂: 槽内所有非空物品必须被配方声明
        val catalysts = HashSet<String>()
        for (slot in catalystSlots) {
            val key = getInput(slot.index) ?: continue
            if (getAmount(slot.index) > 0) catalysts.add(MachineSlot.normalizeKey(key))
        }
        // 候选列表不可变 (写时替换), 直接 volatile 读, 免锁免拷贝
        val candidates = byMachine[machineType] ?: emptyList()
        var best: MachineRecipe? = null
        for (recipe in candidates) {
            if (!matchesInputs(recipe, available, allowInputFree)) continue
            if (!matchesCatalyst(recipe, catalysts)) continue
            val current = best
            if (current == null || recipe.priority > current.priority) best = recipe
        }
        return best
    }

    private fun matchesInputs(
        recipe: MachineRecipe,
        available: Map<String, Int>,
        allowInputFree: Boolean,
    ): Boolean {
        // 无输入配方 (材料生成器 / 燃料发电): 只有允许无配方开工的类型才认
        if (recipe.inputs.isEmpty()) return allowInputFree
        // 每种输入都要有足够存量; 额外物品允许留在槽内 (同一槽多物品并存)
        for (item in recipe.inputs) {
            val have = available[item.normalized] ?: return false
            if (have < item.amount) return false
        }
        return true
    }

    private fun matchesCatalyst(recipe: MachineRecipe, catalysts: Set<String>): Boolean {
        // 槽内无催化剂 -> 只匹配无催化剂要求的配方
        if (catalysts.isEmpty()) return recipe.catalyst == null
        // 槽内有催化剂: 有催化剂要求的配方必须声明该催化剂
        if (recipe.catalyst != null) return catalysts.contains(recipe.catalyst.normalized)
        // 无催化剂要求的配方也可运行 (催化剂槽只是额外约束)
        return true
    }
}

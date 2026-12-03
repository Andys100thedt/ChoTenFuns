package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey

/**
 * 机器库存访问抽象: 进程系统只通过它读写槽位。
 * 生产实现包装 Bukkit Inventory; 单元测试用内存表实现。
 */
interface MachineAccess {
    /** 槽位物品 key (material:XXX / chotenfuns:xxx), 空槽返回 null。 */
    fun itemKey(index: Int): String?

    /** 槽位数量 (空槽为 0)。 */
    fun itemAmount(index: Int): Int

    /** 扣除槽位物品, 不足时返回 false 且不变更。 */
    fun consume(index: Int, amount: Int): Boolean

    /**
     * 向指定槽位放入物品 (同 key 堆叠, 空槽新建), 上限 64。
     * @return 未放入的剩余数量 (0 = 全部放入)
     */
    fun insert(index: Int, key: String, amount: Int): Int

    /**
     * 该物品 key 在本库存中的单格堆叠上限 (默认实现恒 64)。
     * [MachineProcessor.hasRoom] 与生产实现 (真实 maxStackSize) 保持一致,
     * 避免低堆叠物品预检放行但塞不进去导致假性 OUTPUT_FULL。
     */
    fun maxStackOf(key: String): Int = 64

    /** 输入槽内容签名 (用于变化检测/配方匹配缓存)。 */
    fun signature(slotIndexes: List<Int>): Long
}

/**
 * 运行环境: 能量与红石访问。生产实现走电网能量池 + Bukkit 方块电源状态。
 */
interface MachineEnvironment {
    /**
     * 从机器所在电网取电, 返回实际取到的量 (B)。
     * 机器不在电网中时返回 0。
     */
    fun drawFromGrid(key: PowerNodeKey, amount: Long): Long

    /** 方块当前是否被红石供能; 查询失败返回 null (按忽略处理)。 */
    fun isRedstonePowered(key: PowerNodeKey): Boolean?

    /**
     * 向机器所在电网注入能量 (发电机), 返回实际注入的量 (B)。
     * 机器不在电网中 / 网络非活跃时返回 0 —— 发电机空转, 能量不凭空出现。
     */
    fun generateToGrid(key: PowerNodeKey, amount: Long): Long = 0L

    /**
     * 电网此刻是否还能收下发电量 (点火前的探针)。
     *
     * 点火是不可逆的 (燃料当场被消耗), 而 [generateToGrid] 在电网满 / 未接网时
     * 只返回 0 而不报错 —— 不先探一次的话, 燃料照烧、电一点都存不进去。
     *
     * 默认 true: 不实现该能力的平台 (单元测试等) 保持原来的点火行为,
     * 生产实现返回真实的可容纳量判定。
     */
    fun canAcceptGeneration(key: PowerNodeKey): Boolean = true

    /**
     * 太阳能采光系数: 1.0 = 全采光, 0.0 = 完全遮挡/夜间,
     * 中间值按比例折算发电量 (见 [SolarMachineHandler])。
     *
     * 默认返回 null = "该环境不提供采光信息", 此时太阳能机器按全采光运行
     * (单元测试/未实现该能力的平台不会莫名停机)。生产实现返回真实值。
     */
    fun solarFactor(key: PowerNodeKey): Double? = null

    /**
     * 世界名查询 (Bukkit 世界名, 如 `world` / `world_nether` / `world_the_end`),
     * 供 `SolarConfig.worldFactors` 等按世界名配置的功能使用。
     *
     * 默认实现直接把传入的 id 原样返回 (单元测试里 worldId 本身就是世界名);
     * 生产实现把世界 UUID 解析成世界名。
     */
    fun worldName(worldId: String): String = worldId
}

/** 待输出的产物 (成品或副产物)。 */
data class PendingItem(
    val key: String,
    val amount: Int
)

/**
 * 机器实例: 定义 + 运行时状态 + 库存访问。
 * 定义在 reload 后动态重解析 ([definition] 委托注册表), 保证 reload 生效。
 */
class MachineInstance(
    /** 位置键 (世界 UUID + 坐标) */
    val key: PowerNodeKey,
    /** 机器类型 ID (机器定义注册表键) */
    val machineId: String,
    /** 库存访问 */
    val access: MachineAccess,
    /** 运行环境 */
    val environment: MachineEnvironment,
) {
    val state = MachineState()

    /** 当前定义 (reload 后自动跟随注册表); 定义被移除时为 null -> ERROR。 */
    val definition: MachineDefinition?
        get() = MachineDefinitionRegistry.get(machineId)

    /** 槽位表快照 (由定义派生; 定义缺失时为空表)。 */
    val slotMap: SlotMap
        get() = definition?.let { MachineDefinitionRegistry.slotMap(it) } ?: SlotMap.of(emptyList())

    /** 输入签名缓存键的异步匹配结果 (调度器异步预热, 主线程消费)。 */
    @Volatile
    var asyncRecipe: Pair<Long, MachineRecipe?>? = null

    /** 上次异步预热使用的输入签名 (去抖; 独立于 state.inputSignature, 后者由 step 每次更新)。 */
    @Volatile
    var lastWarmSignature: Long = Long.MIN_VALUE

    /** 是否正在运行任务。 */
    val isRunning: Boolean get() = state.job != null

    /**
     * "本机状态需要落盘"回调 (由方块控制器注入, 未注入时为 null)。
     *
     * CE 只在区块 unsaved 时才保存自定义 NBT, 而库存/在制任务/燃烧进度都不改
     * 方块状态, 因此必须在这些字段真正变化时主动请求保存, 否则玩家退出即丢库存。
     * 见 [MachineBlockBehavior.markDirty]。
     */
    @Volatile
    var persistHook: (() -> Unit)? = null

    /**
     * 上一次已落盘的运行时签名 (能量/任务/燃烧/待输出)。
     *
     * 用来把 markDirty 限制在"真的变了"的时候: 每 ctick 无条件标记会让
     * 每个载入区块永久处于脏状态, 每次保存都要全量序列化。
     */
    @Volatile
    private var lastPersistedSignature: Long = Long.MIN_VALUE

    /**
     * 若运行时状态相对上次落盘有变化, 请求 CE 保存本区块。
     *
     * 调度器每 ctick 在处理完一台机器后调用一次 (主线程)。
     */
    fun persistIfChanged() {
        val hook = persistHook ?: return
        val signature = runCatching { MachineCodec.persistSignature(state) }.getOrNull() ?: return
        if (signature == lastPersistedSignature) return
        lastPersistedSignature = signature
        runCatching { hook() }
    }

    override fun toString(): String = "Machine($machineId@$key)"
}

/**
 * 机器实例注册表 (机器实例数据 - 实现顺序第 2 步)。
 * 实例随 CE 区块生命周期 onLoad/onUnload 注册/注销, 因此注册表内
 * 永远只有"区块已加载"的机器 —— 调度器无需关心区块状态。
 */
object MachineRegistry {

    private val lock = Any()
    private val instances = LinkedHashMap<PowerNodeKey, MachineInstance>()

    val size: Int
        get() = synchronized(lock) { instances.size }

    fun get(key: PowerNodeKey): MachineInstance? = synchronized(lock) { instances[key] }

    fun all(): List<MachineInstance> = synchronized(lock) { instances.values.toList() }

    fun register(instance: MachineInstance): Boolean = synchronized(lock) {
        if (instances.containsKey(instance.key)) return false
        instances[instance.key] = instance
        true
    }

    fun unregister(key: PowerNodeKey): MachineInstance? = synchronized(lock) { instances.remove(key) }

    fun clear() = synchronized(lock) { instances.clear() }

    /** 同世界的所有实例 (调试命令/分世界统计)。 */
    fun byWorld(worldId: String): List<MachineInstance> = synchronized(lock) {
        instances.values.filter { it.key.worldId == worldId }
    }

    /** 该世界是否还有已注册实例 (调度器回收空世界状态用)。 */
    fun anyInWorld(worldId: String): Boolean = synchronized(lock) {
        instances.values.any { it.key.worldId == worldId }
    }
}

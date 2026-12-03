package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.logger.warningS

/**
 * 机器内容注册器。
 *
 * 机器与机器配方全部由代码注册 (内置内容见
 * `io.github.zzzyyylllty.chotenfun.content.ChoTenContent`),
 * [MachineContentLoader] 只保留**校验 + 落地**的纪律, 而不是文件解析:
 *
 *  - 校验配方引用的机器类型必须已注册 (悬空引用会让机器永远无法匹配配方);
 *  - 注册是幂等的, 因此重复调用不会产生重复条目。
 */
object MachineContentLoader {

    /**
     * 注册一批机器定义, 返回最终机器数量。
     *
     * 注意这里**不再 clear()**: 机器定义可能被其他插件通过 [MachineApi]
     * 追加注册, 全量清空会把它们的定义一起抹掉。重复注册同一 id 时
     * [MachineDefinitionRegistry.register] 本身是覆盖语义, 天然幂等。
     */
    fun registerMachines(definitions: Iterable<MachineDefinition>): Int {
        definitions.forEach { MachineDefinitionRegistry.register(it) }
        return MachineDefinitionRegistry.size
    }

    /**
     * 注册一批机器配方, 返回实际注册数量。
     *
     * 引用了未注册机器类型的配方会被跳过并告警 —— 这种配方永远不会被
     * 匹配到 (MachineProcessor 按机器类型过滤), 留着只会在排障时误导。
     */
    fun registerRecipes(recipes: Iterable<MachineRecipe>): Int {
        var registered = 0
        for (recipe in recipes) {
            if (MachineDefinitionRegistry.get(recipe.machineType) == null) {
                warningS("Machine recipe '${recipe.id}' references unknown machine type '${recipe.machineType}' - skipped")
                continue
            }
            MachineRecipeManager.register(recipe)
            registered++
        }
        return registered
    }
}

/**
 * 机器扩展 API (实现顺序第 9 步): 供其他插件和脚本使用的门面。
 */
object MachineApi {

    /** 注册机器定义 (运行时扩展; reload 会覆盖回文件配置)。 */
    fun registerMachine(definition: MachineDefinition) = MachineDefinitionRegistry.register(definition)

    /** 注册机器配方。 */
    fun registerRecipe(recipe: MachineRecipe) = MachineRecipeManager.register(recipe)

    fun getMachine(id: String): MachineDefinition? = MachineDefinitionRegistry.find(id)

    fun getRecipe(id: String): MachineRecipe? = MachineRecipeManager.byId(id)

    /** 按位置取机器实例 (区块未加载时为 null)。 */
    fun machineAt(worldId: String, x: Int, y: Int, z: Int): MachineInstance? =
        MachineRegistry.get(io.github.zzzyyylllty.chotenfun.power.PowerNodeKey(worldId, x, y, z))

    /** 机器当前状态 (不存在返回 null)。 */
    fun statusAt(worldId: String, x: Int, y: Int, z: Int): MachineStatus? =
        machineAt(worldId, x, y, z)?.state?.status

    /** 机器内部缓存电力。 */
    fun energyAt(worldId: String, x: Int, y: Int, z: Int): Long? =
        machineAt(worldId, x, y, z)?.state?.storedEnergy

    /** 全部在线机器数量。 */
    fun machineCount(): Int = MachineRegistry.size

    /** 展开机器占位符 (供 PAPI 扩展等)。 */
    fun placeholder(machine: MachineInstance, key: String): String = MachineMenus.placeholder(machine, key)

    /** 全局暂停/恢复 (管理用)。 */
    fun setSchedulerPaused(paused: Boolean) = MachineScheduler.setPaused(paused)
}

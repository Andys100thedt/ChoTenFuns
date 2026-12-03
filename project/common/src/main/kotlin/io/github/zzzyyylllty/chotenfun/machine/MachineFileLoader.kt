package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.logger.infoS
import io.github.zzzyyylllty.chotenfun.logger.warningS
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.releaseResourceFolder
import taboolib.module.configuration.Configuration
import taboolib.library.configuration.ConfigurationSection
import java.io.File

/**
 * 机器 YML 文件注册器。
 *
 * 机器与机器配方支持两种注册形式:
 *
 *  1. **文件注册** (本类): 扫描 `dataFolder/machines/` 下全部 `*.yml` / `*.yaml`
 *     (**支持任意层级的文件夹嵌套**, 递归遍历)。每个文件的根节点就是一台机器,
 *     因此一个文件可以声明任意多台机器:
 *
 *     ```yaml
 *     electric_furnace:          # 根节点 = 机器 id
 *       name: "<#c2a06a>电炉"
 *       type: standard
 *       energy: { capacity: 5000, max-draw: 40 }
 *       ui: { ... }
 *       recipes:
 *         smelt_iron: { ... }    # 机器配方挂在机器节点下
 *     coal_generator:
 *       type: fuel
 *       ...
 *     ```
 *
 *  2. **API 注册**: `MachineApi.registerMachine(definition)` /
 *     `MachineApi.registerRecipe(recipe)`, 供外部插件运行时追加。
 *
 * reload 语义: 文件注册的内容每次 reload 全量重读。Loader 会记住上一轮从文件
 * 加载的 id 集合, 本轮不再出现的 id 会被**注销** (删文件 = 删机器); API 注册
 * 的条目不受影响, 但与文件同 id 时文件覆盖 API (与既有 "reload 覆盖回文件配置"
 * 的约定一致)。
 *
 * 解析全部走 [ConfigurationSection], 不触碰 Bukkit 运行时, 因此单元测试可以
 * 直接用资源里的 yml 文件调用 [parseFile] 做离线断言。
 */
object MachineFileLoader {

    /** 机器配置目录名 (dataFolder 下)。 */
    const val DIR_NAME = "machines"

    /**
     * 安全告警: 日志服务依赖 TabooLib 的 PlatformExecutor, 离线环境 (单元测试)
     * 不可用, 与 MachineTypeRegistry.resolve 的约定一致包一层 runCatching。
     */
    private fun warn(message: String): Result<Unit> = runCatching { warningS(message) }

    /** 上一轮从文件加载的机器 id (用于 reload 时注销已删除的条目)。 */
    @Volatile
    private var fileMachineIds: Set<String> = emptySet()

    /** 上一轮从文件加载的配方 id。 */
    @Volatile
    private var fileRecipeIds: Set<String> = emptySet()

    /**
     * 从默认目录 (`dataFolder/machines/`) 加载机器与配方。
     *
     * 目录不存在时先从插件 jar 释放内置示例 (保持目录结构, 含嵌套子文件夹),
     * 随后递归扫描。返回 (机器数, 配方数)。
     */
    fun loadDefault(): Pair<Int, Int> {
        val dir = File(getDataFolder(), DIR_NAME)
        if (!dir.exists()) {
            runCatching { releaseResourceFolder(DIR_NAME, false) }
                .onFailure { warn("Failed to release default machine files: ${it.message}") }
        }
        if (!dir.isDirectory) {
            warn("Machine directory '${dir.absolutePath}' missing - no machines loaded from files")
            return 0 to 0
        }
        return load(dir)
    }

    /**
     * 递归扫描 [dir] 下全部 yml 文件并注册。
     *
     * 先解析完全部文件再统一注册 (机器先于配方), 因此配方可以引用**另一个文件**
     * 里声明的机器; 同一文件内的顺序也无关紧要。
     */
    fun load(dir: File): Pair<Int, Int> {
        val files = dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in setOf("yml", "yaml") }
            .sortedBy { it.relativeTo(dir).path }
            .toList()

        val machines = LinkedHashMap<String, MachineDefinition>()
        val recipes = LinkedHashMap<String, MachineRecipe>()
        for (file in files) {
            val (m, r) = parseFile(file, dir)
            m.forEach { machines[it.id] = it }   // 后加载的文件覆盖同 id 机器
            r.forEach { recipes[it.id] = it }
        }

        // 注销上一轮文件注册、本轮已消失的条目 (删文件/删节点即删机器)。
        // API 注册的 id 不在跟踪集合里, 不受影响。
        (fileMachineIds - machines.keys).forEach { MachineDefinitionRegistry.unregister(it) }
        (fileRecipeIds - recipes.keys).forEach { MachineRecipeManager.unregister(it) }

        MachineContentLoader.registerMachines(machines.values)
        MachineContentLoader.registerRecipes(recipes.values)

        fileMachineIds = machines.keys.toSet()
        fileRecipeIds = recipes.keys.toSet()

        infoS("Loaded ${machines.size} machines and ${recipes.size} machine recipes from ${files.size} file(s) in '${dir.name}/'")
        return machines.size to recipes.size
    }

    /**
     * 解析单个机器文件: 根节点 = 机器 id -> 机器定义 (含其 `recipes` 子节点)。
     *
     * @param baseDir 扫描根目录 (仅用于日志里的相对路径展示), 可为 null
     * @return (机器列表, 配方列表); 解析失败的条目跳过并告警, 不影响其它条目。
     */
    fun parseFile(file: File, baseDir: File? = null): Pair<List<MachineDefinition>, List<MachineRecipe>> {
        val label = baseDir?.let { runCatching { file.relativeTo(it).path }.getOrNull() } ?: file.name
        val config = runCatching { Configuration.loadFromFile(file) }.getOrElse {
            warn("Failed to parse machine file '$label': ${it.message}")
            return emptyList<MachineDefinition>() to emptyList()
        }
        val machines = ArrayList<MachineDefinition>()
        val recipes = ArrayList<MachineRecipe>()
        for (id in config.getKeys(false)) {
            val section = config.getConfigurationSection(id)
            if (section == null) {
                warn("Machine file '$label': root node '$id' is not a section - skipped")
                continue
            }
            val definition = runCatching { parseMachine(id, section) }.onFailure {
                warn("Machine file '$label': failed to parse machine '$id': ${it.message}")
            }.getOrNull() ?: continue
            machines += definition
            recipes += parseRecipes(definition, section, label)
        }
        return machines to recipes
    }

    // ------------------------------------------------------------------ //
    // 解析细节全部委托给纯解析器 [MachineFileParser] (平台无关, 可离线单测)。
    // 这里保留转发入口是为了兼容既有调用方 (测试/外部插件)。
    // ------------------------------------------------------------------ //

    fun parseMachine(id: String, section: ConfigurationSection): MachineDefinition = MachineFileParser.parseMachine(id, section)

    fun parseUi(ui: ConfigurationSection?): MachineUiConfig = MachineFileParser.parseUi(ui)

    fun parseSlots(raw: List<*>?): List<MachineSlot> = MachineFileParser.parseSlots(raw)

    fun parseSolar(solar: ConfigurationSection?): SolarConfig? = MachineFileParser.parseSolar(solar)

    fun parseFuels(raw: Any?): List<MachineFuel> = MachineFileParser.parseFuels(raw)

    fun parseRecipes(definition: MachineDefinition, machineSection: ConfigurationSection, label: String): List<MachineRecipe> =
        MachineFileParser.parseRecipes(definition, machineSection, label)

    fun parseRecipe(id: String, machineType: String, section: ConfigurationSection): MachineRecipe =
        MachineFileParser.parseRecipe(id, machineType, section)
}
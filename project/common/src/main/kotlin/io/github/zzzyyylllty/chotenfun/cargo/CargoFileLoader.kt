package io.github.zzzyyylllty.chotenfun.cargo

import io.github.zzzyyylllty.chotenfun.logger.infoS
import io.github.zzzyyylllty.chotenfun.logger.warningS
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.releaseResourceFolder
import taboolib.module.configuration.Configuration
import java.io.File

/**
 * 物流节点 YML 文件注册器 (与 [io.github.zzzyyylllty.chotenfun.machine.MachineFileLoader] 同构)。
 *
 * 扫描 `dataFolder/cargo/` 下全部 `*.yml`/`*.yaml` (支持任意层级文件夹嵌套),
 * 每个文件根节点 = 一个物流节点 id, 一个文件可声明任意多个节点。
 *
 * reload 语义与机器一致: 全量重读; 上一轮从文件加载、本轮已消失的 id 被注销
 * (删文件 = 删节点); API 注册条目不受影响, 同 id 时文件覆盖 API。
 */
object CargoFileLoader {

    /** 物流配置目录名 (dataFolder 下)。 */
    const val DIR_NAME = "cargo"

    private fun warn(message: String): Result<Unit> = runCatching { warningS(message) }

    /** 上一轮从文件加载的节点 id。 */
    @Volatile
    private var fileCargoIds: Set<String> = emptySet()

    /** 从默认目录加载; 目录不存在时先释放 jar 内置示例。返回注册数。 */
    fun loadDefault(): Int {
        val dir = File(getDataFolder(), DIR_NAME)
        if (!dir.exists()) {
            runCatching { releaseResourceFolder(DIR_NAME, false) }
                .onFailure { warn("Failed to release default cargo files: ${it.message}") }
        }
        if (!dir.isDirectory) {
            warn("Cargo directory '${dir.absolutePath}' missing - no cargo nodes loaded from files")
            return 0
        }
        return load(dir)
    }

    /** 递归扫描 [dir] 并注册 (后加载的文件覆盖同 id 节点)。 */
    fun load(dir: File): Int {
        val files = dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in setOf("yml", "yaml") }
            .sortedBy { it.relativeTo(dir).path }
            .toList()

        val nodes = LinkedHashMap<String, CargoDefinition>()
        for (file in files) {
            parseFile(file, dir).forEach { nodes[it.id] = it }
        }

        (fileCargoIds - nodes.keys).forEach { CargoDefinitionRegistry.unregister(it) }
        nodes.values.forEach { CargoDefinitionRegistry.register(it) }
        fileCargoIds = nodes.keys.toSet()

        infoS("Loaded ${nodes.size} cargo nodes from ${files.size} file(s) in '${dir.name}/'")
        return nodes.size
    }

    /** 解析单个文件: 根节点 = 节点 id (委托 [CargoFileParser])。 */
    fun parseFile(file: File, baseDir: File? = null): List<CargoDefinition> {
        val label = baseDir?.let { runCatching { file.relativeTo(it).path }.getOrNull() } ?: file.name
        val config = runCatching { Configuration.loadFromFile(file) }.getOrElse {
            warn("Failed to parse cargo file '$label': ${it.message}")
            return emptyList()
        }
        return CargoFileParser.parseFile(config, label)
    }
}

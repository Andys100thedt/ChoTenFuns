package io.github.zzzyyylllty.chotenfun.cargo

import io.github.zzzyyylllty.chotenfun.logger.warningS
import taboolib.library.configuration.ConfigurationSection

/**
 * 物流节点 yml 纯解析器 (平台无关, 可离线单测; 与 MachineFileParser 同纪律)。
 *
 * 根节点 = 物流节点 id:
 *
 * ```yaml
 * cargo_hub:                       # 根节点 = 节点 id
 *   cargo-type: hub                # 行为实现类型 (可写 type)
 *   node-type: hub                 # 可选, 省略从 cargo-type 推断
 *   category: hub                  # 可选, 省略从 cargo-type 推断
 *   link-distance: 8
 *   variant: layered               # 仅 unit
 *   params:                        # 透传参数段 (也可顶层平铺, params 优先)
 *     rate: 64
 *     energy-per-item: 1
 * ```
 */
object CargoFileParser {

    private fun warn(message: String): Result<Unit> = runCatching { warningS(message) }

    /** 定义段的保留 key (不进 params)。 */
    private val RESERVED = setOf(
        "cargo-type", "type", "node-type", "category", "link-distance", "variant", "params",
    )

    fun parse(id: String, section: ConfigurationSection): CargoDefinition {
        val cargoType = (section.getString("cargo-type") ?: section.getString("type"))
            ?.takeIf { it.isNotBlank() }?.lowercase()
            ?: throw IllegalArgumentException("cargo node '$id' missing 'cargo-type'")
        val nodeType = CargoNodeType.parse(section.getString("node-type"))
            ?: CargoNodeType.parse(cargoType)
            ?: CargoNodeType.UNIT
        val category = CargoCategory.parse(section.getString("category")) ?: CargoCategory.of(cargoType)
        val linkDistance = section.getInt("link-distance", 8).coerceAtLeast(0)
        val variant = CargoUnitVariant.parse(section.getString("variant"))
        val params = LinkedHashMap<String, Any>()
        // 顶层平铺的非保留 key 进 params
        for (key in section.getKeys(false)) {
            if (key in RESERVED) continue
            section.get(key)?.let { params[key] = it }
        }
        // params 段优先 (覆盖平铺)
        section.getConfigurationSection("params")?.let { p ->
            for (key in p.getKeys(false)) {
                p.get(key)?.let { params[key] = it }
            }
        }
        return CargoDefinition(
            id = id,
            cargoType = cargoType,
            nodeType = nodeType,
            category = category,
            linkDistance = linkDistance,
            variant = variant,
            params = params,
        )
    }

    /** 解析单个文件: 根节点 = 节点 id。解析失败的条目跳过并告警。 */
    fun parseFile(root: ConfigurationSection, label: String): List<CargoDefinition> {
        val out = ArrayList<CargoDefinition>()
        for (id in root.getKeys(false)) {
            val section = root.getConfigurationSection(id)
            if (section == null) {
                warn("Cargo file '$label': root node '$id' is not a section - skipped")
                continue
            }
            runCatching { parse(id, section) }
                .onFailure { warn("Cargo file '$label': failed to parse cargo node '$id': ${it.message}") }
                .getOrNull()?.let { out += it }
        }
        return out
    }
}

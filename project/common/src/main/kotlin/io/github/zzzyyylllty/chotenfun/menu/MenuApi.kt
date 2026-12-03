package io.github.zzzyyylllty.chotenfun.menu

import io.github.zzzyyylllty.chotenfun.logger.infoS
import io.github.zzzyyylllty.chotenfun.logger.warningS

/**
 * 菜单模块的对外门面 (供其他插件/脚本使用)。
 *
 * 菜单已从 `config.yml` 的 `menu:` / `machine.ui:` 段**完全独立**成一个文件夹
 * (`plugins/ChoTenFuns/menus/`), 一个 yml 文件可声明任意多个菜单, 支持任意层级
 * 子文件夹嵌套; `/ctf reload` 会全量重读 (删文件 = 删菜单)。
 *
 * ```kotlin
 * // 读一个菜单
 * val menu = MenuApi.get("guide_main")
 * val slots = menu?.slots              // 展开后的格子 (含角色/物品/动作)
 *
 * // 运行时注册 (reload 会被同 id 的文件覆盖)
 * MenuApi.register(myMenuDefinition)
 *
 * // 列出全部菜单
 * MenuApi.list()
 * ```
 *
 * 与 TabooLib `chest-menu` 的对应关系 (见 taboowiki):
 *  - `rows(n)`          -> `rows: n`
 *  - `map("###", ...)`  -> `layout: ["###", ...]`
 *  - `set('#', item)`   -> `chars: { "#": { role: border } }` + `items.border`
 *  - `onClick(lock)`    -> `chars: { "X": { role: close, action: close } }`
 *  - `onBuild/onClose`  -> 由宿主代码挂在动态角色上 (机器/图鉴/物流)
 */
object MenuApi {

    /** 目录名 (dataFolder 下)。 */
    const val DIRECTORY: String = MenuFileLoader.DIR_NAME

    /** 按 id 取菜单。 */
    fun get(id: String): MenuDefinition? = MenuRegistry.get(id)

    /** 按 id 取菜单, 缺失时退到内置兜底。 */
    fun getOrFallback(id: String): MenuDefinition? = MenuRegistry.getOrFallback(id)

    /** 全部菜单 id。 */
    fun ids(): Set<String> = MenuRegistry.ids()

    /** 全部菜单。 */
    fun list(): List<MenuDefinition> = MenuRegistry.all()

    /** 注册菜单 (运行时扩展; `/ctf reload` 会用同 id 的文件内容覆盖)。 */
    fun register(definition: MenuDefinition) = MenuRegistry.register(definition)

    /** 注销菜单。 */
    fun unregister(id: String): Boolean = MenuRegistry.unregister(id)

    /** 重新从 `menus/` 目录加载 (不触发整体 reload)。 */
    fun reload(): Int = MenuFileLoader.loadDefault().also {
        infoS("Menu reload finished: $it menu(s) loaded")
    }

    /** 某个角色所在的第一份菜单 (宿主代码找菜单用)。 */
    fun firstWithRole(role: MenuSlotRole): MenuDefinition? = MenuRegistry.firstWithRole(role)

    /** 摘要 (调试/启动日志用)。 */
    fun summary(): List<String> {
        val all = list()
        if (all.isEmpty()) return listOf("menus: none loaded (check '${DIRECTORY}/' in the plugin data folder)")
        return buildList {
            add("menus: ${all.size} loaded, ${MenuRegistry.fallbackSize()} built-in fallback(s)")
            all.forEach { menu ->
                val roles = menu.slots.groupingBy { it.role }.eachCount()
                    .entries.sortedBy { it.key.key }
                    .joinToString(", ") { "${it.key.key}x${it.value}" }
                add("  - ${menu.id} (${menu.type}, ${menu.resolvedRows} 行) <- ${menu.source} : $roles")
            }
        }
    }

    /**
     * 把布局画成 ASCII 图 (调试用, `/ctfmenu show <id>`)。
     *
     * 每个格子显示它绑定的角色首字母, 未绑定显示 `.`, 空槽显示空格。
     */
    fun draw(definition: MenuDefinition): List<String> {
        val rows = definition.resolvedRows
        val byIndex = definition.slots.associateBy { it.index }
        val out = ArrayList<String>(rows + 2)
        out += "menu '${definition.id}' (${definition.type}), $rows x 9, title=${definition.title}"
        val header = StringBuilder("    ")
        for (col in 0 until 9) header.append(String.format("%-4d", col))
        out += header.toString()
        for (row in 0 until rows) {
            val line = StringBuilder(String.format("%2d  ", row))
            for (col in 0 until 9) {
                val index = row * 9 + col
                val slot = byIndex[index]
                val glyph = when {
                    slot == null -> ' '
                    slot.role == MenuSlotRole.EMPTY -> '.'
                    slot.char != null -> slot.char!!
                    else -> slot.role.name.first()
                }
                line.append('[').append(glyph).append("] ")
            }
            out += line.toString()
        }
        val legend = definition.layout.chars.entries.joinToString(", ") { (ch, slot) ->
            "$ch=${slot.role.key}" + (slot.item?.let { ":$it" } ?: "") + (slot.action?.let { " -> ${it.type.key}" } ?: "")
        }
        if (legend.isNotEmpty()) out += "legend: $legend"
        definition.layout.explicit.forEach { slot ->
            out += "extra slot ${slot.index}: ${slot.role.key}" + (slot.item?.let { ":$it" } ?: "")
        }
        return out
    }

    /** 校验一个菜单, 返回告警列表 (空 = 没问题)。`/ctfmenu check` 与启动自检共用。 */
    fun validate(definition: MenuDefinition): List<String> {
        val problems = ArrayList<String>()
        val rows = definition.resolvedRows
        val size = rows * 9
        definition.slots.forEach { slot ->
            if (slot.index < 0 || slot.index >= size) {
                problems += "slot ${slot.index} (char=${slot.char}) is outside the $rows-row inventory (max ${size - 1})"
            }
            val template = slot.item
            if (template != null && definition.itemTemplate(template) == null) {
                problems += "slot ${slot.index} references unknown item template '$template'"
            }
        }
        definition.layout.chars.keys.forEach { ch ->
            if (definition.layout.rows.isNotEmpty() && definition.layout.firstSlotOf(ch) < 0) {
                problems += "char '$ch' is declared but never appears in the layout"
            }
        }
        definition.layout.rows.forEachIndexed { rowIdx, line ->
            if (line.length > 9) {
                problems += "layout row $rowIdx is ${line.length} chars long (only the first 9 are used)"
            }
        }
        if (definition.layout.rows.isNotEmpty()) {
            val layoutRows = definition.rows.takeIf { it > 0 }
            if (layoutRows != null && layoutRows < definition.layout.requiredRows()) {
                problems += "rows: $layoutRows is smaller than the layout needs (${definition.layout.requiredRows()})"
            }
        }
        return problems
    }

    /** 校验并记录告警 (启动/reload 时调用)。 */
    fun validateAndWarn(definitions: Iterable<MenuDefinition> = MenuRegistry.all()) {
        for (menu in definitions) {
            validate(menu).forEach { warningS("Menu '${menu.id}': $it") }
        }
    }

    /** 测试用: 清空注册表 (含兜底)。 */
    internal fun clearForTest() = MenuRegistry.clear()
}

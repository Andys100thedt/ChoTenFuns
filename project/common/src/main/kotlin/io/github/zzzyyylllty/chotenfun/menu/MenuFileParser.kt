package io.github.zzzyyylllty.chotenfun.menu

import io.github.zzzyyylllty.chotenfun.logger.warningS
import taboolib.library.configuration.ConfigurationSection

/**
 * 菜单 YML **纯解析器** (平台无关, 可离线单测; 与 `MachineFileParser` 同纪律)。
 *
 * 一个文件可以声明**多个菜单**, 支持三种写法:
 *
 * ### 1. 单菜单 (最常用)
 * ```yaml
 * menu:                       # 可省略外层 (见写法 2)
 *   id: guide_main
 *   rows: 6
 *   title: "物品图鉴"
 *   items: { ... }
 *   layout: [ ... ]
 * ```
 *
 * ### 2. 根节点即菜单
 * ```yaml
 * id: guide_main
 * rows: 6
 * layout: [ ... ]
 * ```
 *
 * ### 3. 多菜单 / 命名段
 * ```yaml
 * menus:
 *   guide_main:  { ... }
 *   shop_main:   { ... }
 * # 或任意根节点名 (根节点名即菜单 id)
 * others:
 *   some_menu:
 *     title: "..."
 *     layout: [ ... ]
 * ```
 *
 * 菜单里的 `sub-menus:` 会展开成 `<parentId>_<subName>` 的独立菜单 (共享父级 `items`
 * 与 `actions`), 便于把"主菜单/分类页/详情页"写在同一个文件里。
 */
object MenuFileParser {

    private fun warn(message: String): Result<Unit> = runCatching { warningS(message) }

    /** 容器键名 (不参与"根节点即菜单"的推导)。 */
    private val WRAPPER_KEYS = setOf("menu", "menus", "menus-block", "definitions")

    /**
     * 解析一个文件 (或任意根 ConfigurationSection):
     * 返回 `菜单全名 -> 定义` (含 sub-menus 展开)。
     *
     * @param label 来源描述 (日志/错误信息用)
     * @param defaultIdOf 根节点没有 `id` 时用于推导 id 的函数 (默认用节点名)
     */
    fun parseFile(
        root: ConfigurationSection,
        label: String,
        defaultIdOf: (String) -> String = { it },
    ): LinkedHashMap<String, MenuDefinition> {
        val out = LinkedHashMap<String, MenuDefinition>()
        parseInto(out, root, label, defaultIdOf, parentId = null, parentItems = emptyMap())
        return out
    }

    private fun parseInto(
        out: MutableMap<String, MenuDefinition>,
        root: ConfigurationSection,
        label: String,
        defaultIdOf: (String) -> String,
        parentId: String?,
        parentItems: Map<String, MenuItemTemplate>,
    ) {
        // 写法 1: 有 `menu:` 段 -> 单菜单
        root.getConfigurationSection("menu")?.let { single ->
            register(out, single, label, defaultIdOf("menu"), parentId, parentItems)
            return
        }

        // 写法 3a: 有 `menus:` 段 -> 多菜单
        val menusBlock = root.getConfigurationSection("menus")
        if (menusBlock != null) {
            for (key in menusBlock.getKeys(false)) {
                val sub = menusBlock.getConfigurationSection(key) ?: continue
                register(out, sub, "$label#menus.$key", defaultIdOf(key), parentId, parentItems)
            }
            return
        }

        // 写法 2: 根节点本身就是菜单 (含 layout / slots / title 等菜单字段)
        if (looksLikeMenu(root)) {
            register(out, root, label, defaultIdOf("menu"), parentId, parentItems)
            return
        }

        // 写法 3b: 任意根节点 -> 每个 section 是一个菜单
        var any = false
        for (key in root.getKeys(false)) {
            if (key in WRAPPER_KEYS) continue
            val sub = root.getConfigurationSection(key) ?: continue
            any = true
            register(out, sub, "$label#$key", defaultIdOf(key), parentId, parentItems)
        }
        if (!any) {
            warn("Menu file '$label': no menu definition found (expected `menu:` / `menus:` / root menu section)")
        }
    }

    /** 该段看起来是不是一个菜单 (而不是一层分组)。 */
    private fun looksLikeMenu(section: ConfigurationSection): Boolean {
        val menuFields = setOf(
            "id", "menu-id", "title", "rows", "size", "layout", "slots", "chars",
            "items", "actions", "defaults", "type", "menu-type", "sub-menus", "submenus",
        )
        if (menuFields.any { section.contains(it) }) return true
        // 顶级单字符键也视为菜单 (字符槽位内联声明)
        return section.getKeys(false).any { it.length == 1 }
    }

    private fun register(
        out: MutableMap<String, MenuDefinition>,
        section: ConfigurationSection,
        source: String,
        fallbackId: String,
        parentId: String?,
        parentItems: Map<String, MenuItemTemplate>,
    ) {
        val definition = runCatching {
            MenuDefinition.parse(
                id = fallbackId,
                section = section,
                source = source,
                parentItems = parentItems,
                parentId = parentId,
            )
        }.onFailure {
            warn("Menu file '$source': failed to parse menu: ${it.message}")
        }.getOrNull() ?: return

        // 全名: 子菜单拼上父 id, 避免不同文件里的 `category` 互相覆盖
        val fullId = if (parentId != null && !definition.id.startsWith("${parentId}_")) {
            MenuDefinition.normalizeId("${parentId}_${definition.id}")
        } else {
            definition.id
        }

        val withId = if (fullId != definition.id) definition.copy(id = fullId) else definition

        if (!withId.enabled) {
            warn("Menu file '$source': menu '${withId.id}' is disabled - skipped")
            return
        }
        if (out.containsKey(withId.id)) {
            warn("Menu file '$source': duplicate menu id '${withId.id}' - later definition wins")
        }
        out[withId.id] = withId

        // 子菜单: 继承父级 items + actions, 并展开登记
        val children = LinkedHashMap<String, MenuDefinition>()
        for ((key, sub) in withId.subMenus) {
            val childId = MenuDefinition.normalizeId("${withId.id}_$key")
            val child = sub.copy(
                id = childId,
                items = LinkedHashMap(withId.items).apply { putAll(sub.items) },
                actions = LinkedHashMap(withId.actions).apply { putAll(sub.actions) },
                defaults = LinkedHashMap(withId.defaults).apply { putAll(sub.defaults) },
                sounds = LinkedHashMap(withId.sounds).apply { putAll(sub.sounds) },
                source = sub.source.ifEmpty { "$source#sub-menus.$key" },
            )
            children[childId] = child
            if (out.containsKey(childId)) {
                warn("Menu file '$source': duplicate sub-menu id '$childId' - later definition wins")
            }
            out[childId] = child
        }
        if (children.isNotEmpty()) {
            out[withId.id] = out.getValue(withId.id).copy(children = children)
        }
    }
}

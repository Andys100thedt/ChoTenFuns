package io.github.zzzyyylllty.chotenfun.menu

import io.github.zzzyyylllty.chotenfun.machine.SlotRole
import taboolib.library.configuration.ConfigurationSection

/**
 * 单个菜单格子的完整声明。
 *
 * @property index 库存绝对槽位号 (0 基, 逐行 9 列)
 * @property char 来源字符 (手工 `slots` 声明时为 null)
 * @property role 槽位角色
 * @property item 静态外观 (引用 `items` 段的模板名)
 * @property inlineName 内联名称覆盖 (MiniMessage)
 * @property inlineLore 内联描述覆盖
 * @property action 点击行为
 * @property machineRole 该格绑定的机器容器槽角色 (仅 [MenuSlotRole.MACHINE_SLOT])
 * @property filters 允许放入的物品 key 列表 (空 = 不限)
 * @property canInput 玩家能否放入
 * @property canOutput 玩家能否取出
 */
data class MenuSlot(
    val index: Int,
    val char: Char? = null,
    val role: MenuSlotRole = MenuSlotRole.EMPTY,
    val item: String? = null,
    val inlineName: String? = null,
    val inlineLore: List<String>? = null,
    val inlineItemModel: String? = null,
    val inlineCustomModelData: Int? = null,
    val inlineAmount: Int? = null,
    val action: MenuAction? = null,
    val machineRole: SlotRole? = null,
    val filters: List<String> = emptyList(),
    val canInput: Boolean = true,
    val canOutput: Boolean = true,
) {
    /** 该格是否渲染静态图标 (有模板引用或内联覆盖)。 */
    val hasStaticIcon: Boolean
        get() = item != null || inlineName != null || inlineLore != null ||
            inlineItemModel != null || inlineCustomModelData != null

    /** 该格是否可被玩家交互 (放入/取出)。 */
    fun interactive(): Boolean = role.interactive

    /** 机器容器槽角色 (未显式声明时回退到 [SlotRole.INPUT])。 */
    fun resolvedMachineRole(): SlotRole = machineRole ?: role.toMachineRole() ?: SlotRole.INPUT
}

/**
 * 点击行为声明 (`actions` 段或槽位内联)。
 *
 * 行为类型刻意做成"轻量可枚举"的集合: 菜单是资源文件, 不能执行任意代码,
 * 因此只提供 [MenuActionType] 里列出的原语, 更复杂的状态由宿主代码挂在
 * 动态角色上 (机器按钮/翻页等)。
 */
data class MenuAction(
    val type: MenuActionType,
    val menu: String? = null,
    val commands: List<String> = emptyList(),
    val message: String? = null,
    val sound: String? = null,
    val permission: String? = null,
    val item: String? = null,
    val amount: Int = 1,
    val page: Int = -1,
    val raw: String = type.key,
)

/** 菜单动作类型。 */
enum class MenuActionType(val key: String) {
    /** 无动作 (只发消息/播声音)。 */
    NONE("none"),

    /** 打开另一个菜单。 */
    OPEN("open"),

    /** 关闭当前菜单。 */
    CLOSE("close"),

    /** 上一页。 */
    PREV_PAGE("prev-page"),

    /** 下一页。 */
    NEXT_PAGE("next-page"),

    /** 返回上一级菜单。 */
    BACK("back"),

    /** 玩家身份执行指令。 */
    PLAYER_COMMAND("player-command"),

    /** 控制台身份执行指令。 */
    CONSOLE_COMMAND("console-command"),

    /** 给玩家物品。 */
    GIVE("give"),

    /** 刷新当前菜单 (重新构建)。 */
    REFRESH("refresh"),

    /** 宿主代码接管的动作 (机器按钮/图鉴分类等, 由 MenuSlotRole 决定)。 */
    HOST("host");

    companion object {

        private val ALIASES: Map<String, MenuActionType> = HashMap<String, MenuActionType>().also { map ->
            for (type in entries) {
                map[type.key] = type
                map[type.name.lowercase()] = type
            }
            map["command"] = PLAYER_COMMAND
            map["cmd"] = PLAYER_COMMAND
            map["player"] = PLAYER_COMMAND
            map["player_command"] = PLAYER_COMMAND
            map["console"] = CONSOLE_COMMAND
            map["console_command"] = CONSOLE_COMMAND
            map["op"] = CONSOLE_COMMAND
            map["next"] = NEXT_PAGE
            map["nextpage"] = NEXT_PAGE
            map["next_page"] = NEXT_PAGE
            map["previous"] = PREV_PAGE
            map["prev"] = PREV_PAGE
            map["prevpage"] = PREV_PAGE
            map["prev_page"] = PREV_PAGE
            map["return"] = BACK
            map["menu"] = OPEN
            map["open-menu"] = OPEN
            map["open_menu"] = OPEN
            map["exit"] = CLOSE
            map["quit"] = CLOSE
            map["reload"] = REFRESH
        }

        fun parse(raw: String?): MenuActionType? {
            val normalized = raw?.trim()?.lowercase()?.replace('_', '-')
            if (normalized.isNullOrEmpty()) return null
            ALIASES[normalized]?.let { return it }
            return ALIASES[normalized.replace('-', '_')]
        }
    }
}

/**
 * 菜单布局: 字符网格 + 字符 -> 槽位声明。
 *
 * 与 taboowiki `chest-menu` 的 `map()` 完全一致: 一个字符可以出现在任意多个格子上,
 * 它们共享同一份 [MenuSlot] 声明 (角色/外观/行为), 只是 [MenuSlot.index] 不同。
 */
data class MenuLayout(
    /** 布局字符行 (每行最多 9 字符; 不足右侧留空) */
    val rows: List<String> = emptyList(),
    /** 布局首行对应的库存行 (0 基) */
    val rowOffset: Int = 0,
    /** 字符 -> 声明 */
    val chars: Map<Char, MenuSlot> = emptyMap(),
    /** 手工声明的绝对槽位 (与布局叠加, 手工优先) */
    val explicit: List<MenuSlot> = emptyList(),
) {

    /** 每个字符出现过的全部槽位号 (按行优先顺序)。 */
    fun slotsOf(char: Char): List<Int> {
        val out = ArrayList<Int>()
        rows.forEachIndexed { rowIdx, line ->
            line.take(9).forEachIndexed { colIdx, ch ->
                if (ch == char) out.add((rowOffset + rowIdx) * 9 + colIdx)
            }
        }
        return out
    }

    /** 字符在布局里第一次出现的位置 (不存在返回 -1)。 */
    fun firstSlotOf(char: Char): Int = slotsOf(char).firstOrNull() ?: -1

    /** 字符 -> 全部槽位号 (空格与未声明字符不出现)。 */
    fun charToSlots(): Map<Char, List<Int>> {
        val out = LinkedHashMap<Char, MutableList<Int>>()
        rows.forEachIndexed { rowIdx, line ->
            line.take(9).forEachIndexed { colIdx, ch ->
                if (ch == ' ') return@forEachIndexed
                val index = (rowOffset + rowIdx) * 9 + colIdx
                val bucket = out[ch] ?: ArrayList<Int>().also { out[ch] = it }
                bucket.add(index)
            }
        }
        return out
    }

    /** 该位置对应的字符 (空格/越界返回 null)。 */
    fun charAt(index: Int): Char? {
        val row = index / 9 - rowOffset
        if (row < 0 || row >= rows.size) return null
        val col = index % 9
        val line = rows[row]
        if (col >= line.length) return null
        return line[col].takeIf { it != ' ' }
    }

    /**
     * 展开成"格子列表": 布局字符展开 (同字符多格) + 手工槽位覆盖。
     *
     * 同一个槽位既有布局又有手工声明时, 手工声明获胜 (显式优先)。
     */
    fun resolveSlots(): List<MenuSlot> {
        val byIndex = LinkedHashMap<Int, MenuSlot>()
        for ((char, indexes) in charToSlots()) {
            val decl = chars[char] ?: continue
            for (index in indexes) {
                byIndex[index] = decl.copy(index = index, char = char)
            }
        }
        for (slot in explicit) byIndex[slot.index] = slot
        return byIndex.values.sortedBy { it.index }
    }

    /** 该布局需要的最少行数。 */
    fun requiredRows(): Int = (rowOffset + rows.size).coerceAtLeast(1)

    companion object {

        private val RESERVED_SLOT_KEYS = setOf(
            "index", "slot", "slots", "chars", "char",
            "role", "type",
            "item", "template", "icon",
            "name", "lore", "item-model", "item_model", "custom-model-data", "custom_model_data", "amount",
            "action", "actions", "on-click", "on_click", "click",
            "machine-role", "machine_role", "slot-role", "slot_role",
            "filter", "filters",
            "can-input", "can_input", "can-output", "can_output",
        )

        /**
         * 解析布局段。
         *
         * 支持三种 `layout` 写法:
         *  - 字符串列表: `layout: ["#########", "#  I  O #"]`
         *  - 单段多行字符串: `layout: "#########\n#  I  O #"`
         *  - 带 `row-offset` 的完整段
         */
        fun parse(section: ConfigurationSection?): MenuLayout {
            if (section == null) return MenuLayout()

            val rows = ArrayList<String>()
            when (val raw = section.get("layout")) {
                is String -> raw.split('\n').forEach { rows.add(it.trimEnd('\r')) }
                is List<*> -> raw.forEach { line -> line?.toString()?.let { rows.add(it) } }
                else -> section.getStringList("rows").forEach { rows.add(it) }
            }

            val rowOffset = section.getInt("row-offset", section.getInt("row_offset", 0)).coerceIn(0, 5)

            val chars = LinkedHashMap<Char, MenuSlot>()

            // 1) `chars` 段: 字符 -> 角色名 或 完整声明
            // 用原始 Map 遍历: ConfigurationSection.getKeys() 会把键强转 String,
            // 而 SnakeYAML 可能把 `1:` / `true:` 这类键解析成 Integer/Boolean。
            val charsRaw = section.get("chars") as? Map<*, *>
            if (charsRaw != null) {
                for ((rawKey, value) in charsRaw) {
                    val ch = keyString(rawKey).firstOrNull() ?: continue
                    when {
                        value is String -> {
                            val role = MenuSlotRole.parse(value)
                            if (role != null) chars[ch] = MenuSlot(index = -1, char = ch, role = role)
                        }
                        value is Map<*, *> -> {
                            val slot = parseSlotMap(value, ch, index = -1)
                            if (slot != null) chars[ch] = slot
                        }
                    }
                }
            }

            // 2) `slots` 段: 既可写字符键 (`"#": {...}`) 也可写数字键 (`10: {...}`)
            // 注意: 数字键在 SnakeYAML 里是 Integer, 而 ConfigurationSection.getKeys()
            // 的实现会把键强转 String 直接抛 ClassCastException —— 因此这里用
            // getValues(false) 拿原始 Map 遍历, 键名一律走 keyString()。
            val explicit = ArrayList<MenuSlot>()
            val slotsRaw = section.get("slots") as? Map<*, *>
            if (slotsRaw != null) {
                for ((rawKey, rawValue) in slotsRaw) {
                    val key = keyString(rawKey)
                    val raw = rawValue
                    val asInt = key.trim().toIntOrNull()
                    if (asInt != null) {
                        val decl = when {
                            raw is String -> MenuSlot(
                                index = asInt,
                                role = MenuSlotRole.parse(raw) ?: MenuSlotRole.EMPTY,
                            )
                            raw is Map<*, *> -> parseSlotMap(raw, null, asInt)
                            else -> null
                        }
                        if (decl != null) explicit.add(decl)
                    } else if (key.length >= 1) {
                        val ch = key[0]
                        when {
                            raw is Map<*, *> -> {
                                val slot = parseSlotMap(raw, ch, index = -1)
                                if (slot != null) chars[ch] = slot
                            }
                            raw is String -> {
                                val role = MenuSlotRole.parse(raw)
                                if (role != null) chars[ch] = MenuSlot(index = -1, char = ch, role = role)
                            }
                        }
                    }
                }
            }

            // 3) 段内直接写的单字符键 (`"#": { ... }`) —— 同样走原始 Map, 避开
            //    ConfigurationSection.getKeys() 的 String 强转。
            val topRaw = section.getValues(false)
            for ((rawKey, rawValue) in topRaw) {
                val key = keyString(rawKey)
                if (RESERVED_SLOT_KEYS.contains(key)) continue
                if (key.length != 1) continue
                val raw = rawValue ?: continue
                val ch = key[0]
                when {
                    raw is String -> {
                        val role = MenuSlotRole.parse(raw)
                        if (role != null) chars[ch] = MenuSlot(index = -1, char = ch, role = role)
                    }
                    raw is Map<*, *> -> {
                        val slot = parseSlotMap(raw, ch, index = -1)
                        if (slot != null) chars[ch] = slot
                    }
                }
            }

            return MenuLayout(rows = rows, rowOffset = rowOffset, chars = chars, explicit = explicit)
        }

        /** 键名统一转成字符串 (SnakeYAML 可能给出 Integer/Boolean 等类型)。 */
        private fun keyString(key: Any?): String = key?.toString() ?: ""

        /** 解析一个槽位声明段。 */
        fun parseSlotDecl(section: ConfigurationSection, char: Char?, index: Int): MenuSlot {
            val role = MenuSlotRole.parse(section.getString("role") ?: section.getString("type"))
                ?: MenuSlotRole.DECORATION

            val machineRole = SlotRole.parse(
                section.getString("machine-role")
                    ?: section.getString("machine_role")
                    ?: section.getString("slot-role")
                    ?: section.getString("slot_role")
            )

            val filters = section.getStringList("filter") + section.getStringList("filters")

            return MenuSlot(
                index = index,
                char = char,
                role = role,
                item = firstText(section, "item", "template", "icon"),
                inlineName = section.getString("name")?.takeIf { it.isNotBlank() },
                inlineLore = section.getStringList("lore").takeIf { it.isNotEmpty() },
                inlineItemModel = firstText(section, "item-model", "item_model"),
                inlineCustomModelData = firstText(section, "custom-model-data", "custom_model_data")
                    ?.toIntOrNull(),
                inlineAmount = section.getString("amount")?.trim()?.toIntOrNull()?.coerceAtLeast(1),
                action = parseActionOf(section),
                machineRole = machineRole ?: role.toMachineRole(),
                filters = filters,
                canInput = section.getBoolean("can-input", section.getBoolean("can_input", true)),
                canOutput = section.getBoolean("can-output", section.getBoolean("can_output", true)),
            )
        }

        private fun firstText(section: ConfigurationSection, vararg keys: String): String? {
            for (key in keys) {
                val value = section.getString(key)?.trim()
                if (!value.isNullOrEmpty()) return value
            }
            return null
        }

        /** 解析 Map 形态的槽位声明 (单测/API 用)。 */
        fun parseSlotMap(map: Map<*, *>, char: Char?, index: Int): MenuSlot? {
            fun text(vararg keys: String): String? {
                for (key in keys) {
                    val value = map[key] ?: continue
                    val s = value.toString().trim()
                    if (s.isNotEmpty()) return s
                }
                return null
            }

            val role = MenuSlotRole.parse(text("role", "type")) ?: MenuSlotRole.DECORATION

            val lore: List<String>? = when (val raw = map["lore"]) {
                is List<*> -> raw.mapNotNull { it?.toString() }
                is String -> listOf(raw)
                else -> null
            }
            val filters: List<String> = when (val raw = map["filters"] ?: map["filter"]) {
                is List<*> -> raw.mapNotNull { it?.toString() }
                is String -> listOf(raw)
                else -> emptyList()
            }

            return MenuSlot(
                index = index,
                char = char,
                role = role,
                item = text("item", "template", "icon"),
                inlineName = text("name"),
                inlineLore = lore,
                inlineItemModel = text("item-model", "item_model"),
                inlineCustomModelData = text("custom-model-data", "custom_model_data")?.toIntOrNull(),
                inlineAmount = text("amount")?.toIntOrNull(),
                action = parseActionValue(map["action"] ?: map["on-click"] ?: map["click"]),
                machineRole = SlotRole.parse(text("machine-role", "machine_role", "slot-role")),
                filters = filters,
                canInput = text("can-input", "can_input")?.toBooleanStrictOrNull() ?: true,
                canOutput = text("can-output", "can_output")?.toBooleanStrictOrNull() ?: true,
            )
        }

        /** 从段里读 `action` / `on-click` / `actions`。 */
        fun parseActionOf(section: ConfigurationSection): MenuAction? {
            val nested = section.getConfigurationSection("action")
            if (nested != null) return parseActionSection(nested)

            val listActions = section.getStringList("actions")
            if (listActions.isNotEmpty()) return parseActionList(listActions)

            return parseActionValue(
                section.get("action") ?: section.get("on-click") ?: section.get("on_click") ?: section.get("click")
            )
        }

        /** 解析一个动作段。 */
        fun parseActionSection(section: ConfigurationSection): MenuAction? {
            val typeRaw = section.getString("type") ?: section.getString("action")
            val commands = section.getStringList("command") +
                section.getStringList("commands") +
                section.getStringList("console-command") +
                section.getStringList("player-command")
            val type: MenuActionType = MenuActionType.parse(typeRaw) ?: run {
                when {
                    !section.getString("menu").isNullOrBlank() -> MenuActionType.OPEN
                    commands.isNotEmpty() -> MenuActionType.PLAYER_COMMAND
                    !section.getString("item").isNullOrBlank() -> MenuActionType.GIVE
                    else -> return null
                }
            }
            return MenuAction(
                type = type,
                menu = section.getString("menu")?.trim()?.takeIf { it.isNotEmpty() },
                commands = commands.ifEmpty {
                    section.getString("command")?.let { listOf(it) } ?: emptyList()
                },
                message = section.getString("message")?.takeIf { it.isNotBlank() },
                sound = section.getString("sound")?.takeIf { it.isNotBlank() },
                permission = section.getString("permission")?.takeIf { it.isNotBlank() },
                item = section.getString("item")?.trim()?.takeIf { it.isNotEmpty() },
                amount = section.getInt("amount", 1).coerceAtLeast(1),
                page = section.getInt("page", -1),
                raw = typeRaw ?: type.key,
            )
        }

        /** 解析字符串/map 形态的动作。 */
        fun parseActionValue(raw: Any?): MenuAction? {
            return when (raw) {
                null -> null
                is String -> parseActionList(listOf(raw))
                is List<*> -> parseActionList(raw.mapNotNull { it?.toString() })
                is ConfigurationSection -> parseActionSection(raw)
                is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val map = raw as Map<String, Any?>
                    val typeRaw = map["type"]?.toString() ?: map["action"]?.toString()
                    val type = MenuActionType.parse(typeRaw)
                    if (type == null) {
                        null
                    } else {
                        val commands: List<String> = when (val c = map["command"] ?: map["commands"]) {
                            is List<*> -> c.mapNotNull { item -> item?.toString() }
                            is String -> listOf(c)
                            else -> emptyList()
                        }
                        MenuAction(
                            type = type,
                            menu = map["menu"]?.toString()?.takeIf { it.isNotBlank() },
                            commands = commands,
                            message = map["message"]?.toString()?.takeIf { it.isNotBlank() },
                            sound = map["sound"]?.toString()?.takeIf { it.isNotBlank() },
                            permission = map["permission"]?.toString()?.takeIf { it.isNotBlank() },
                            item = map["item"]?.toString()?.takeIf { it.isNotBlank() },
                            amount = map["amount"]?.toString()?.toIntOrNull() ?: 1,
                            page = map["page"]?.toString()?.toIntOrNull() ?: -1,
                            raw = typeRaw ?: "",
                        )
                    }
                }
                else -> null
            }
        }

        /**
         * 解析动作字符串列表。
         *
         * 支持的行内简写:
         *   `close` / `back` / `next-page` / `prev-page` / `refresh` / `none`
         *   `menu:shop`                打开菜单 shop
         *   `player-command: spawn`    玩家身份执行
         *   `console-command: say hi`  控制台身份执行
         *   `command: tellraw ...`     玩家身份执行 (简写)
         *   `give: material:diamond 4` 给物品
         *   `message: <green>好耶`      发送消息
         *   `sound: minecraft:ui.button.click`
         *
         * 多行时第一行是主动作, 其余行的指令/跳转会被串成一条动作链。
         */
        fun parseActionList(lines: List<String>): MenuAction? {
            val parsed = lines.mapNotNull { line -> parseActionLine(line) }
            if (parsed.isEmpty()) return null
            if (parsed.size == 1) return parsed[0]
            // 多条动作: 合成成指令链 (宿主按顺序执行), 用 raw 记录原文便于诊断
            val first = parsed[0]
            return first.copy(
                commands = parsed.flatMap { action -> actionCommandOf(action) },
                message = parsed.mapNotNull { it.message }.joinToString("\n").takeIf { it.isNotEmpty() },
                raw = lines.joinToString(" & "),
            )
        }

        /** 把一条动作转成"可顺序执行的指令列表" (用于动作链)。 */
        private fun actionCommandOf(action: MenuAction): List<String> {
            return when (action.type) {
                MenuActionType.PLAYER_COMMAND -> action.commands.map { "player:$it" }
                MenuActionType.CONSOLE_COMMAND -> action.commands.map { "console:$it" }
                MenuActionType.CLOSE -> listOf("close:")
                MenuActionType.BACK -> listOf("back:")
                MenuActionType.REFRESH -> listOf("refresh:")
                MenuActionType.NEXT_PAGE -> listOf("next-page:")
                MenuActionType.PREV_PAGE -> listOf("prev-page:")
                MenuActionType.OPEN -> listOfNotNull(action.menu?.let { "menu:$it" })
                MenuActionType.GIVE -> listOfNotNull(action.item?.let { "give:$it ${action.amount}" })
                else -> emptyList()
            }
        }

        /** 解析单行动作。 */
        fun parseActionLine(line: String): MenuAction? {
            val text = line.trim()
            if (text.isEmpty()) return null

            // 无参关键字
            val keyword = MenuActionType.parse(text)
            if (keyword != null) return MenuAction(type = keyword, raw = text)

            val colon = text.indexOf(':')
            if (colon < 0) return null
            val head = text.substring(0, colon).trim().lowercase()
            val body = text.substring(colon + 1).trim()

            // message / sound / permission 只是"附加属性", 单独出现时按 NONE 处理
            when (head) {
                "message", "msg" -> return MenuAction(type = MenuActionType.NONE, message = body, raw = text)
                "sound" -> return MenuAction(type = MenuActionType.NONE, sound = body, raw = text)
                "permission", "perm" -> return MenuAction(type = MenuActionType.NONE, permission = body, raw = text)
                else -> Unit
            }

            val type = MenuActionType.parse(head) ?: return null
            return when (type) {
                MenuActionType.OPEN -> MenuAction(type = MenuActionType.OPEN, menu = body, raw = text)
                MenuActionType.PLAYER_COMMAND ->
                    MenuAction(type = MenuActionType.PLAYER_COMMAND, commands = listOf(body), raw = text)
                MenuActionType.CONSOLE_COMMAND ->
                    MenuAction(type = MenuActionType.CONSOLE_COMMAND, commands = listOf(body), raw = text)
                MenuActionType.GIVE -> {
                    val parts = body.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    MenuAction(
                        type = MenuActionType.GIVE,
                        item = parts.getOrNull(0),
                        amount = parts.getOrNull(1)?.toIntOrNull() ?: 1,
                        raw = text,
                    )
                }
                else -> MenuAction(type = type, raw = text)
            }
        }
    }
}

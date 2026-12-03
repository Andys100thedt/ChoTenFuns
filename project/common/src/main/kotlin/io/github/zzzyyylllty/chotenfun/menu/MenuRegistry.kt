package io.github.zzzyyylllty.chotenfun.menu

/**
 * 菜单注册表 (与 `MachineDefinitionRegistry` / `CargoDefinitionRegistry` 同纪律:
 * LinkedHashMap + 覆盖式注册, 线程安全)。
 *
 * ## 两层查询
 *  - **[get]/[all]**: 全部已注册菜单 (文件 + API), 文件与 API 同 id 时以文件为准。
 *  - **[getOrFallback]/[firstOfKind]**: 便于宿主代码 "拿不到配置就用内置兜底",
 *    绝不让菜单缺失把玩法功能带崩。
 */
object MenuRegistry {

    private val definitions = LinkedHashMap<String, MenuDefinition>()

    /** 内置兜底菜单 (代码注册, 不随文件 reload 消失)。 */
    private val fallbacks = LinkedHashMap<String, MenuDefinition>()

    // ------------------------------------------------------------------ //
    // 注册
    // ------------------------------------------------------------------ //

    @Synchronized
    fun register(definition: MenuDefinition) {
        definitions[definition.id] = definition
    }

    /** 批量注册 (返回最终数量)。 */
    @Synchronized
    fun registerAll(batch: Iterable<MenuDefinition>): Int {
        batch.forEach { definitions[it.id] = it }
        return definitions.size
    }

    /** 注册内置兜底 (文件缺失时使用)。 */
    @Synchronized
    fun registerFallback(definition: MenuDefinition) {
        fallbacks[definition.id] = definition
    }

    /** 注销 (文件 reload 时删除已消失的菜单)。 */
    @Synchronized
    fun unregister(id: String): Boolean = definitions.remove(id) != null

    @Synchronized
    fun clear() {
        definitions.clear()
        fallbacks.clear()
    }

    /** 只清文件注册的内容 (兜底保留)。 */
    @Synchronized
    fun clearDefinitions() {
        definitions.clear()
    }

    // ------------------------------------------------------------------ //
    // 查询
    // ------------------------------------------------------------------ //

    fun get(id: String): MenuDefinition? = synchronized(this) { definitions[id] }

    /** 取菜单, 没有则退到内置兜底, 再没有返回 null。 */
    fun getOrFallback(id: String): MenuDefinition? =
        synchronized(this) { definitions[id] ?: fallbacks[id] }

    /** 全部已注册菜单 (含内部 id 排序, 便于 `/ctfmenu list` 输出稳定)。 */
    fun all(): List<MenuDefinition> = synchronized(this) { definitions.values.toList() }

    fun ids(): Set<String> = synchronized(this) { definitions.keys.toSet() }

    fun size(): Int = synchronized(this) { definitions.size }

    fun fallbackSize(): Int = synchronized(this) { fallbacks.size }

    /**
     * 按角色找菜单: 返回第一个包含该角色槽位的菜单。
     *
     * 这是"宿主代码不知道菜单叫什么"时的兜底入口 —— 例如机器菜单文件被改名,
     * 只要还有菜单声明了 `machine-slot`, 机器界面依然能用。
     */
    fun firstWithRole(role: MenuSlotRole): MenuDefinition? {
        val snapshot = all() + synchronized(this) { fallbacks.values.toList() }
        return snapshot.firstOrNull { it.firstSlotOfRole(role) >= 0 }
    }

    /** 按类型找菜单 (`chest` / `storable-chest` / ...)。 */
    fun firstOfType(type: String): MenuDefinition? = all().firstOrNull { it.type == type }
}

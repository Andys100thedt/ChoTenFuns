package io.github.zzzyyylllty.chotenfun.item

import io.github.zzzyyylllty.chotenfun.logger.fineS
import io.github.zzzyyylllty.chotenfun.logger.infoS
import io.github.zzzyyylllty.chotenfun.logger.warningS
import io.github.zzzyyylllty.sertraline.Sertraline
import io.github.zzzyyylllty.sertraline.event.SertralineAllFileLoadPostEvent
import org.bukkit.Bukkit
import taboolib.common.platform.event.SubscribeEvent

/**
 * Sertraline 物品源 —— 可选软依赖, 在 `SertralineAllFileLoadPostEvent` 里调用
 * `Sertraline.api().getAllItems()` 自动注册全部物品。
 *
 * 这里直接引用 Sertraline 的类型, 不使用反射: `build.gradle.kts` 以 `compileOnly`
 * 提供 `libs/Sertraline-3.13.0.0-api.jar`, 运行时由服务端的 Sertraline 提供。
 * 服务器没装 Sertraline 时, TabooLib 按方法参数的静态类型找不到事件类, 只会打一条
 * warning 并跳过该监听器 (EventBus.kt:39-56); 而 `sync()` 先做插件存在性判断,
 * 因此不会触发 `NoClassDefFoundError`。
 *
 * 物品构建仍交给 ItemBridge 的 `sertraline` provider (1.0.31 内置),
 * 本对象只负责「清单」: 让 `sertraline:<id>` 与裸 ID 能被识别成外部物品。
 */
object SertralineItemSource {

    /** 与 ItemBridge 内置 provider 同名的前缀, 配方里写作 `sertraline:ruby_sword`。 */
    const val PROVIDER: String = "sertraline"

    private const val PLUGIN_NAME = "Sertraline"

    /**
     * 小写 id -> Sertraline 中的原始 id (其 key 大小写敏感)。
     *
     * copy-on-write: 只整体替换引用, 不就地修改 —— 异步配方预热会在别的线程
     * 读它, 就地 clear + putAll 会让读者看到空表甚至抛 ConcurrentModificationException。
     */
    @Volatile
    private var registeredIds: Map<String, String> = emptyMap()

    @Volatile
    private var registered = false

    @Volatile
    private var enabled = false

    @Volatile
    private var includePrivate = false

    /** 由 config.yml 的 `sertraline` 段驱动; 关闭时本物品源整体失效。 */
    fun configure(enabled: Boolean, includePrivate: Boolean) {
        this.enabled = enabled
        this.includePrivate = includePrivate
        if (!enabled) {
            registeredIds = emptyMap()
            registered = false
        }
    }

    fun isEnabled(): Boolean = enabled

    /**
     * Sertraline 全量文件加载完成 (含 `/sertraline reload`) 后自动同步一次。
     *
     * `published = false` 表示这次加载失败、沿用了上一份可用数据, 此时同样同步,
     * 因为 `getAllItems()` 拿到的仍是完整可用的物品表。
     */
    @SubscribeEvent
    fun onSertralineAllFileLoadPost(event: SertralineAllFileLoadPostEvent) {
        if (!enabled) return
        sync(if (event.published) "file-load" else "file-load (not published, last-good)")
    }

    /**
     * 同步物品清单。
     *
     * @return 同步后的物品数量; Sertraline 未安装或本物品源被关闭时返回 -1。
     */
    fun sync(reason: String = "manual"): Int {
        if (!enabled) return -1
        if (Bukkit.getPluginManager().getPlugin(PLUGIN_NAME) == null) {
            // 没装 Sertraline: 不碰 Sertraline 的任何类, 只清空本清单
            registeredIds = emptyMap()
            registered = false
            return -1
        }
        return applyItems(fetchAllItems(), reason)
    }

    /**
     * 用给定 id 集合刷新清单, 返回收录后的数量。
     *
     * 与 Sertraline 运行时解耦, 便于单元测试直接喂数据。
     */
    internal fun applyItems(all: Collection<String>, reason: String = "manual"): Int {
        if (!enabled) return -1
        val next = LinkedHashMap<String, String>()
        var skipped = 0
        for (id in all) {
            if (id.isBlank()) continue
            // `__` 前缀是 Sertraline 内部/私人物品, 默认不暴露给配方
            if (!includePrivate && id.startsWith("__")) {
                skipped++
                continue
            }
            next[id.lowercase()] = id
        }
        val previousCount = registeredIds.size
        registeredIds = next
        registered = true
        if (previousCount != next.size) {
            safeLog {
                infoS(
                    "Sertraline item source ready ($reason): ${next.size} item(s)" +
                        if (skipped > 0) ", $skipped private item(s) skipped" else ""
                )
            }
        } else {
            safeLog { fineS("Sertraline item source re-synced ($reason): ${next.size} item(s)") }
        }
        return next.size
    }

    /** 读取 `Sertraline.api().getAllItems()`; 失败只记日志并返回空表。 */
    private fun fetchAllItems(): Set<String> {
        return runCatching {
            Sertraline.api().getAllItems().keys.toSet()
        }.onFailure {
            val reason = it.message
            safeLog { warningS("Sertraline item source unavailable: $reason") }
        }.getOrDefault(emptySet())
    }

    fun has(id: String): Boolean = enabled && id.isNotEmpty() && registeredIds.containsKey(id.lowercase())

    /** Sertraline 中的原始 id (保留大小写), 找不到返回 null。 */
    fun originalId(id: String): String? = if (enabled) registeredIds[id.lowercase()] else null

    fun ids(): Set<String> = if (enabled) registeredIds.values.toSet() else emptySet()

    fun isRegistered(): Boolean = enabled && registered

    internal fun resetForTest() {
        registeredIds = emptyMap()
        registered = false
        enabled = false
        includePrivate = false
    }

    /**
     * 记录日志是尽力而为: langLog 的 `xxxS` 依赖 TabooLib 平台服务,
     * 在单元测试或平台服务就绪前调用会抛 `PlatformExecutor not found`,
     * 日志失败绝不能把业务逻辑拖成异常。
     */
    private inline fun safeLog(block: () -> Unit) {
        runCatching(block)
    }
}

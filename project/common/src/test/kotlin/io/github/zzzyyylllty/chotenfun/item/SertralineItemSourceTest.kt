package io.github.zzzyyylllty.chotenfun.item

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sertraline 物品源清单的纯逻辑测试。
 *
 * 测试环境没有 Bukkit / TabooLib 运行时, 因此只验证"清单"这一层:
 * [SertralineItemSource.applyItems] 与开关语义。事件订阅、`Sertraline.api()`
 * 调用由运行期负责, 这里不触碰任何 Sertraline 类型。
 */
class SertralineItemSourceTest {

    @AfterTest
    fun tearDown() {
        SertralineItemSource.resetForTest()
    }

    @Test
    fun `provider name is the key prefix`() {
        assertEquals("sertraline", SertralineItemSource.PROVIDER)
    }

    @Test
    fun `unregistered source reports no ids`() {
        assertFalse(SertralineItemSource.isRegistered())
        assertTrue(SertralineItemSource.ids().isEmpty())
        assertFalse(SertralineItemSource.has("ruby_stew"))
    }

    @Test
    fun `freshly loaded source is disabled until configured`() {
        // 默认关闭: 只有读到 config.yml 的 sertraline.enabled 才启用,
        // 避免服务器没装 Sertraline 时多做无用功。
        assertFalse(SertralineItemSource.isEnabled())
        assertFalse(SertralineItemSource.isRegistered())
    }

    @Test
    fun `applyItems registers lowercase lookup and keeps original case`() {
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        val count = SertralineItemSource.applyItems(listOf("Ruby_Stew", "iron_dust"), "test")

        assertEquals(2, count)
        assertTrue(SertralineItemSource.isRegistered())
        // 查找大小写不敏感, 但保留 Sertraline 里的原始写法
        assertTrue(SertralineItemSource.has("ruby_stew"))
        assertTrue(SertralineItemSource.has("RUBY_STEW"))
        assertEquals("Ruby_Stew", SertralineItemSource.originalId("ruby_stew"))
        assertEquals(setOf("Ruby_Stew", "iron_dust"), SertralineItemSource.ids())
    }

    @Test
    fun `applyItems skips private items by default`() {
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        SertralineItemSource.applyItems(listOf("public_item", "__internal"), "test")

        assertTrue(SertralineItemSource.has("public_item"))
        assertFalse(SertralineItemSource.has("__internal"))
        assertNull(SertralineItemSource.originalId("__internal"))
    }

    @Test
    fun `applyItems keeps private items when configured`() {
        SertralineItemSource.configure(enabled = true, includePrivate = true)
        SertralineItemSource.applyItems(listOf("public_item", "__internal"), "test")

        assertTrue(SertralineItemSource.has("__internal"))
    }

    @Test
    fun `applyItems drops blank ids and resyncs to the new snapshot`() {
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        SertralineItemSource.applyItems(listOf("a", " ", "", "b"), "test")
        assertEquals(2, SertralineItemSource.ids().size)

        // 再同步一次: 清单被整体替换, 而不是累加
        assertEquals(1, SertralineItemSource.applyItems(listOf("c"), "test"))
        assertTrue(SertralineItemSource.ids().containsAll(setOf("c")))
        assertFalse(SertralineItemSource.has("a"))
    }

    @Test
    fun `applyItems on empty input marks source registered but empty`() {
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        assertEquals(0, SertralineItemSource.applyItems(emptyList(), "test"))
        assertTrue(SertralineItemSource.isRegistered())
        assertTrue(SertralineItemSource.ids().isEmpty())
    }

    @Test
    fun `disabling the source clears the catalogue`() {
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        SertralineItemSource.applyItems(listOf("ruby_stew"), "test")
        assertTrue(SertralineItemSource.has("ruby_stew"))

        SertralineItemSource.configure(enabled = false, includePrivate = false)
        assertFalse(SertralineItemSource.isEnabled())
        assertFalse(SertralineItemSource.isRegistered())
        assertFalse(SertralineItemSource.has("ruby_stew"))
        assertTrue(SertralineItemSource.ids().isEmpty())
    }

    @Test
    fun `disabled source refuses to sync and to register items`() {
        SertralineItemSource.configure(enabled = false, includePrivate = false)
        assertEquals(-1, SertralineItemSource.sync("test"))
        assertEquals(-1, SertralineItemSource.applyItems(listOf("ruby_stew"), "test"))
        assertFalse(SertralineItemSource.isRegistered())
        assertFalse(SertralineItemSource.has("ruby_stew"))
    }

    @Test
    fun `uninstalled Sertraline never registers items`() {
        // 测试环境没有 Bukkit 插件管理器, `sync` 会在 `getPlugin` 处失败并返回 -1;
        // 关键是它不得登记任何物品, 也不得抛出未捕获异常。
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        runCatching { SertralineItemSource.sync("test") }

        assertFalse(SertralineItemSource.isRegistered())
        assertTrue(SertralineItemSource.ids().isEmpty())
    }

    @Test
    fun `resetForTest clears registered flag and ids`() {
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        SertralineItemSource.applyItems(listOf("a"), "test")

        SertralineItemSource.resetForTest()
        assertFalse(SertralineItemSource.isEnabled())
        assertFalse(SertralineItemSource.isRegistered())
        assertFalse(SertralineItemSource.has("a"))
    }

    @Test
    fun `re-enabling restores default behaviour`() {
        SertralineItemSource.configure(enabled = false, includePrivate = false)
        SertralineItemSource.configure(enabled = true, includePrivate = false)
        assertTrue(SertralineItemSource.isEnabled())
    }
}

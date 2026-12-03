package io.github.zzzyyylllty.chotenfun.item

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/**
 * ItemPredicate 配置层测试。
 *
 * 注意: 单元测试环境没有 Bukkit 运行时, ItemStack/ItemTag 不可用,
 * 因此这里只验证**配置状态** (键顺序与开关), 不构建真实物品。
 * getChoTenId() 的 NBT 读取路径需要真实服务端, 由集成测试覆盖。
 */
class ItemPredicateTest {

    @AfterTest
    fun tearDown() {
        ItemPredicate.reset()
    }

    @Test
    fun `default keys are external first then builtin`() {
        ItemPredicate.reset()
        assertEquals(listOf("sertraline_id", "chotenfuns.id"), ItemTagKeys.idKeys)
    }

    @Test
    fun `load applies configured order verbatim`() {
        ItemPredicate.load(listOf("sertraline_id", "chotenfuns.id"), true)
        assertEquals(listOf("sertraline_id", "chotenfuns.id"), ItemTagKeys.idKeys)
    }

    @Test
    fun `order is preserved so first key wins`() {
        ItemPredicate.load(listOf("chotenfuns.id", "sertraline_id"), true)
        assertEquals("chotenfuns.id", ItemTagKeys.idKeys.first())
    }

    @Test
    fun `single custom key is accepted`() {
        ItemPredicate.load(listOf("my_lib_id"), true)
        assertEquals(listOf("my_lib_id"), ItemTagKeys.idKeys)
    }

    @Test
    fun `blank entries are dropped`() {
        ItemPredicate.load(listOf("sertraline_id", "  ", "", "chotenfuns.id"), true)
        assertEquals(listOf("sertraline_id", "chotenfuns.id"), ItemTagKeys.idKeys)
    }

    @Test
    fun `entries are trimmed`() {
        ItemPredicate.load(listOf("  sertraline_id  "), true)
        assertEquals(listOf("sertraline_id"), ItemTagKeys.idKeys)
    }

    @Test
    fun `duplicates are removed keeping first occurrence`() {
        ItemPredicate.load(listOf("a", "b", "a"), true)
        assertEquals(listOf("a", "b"), ItemTagKeys.idKeys)
    }

    @Test
    fun `empty list falls back to defaults`() {
        ItemPredicate.load(emptyList(), true)
        assertEquals(ItemPredicate.DEFAULT_ID_KEYS, ItemTagKeys.idKeys)
    }

    @Test
    fun `null list falls back to defaults`() {
        ItemPredicate.load(null, true)
        assertEquals(ItemPredicate.DEFAULT_ID_KEYS, ItemTagKeys.idKeys)
    }

    @Test
    fun `all-blank list falls back to defaults`() {
        ItemPredicate.load(listOf("", "   "), true)
        assertEquals(ItemPredicate.DEFAULT_ID_KEYS, ItemTagKeys.idKeys)
    }

    @Test
    fun `write-builtin-id defaults to true and can be disabled`() {
        ItemPredicate.reset()
        assertTrue(ItemTagKeys.writeBuiltinId)

        ItemPredicate.load(listOf("sertraline_id"), writeBuiltinId = false)
        assertFalse(ItemTagKeys.writeBuiltinId)

        ItemPredicate.load(listOf("sertraline_id"), writeBuiltinId = true)
        assertTrue(ItemTagKeys.writeBuiltinId)
    }

    @Test
    fun `disabling builtin write does not remove it from read keys`() {
        // 关闭写入不应影响读取列表: 老存档物品仍需能被识别
        ItemPredicate.load(listOf("sertraline_id", "chotenfuns.id"), writeBuiltinId = false)
        assertFalse(ItemTagKeys.writeBuiltinId)
        assertTrue(ItemTagKeys.idKeys.contains("chotenfuns.id"))
    }
}

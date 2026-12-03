package io.github.zzzyyylllty.chotenfun.item

import io.github.zzzyyylllty.chotenfun.machine.MachineSlot
import io.github.zzzyyylllty.chotenfun.machine.SlotRole
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ItemKey 解析层测试。
 *
 * 注意: 单元测试环境没有 Bukkit 运行时, `Material.matchMaterial` 与 `ItemStack`
 * 都不可用, 因此这里只断言**纯字符串**层面的行为 (前缀识别 / 归一化 / 未挂钩源
 * 不被误判)。实际构建路径需在服务端验证。
 */
class ItemKeyTest {

    @Test
    fun `blank and null parse to null`() {
        assertNull(ItemKey.parse(null))
        assertNull(ItemKey.parse(""))
        assertNull(ItemKey.parse("   "))
    }

    @Test
    fun `unhooked provider prefix is not treated as external`() {
        // 未挂钩的 provider 名不能被认成外部源, 否则任何拼错的前缀都会变成一个
        // 永远构建失败的 External, 排查时看不出真正的问题。
        val key = ItemKey.parse("nosuchprovider:someid")
        assertTrue(key !is ItemKey.External, "unhooked provider must not be External, got $key")
    }

    @Test
    fun `external key canonical format is provider colon id`() {
        assertEquals("itemsadder:ruby_sword", ItemKey.External("itemsadder", "ruby_sword").canonical)
    }

    @Test
    fun `external canonical is case preserved as given`() {
        // provider/id 由 ItemKey.External 的构造方 (解析层) 负责小写化 provider;
        // 此处验证 canonical 的拼接格式本身。
        assertEquals("oraxen:mypickaxe", ItemKey.External("oraxen", "mypickaxe").canonical)
    }

    @Test
    fun `choten canonical uses fullId namespace`() {
        assertEquals("chotenfuns:ruby", ItemKey.ChoTen(ChoTenItem(id = "ruby", material = "DIAMOND")).canonical)
    }

    @Test
    fun `choten item with explicit namespace keeps it`() {
        assertEquals(
            "chotenfuns:ruby",
            ItemKey.ChoTen(ChoTenItem(id = "chotenfuns:ruby", material = "DIAMOND")).canonical,
        )
    }

    @Test
    fun `unknown canonical lowercases raw`() {
        assertEquals("bogus:thing", ItemKey.Unknown("  BOGUS:Thing ").canonical)
    }

    @Test
    fun `external build fails cleanly when source not hooked`() {
        // 未挂钩时 build 必须返回 null 而不是抛异常 (机器 tick / 物流热路径)
        val key = ItemKey.External("nosuchprovider", "someid")
        assertNull(key.build(1))
        assertNull(key.buildSample())
    }

    @Test
    fun `unknown build returns null`() {
        assertNull(ItemKey.Unknown("whatever").build(1))
    }
}

/**
 * 归一化兼容性测试: 接入外部物品源后, 老配置 (`material:` / `chotenfuns:` / 裸材质名)
 * 的归一化结果必须一字不变。
 */
class ItemKeyNormalizationCompatTest {

    @Test
    fun `slot normalizeKey keeps old behavior`() {
        assertEquals("material:iron_ore", MachineSlot.normalizeKey("material:iron_ore"))
        assertEquals("material:iron_ore", MachineSlot.normalizeKey("minecraft:iron_ore"))
        assertEquals("material:iron_ore", MachineSlot.normalizeKey("MATERIAL:IRON_ORE"))
        assertEquals("chotenfuns:ruby", MachineSlot.normalizeKey("chotenfuns:ruby"))
        assertEquals("chotenfuns:ruby", MachineSlot.normalizeKey("ChoTenFuns:Ruby"))
    }

    @Test
    fun `slot normalizeKey passes through provider keys`() {
        // 关键点: normalizeKey 不能把未知前缀改写成 material:, 否则外部源 key 会被
        // 悄悄变成一个不存在的原版材质。它只做 lowercase。
        assertEquals("itemsadder:ruby_sword", MachineSlot.normalizeKey("itemsadder:ruby_sword"))
        assertEquals("oraxen:mypickaxe", MachineSlot.normalizeKey("oraxen:MyPickaxe"))
    }

    @Test
    fun `slot filter matches provider key`() {
        val slot = MachineSlot(0, SlotRole.INPUT, filter = listOf("itemsadder:ruby_sword"))
        assertTrue(slot.accepts("itemsadder:ruby_sword"))
        assertTrue(!slot.accepts("oraxen:ruby_sword"))
    }

    @Test
    fun `slot filter still matches legacy keys`() {
        val slot = MachineSlot(0, SlotRole.INPUT, filter = listOf("material:iron_ore"))
        assertTrue(slot.accepts("material:iron_ore"))
        assertTrue(slot.accepts("MINECRAFT:IRON_ORE"))
        assertTrue(!slot.accepts("itemsadder:iron_ore"))
    }

    @Test
    fun `unfiltered slot accepts provider key`() {
        assertTrue(MachineSlot(1, SlotRole.INPUT).accepts("itemsadder:ruby_sword"))
    }
}

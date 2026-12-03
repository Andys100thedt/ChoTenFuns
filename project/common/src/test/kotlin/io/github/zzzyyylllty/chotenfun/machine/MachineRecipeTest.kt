package io.github.zzzyyylllty.chotenfun.machine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MachineRecipeTest {

    @Test
    fun `parse item with amount suffix`() {
        val item = RecipeItem.parse("material:iron_ore*3")
        assertEquals("material:iron_ore", item.key)
        assertEquals(3, item.amount)
        assertEquals("material:iron_ore", item.normalized)
    }

    @Test
    fun `parse item without amount defaults to one`() {
        val item = RecipeItem.parse("chotenfuns:ruby")
        assertEquals(1, item.amount)
    }

    @Test
    fun `energy per tick rounds up`() {
        assertEquals(3L, MachineRecipe(
            id = "r", machineType = "m", inputs = listOf(RecipeItem("material:a", 1)),
            output = "material:b", durationTicks = 100L, energyCost = 201L
        ).energyPerTick)
        assertEquals(0L, MachineRecipe(
            id = "r2", machineType = "m", inputs = listOf(RecipeItem("material:a", 1)),
            output = "material:b", durationTicks = 100L, energyCost = 0L
        ).energyPerTick)
    }

    @Test
    fun `match finds recipe with sufficient inputs`() {
        MachineRecipeManager.clear()
        MachineRecipeManager.register(MachineRecipe(
            id = "smelt", machineType = "furnace",
            inputs = listOf(RecipeItem("material:iron_ore", 2)),
            output = "material:iron_ingot",
        ))
        val inputSlot = MachineSlot(0, SlotRole.INPUT)
        val recipe = MachineRecipeManager.match(
            "furnace", listOf(inputSlot), emptyList(),
            { if (it == 0) "material:iron_ore" else null },
            { if (it == 0) 2 else 0 }
        )
        assertNotNull(recipe)
        assertEquals("smelt", recipe.id)
    }

    @Test
    fun `match rejects insufficient inputs`() {
        MachineRecipeManager.clear()
        MachineRecipeManager.register(MachineRecipe(
            id = "smelt", machineType = "furnace",
            inputs = listOf(RecipeItem("material:iron_ore", 2)),
            output = "material:iron_ingot",
        ))
        val inputSlot = MachineSlot(0, SlotRole.INPUT)
        val recipe = MachineRecipeManager.match(
            "furnace", listOf(inputSlot), emptyList(),
            { if (it == 0) "material:iron_ore" else null },
            { 1 }
        )
        assertNull(recipe)
    }

    @Test
    fun `match spreads across multiple slots`() {
        MachineRecipeManager.clear()
        MachineRecipeManager.register(MachineRecipe(
            id = "ruby", machineType = "furnace",
            inputs = listOf(RecipeItem("chotenfuns:ruby_chunk", 4)),
            output = "chotenfuns:ruby",
        ))
        val a = MachineSlot(0, SlotRole.INPUT)
        val b = MachineSlot(1, SlotRole.INPUT)
        val recipe = MachineRecipeManager.match(
            "furnace", listOf(a, b), emptyList(),
            { if (it == 0) "chotenfuns:ruby_chunk" else if (it == 1) "chotenfuns:ruby_chunk" else null },
            { if (it == 0) 2 else if (it == 1) 2 else 0 }
        )
        assertNotNull(recipe)
    }

    @Test
    fun `higher priority wins`() {
        MachineRecipeManager.clear()
        MachineRecipeManager.register(MachineRecipe(
            id = "plain", machineType = "m",
            inputs = listOf(RecipeItem("material:x", 1)),
            output = "material:out",
        ))
        MachineRecipeManager.register(MachineRecipe(
            id = "catalyzed", machineType = "m",
            inputs = listOf(RecipeItem("material:x", 1)),
            output = "material:out2",
            catalyst = RecipeItem("material:cat", 1),
            priority = 5,
        ))
        val slot = MachineSlot(0, SlotRole.INPUT)
        val cat = MachineSlot(1, SlotRole.CATALYST)
        // 无催化剂 -> 只有 plain 可匹配 (催化剂槽为空不拦截)
        val noCat = MachineRecipeManager.match("m", listOf(slot), listOf(cat),
            { if (it == 0) "material:x" else null }, { 1 })
        assertEquals("plain", noCat?.id)
        // 有催化剂 -> catalyzed 优先
        val withCat = MachineRecipeManager.match("m", listOf(slot), listOf(cat),
            { if (it == 0) "material:x" else if (it == 1) "material:cat" else null }, { 1 })
        assertEquals("catalyzed", withCat?.id)
    }
}

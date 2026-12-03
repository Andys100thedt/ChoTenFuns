package io.github.zzzyyylllty.chotenfun.content

import io.github.zzzyyylllty.chotenfun.item.ChoTenItem
import io.github.zzzyyylllty.chotenfun.machine.MachineDefinition
import io.github.zzzyyylllty.chotenfun.machine.MachineDefinitionRegistry
import io.github.zzzyyylllty.chotenfun.machine.MachineFileParser
import io.github.zzzyyylllty.chotenfun.machine.MachineRecipe
import io.github.zzzyyylllty.chotenfun.machine.MemoryConfigurationSection
import io.github.zzzyyylllty.chotenfun.machine.MachineType
import io.github.zzzyyylllty.chotenfun.machine.SlotRole
import io.github.zzzyyylllty.chotenfun.recipe.ChoTenRecipe
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 内置内容回归测试: 断言 [ChoTenContent] 的纯数据表 (物品/分类/配方) 与
 * `resources/machines/` 下 yml 声明的机器/机器配方 (数量 + 关键取值)。
 *
 * 机器改走 YML 文件注册后, 这些用例是护栏: 用 [MachineFileParser] +
 * [MemoryConfigurationSection] 离线解析资源里的 yml (解析路径只依赖 TabooLib
 * 的 ConfigurationSection 接口, 不触碰 Bukkit / nightconfig), 断言解析结果与
 * 预期一致。线上路径 [io.github.zzzyyylllty.chotenfun.machine.MachineFileLoader]
 * 委托同一个 [MachineFileParser], 解析语义一致。
 *
 * 环境限制: 单元测试没有 Bukkit 运行时, 因此**只读数据与解析结果, 不调
 * `registerAll()` / `MachineFileLoader.loadDefault()`** (后者要 getDataFolder)。
 * 与 [io.github.zzzyyylllty.chotenfun.item.ItemKeyTest] 的约定一致。
 */
class ChoTenContentTest {

    companion object {
        /** 解析资源里全部内置机器 yml (含嵌套子目录), 离线可跑。 */
        private val machinesDir: File by lazy {
            val url = ChoTenContentTest::class.java.classLoader.getResource("machines")
                ?: error("resources/machines 目录缺失")
            File(url.toURI())
        }

        /** 离线解析机器 yml (根节点 = 机器 id)。 */
        private fun parseMachineFile(file: File): Pair<List<MachineDefinition>, List<MachineRecipe>> {
            val config = MemoryConfigurationSection.fromFile(file)
            val machines = ArrayList<MachineDefinition>()
            val recipes = ArrayList<MachineRecipe>()
            for (id in config.getKeys(false)) {
                val section = config.getConfigurationSection(id) ?: continue
                val definition = MachineFileParser.parseMachine(id, section)
                machines += definition
                recipes += MachineFileParser.parseRecipes(definition, section, file.name)
            }
            return machines to recipes
        }

        val machines: List<MachineDefinition> by lazy {
            machinesDir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("yml", "yaml") }
                .sortedBy { it.relativeTo(machinesDir).path }
                .flatMap { parseMachineFile(it).first }
                .toList()
        }

        val machineRecipes: List<MachineRecipe> by lazy {
            machinesDir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("yml", "yaml") }
                .sortedBy { it.relativeTo(machinesDir).path }
                .flatMap { parseMachineFile(it).second }
                .toList()
        }
    }

    /** 按 id 取内置机器定义。 */
    private fun def(id: String): MachineDefinition =
        assertNotNull(machines.firstOrNull { it.id == id }, "机器 $id 缺失")

    /** 按 id 取内置机器配方。 */
    private fun recipe(id: String): MachineRecipe =
        assertNotNull(machineRecipes.firstOrNull { it.id == id }, "机器配方 $id 缺失")

    /** 按 fullId 取内置物品。 */
    private fun item(id: String): ChoTenItem =
        assertNotNull(ChoTenContent.items.firstOrNull { it.fullId == id || it.path == id }, "物品 $id 缺失")

    // ------------------------------------------------------------------ //
    // 数量
    // ------------------------------------------------------------------ //

    @Test
    fun `built in content matches the original yml counts`() {
        assertEquals(5, ChoTenContent.categories.size, "categories.yml 有 5 个分类")
        assertEquals(17, ChoTenContent.items.size, "items/example.yml 有 17 个物品")
        assertEquals(4, ChoTenContent.recipeTypes.size, "recipe_types.yml 有 4 种配方类型")
        assertEquals(4, ChoTenContent.recipes.size, "recipes/example.yml 有 4 条图鉴配方")
        assertEquals(10, machines.size, "machines/ 下有 10 台机器")
        assertEquals(37, machineRecipes.size, "machines/ 下有 37 条机器配方 (2+5+8+4+2+8+8)")
    }

    @Test
    fun `machine files support nested folders`() {
        // 内置资源刻意放进子目录, 验证递归扫描能解析到 (不嵌套时这里拿不到全部机器)
        val ids = machines.map { it.id }.toSet()
        listOf(
            "electric_furnace", "electric_crusher", "electric_grinder",
            "electric_compressor", "electric_assembler", "water_collector", "arc_furnace",
            "coal_generator", "fuel_generator", "solar_generator",
        ).forEach { assertTrue(it in ids, "机器 $it 缺失") }
    }

    @Test
    fun `recipe types are declared`() {
        assertEquals(
            setOf("crafting_table", "furnace", "smithing_table", "ruby_forge"),
            ChoTenContent.recipeTypes.map { it.id }.toSet()
        )
    }

    @Test
    fun `ids are unique within each content table`() {
        listOf(
            "categories" to ChoTenContent.categories.map { it.id },
            "items" to ChoTenContent.items.map { it.fullId },
            "recipeTypes" to ChoTenContent.recipeTypes.map { it.id },
            "machines" to machines.map { it.id },
            "machineRecipes" to machineRecipes.map { it.id },
        ).forEach { (name, ids) ->
            assertEquals(ids.size, ids.toSet().size, "$name 里有重复 id")
        }
    }

    // ------------------------------------------------------------------ //
    // 物品
    // ------------------------------------------------------------------ //

    @Test
    fun `items keep material and category from the yml`() {
        val expected = mapOf(
            "ruby_sword" to ("NETHERITE_SWORD" to "weapons"),
            "ruby" to ("RED_DYE" to "materials"),
            "ruby_pickaxe" to ("NETHERITE_PICKAXE" to "tools"),
            "ruby_stew" to ("SUSPICIOUS_STEW" to "food"),
            "ruby_chunk" to ("REDSTONE" to "materials"),
            "iron_dust" to ("GUNPOWDER" to "materials"),
            "gold_dust" to ("GLOWSTONE_DUST" to "materials"),
            "dust_dust" to ("SUGAR" to "materials"),
            "copper_dust" to ("RED_SAND" to "materials"),
            "netherite_scrap_dust" to ("BROWN_DYE" to "materials"),
            "iron_plate" to ("IRON_INGOT" to "materials"),
            "gold_plate" to ("GOLD_INGOT" to "materials"),
            "copper_plate" to ("COPPER_INGOT" to "materials"),
            "iron_gear" to ("SHEARS" to "materials"),
            "advanced_gear" to ("FLOWER_BANNER_PATTERN" to "materials"),
            "circuit_basic" to ("REPEATER" to "materials"),
            "circuit_advanced" to ("COMPARATOR" to "materials"),
        )
        expected.forEach { (path, pair) ->
            val item = item(path)
            assertNotNull(item, "物品 $path 未注册")
            assertEquals(pair.first, item.material, "$path 材质不符")
            assertEquals(pair.second, item.category, "$path 分类不符")
        }
    }

    @Test
    fun `ruby_sword keeps model data enchant glow and unbreakable`() {
        val sword = assertNotNull(item("ruby_sword"))
        assertEquals(1001, sword.customModelData)
        assertEquals("chotenfuns:item/ruby_sword", sword.itemModel)
        assertTrue(sword.glint)
        assertTrue(sword.unbreakable)
        assertEquals(4, sword.lore.size, "红宝石之剑有 4 行 lore (含空行)")
        assertEquals("", sword.lore[1], "第 2 行是空行")
    }

    @Test
    fun `items use the chotenfuns namespace by default`() {
        assertEquals("chotenfuns:ruby", item("ruby")?.fullId)
    }

    // ------------------------------------------------------------------ //
    // 图鉴配方
    // ------------------------------------------------------------------ //

    @Test
    fun `ruby_sword pattern expands to the expected nine slots`() {
        val recipe = assertNotNull(
            ChoTenRecipe.fromPattern(
                " R / R / I ",
                mapOf("R" to "chotenfuns:ruby", "I" to "material:stick"),
            ),
            "pattern 应能展开",
        )
        assertEquals(
            listOf(
                "", "chotenfuns:ruby", "",
                "", "chotenfuns:ruby", "",
                "", "material:stick", "",
            ),
            recipe.ingredients,
        )
    }

    @Test
    fun `blank and underscore are empty slots`() {
        val single = assertNotNull(ChoTenRecipe.fromPattern("_X_", mapOf("X" to "material:coal")))
        assertEquals("material:coal", single.ingredients[1], "行内第 2 格")
        assertEquals(8, single.ingredients.count { it.isEmpty() })
        // 空格与下划线都算空格子
        val spaced = assertNotNull(ChoTenRecipe.fromPattern(" X ", mapOf("X" to "material:coal")))
        assertEquals(single.ingredients, spaced.ingredients, "空格与下划线等价")
        // 短行按 (3-size)/2 向左取整居中
        val short = assertNotNull(ChoTenRecipe.fromPattern("X", mapOf("X" to "material:coal")))
        assertEquals("material:coal", short.ingredients[1], "单格行居中到中间")
    }

    // ------------------------------------------------------------------ //
    // 机器定义 (解析自 machines/*.yml)
    // ------------------------------------------------------------------ //

    @Test
    fun `machines keep energy settings from the yml`() {
        val furnace = assertNotNull(def("electric_furnace"))
        assertEquals(5_000L, furnace.energyCapacity)
        assertEquals(40L, furnace.maxDrawPerTick)
        assertEquals(1L, furnace.idleDrain)
        assertEquals(1_200L, furnace.idleTimeout)

        val arc = assertNotNull(def("arc_furnace"))
        assertEquals(MachineType.VARIABLE, arc.type)
        assertEquals(30_000L, arc.energyCapacity)
        assertEquals(200L, arc.maxDrawPerTick)
    }

    @Test
    fun `generators do not store energy`() {
        listOf("coal_generator", "fuel_generator", "solar_generator").forEach { id ->
            val generator = assertNotNull(def(id), "$id 未注册")
            assertEquals(0L, generator.energyCapacity, "$id 不应自储电")
            assertEquals(0L, generator.maxDrawPerTick, "$id 不应从电网取电")
        }
    }

    @Test
    fun `coal generator fuels match the yml`() {
        val generator = assertNotNull(def("coal_generator"))
        assertEquals(20L, generator.generationPerTick)
        fun fuel(key: String) = assertNotNull(generator.fuelFor(key), "燃料 $key 缺失")
        assertEquals(160L, fuel("material:coal").burnTicks)
        assertEquals(160L, fuel("material:charcoal").burnTicks)
        assertEquals(1_600L, fuel("material:coal_block").burnTicks)
        assertEquals(240L, fuel("material:blaze_rod").burnTicks)
        assertEquals("material:blaze_powder", fuel("material:blaze_rod").byproduct)
        assertEquals(2_000L, fuel("material:lava_bucket").burnTicks)
        assertEquals("material:bucket", fuel("material:lava_bucket").output)
    }

    @Test
    fun `fuel generator uses the dynamic fuel type and per fuel generation`() {
        val generator = assertNotNull(def("fuel_generator"))
        assertEquals(MachineType.DYNAMIC_FUEL, generator.type, "yml 写的 dynamic 应解析到代码枚举")
        assertEquals(10L, generator.generationPerTick)
        assertEquals(1.0, generator.generationMultiplier)
        assertEquals(20L, assertNotNull(generator.fuelFor("material:coal")).generationPerTick)
        assertEquals(40L, assertNotNull(generator.fuelFor("material:blaze_rod")).generationPerTick)
        assertEquals(60L, assertNotNull(generator.fuelFor("material:lava_bucket")).generationPerTick)
    }

    @Test
    fun `solar generator keeps world factors`() {
        val solar = assertNotNull(def("solar_generator"))
        assertEquals(MachineType.SOLAR, solar.type)
        assertEquals(8L, solar.generationPerTick)
        val config = assertNotNull(solar.solarConfig)
        assertEquals(0.0, config.nightFactor)
        assertEquals(1.0, config.worldFactor("world"))
        assertEquals(0.5, config.worldFactor("world_the_end"))
        assertEquals(0.0, config.worldFactor("world_nether"))
    }

    @Test
    fun `machine slots come from the ui layout`() {
        val grinder = assertNotNull(def("electric_grinder"))
        val slotMap = MachineDefinitionRegistry.slotMap(grinder)
        // 布局第 2 行 "#IICXOOWS": I 在 col1 = index 10, 第二个 I 在 col2 = index 11
        assertEquals(SlotRole.INPUT, slotMap.slots.first { it.index == 10 }.role)
        assertEquals(SlotRole.INPUT, slotMap.slots.first { it.index == 11 }.role)
        // O 在 col5..6 -> index 14, 15
        assertEquals(SlotRole.OUTPUT, slotMap.slots.first { it.index == 14 }.role)
        assertEquals(SlotRole.OUTPUT, slotMap.slots.first { it.index == 15 }.role)
    }

    @Test
    fun `crusher has a byproduct slot`() {
        val crusher = assertNotNull(def("electric_crusher"))
        val slotMap = MachineDefinitionRegistry.slotMap(crusher)
        // 布局第 3 行 "#P###N#KR": P 在 col1 -> index 19
        assertEquals(SlotRole.BYPRODUCT, slotMap.slots.first { it.index == 19 }.role)
    }

    @Test
    fun `input filters are preserved`() {
        val furnace = assertNotNull(def("electric_furnace"))
        val slotMap = MachineDefinitionRegistry.slotMap(furnace)
        val inputSlot = slotMap.slots.first { it.role == SlotRole.INPUT }
        assertEquals(
            listOf(
                "material:iron_ore", "material:gold_ore", "material:copper_ore",
                "material:ancient_debris", "material:sand", "material:cobblestone",
                "chotenfuns:ruby_chunk",
            ),
            inputSlot.filter,
        )
    }

    @Test
    fun `generator layouts keep their fuel slot row`() {
        listOf("coal_generator", "fuel_generator").forEach { id ->
            val generator = assertNotNull(def(id))
            val slotMap = MachineDefinitionRegistry.slotMap(generator)
            assertTrue(
                slotMap.slots.any { it.role == SlotRole.FUEL },
                "$id 应有燃料槽 (布局第 2 行)",
            )
        }
    }

    // ------------------------------------------------------------------ //
    // 机器配方 (解析自 machines/*.yml)
    // ------------------------------------------------------------------ //

    @Test
    fun `electric furnace recipes match the yml durations and energy`() {
        assertEquals(100L, recipe("electric_furnace_smelt_iron").durationTicks)
        assertEquals(200L, recipe("electric_furnace_smelt_iron").energyCost)
        assertEquals(100L, recipe("electric_furnace_smelt_gold").durationTicks)
        assertEquals(120L, recipe("electric_furnace_smelt_copper").durationTicks)
        assertEquals(240L, recipe("electric_furnace_smelt_copper").energyCost)
        assertEquals(80L, recipe("electric_furnace_smelt_sand").durationTicks)
        assertEquals(120L, recipe("electric_furnace_smelt_sand").energyCost)

        val ruby = recipe("electric_furnace_smelt_ruby")
        assertEquals(200L, ruby.durationTicks)
        assertEquals(800L, ruby.energyCost)
        assertEquals(1, ruby.priority)
        assertEquals(4, ruby.inputs.single().amount)
    }

    @Test
    fun `arc furnace recipes keep their per recipe energy`() {
        assertEquals(180L, recipe("arc_furnace_iron").energyCost)
        assertEquals("material:iron_ore", recipe("arc_furnace_iron").inputs.single().key)
        assertEquals(180L, recipe("arc_furnace_gold").energyCost)
        assertEquals(160L, recipe("arc_furnace_copper").energyCost)
        assertEquals(120L, recipe("arc_furnace_dust_iron").energyCost)
        assertEquals(20L, recipe("arc_furnace_dust_iron").durationTicks)
        assertEquals(120L, recipe("arc_furnace_dust_gold").energyCost)
        assertEquals(100L, recipe("arc_furnace_dust_copper").energyCost)
        assertEquals(80L, recipe("arc_furnace_glass").energyCost)
        assertEquals(15L, recipe("arc_furnace_glass").durationTicks)
    }

    @Test
    fun `arc furnace plate uses production per tick`() {
        val plate = assertNotNull(recipe("arc_furnace_plate"))
        assertEquals(4.0, plate.productionPerTick)
        assertEquals(240L, plate.energyCost)
        assertEquals(2, plate.outputAmount)
    }

    @Test
    fun `water collector water recipe has no inputs`() {
        val water = assertNotNull(recipe("water_collector_water"))
        assertTrue(water.inputs.isEmpty(), "集水器产水不应消耗输入")
        assertEquals("material:water_bucket", water.output)
        assertEquals(200L, water.durationTicks)
        assertEquals(25L, water.energyCost)
    }

    @Test
    fun `crusher iron recipe produces raw iron with gravel byproduct`() {
        val recipe = assertNotNull(recipe("electric_crusher_iron"))
        assertEquals("material:iron_ingot", recipe.inputs.single().key)
        assertEquals("material:raw_iron", recipe.output)
        assertEquals("material:gravel", recipe.byproduct)
        assertEquals(1, recipe.byproductAmount)
        assertEquals(60L, recipe.durationTicks)
        assertEquals(120L, recipe.energyCost)
    }

    @Test
    fun `assembler inputs map to the two input slots`() {
        val gear = assertNotNull(recipe("electric_assembler_iron_gear"))
        assertEquals(
            listOf("chotenfuns:iron_plate" to 2, "material:iron_ingot" to 2),
            gear.inputs.map { it.key to it.amount },
        )
    }

    @Test
    fun `assembler ruby sword core produces netherite scrap`() {
        val core = assertNotNull(recipe("electric_assembler_ruby_sword_core"))
        assertEquals("material:netherite_scrap", core.output)
        assertEquals("material:experience_bottle", core.byproduct)
        assertEquals(2, core.byproductAmount)
        assertEquals(240L, core.durationTicks)
        assertEquals(2_000L, core.energyCost)
    }

    @Test
    fun `every built in machine recipe references a registered machine`() {
        machineRecipes.forEach { recipe ->
            assertNotNull(
                def(recipe.machineType),
                "配方 ${recipe.id} 引用了未注册的机器 ${recipe.machineType}",
            )
        }
    }

    @Test
    fun `every built in item reference resolves to a registered item or vanilla material`() {
        val chotenRefs = ArrayList<String>()
        machineRecipes.forEach { recipe ->
            (recipe.inputs.map { it.key } + listOfNotNull(recipe.output, recipe.byproduct, recipe.catalyst?.key))
                .filter { it.startsWith("chotenfuns:") }
                .forEach { chotenRefs += it }
        }
        chotenRefs.distinct().forEach { ref ->
            assertNotNull(
                item(ref),
                "机器配方引用了未注册的本插件物品 $ref",
            )
        }
    }
}

package io.github.zzzyyylllty.chotenfun.machine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MachineCodecTest {

    @Test
    fun `round trip preserves state`() {
        val state = MachineState()
        state.storedEnergy = 123_456L
        state.paused = true
        state.redstoneMode = RedstoneMode.OFF
        state.autoOutput = true
        state.idleTicks = 42L
        state.off = true
        state.job = MachineJob("my_recipe", progress = 7L, totalTicks = 20L, energyPerTick = 3L)
        state.pendingOutput = PendingItem("material:iron_ingot", 2)
        state.pendingByproduct = PendingItem("material:gravel", 1)

        val data = MachineCodec.serialize(state)
        val restored = MachineState()
        MachineCodec.deserialize(data, restored)

        assertEquals(123_456L, restored.storedEnergy)
        assertTrue(restored.paused)
        assertEquals(RedstoneMode.OFF, restored.redstoneMode)
        assertTrue(restored.autoOutput)
        assertEquals(42L, restored.idleTicks)
        assertTrue(restored.off)
        assertNotNull(restored.job)
        assertEquals("my_recipe", restored.job!!.recipeId)
        assertEquals(7L, restored.job!!.progress)
        assertEquals(20L, restored.job!!.totalTicks)
        assertEquals(3L, restored.job!!.energyPerTick)
        assertEquals(PendingItem("material:iron_ingot", 2), restored.pendingOutput)
        assertEquals(PendingItem("material:gravel", 1), restored.pendingByproduct)
    }

    @Test
    fun `empty state serializes without job`() {
        val data = MachineCodec.serialize(MachineState())
        assertNull(data["job"])
        val restored = MachineState()
        MachineCodec.deserialize(data, restored)
        assertNull(restored.job)
        assertNull(restored.pendingOutput)
        assertFalse(restored.paused)
        assertEquals(0L, restored.storedEnergy)
    }

    @Test
    fun `malformed data falls back to defaults`() {
        val restored = MachineState()
        MachineCodec.deserialize(mapOf(
            "energy" to "not-a-number",
            "redstone" to "bogus",
            "job" to mapOf("recipe" to "r", "progress" to "x", "total" to -5),
            "pending-output" to mapOf("amount" to 3), // 缺 key -> 丢弃
        ), restored)
        assertEquals(0L, restored.storedEnergy)
        assertEquals(RedstoneMode.IGNORE, restored.redstoneMode)
        assertNotNull(restored.job)
        assertEquals(1L, restored.job!!.totalTicks) // 非法总时长被夹紧
        assertEquals(0L, restored.job!!.progress)
        assertNull(restored.pendingOutput)
    }

    @Test
    fun `job progress clamps on load`() {
        val restored = MachineState()
        MachineCodec.deserialize(mapOf(
            "job" to mapOf("recipe" to "r", "progress" to 99, "total" to 10),
        ), restored)
        assertEquals(10L, restored.job!!.progress) // 不超过 total
    }
}

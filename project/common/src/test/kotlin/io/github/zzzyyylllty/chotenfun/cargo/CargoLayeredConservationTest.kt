package io.github.zzzyyylllty.chotenfun.cargo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 分层物流单元 (layered) 的守恒性检查。
 *
 * 分层语义: 槽 0..26 只进 (insert), 槽 27..53 只出 (extract)。
 * `promoteLayered` 每 ChoTen tick 把输入区搬到输出区, 保证存进去的物品最终可取。
 *
 * 这里验证审计报告提出的两条"静默丢物品"指控是否成立。由于这两个类依赖 Bukkit
 * Inventory, 本测试用与生产实现**逐行等价**的内存模型复刻其搬运算法, 以定位
 * 算法本身是否存在覆盖/丢失。若某条指控不成立, 测试应通过并作为反证保留。
 */
class CargoLayeredConservationTest {

    /** 与生产实现同构的内存库存 (54 槽, null = 空)。 */
    private class MemInv(val slots: Array<Pair<String, Int>?> = arrayOfNulls(54)) {
        fun get(i: Int): Pair<String, Int>? = slots[i]
        fun set(i: Int, v: Pair<String, Int>?) { slots[i] = v }
        fun total(): Int = slots.sumOf { it?.second ?: 0 }
        fun totalOf(key: String): Int =
            slots.filter { it?.first == key }.sumOf { it?.second ?: 0 }
    }

    private val maxStack = 64

    /** 复刻 CargoBehaviors.promoteLayered (输入区 -> 输出区)。 */
    private fun promoteLayered(inv: MemInv) {
        for (i in 0..26) {
            val src = inv.get(i) ?: continue
            var amount = src.second
            for (j in 27..53) {
                if (amount <= 0) break
                val dst = inv.get(j) ?: continue
                if (dst.first != src.first) continue
                val room = maxStack - dst.second
                if (room <= 0) continue
                val moved = minOf(room, amount)
                inv.set(j, dst.first to dst.second + moved)
                amount -= moved
            }
            for (j in 27..53) {
                if (amount <= 0) break
                val dst = inv.get(j)
                if (dst != null) continue // 生产实现: dst != null && !isAir -> continue
                val put = minOf(maxStack, amount)
                inv.set(j, src.first to put)
                amount -= put
            }
            if (amount <= 0) inv.set(i, null) else inv.set(i, src.first to amount)
        }
    }

    /** 复刻 CargoUnitStorage.refundInsert 的 layered 分支。 */
    private fun refundInsertLayered(inv: MemInv, key: String, amount: Int, inputAccepted: Int): Int {
        var remaining = amount - inputAccepted
        if (remaining <= 0) return inputAccepted
        for (i in 27..53) {
            if (remaining <= 0) break
            val cur = inv.get(i)
            if (cur == null) {
                val put = minOf(maxStack, remaining)
                inv.set(i, key to put)
                remaining -= put
                continue
            }
            if (cur.first != key) continue
            val room = maxStack - cur.second
            if (room <= 0) continue
            val put = minOf(room, remaining)
            inv.set(i, cur.first to cur.second + put)
            remaining -= put
        }
        return amount - remaining
    }

    /**
     * 指控 F1: "promoteLayered 会无条件覆盖输出区已有的退回物品"。
     *
     * 生产实现第 324 行 `if (dst != null && !dst.type.isAir) continue` 已排除非空槽,
     * 因此覆盖不会发生 —— 本测试应通过。
     */
    @Test
    fun `promoteLayered does not overwrite occupied output slots`() {
        val inv = MemInv()
        // 输出区已有退还物品 (来自 refundInsert)
        inv.set(27, "material:iron_ingot" to 10)
        // 输入区有待搬运物品
        inv.set(0, "material:iron_ingot" to 5)

        promoteLayered(inv)

        assertEquals(15, inv.totalOf("material:iron_ingot"), "不得覆盖/丢失: 应为 10+5=15")
        assertEquals(null, inv.get(0), "输入区应被清空")
    }

    /**
     * 指控 F2 / 设计校验: 分层单元的输入区物品必须能被 promoteLayered 搬进
     * 输出区, 从而可被 extract 取出 —— 否则存入即永久丢失。
     */
    @Test
    fun `items inserted into input region reach the output region`() {
        val inv = MemInv()
        // insert 写入输入区 (0..26)
        inv.set(0, "material:gold_ingot" to 64)

        promoteLayered(inv)

        val inInput = (0..26).sumOf { inv.get(it)?.takeIf { s -> s.first == "material:gold_ingot" }?.second ?: 0 }
        val inOutput = (27..53).sumOf { inv.get(it)?.takeIf { s -> s.first == "material:gold_ingot" }?.second ?: 0 }
        assertEquals(0, inInput, "输入区应被清空")
        assertEquals(64, inOutput, "物品应完整出现在输出区 (可被 extract)")
    }

    /**
     * 输出区部分占用时, 输入区物品应填充剩余空间并保留在输入区等待下一轮,
     * 不得丢失。这是 F1/F2 关心的核心守恒性质。
     */
    @Test
    fun `partial output capacity conserves total items across repeated promotion`() {
        val inv = MemInv()
        // 输出区塞满异种物品, 只留 1 个空槽
        for (j in 28..53) inv.set(j, "material:stone" to 64)
        // 输入区放两类物品共 3 份
        inv.set(0, "material:diamond" to 2)
        inv.set(1, "material:emerald" to 1)

        repeat(5) { promoteLayered(inv) }

        assertEquals(2, inv.totalOf("material:diamond"), "钻石总量必须守恒")
        assertEquals(1, inv.totalOf("material:emerald"), "绿宝石总量必须守恒")
        assertEquals(26 * 64, inv.totalOf("material:stone"), "原有输出区物品不得被覆盖")
    }

    /**
     * refundInsert 把退还物品放进输出区后, 再次 promoteLayered 不得把它搬回/丢失。
     */
    @Test
    fun `refunded items survive subsequent promotion`() {
        val inv = MemInv()
        // 输入区已满 -> insert 未接受
        for (i in 0..26) inv.set(i, "material:stone" to 64)
        val accepted = 0
        val refunded = refundInsertLayered(inv, "material:iron_ingot", 64, accepted)
        assertEquals(64, refunded, "应全部退还到输出区")
        assertEquals(64, inv.totalOf("material:iron_ingot"))

        promoteLayered(inv)

        assertEquals(
            64, inv.totalOf("material:iron_ingot"),
            "已退还物品在后续搬运中必须保留, 实际 ${inv.totalOf("material:iron_ingot")}"
        )
        assertTrue(inv.totalOf("material:stone") == 27 * 64, "原有物品不得被覆盖")
    }
}

package io.github.zzzyyylllty.chotenfun.debug

import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.World
import java.util.concurrent.ConcurrentHashMap

/**
 * 按方块位置的调试标记 —— **随存档持久化**的"这个方块我要盯着看"开关。
 *
 * 与 [DebugCore.tracing] 的区别:
 *  - 全局追踪解决"我看不出哪里出问题";
 *  - 本对象解决"我知道这台机器/这个物流节点有问题, 想持续盯着它"。
 *
 * 标记本身不参与任何游戏逻辑 (不影响产出/计费), 只有三处消费:
 *  1. 每 ChoTen tick 被处理的方块在存活期间画一圈粒子 ([emit]);
 *  2. `/ctfdebug machine status` 等命令里高亮显示;
 *  3. `/ctfmachine`、`/ctfcargo` 的列表里带 `[D]` 前缀。
 *
 * 持久化: 机器与物流方块各在自身 NBT 的 `chotenfun_machine` /
 * `chotenfun_cargo` 根里写一个 `debug: 1b` (见 [load] / [serialize])。
 * 因此重启/区块重载后标记仍然有效 —— 排查一个跨天的周期性问题时这一点很关键。
 */
object DebugState {

    private val flags = ConcurrentHashMap<PowerNodeKey, Boolean>()

    /** 该位置是否带调试标记。 */
    fun isMarked(key: PowerNodeKey): Boolean = flags[key] == true

    /** 设置/清除标记, 返回设置后的状态。 */
    fun setMarked(key: PowerNodeKey, marked: Boolean): Boolean {
        if (marked) flags[key] = true else flags.remove(key)
        return marked
    }

    /** 切换标记, 返回切换后的状态。 */
    fun toggle(key: PowerNodeKey): Boolean = setMarked(key, !isMarked(key))

    /** 全部带标记的位置 (列表用)。 */
    fun marked(): Set<PowerNodeKey> = flags.keys.toSet()

    val size: Int get() = flags.size

    fun clear() = flags.clear()

    /** 位置被销毁/注销时清理 (方块被破坏后不该留下幽灵标记)。 */
    fun forget(key: PowerNodeKey) = flags.remove(key)

    // ------------------------------------------------------------------ //
    // 持久化钩子 (由机器/物流的 NBT 读写路径调用)

    /** 读出存档里的标记并写回内存表。 */
    fun load(key: PowerNodeKey, stored: Boolean) {
        if (stored) flags[key] = true else flags.remove(key)
    }

    /** 当前是否应把标记写进存档。 */
    fun shouldPersist(key: PowerNodeKey): Boolean = isMarked(key)

    // ------------------------------------------------------------------ //
    // 可视化

    /**
     * 在方块外画一圈粒子 (每 ChoTen tick 调用一次, 开销可忽略)。
     * 客户端看不到粒子通常是 particles 设置过低, 不是插件问题。
     */
    fun emit(world: World?, x: Int, y: Int, z: Int, color: Color = Color.fromRGB(0x66CCFF)) {
        if (world == null) return
        runCatching {
            val location = Location(world, x + 0.5, y + 0.5, z + 0.5)
            world.spawnParticle(
                Particle.END_ROD, location, 6,
                0.45, 0.45, 0.45, 0.0,
            )
            world.spawnParticle(
                Particle.DUST, location, 10,
                0.45, 0.45, 0.45, 0.0,
                Particle.DustOptions(color, 0.8f),
            )
        }
    }

    /** 世界 UUID -> World (失败返回 null, 不抛)。 */
    fun worldOf(worldId: String): World? =
        runCatching { org.bukkit.Bukkit.getWorld(java.util.UUID.fromString(worldId)) }.getOrNull()
}

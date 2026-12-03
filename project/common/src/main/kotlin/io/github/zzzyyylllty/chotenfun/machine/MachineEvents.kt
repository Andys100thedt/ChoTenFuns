package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.ChoTenFun
import taboolib.platform.type.BukkitProxyEvent

/**
 * 机器事件族 (扩展 API 的一部分)。全部在主线程触发。
 */

/** 机器开始一个加工任务。 */
class MachineStartEvent(val machineId: String, val recipeId: String, val location: MachineLocation) : BukkitProxyEvent() {
    fun machine(): MachineInstance? = MachineRegistry.get(
        io.github.zzzyyylllty.chotenfun.power.PowerNodeKey(location.worldId, location.x, location.y, location.z)
    )
}

/** 机器完成一个加工任务 (产出已进入待输出/槽位)。 */
class MachineCompleteEvent(
    val machineId: String,
    val recipeId: String,
    val output: PendingItem?,
    val byproduct: PendingItem?,
    val location: MachineLocation,
) : BukkitProxyEvent()

/** 机器状态变化。 */
class MachineStatusChangeEvent(
    val machineId: String,
    val previous: MachineStatus,
    val current: MachineStatus,
    val location: MachineLocation,
) : BukkitProxyEvent()

/** 发电机点火: 消耗一份燃料开始燃烧。 */
class MachineBurnStartEvent(
    val machineId: String,
    val fuelKey: String,
    /** 本次燃烧总时长 (tick) */
    val burnTicks: Long,
    /** 燃烧期间每 tick 发电量 (B) */
    val generationPerTick: Long,
    val location: MachineLocation,
) : BukkitProxyEvent()

/** 发电机燃尽一份燃料 (产出已进入待输出/槽位)。 */
class MachineBurnFinishEvent(
    val machineId: String,
    val fuelKey: String,
    val location: MachineLocation,
) : BukkitProxyEvent()

/** 位置快照 (事件数据; 不直接持有 Bukkit/CE 类型, 便于 API 消费方序列化)。 */
data class MachineLocation(
    val worldId: String,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
)

internal object MachineEvents {

    fun fireStart(machine: MachineInstance) {
        val job = machine.state.job ?: return
        fireSafely { MachineStartEvent(machine.machineId, job.recipeId, machine.toLocation()) }
    }

    fun fireComplete(machine: MachineInstance, result: MachineProcessor.StepResult) {
        fireSafely {
            MachineCompleteEvent(
                machine.machineId,
                lastCompletedRecipe.getAndSet(null) ?: "unknown",
                machine.state.pendingOutput,
                machine.state.pendingByproduct,
                machine.toLocation(),
            )
        }
    }

    /**
     * 完工配方 ID: 处理器在完工的同一 tick 记录 (job 已清空, 无法回溯)。
     * 主线程单线程消费, 用 getAndSet 保证不串台。
     */
    private val lastCompletedRecipe = java.util.concurrent.atomic.AtomicReference<String?>(null)

    internal fun recordCompletedRecipe(recipeId: String) {
        lastCompletedRecipe.set(recipeId)
    }

    fun fireStatusChange(machine: MachineInstance, previous: MachineStatus, current: MachineStatus) {
        fireSafely { MachineStatusChangeEvent(machine.machineId, previous, current, machine.toLocation()) }
    }

    fun recordBurnStarted(machine: MachineInstance, fuelKey: String, burnTicks: Long, generationPerTick: Long) {
        fireSafely {
            MachineBurnStartEvent(machine.machineId, fuelKey, burnTicks, generationPerTick, machine.toLocation())
        }
    }

    fun recordBurnFinished(machine: MachineInstance, fuelKey: String) {
        fireSafely { MachineBurnFinishEvent(machine.machineId, fuelKey, machine.toLocation()) }
    }

    private fun fire(event: BukkitProxyEvent) {
        // 双重防护: 单元测试/早期启动阶段没有 Bukkit 运行时, `event.call()`
        // 会抛 NPE; 而失败分支里的 warningS 走 taboolib submitAsync, 同样要
        // 碰 Bukkit.server —— 于是异常会在"错误处理"里再次抛出并逃逸。
        // 这里把两个环节都吞掉: 事件派发失败绝不能影响机器 tick。
        io.github.zzzyyylllty.chotenfun.debug.DebugCore.eventsFired.incrementAndGet()
        if (io.github.zzzyyylllty.chotenfun.debug.DebugCore.tracing) {
            io.github.zzzyyylllty.chotenfun.debug.DebugCore.trace("event ${event::class.simpleName}")
        }
        runCatching { event.call() }
            .onFailure {
                io.github.zzzyyylllty.chotenfun.debug.DebugCore.countError("event.${event::class.simpleName}", it)
                logQuietly("Failed to dispatch ${event::class.simpleName}: ${it.message}")
            }
    }

    /**
     * 事件构造 + 派发的整体防护。
     *
     * `BukkitProxyEvent` 的**构造函数**就会调用 `Bukkit.isPrimaryThread()`
     * (taboolib BukkitProxyEvent.kt:15), 因此只保护 `call()` 不够: 无 Bukkit
     * 环境下 new 事件本身就抛 NPE。所有事件入口都必须走这里。
     */
    private inline fun fireSafely(build: () -> BukkitProxyEvent) {
        runCatching { fire(build()) }
            .onFailure { logQuietly("Failed to build machine event: ${it.message}") }
    }

    /** 与 [io.github.zzzyyylllty.chotenfun.logger.warningS] 等价, 但在无 Bukkit 环境下静默降级。 */
    private fun logQuietly(message: String) {
        runCatching { io.github.zzzyyylllty.chotenfun.logger.warningS(message) }
    }
}

internal fun MachineInstance.toLocation(): MachineLocation {
    val worldName = runCatching {
        org.bukkit.Bukkit.getWorld(java.util.UUID.fromString(key.worldId))?.name
    }.getOrNull() ?: key.worldId
    return MachineLocation(key.worldId, worldName, key.x, key.y, key.z)
}

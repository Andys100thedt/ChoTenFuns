package io.github.zzzyyylllty.chotenfun.cargo

import io.github.zzzyyylllty.chotenfun.machine.MachineInstance
import io.github.zzzyyylllty.chotenfun.machine.PendingItem

/**
 * 机器自动输出 -> 物流桥 (物流完成后对接)。
 *
 * `auto-output: true` 且面板开关打开的机器, 待输出滞留时按序尝试:
 *  1. 所在物流网络的全部端点 (unit/injector);
 *  2. 六方向相邻原版容器 (无物流网时的兜底)。
 *
 * 全部失败保留滞留 (机器 OUTPUT_FULL 状态不变)。
 * 以 [install] 把 [pushOut] 挂进 MachineProcessor 的可插拔钩子。
 */
object MachineAutoOutputBridge {

    @Volatile
    private var installed = false

    /** 挂接 MachineProcessor.autoOutputHook (ENABLE 阶段调用一次)。 */
    fun install() {
        if (installed) return
        io.github.zzzyyylllty.chotenfun.machine.MachineProcessor.autoOutputHook = { machine, item ->
            pushOut(machine, item)
        }
        installed = true
    }

    /**
     * 把滞留产物尽量送出机器。
     *
     * 只有能按 key 无损重建的物品才允许进入下游容器: 滞留产物只带 key+数量
     * (见 [PendingItem]), 一旦投进真实容器就会被重建为裸模板, 附魔/改名/
     * 容器内容等 meta 全部丢失。链式 (CargoTransfer.isPlainStack) 侧的守卫拦不住
     * 这条"由机器直接构造"的入口, 因此在这里拦一次。
     *
     * @return 剩余滞留 (null = 全部送出)
     */
    fun pushOut(machine: MachineInstance, item: PendingItem): PendingItem? {
        // 无法重建的 key: 一步都不搬, 原样留在机器里 (宁可堵住也不静默吞掉)
        if (!CargoTransfer.isRebuildable(item.key)) return item
        var remaining = item.amount
        val key = CargoNodeKey(machine.key.worldId, machine.key.x, machine.key.y, machine.key.z)
        // 1) 物流网络端点
        val network = CargoNetworkManager.network(key)
        if (network != null && network.isUsable) {
            for (storage in network.storages()) {
                if (remaining <= 0) break
                remaining -= storage.insert(item.key, remaining)
            }
        }
        if (remaining <= 0) return null
        // 2) 相邻原版容器 (物流网外兜底)
        for (dir in ADJACENT) {
            if (remaining <= 0) break
            val pos = CargoNodeKey(key.worldId, key.x + dir[0], key.y + dir[1], key.z + dir[2])
            val container = VanillaContainerStorage.at(pos) ?: continue
            remaining -= container.insert(item.key, remaining)
        }
        return if (remaining > 0) PendingItem(item.key, remaining) else null
    }

    val ADJACENT: Array<IntArray> = arrayOf(
        intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0),
        intArrayOf(0, 1, 0), intArrayOf(0, -1, 0),
        intArrayOf(0, 0, 1), intArrayOf(0, 0, -1),
    )
}

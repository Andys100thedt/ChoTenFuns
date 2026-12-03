package io.github.zzzyyylllty.chotenfun.power

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * 电网能量池。按 [PowerNetworkSnapshot.identity] 维护一张可充放能量的池表:
 *
 *  - 发电机 (generationRate > 0) 每 tick 向池中注入能量
 *  - 电容 (energyCapacity) 与活跃中枢的基础容量决定池的上限
 *  - 耗电器 (机器) 按需抽取; 池内不足时只能取到剩余部分
 *
 * 池只在网络 [PowerNetworkStatus.ACTIVE] 时充能/取能。identity 在拓扑不变时稳定,
 * 网络拆分/合并会换 identity, 旧池在下一轮清理时移除 (能量不跨网络迁移, 符合
 * "区块卸载断网" 的既有约定)。
 *
 * 线程安全: 所有方法可在任意线程调用 (拓扑 apply 与机器 tick 都在主线程,
 * 预留锁以便未来异步计算)。数据纯内存, 不持久化 —— 电网池是瞬时缓冲,
 * 重启后由发电机组重新充满, 机器自身缓存不受影响。
 */
class PowerGridEnergyManager {

    data class GridPool(
        val stored: Long,
        val capacity: Long,
        val generationPerTick: Long
    )

    private val lock = ReentrantReadWriteLock()
    private val pools = HashMap<String, Pool>()
    private var hubBaseCapacity: Long = 0L

    /** 由主类在启动/reload 时同步中枢基础容量设置。 */
    fun setHubBaseCapacity(capacity: Long) {
        lock.write {
            hubBaseCapacity = capacity.coerceAtLeast(0L)
            // 容量变化即时生效: 下一轮 sync 会夹紧存量。
        }
    }

    fun hubBaseCapacity(): Long = lock.read { hubBaseCapacity }

    /**
     * 每 tick 同步一次: 用最新拓扑聚合值推进所有池 (发电入池、按容量夹紧),
     * 并移除已消失的网络。在主线程由定时任务调用。
     */
    fun tick(networks: List<PowerNetworkSnapshot>) {
        val seen = HashSet<String>(networks.size * 2)
        lock.write {
            // 网络合并时, identity 取的是成员节点键的最小值, 因此合并后只会
            // 命中其中一个旧池, 另一个池的存量会被 retainAll 直接删掉 (能量
            // 凭空消失)。这里先把本轮未被任何网络认领的池的存量汇总, 稍后
            // 补偿给承接它的池, 保证网络合并/拆分都不损失已有能量。
            val live = networks.mapTo(HashSet(networks.size * 2)) { it.identity }
            // 孤儿池存量只结算一次: 网络拆分时每个新网络都会换掉 identity,
            // 若把 orphaned 全额补偿给每个后继池, 能量会按拆分数量成倍复制。
            // 这里按 identity 排序后依次向活跃池注入 (装满再轮到下一个), 保证
            // 合并/拆分都不丢也不多能量; 非活跃池冻结, 不参与承接。
            var remainingOrphaned = pools.entries
                .filter { it.key !in live }
                .sumOf { it.value.stored }

            for (network in networks.sortedBy { it.identity }) {
                seen.add(network.identity)
                val capacity = network.capacitorCapacity
                val pool = pools[network.identity]
                when {
                    // 只有活跃电网运转
                    network.status != PowerNetworkStatus.ACTIVE -> {
                        // 非活跃: 冻结 (不清零, 恢复后能量回来)。仍要记录容量供展示。
                        if (pool == null) {
                            pools[network.identity] = Pool(0L, capacity)
                        } else {
                            pool.capacity = capacity
                        }
                        pools[network.identity]!!.apply {
                            status = network.status
                            generationPerTick = network.generationPerTick
                        }
                    }
                    pool == null -> {
                        // 新电网: 从 0 开始, 首个 tick 直接充入一期发电
                        val stored = minOf(capacity, network.generationPerTick)
                        val created = Pool(stored, capacity)
                        created.status = network.status
                        created.generationPerTick = network.generationPerTick
                        pools[network.identity] = created
                        // 拆分补偿: 孤儿能量只进第一个装得下的活跃池
                        if (remainingOrphaned > 0L) {
                            val room = capacity - created.stored
                            if (room > 0L) {
                                val added = minOf(room, remainingOrphaned)
                                created.stored += added
                                remainingOrphaned -= added
                            }
                        }
                    }
                    else -> {
                        pool.capacity = capacity
                        pool.status = network.status
                        pool.generationPerTick = network.generationPerTick
                        // 拆分/合并补偿: 孤儿存量按序注入, 装满一个再轮到下一个
                        if (remainingOrphaned > 0L && pool.stored < capacity) {
                            val added = minOf(capacity - pool.stored, remainingOrphaned)
                            pool.stored += added
                            remainingOrphaned -= added
                        }
                        // 容量收缩 (拆电容): 立即夹紧存量; 未满时继续充能
                        if (pool.stored > capacity) {
                            pool.stored = capacity
                        } else if (pool.stored < capacity) {
                            pool.stored = minOf(capacity, pool.stored + network.generationPerTick)
                        }
                    }
                }
            }
            pools.keys.retainAll(seen)
        }
    }

    /**
     * 从指定电网池抽取至多 [amount] 能量, 返回实际抽到的量。
     * 电网不存在 / 非活跃 / 池空时返回 0。
     */
    fun draw(identity: String, amount: Long): Long {
        if (amount <= 0L) return 0L
        lock.write {
            val pool = pools[identity] ?: return 0L
            if (pool.status != PowerNetworkStatus.ACTIVE) return 0L
            val taken = minOf(pool.stored, amount)
            if (taken > 0L) pool.stored -= taken
            return taken
        }
    }

    /**
     * 向指定电网池注入至多 [amount] 能量, 返回实际注入的量 (受容量上限约束)。
     *
     * 供机器发电机使用: 与 [tick] 的拓扑驱动发电不同, 这里的注入来自具体方块的
     * 燃烧/光照逻辑, 每 ctick 调用一次。电网不存在 / 非活跃时返回 0 ——
     * 机器必须真的接入一个活跃电网, 否则发出的电无处可去。
     */
    fun deposit(identity: String, amount: Long): Long {
        if (amount <= 0L) return 0L
        lock.write {
            val pool = pools[identity] ?: return 0L
            if (pool.status != PowerNetworkStatus.ACTIVE) return 0L
            val room = pool.capacity - pool.stored
            if (room <= 0L) return 0L
            val added = minOf(room, amount)
            pool.stored += added
            return added
        }
    }

    /** 查询电网池状态 (不存在返回 null)。 */
    fun pool(identity: String): GridPool? = lock.read {
        pools[identity]?.let { GridPool(it.stored, it.capacity, it.generationPerTick) }
    }

    /**
     * 电网池还能收下多少能量 (只读, 不写入)。
     *
     * 点火/燃烧类发电机在**消耗燃料之前**用它做一次判定: 容量已满 (或电网不存在 /
     * 非活跃) 时应当继续等, 而不是先把燃料烧掉再让 [deposit] 静默截断成 0。
     */
    fun freeCapacity(identity: String): Long = lock.read {
        val pool = pools[identity] ?: return@read 0L
        if (pool.status != PowerNetworkStatus.ACTIVE) return@read 0L
        (pool.capacity - pool.stored).coerceAtLeast(0L)
    }

    /** 电网池剩余能量。 */
    fun stored(identity: String): Long = lock.read { pools[identity]?.stored ?: 0L }

    fun clear() = lock.write { pools.clear() }

    private class Pool(
        var stored: Long,
        var capacity: Long,
        /** 上次 tick 记录的网络状态; [draw]/[deposit] 只对活跃电网放行。 */
        var status: PowerNetworkStatus = PowerNetworkStatus.ACTIVE,
        /** 上次 tick 记录的拓扑聚合发电速率 (供 [pool] 查询展示)。 */
        var generationPerTick: Long = 0L
    )
}

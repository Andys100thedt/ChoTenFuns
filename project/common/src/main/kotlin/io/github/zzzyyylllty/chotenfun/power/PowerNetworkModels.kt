package io.github.zzzyyylllty.chotenfun.power

/** Why a topology component is currently unavailable. */
enum class PowerNetworkStatus {
    ACTIVE,
    MISSING_HUB,
    HUB_CONFLICT
}

data class PowerNetworkSnapshot(
    /**
     * Counter that restarts at 1 on every recomputation. NEVER compare or
     * persist [id] across recomputations - use [identity] for that.
     */
    val id: Long,
    val nodes: Set<PowerNodeKey>,
    val hubCount: Int,
    val status: PowerNetworkStatus,
    val revision: Long,
    /**
     * Stable identity while the component persists: the key of its
     * lexicographically smallest node. Unlike [id] it survives re-computations
     * that do not change the component itself.
     */
    val identity: String = "",
    /** 每 tick 所有发电机注入电网池的能量总和 (B/tick)。 */
    val generationPerTick: Long = 0L,
    /** 电容节点贡献的储能总和 (B)；不含中枢基础容量，由能量管理器叠加。 */
    val capacitorCapacity: Long = 0L
) {
    val isUsable: Boolean
        get() = status == PowerNetworkStatus.ACTIVE

    val reason: String
        get() = when (status) {
            PowerNetworkStatus.ACTIVE -> "active"
            PowerNetworkStatus.MISSING_HUB -> "missing_hub"
            PowerNetworkStatus.HUB_CONFLICT -> "hub_conflict"
        }
}

data class PowerTopologySnapshot(
    val revision: Long,
    val nodes: List<PowerNode>
)

data class PowerTopologyResult(
    val revision: Long,
    val networks: List<PowerNetworkSnapshot>
) {
    val byNode: Map<PowerNodeKey, PowerNetworkSnapshot> by lazy {
        networks.flatMap { network -> network.nodes.map { it to network } }.toMap()
    }
}

/**
 * Lookup helper for consumers. Between a node change and the next recomputation
 * (up to one [recompute period][PowerTopologyService]) the applied snapshot can
 * lag reality: a removed node may still appear in its old network. Consumers
 * must treat "network says the node exists" as provisional; pair with
 * [PowerNetworkManager.node] when correctness matters.
 */
fun PowerTopologyResult.networkOf(key: PowerNodeKey): PowerNetworkSnapshot? = byNode[key]

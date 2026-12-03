package io.github.zzzyyylllty.chotenfun.power

/**
 * Immutable runtime description of a configured node.
 *
 * @param generationRate 每 tick 注入所在电网池的能量 (B/tick)，仅 GENERATOR 节点使用
 * @param energyCapacity 为所在电网池贡献的储能上限 (B)，仅 CAPACITOR 节点使用
 */
data class PowerNode(
    val key: PowerNodeKey,
    val type: PowerNodeType,
    val powerDistance: Int = 0,
    val facing: String? = null,
    val generationRate: Long = 0L,
    val energyCapacity: Long = 0L
) {
    init {
        require(powerDistance >= 0) { "powerDistance must not be negative" }
        require(generationRate >= 0) { "generationRate must not be negative" }
        require(energyCapacity >= 0) { "energyCapacity must not be negative" }
    }

    fun supportsBasicDistanceEdges(): Boolean = type.usesBasicDistanceEdges && powerDistance > 0
}

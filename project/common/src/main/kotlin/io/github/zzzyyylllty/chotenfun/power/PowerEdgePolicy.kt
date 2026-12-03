package io.github.zzzyyylllty.chotenfun.power

/** Distance policy for the first basic connector topology. */
fun interface PowerEdgePolicy {
    fun connects(first: PowerNode, second: PowerNode): Boolean
}

object EuclideanPowerEdgePolicy : PowerEdgePolicy {
    override fun connects(first: PowerNode, second: PowerNode): Boolean {
        if (first.key.worldId != second.key.worldId) return false
        if (!first.supportsBasicDistanceEdges() || !second.supportsBasicDistanceEdges()) return false
        val dx = (first.key.x - second.key.x).toLong()
        val dy = (first.key.y - second.key.y).toLong()
        val dz = (first.key.z - second.key.z).toLong()
        val distanceSquared = dx * dx + dy * dy + dz * dz
        val range = minOf(first.powerDistance, second.powerDistance).toLong()
        return distanceSquared <= range * range
    }
}

package io.github.zzzyyylllty.chotenfun.power

/** Stable world/block identity used by the topology layer. */
data class PowerNodeKey(
    val worldId: String,
    val x: Int,
    val y: Int,
    val z: Int
) {
    override fun toString(): String = "$worldId:$x,$y,$z"
}

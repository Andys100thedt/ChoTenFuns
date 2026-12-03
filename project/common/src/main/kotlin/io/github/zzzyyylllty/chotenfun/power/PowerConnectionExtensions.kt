package io.github.zzzyyylllty.chotenfun.power

/** Extension point for connector types with custom geometry (planar/solid matrix). */
fun interface PowerGeometryResolver {
    /** Returns the subset of [candidates] that [node] connects to. */
    fun resolveConnections(node: PowerNode, candidates: Collection<PowerNode>): Set<PowerNodeKey>
}

/**
 * Registry of resolvers per node type. Types without an entry use the default
 * edge policy. Populated by future extensions; the topology calculation reads
 * it for every node of PLANAR_MATRIX_CONNECTOR / SOLID_MATRIX_CONNECTOR /
 * REMOTE_CONNECTOR type.
 */
object PowerConnectionResolvers {
    private val resolvers = HashMap<PowerNodeType, PowerGeometryResolver>()

    @Synchronized
    fun register(type: PowerNodeType, resolver: PowerGeometryResolver) {
        resolvers[type] = resolver
    }

    @Synchronized
    fun unregister(type: PowerNodeType) {
        resolvers.remove(type)
    }

    @Synchronized
    fun resolverFor(type: PowerNodeType): PowerGeometryResolver? = resolvers[type]
}

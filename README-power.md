# CraftEngine power-node binding

ChoTenFuns only registers the behavior type. Existing CraftEngine block definitions opt into it by adding the behavior to their own definition:

```yaml
behavior:
  type: chotenfun:power_node
  node_type: hub # hub, basic_connector, generator, capacitor, consumer,
                # planar_matrix_connector, solid_matrix_connector, or remote_connector
  power_distance: 8
  # Generator / capacitor metadata:
  # generation_rate: 20   # B per tick injected into the network pool
  # energy_capacity: 50000 # B added to the network pool capacity
  # Optional metadata reserved for directional/remote integrations.
  # facing: north
```

No block ID, item ID, model, texture, or resource-pack entry is supplied by ChoTenFuns. `power_distance` is read per external definition; `power.enabled`, `power.recompute-period`, `power.default-power-distance` and `power.hub-base-capacity` are plugin-level settings. Blocks that omit `power_distance` fall back to `power.default-power-distance`.

The first topology implementation connects basic nodes in the same world using an inclusive Euclidean range: an edge exists when `distance <= min(nodeA.power_distance, nodeB.power_distance)`, i.e. the connector occupies the *last* powered cell of the plan diagram (`M-----C`). Matrix and remote connector types are intentionally inactive until their geometry/provider rules are configured by a future extension.

## Energy model

Each ACTIVE network owns a transient energy pool (`PowerGridEnergyManager`, not persisted - it refills from generators after a restart):

- **hub** - required exactly once per network; provides `power.hub-base-capacity` (config) of pool capacity.
- **generator** - injects `generation_rate` B/tick into the pool.
- **capacitor** - adds `energy_capacity` B of pool capacity.
- **consumer** (power_node or machine blocks with `node_type: consumer`) - draws from the pool on demand.

Networks without a hub (`missing_hub`) or with several (`hub_conflict`) freeze: pools hold their charge but neither generate nor discharge. Removing a capacitor immediately clamps the pool to the new capacity.

## Lifecycle notes

- The behavior type is registered during the plugin `LOAD` phase, before CraftEngine parses block configs, so it is safe to reference `chotenfun:power_node` in CE configurations even when `power.enabled` is `false` (the node type simply never joins a topology). When disabled, nodes also get no block entity, costing no memory or save data.
- After a server restart, existing power nodes are re-registered by scanning loaded CE chunk block entities during `ENABLE`, because world/chunk loading happens before this plugin enables. Machine blocks (`chotenfun:machine`) are covered by the same scan for their grid-node registration.
- **Chunk unload disconnects the network.** Node membership is bound to CE block entity lifecycle: when a chunk holding connectors or a hub unloads, those nodes leave the topology and networks split at that stretch; reloading the chunk re-registers the nodes and heals the network. This matches the usual "machines only work in loaded chunks" convention - keep hubs and critical spans inside permanently loaded chunks (e.g. a spawn chunk loader).
- Blocks moved by pistons or WorldEdit are not tracked by CraftEngine placement/removal callbacks; avoid moving power nodes with them.
- An unknown `node_type` logs a warning and degrades to a node that does not participate in the topology.
- Node types with custom geometry (planar/solid matrix, remote) stay inert until a `PowerGeometryResolver` is registered via [PowerConnectionResolvers]; the topology calculation consults it for those node types.

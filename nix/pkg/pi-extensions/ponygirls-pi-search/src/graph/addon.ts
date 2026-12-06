// The USearch addon is loaded when a graph is opened and not when the package is imported: a consumer of the text
// half must work where the addon cannot load.
import { createRequire } from 'node:module';
import { VectorGraphUnavailable } from './errors.ts';
import { GRAPH_CONNECTIVITY, GRAPH_EXPANSION_ADD, GRAPH_EXPANSION_SEARCH } from './settings.ts';

export type GraphAddon = typeof import('usearch');
export type AddonIndex = InstanceType<GraphAddon['Index']>;

const ADDON_PACKAGE = 'usearch';

export function loadAddon(): GraphAddon {
  try {
    const addon: GraphAddon = createRequire(import.meta.url)(ADDON_PACKAGE);
    return addon;
  } catch (cause) {
    throw new VectorGraphUnavailable(cause);
  }
}

/** An empty graph of the engine's settings for vectors of `dimensions`. A file opened with it brings its own
 *  dimensions, metric, quantization and connectivity, and takes the two search efforts from it. */
export function emptyGraph(addon: GraphAddon, dimensions: number): AddonIndex {
  return new addon.Index({
    dimensions, metric: addon.MetricKind.IP, quantization: addon.ScalarKind.F16,
    connectivity: GRAPH_CONNECTIVITY, expansion_add: GRAPH_EXPANSION_ADD, expansion_search: GRAPH_EXPANSION_SEARCH, multi: false,
  });
}

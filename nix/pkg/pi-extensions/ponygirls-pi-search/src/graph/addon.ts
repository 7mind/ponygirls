// The USearch addon is loaded when a graph is opened and not when the package is imported: a consumer of the text
// half must work where the addon cannot load.
import { createRequire } from 'node:module';
import { VectorGraphUnavailable } from './errors.ts';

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

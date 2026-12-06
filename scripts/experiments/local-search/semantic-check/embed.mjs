/** The embedding of a corpus through the engine's semantic search, by steps, for the runner of the second check. */
import { performance } from 'node:perf_hooks';

/** What one step may do beside its one request: the graph takes in the vectors of several requests at once. */
export const STEP_BUDGET = { vectors: 2_000, milliseconds: 500 };
/** The steps a corpus can need, several times over: one request of chunks a step, and the steps of the graph. */
const STEPS_PER_REQUEST_OF_CHUNKS = 4;
const SPARE_STEPS = 100;

/**
 * Steps until every chunk has a vector that the graph holds, and what that took. A failed request stops it: nothing
 * is tried again. `remaining` gives the whole milliseconds the run has left and throws when there are none.
 */
export async function embedAll(engine, search, chunkCount, remaining) {
  const maxSteps = STEPS_PER_REQUEST_OF_CHUNKS * Math.ceil(chunkCount / engine.CHUNKS_PER_REQUEST) + SPARE_STEPS;
  const started = performance.now();
  let embeddedAfter = null;
  for (let steps = 1; steps <= maxSteps; steps++) {
    const stepReport = await search.step(STEP_BUDGET, AbortSignal.timeout(remaining()));
    const status = search.status();
    if (stepReport.cancelled) throw new Error('a step was cancelled: the run is beyond its deadline');
    if (status.hold !== null) throw new Error(`the engine holds: ${status.hold}`);
    if (status.unavailable > 0) throw new Error(`${status.unavailable} chunks belong to documents the engine found unavailable`);
    if (status.lastFailure !== null) throw new Error(`a request to the embedding service failed: ${JSON.stringify(status.lastFailure)}`);
    const embedded = status.adopted !== null && status.withVector === status.chunks;
    if (embeddedAfter === null && embedded) embeddedAfter = performance.now() - started;
    if (!stepReport.more && embedded && status.inGraph === status.chunks) {
      const seconds = embeddedAfter / 1000;
      return { adopted: status.adopted, chunks: status.chunks, seconds, chunksPerSecond: status.chunks / seconds, steps, secondsUntilGraph: (performance.now() - started) / 1000 };
    }
  }
  throw new Error(`the corpus was not embedded within ${maxSteps} steps`);
}

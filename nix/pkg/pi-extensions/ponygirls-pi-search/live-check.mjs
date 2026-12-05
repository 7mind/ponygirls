// One run against a live embedding service, outside the flake check:
//   node live-check.mjs <operation URL> <manifest URL> <path of the credential file>
// It prints what the service reports and how its answers compare with it. It never prints the credential.
import { embeddingService, manifestId, nodeEmbeddingDependencies, SPACE_HEADER } from './src/index.ts';

const ARGUMENTS = 3;
const DEADLINE_MS = 30_000;
const MAX_BATCH = 16;
const MAX_INPUT_BYTES = 8192;
const MAX_REQUEST_BYTES = 262_144;
const MAX_RESPONSE_BYTES = 4_194_304;
const QUERY = 'How many moons does the planet Mars have?';
const ANSWERING = 'Mars has two small moons, Phobos and Deimos.';
const UNRELATED = 'The bakery on the corner sells sourdough bread on Saturdays.';

const [operationUrl, manifestUrl, credentialFile] = process.argv.slice(2);
if (process.argv.length !== 2 + ARGUMENTS || operationUrl === undefined || manifestUrl === undefined || credentialFile === undefined) {
  console.error('usage: node live-check.mjs <operation URL> <manifest URL> <path of the credential file>');
  process.exit(2);
}

// The stamps of the answers as the service sent them: the client compares each with the bound manifest's id and
// gives no vector of an answer under another one.
const stamps = [];
const node = nodeEmbeddingDependencies();
const dependencies = {
  ...node,
  fetch: async (url, request) => {
    const answer = await node.fetch(url, request);
    if (request.method === 'POST') stamps.push(answer.headers.get(SPACE_HEADER));
    return answer;
  },
};
const configuration = {
  operationUrl, credentialFile, manifestUrl,
  model: null, revision: null, dimensions: null, sendDimensions: null, queryPrefix: null, documentPrefix: null, normalization: null,
  deadlineMs: DEADLINE_MS, maxBatch: MAX_BATCH, maxInputBytes: MAX_INPUT_BYTES, maxRequestBytes: MAX_REQUEST_BYTES, maxResponseBytes: MAX_RESPONSE_BYTES,
};
const never = new AbortController().signal;
const norm = (vector) => Math.hypot(...vector);
const cosine = (left, right) => left.reduce((sum, value, place) => sum + value * right[place], 0) / (norm(left) * norm(right));

try {
  const service = embeddingService(configuration, dependencies);
  const manifest = await service.current(never);
  const id = manifestId(manifest);
  const { space, details } = manifest;
  console.log(`manifest id: ${id}`);
  console.log(`model: ${JSON.stringify(space.model)}`);
  console.log(`revision: ${JSON.stringify(space.revision)}`);
  console.log(`dimensions: ${space.dimensions} (sent with a request: ${space.sendDimensions})`);
  console.log(`query prefix: ${JSON.stringify(space.queryPrefix)}`);
  console.log(`document prefix: ${JSON.stringify(space.documentPrefix)}`);
  console.log(`normalization: ${JSON.stringify(space.normalization)}`);
  console.log(`details: ${JSON.stringify(details)}`);

  const embedder = service.bound(manifest);
  const [answering, unrelated] = await embedder.documents([ANSWERING, UNRELATED], never);
  const query = await embedder.query(QUERY, never);
  console.log(`stamps of the answers: ${JSON.stringify(stamps)}`);
  console.log(`every stamp equals the id computed from the manifest: ${stamps.length > 0 && stamps.every((stamp) => stamp === id)}`);
  console.log(`vector lengths: ${[answering, unrelated, query].map((vector) => vector.length).join(', ')}`);
  console.log(`vector norms: ${[answering, unrelated, query].map((vector) => norm(vector).toFixed(6)).join(', ')}`);
  const [near, far] = [cosine(query, answering), cosine(query, unrelated)];
  console.log(`cosine of the query with the sentence that answers it: ${near.toFixed(4)}`);
  console.log(`cosine of the query with the unrelated sentence: ${far.toFixed(4)}`);
  console.log(`the query is nearer to the sentence that answers it: ${near > far}`);
} catch (error) {
  // An EmbeddingError holds its reason and no credential; anything else is shown by its name alone.
  console.error(error !== null && typeof error === 'object' && 'reason' in error ? `failed: ${JSON.stringify(error.reason)}` : `failed: ${error instanceof Error ? error.name : 'an unknown error'}`);
  process.exit(1);
}

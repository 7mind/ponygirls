// One run against a live embedding service, outside the flake check:
//   node live-check.mjs <operation URL> <manifest URL> <path of the credential file>
// It prints how the service's answers compare with what it reports. It never prints the credential, and no text
// that the service chose (a model's name, a revision, a prefix, a stamp): a service can put into those what it
// was sent, the credential included. Of them it prints the id, which is a hash, and their lengths. Every line it
// prints passes through `print`, which puts `<credential>` in the place of the credential's text wherever a line
// holds it, so that no field of an answer, text or number, can put the credential into the output.
import { embeddingService, manifestId, nodeEmbeddingDependencies, SPACE_HEADER } from './src/index.ts';
import { readCredential } from './src/embedding/credential.ts';

const ARGUMENTS = 3;
const DEADLINE_MS = 30_000;
const MAX_BATCH = 16;
const MAX_INPUT_BYTES = 8192;
const MAX_REQUEST_BYTES = 262_144;
const MAX_RESPONSE_BYTES = 4_194_304;
const QUERY = 'How many moons does the planet Mars have?';
const ANSWERING = 'Mars has two small moons, Phobos and Deimos.';
const UNRELATED = 'The bakery on the corner sells sourdough bread on Saturdays.';
const CREDENTIAL_SHOWN_AS = '<credential>';

// The credential as the client sends it, read once and for this purpose alone; empty until it is read, and for a
// file that holds none.
let credential = '';
/** The one way to the output. */
function print(stream, line) {
  stream.write(`${credential.length === 0 ? line : line.replaceAll(credential, CREDENTIAL_SHOWN_AS)}\n`);
}

const [operationUrl, manifestUrl, credentialFile] = process.argv.slice(2);
if (process.argv.length !== 2 + ARGUMENTS || operationUrl === undefined || manifestUrl === undefined || credentialFile === undefined) {
  print(process.stderr, 'usage: node live-check.mjs <operation URL> <manifest URL> <path of the credential file>');
  process.exit(2);
}

// The stamps of the answers as the service sent them, for the comparison only: the client compares each with the
// bound manifest's id itself and gives no vector of an answer under another one.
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
  credential = await readCredential(node, credentialFile);
  const service = embeddingService(configuration, dependencies);
  const manifest = await service.current(never);
  const id = manifestId(manifest);
  const { space, details } = manifest;
  print(process.stdout, `manifest id: ${id}`);
  print(process.stdout, `dimensions: ${space.dimensions} (sent with a request: ${space.sendDimensions})`);
  print(process.stdout, `UTF-16 units of the model, the revision, the query prefix and the document prefix: ${[space.model, space.revision, space.queryPrefix, space.documentPrefix].map((text) => text.length).join(', ')}`);
  print(process.stdout, details === null ? 'details: none' : `details: native dimensions ${details.nativeDimensions}, Matryoshka widths ${JSON.stringify(details.matryoshka)}, input tokens ${details.maxInputTokens}`);

  const embedder = service.bound(manifest);
  const [answering, unrelated] = await embedder.documents([ANSWERING, UNRELATED], never);
  const query = await embedder.query(QUERY, never);
  print(process.stdout, `answers: ${stamps.length}; the stamp of every one equals the id computed from the manifest: ${stamps.length > 0 && stamps.every((stamp) => stamp === id)}`);
  print(process.stdout, `vector lengths: ${[answering, unrelated, query].map((vector) => vector.length).join(', ')}`);
  print(process.stdout, `vector norms: ${[answering, unrelated, query].map((vector) => norm(vector).toFixed(6)).join(', ')}`);
  const [near, far] = [cosine(query, answering), cosine(query, unrelated)];
  print(process.stdout, `cosine of the query with the sentence that answers it: ${near.toFixed(4)}`);
  print(process.stdout, `cosine of the query with the unrelated sentence: ${far.toFixed(4)}`);
  print(process.stdout, `the query is nearer to the sentence that answers it: ${near > far}`);
} catch (error) {
  // An EmbeddingError holds its reason and no credential; anything else is shown by its name alone.
  print(process.stderr, error !== null && typeof error === 'object' && 'reason' in error ? `failed: ${JSON.stringify(error.reason)}` : `failed: ${error instanceof Error ? error.name : 'an unknown error'}`);
  process.exit(1);
}

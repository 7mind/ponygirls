/**
 * Prints the throwaway server's `retrieval.embedding` block for the scripted endpoint (`src/embedding/endpoint.ts`):
 * `node tests/embedding-config.ts PORT CREDENTIAL_FILE`. Used by `tests/run-real.sh`.
 */
import { scriptedEmbeddingConfig } from "../src/embedding/endpoint.ts";

const [port, credentialFile] = process.argv.slice(2);
if (port === undefined || credentialFile === undefined || !/^\d+$/.test(port)) throw new Error("usage: embedding-config.ts PORT CREDENTIAL_FILE");
process.stdout.write(`${JSON.stringify(scriptedEmbeddingConfig(Number(port), credentialFile))}\n`);

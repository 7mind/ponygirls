// Local projection for the Python acceptance driver. Secrets travel on stdin,
// never argv. HTTP bodies are the generated browser codecs' raw UEBA bytes.
import { readFileSync } from 'node:fs';
import { decodeResponse, encodeRequest } from '../../web/tests/wire.mjs';

const [method, path, status] = process.argv.slice(2);
const input = readFileSync(0);
if (status === undefined) {
  process.stdout.write(encodeRequest(method, path, JSON.parse(input.toString('utf8'))));
} else {
  process.stdout.write(JSON.stringify(decodeResponse(method, path, Number(status), input)));
}

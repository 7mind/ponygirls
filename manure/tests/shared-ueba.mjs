// Test-only adapter to the same self-contained Account and Models codecs as the browser.
// Local fixtures exchange projections through stdin/stdout, never in URLs or arguments.
import { readFileSync } from 'node:fs';
import { encodeAccountRequest, decodeAccountResponse } from '../../shared/account-web/account-ueba.js';
import { decodeModelsResponse } from '../../shared/models-web/models-ueba.js';

const [method, path, status] = process.argv.slice(2);
const input = readFileSync(0);
if (status === undefined) {
    process.stdout.write(encodeAccountRequest(method, path, JSON.parse(input.toString('utf8'))));
} else {
    const value = path.startsWith('/api/models/')
        ? decodeModelsResponse(path, Number(status), input)
        : decodeAccountResponse(method, path, Number(status), input);
    process.stdout.write(JSON.stringify(value));
}

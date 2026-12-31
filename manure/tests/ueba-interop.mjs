// Exercise both directions with the compiled Baboon codecs shipped in the dashboard.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { BaboonCodecContext, decodeUeba, encodeUeba } from '../web/dashboard/current/BaboonSharedRuntime.js';
import * as api from '../web/dashboard/current/manure/api/index.js';

const ctx = BaboonCodecContext.Default;
const vectors = JSON.parse(readFileSync(0, 'utf8'));
const encoded = vectors.map(([type, projection, python]) => {
    const json = api[type].jsonCodec(), bin = api[type].binCodec();
    const decoded = decodeUeba(bin, Buffer.from(python, 'base64'));
    assert.deepEqual(json.encode(ctx, decoded), projection);
    return Buffer.from(encodeUeba(bin, json.decode(ctx, projection))).toString('base64');
});
process.stdout.write(JSON.stringify(encoded));

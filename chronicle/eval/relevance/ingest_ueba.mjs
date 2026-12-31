// Offline projections only. The caller supplies already bounded frames and the isolated executor project.
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { isDeepStrictEqual } from 'node:util';

const [action, name] = process.argv.slice(2);
if (!['IngestRequest', 'IngestReceipt'].includes(name)) throw new Error('unknown ingest type');
const root = pathToFileURL(`${process.env.LIVE_CODEC_PROJECT}/generated/typescript/`);
const { BaboonCodecContext, encodeUeba, decodeUeba } = await import(new URL('BaboonSharedRuntime.ts', root));
const type = (await import(new URL(`chronicle/api/${name}.ts`, root)))[name];
const ctx = BaboonCodecContext.Default;
const project = bytes => type.jsonCodec().encode(ctx, decodeUeba(type.binCodec(), bytes));
const input = readFileSync(0);
if (action === 'encode') {
  const value = JSON.parse(input.toString('utf8'));
  const body = encodeUeba(type.binCodec(), type.jsonCodec().decode(ctx, value));
  if (!isDeepStrictEqual(project(body), value)) throw new Error('lossy ingest projection');
  process.stdout.write(body);
} else if (action === 'decode') {
  process.stdout.write(JSON.stringify(project(input)));
} else throw new Error('unknown ingest operation');

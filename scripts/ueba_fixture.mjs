// Local acceptance drivers project their synthetic JSON fixtures through the real generated codecs.
import { readFileSync, readSync, writeSync } from 'node:fs';
import { registerHooks, stripTypeScriptTypes } from 'node:module';
import { fileURLToPath } from 'node:url';

const roots = new Map(['chronicle', 'haystack', 'blabber', 'manure', 'ontology', 'reins', 'rites'].map(service =>
  [service, new URL(`../${service}/generated/typescript/`, import.meta.url).href]));
function generated(url) { return [...roots.values()].some(root => url.startsWith(root)); }
registerHooks({
  resolve(id, context, next) {
    if (context.parentURL && generated(context.parentURL) && id.startsWith('.') && id.endsWith('.js')) {
      const target = new URL(id.slice(0, -3) + '.ts', context.parentURL).href;
      if (generated(target)) return { url: target, shortCircuit: true };
    }
    return next(id, context);
  },
  load(url, context, next) {
    if (!generated(url) || !url.endsWith('.ts')) return next(url, context);
    return { format: 'module', shortCircuit: true,
      source: stripTypeScriptTypes(readFileSync(new URL(url), 'utf8'), { mode: 'transform', sourceUrl: url }) };
  },
});

export const mediaType = 'application/x-baboon-ueba';
export async function codec(service, name) {
  if (service === 'account') {
    const { encodeAccountRequest, decodeAccountResponse } = await import('../shared/account-web/account-ueba.js');
    const [method, path, status] = name.split(' ');
    return { encode: value => encodeAccountRequest(method, path, value),
      decode: bytes => decodeAccountResponse(method, path, Number(status), bytes) };
  }
  if (service === 'models') {
    const { decodeModelsResponse } = await import('../shared/models-web/models-ueba.js');
    const [path, status] = name.split(' ');
    return { decode: bytes => decodeModelsResponse(path, Number(status), bytes) };
  }
  const root = roots.get(service);
  if (!root || !/^[A-Za-z][A-Za-z0-9_]*$/.test(name)) throw new Error('unknown fixture type');
  const runtime = await import(root + 'BaboonSharedRuntime.ts');
  const mod = await import(`${root}${service}/api/${name}.ts`);
  const binary = mod[name + '_UEBACodec'].instance;
  const json = mod[name + '_JsonCodec'].instance;
  const ctx = runtime.BaboonCodecContext.Default;
  return {
    encode: value => runtime.encodeUeba(binary, json.decode(ctx, value)),
    decode: bytes => json.encode(ctx, runtime.decodeUeba(binary, bytes)),
  };
}

// A persistent subprocess avoids starting Node and transpiling the contracts for every sample.
function read(size) {
  const buf = Buffer.allocUnsafe(size);
  for (let offset = 0; offset < size;) {
    const n = readSync(0, buf, offset, size - offset);
    if (n === 0) {
      if (offset === 0) return null;
      throw new Error('incomplete fixture input');
    }
    offset += n;
  }
  return buf;
}
function write(bytes) {
  for (let offset = 0; offset < bytes.length;) offset += writeSync(1, bytes, offset, bytes.length - offset);
}
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  for (;;) {
    const header = read(8);
    if (header === null) break;
    const [action, service, name] = JSON.parse(read(header.readUInt32BE(0)));
    const data = read(header.readUInt32BE(4));
    const converter = await codec(service, name);
    const length = Buffer.allocUnsafe(4);
    let out;
    try {
      out = action === 'encode' ? converter.encode(JSON.parse(data)) : Buffer.from(JSON.stringify(converter.decode(data)));
    } catch {
      // A refused message is not a failed subprocess. Do not log its inputs.
      length.writeInt32BE(-1);
      write(length);
      continue;
    }
    length.writeUInt32BE(out.byteLength);
    write(length);
    write(out);
  }
}

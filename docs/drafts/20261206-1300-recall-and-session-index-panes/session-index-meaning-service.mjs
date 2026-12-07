#!/usr/bin/env node
/**
 * A scripted embedding service on the loopback interface, for the evidence of the fact `Meaning`: the one of
 * the session index's tests (`tests/meaning-support.ts`), which makes a vector of a text's words and sends
 * nothing anywhere.
 *
 *   node session-index-meaning-service.mjs LAYOUT CONTROL
 *
 * LAYOUT is a directory made by session-index-layout.sh. CONTROL gains `search-defaults.json`, the search
 * settings that name this service, for the evidence to copy into its fixture account. While CONTROL holds a file
 * `hold`, a request for vectors is not answered; while it holds a file `fail`, such a request is answered 503.
 */
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const [layout, control] = process.argv.slice(2);
if (layout === undefined || control === undefined) throw new Error('usage: node session-index-meaning-service.mjs LAYOUT CONTROL');
const POLL_MILLISECONDS = 100;
const { scriptedService, writeSettings } = await import(pathToFileURL(join(layout, 'ponygirls-session-index', 'tests', 'meaning-support.ts')).href);
const service = await scriptedService();
service.coming = async (asked) => {
  if (asked.kind !== 'documents') return;
  while (existsSync(join(control, 'hold'))) await new Promise((resolve) => { setTimeout(resolve, POLL_MILLISECONDS); });
};
setInterval(() => { service.failing = existsSync(join(control, 'fail')) ? 503 : null; }, POLL_MILLISECONDS);
writeSettings(control, service);
console.log(`serving at ${service.origin}`);
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => { void service.close().then(() => process.exit(0)); });

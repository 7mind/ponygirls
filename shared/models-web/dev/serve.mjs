// Static server for the harness of the Models view (dev/index.html). No dependencies.
//   node shared/models-web/dev/serve.mjs [port]      (port 0 or omitted: ephemeral)
// Every answer carries the dashboard policy of Manure, the strictest of the four hosts
// (manure/backend/src/main/scala/manure/Http.scala, `asset`): an inline style is refused by the browser itself.
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const PACKAGE_DIR = fileURLToPath(new URL('..', import.meta.url));
const REPOSITORY_DIR = resolve(PACKAGE_DIR, '../..');
const DEV_DIR = join(PACKAGE_DIR, 'dev');
const UI_DIR = join(REPOSITORY_DIR, 'shared/ui-web');
const ACCOUNT_DIR = join(REPOSITORY_DIR, 'shared/account-web');
const PACKAGE_FILES = ['models.js', 'models-client.js', 'models.css'];
// The account module is on the harness's page as it is on a host's; its own harness's fake answers its requests.
const ACCOUNT_FILES = ['account.js', 'account-client.js', 'account.css'];
/**
 * The example answers of the plane, which the fake serves by name: the exact JSON the plane answers, proved by its own
 * suite. A COPY, until that file is on this branch's line: shared/model-http/src/test/resources/models-answer-examples.json
 * as of commit ea8f78e41 of the branch agent/em-v1 (sha256
 * fd0619d1f6eb0dd37dfb12b1404762fbecf74258f46be0b51a00d0990b025845). When the line has the file, this names it there
 * and the copy goes (README, "Development harness").
 */
export const EXAMPLES_FILE = join(PACKAGE_DIR, 'dev/fixtures/models-answer-examples.json');
const CONTENT_TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.json': 'application/json', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' };
const CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";
const LOOPBACK = '127.0.0.1';

// Resolves a request path to a file inside `base`, or null for anything that escapes it.
function inside(base, relative) {
  const file = normalize(join(base, relative));
  return file.startsWith(base + sep) ? file : null;
}
function resolveFile(pathname) {
  if (pathname === '/' || pathname === '/index.html') return join(DEV_DIR, 'index.html');
  const name = pathname.slice(1);
  if (PACKAGE_FILES.includes(name)) return join(PACKAGE_DIR, name);
  if (ACCOUNT_FILES.includes(name)) return join(ACCOUNT_DIR, name);
  if (pathname === '/examples.json') return EXAMPLES_FILE;
  if (pathname.startsWith('/dev/')) return inside(DEV_DIR, pathname.slice('/dev/'.length));
  if (pathname.startsWith('/account-dev/')) return inside(join(ACCOUNT_DIR, 'dev'), pathname.slice('/account-dev/'.length));
  if (pathname.startsWith('/ui/')) return inside(UI_DIR, pathname.slice('/ui/'.length));
  return null;
}

export async function startDevServer({ port }) {
  const server = createServer(async (request, response) => {
    const file = resolveFile(new URL(request.url, 'http://harness').pathname);
    response.setHeader('Content-Security-Policy', CONTENT_SECURITY_POLICY);
    if (file === null) { response.statusCode = 404; response.end(); return; }
    try {
      const body = await readFile(file);
      response.setHeader('Content-Type', CONTENT_TYPES[extname(file)] ?? 'application/octet-stream');
      response.setHeader('Cache-Control', 'no-store');
      response.end(body);
    } catch (cause) {
      if (cause.code !== 'ENOENT') throw cause;
      response.statusCode = 404; response.end();
    }
  });
  await new Promise(resolveListen => server.listen(port, LOOPBACK, resolveListen));
  return { origin: `http://${LOOPBACK}:${server.address().port}`, close: () => new Promise(resolveClose => server.close(resolveClose)) };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { origin } = await startDevServer({ port: Number(process.argv[2] ?? 0) });
  console.log(`models harness: ${origin}/?scenario=chronicle-models`);
}

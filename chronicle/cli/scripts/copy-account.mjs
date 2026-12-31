// Ship the same self-contained account codecs as the dashboard, including in the installed CLI.
import { readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
const root = process.env.ACCOUNT_WEB_ROOT ?? fileURLToPath(new URL('../../../shared/account-web/', import.meta.url));
// Copy the bytes, not the Nix input's read-only mode: `npm test` builds again.
await writeFile(new URL('../dist/cli/src/account-ueba.js', import.meta.url), await readFile(join(root, 'account-ueba.js')));

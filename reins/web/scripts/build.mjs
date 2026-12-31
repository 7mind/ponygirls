// Builds dist/reins-web: index.html and, under assets/, the compiled modules (tsc keeps the tree below reins/, so the
// generated contract sources resolve by the relative specifiers they are written with), the app stylesheet and
// unchanged copies of the shared design system and account module. No bundler: the browser loads the ES modules.
import { execFileSync } from 'node:child_process';
import { cpSync, mkdirSync, rmSync, existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

const web = fileURLToPath(new URL('..', import.meta.url));
const shared = (variable, fallback) => process.env[variable] ?? join(web, fallback);
const ui = shared('UI_WEB_ROOT', '../../shared/ui-web');
const account = shared('ACCOUNT_WEB_ROOT', '../../shared/account-web');
const out = join(web, 'dist/reins-web');
const assets = join(out, 'assets');

rmSync(out, { recursive: true, force: true });
mkdirSync(assets, { recursive: true });
const local = join(web, 'node_modules/.bin/tsc');
execFileSync(existsSync(local) ? local : 'tsc', ['-p', join(web, 'tsconfig.json')], { stdio: 'inherit', cwd: web });
cpSync(join(web, 'index.html'), join(out, 'index.html'));
cpSync(join(web, 'src/reins.css'), join(assets, 'reins.css'));
cpSync(join(web, 'public/favicon.svg'), join(assets, 'favicon.svg'));
cpSync(join(ui, 'theme-init.js'), join(assets, 'theme.js'));
for (const name of ['tokens.css', 'components.css', 'icons.js', 'query-combobox.js', 'overlay-menu.js', 'fonts/InterVariable.woff2', 'fonts/LICENSE.txt']) cpSync(join(ui, name), join(assets, 'ui', name));
for (const name of ['account.js', 'account-client.js', 'account-ueba.js', 'account.css']) cpSync(join(account, name), join(assets, 'account', name));
console.log(`built ${out}`);

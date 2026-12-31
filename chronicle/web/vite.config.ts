import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { readFileSync, statSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { extname, join, resolve, sep } from 'node:path';
interface SharedAsset { readonly name: string; readonly contentType: string; read(): Promise<string | Uint8Array> }
interface IconModule { iconSprite(): string }
function sharedRoot(variable: string, fallback: string): string { const value = process.env[variable]; return value === undefined ? fileURLToPath(new URL(fallback, import.meta.url)) : value; }
// The name under which the dashboard's sources import the client module of the shared Models view, for the one constant they
// take of it (src/models-web.d.ts), and the id that module is loaded under: its own source, read under the view's root where the
// dashboard is built or served, wherever that root is (the sources of a Nix build hold no path to it).
const MODELS_CLIENT = 'models-web/models-client.js', LOADED_MODELS_CLIENT = `\0${MODELS_CLIENT}`;
const APP_ENTRY = fileURLToPath(new URL('./src/main.tsx', import.meta.url));
function sharedAssets(): Plugin {
  const account = sharedRoot('ACCOUNT_WEB_ROOT', '../../shared/account-web/'), models = sharedRoot('MODELS_WEB_ROOT', '../../shared/models-web/'), ui = sharedRoot('UI_WEB_ROOT', '../../shared/ui-web/');
  const file = (root: string, path: string, name: string, contentType: string): SharedAsset => ({ name, contentType, read: async () => readFileSync(join(root, path)) });
  const assets: readonly SharedAsset[] = [
    file(account, 'account-ueba.js', 'account-ueba.js', 'text/javascript'), file(models, 'models-ueba.js', 'models-ueba.js', 'text/javascript'),
    file(account, 'account.js', 'account.js', 'text/javascript'), file(account, 'account-client.js', 'account-client.js', 'text/javascript'), file(account, 'account.css', 'account.css', 'text/css'),
    file(models, 'models.js', 'models.js', 'text/javascript'), file(models, 'models-client.js', 'models-client.js', 'text/javascript'), file(models, 'models.css', 'models.css', 'text/css'),
    file(ui, 'tokens.css', 'ui/tokens.css', 'text/css'), file(ui, 'components.css', 'ui/components.css', 'text/css'), file(ui, 'theme-init.js', 'ui/theme-init.js', 'text/javascript'),
    file(ui, 'query-combobox.js', 'ui/query-combobox.js', 'text/javascript'), file(ui, 'overlay-menu.js', 'ui/overlay-menu.js', 'text/javascript'),
    file(ui, 'fonts/InterVariable.woff2', 'ui/fonts/InterVariable.woff2', 'font/woff2'), file(ui, 'fonts/LICENSE.txt', 'ui/fonts/LICENSE.txt', 'text/plain'),
    { name: 'ui/icons.svg', contentType: 'image/svg+xml', read: async () => (await import(pathToFileURL(join(ui, 'icons.js')).href) as IconModule).iconSprite() },
  ];
  return {
    name: 'shared-assets',
    resolveId(source, importer) {
      if (source === MODELS_CLIENT) return LOADED_MODELS_CLIENT;
      if (source === 'account-web/account-ueba.js') return join(account, 'account-ueba.js');
      if (source === 'models-web/models-ueba.js' || (importer === LOADED_MODELS_CLIENT && source === './models-ueba.js')) return join(models, 'models-ueba.js');
      if (source.startsWith('ui-web/')) return join(ui, source.slice('ui-web/'.length));
      if (importer && importer.startsWith(ui) && (source === 'react' || source.startsWith('react/'))) {
        return this.resolve(source, APP_ENTRY, { skipSelf: true });
      }
      return null;
    },
    load(id) {
      if (id === LOADED_MODELS_CLIENT) {
        const source = join(models, 'models-client.js');
        // The module is made of this file: an edit of it invalidates the module in a running development server.
        this.addWatchFile(source);
        return readFileSync(source, 'utf8');
      }
      return null;
    },
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const name = new URL(request.url!, 'http://localhost').pathname.slice(1), asset = assets.find(candidate => candidate.name === name);
        if (asset === undefined) { next(); return; }
        asset.read().then(source => { response.setHeader('Content-Type', asset.contentType); response.end(source); }, next);
      });
    },
    async generateBundle() {
      for (const asset of assets) this.emitFile({ type: 'asset', fileName: asset.name, source: await asset.read() });
    },
  };
}
const BUNDLE_CONTENT_TYPES: Readonly<Record<string, string>> = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.txt': 'text/plain' };
// Browser-suite switch (tests-browser/run-all.mjs): files of a prebuilt bundle directory take precedence over dev transforms,
// so pages load as in production instead of compiling hundreds of modules per page in every scenario process.
function prebuiltBundle(directory: string): Plugin {
  const root = resolve(directory);
  return {
    name: 'browser-suite-bundle',
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const pathname = decodeURIComponent(new URL(request.url!, 'http://localhost').pathname), file = resolve(root, `.${pathname === '/' ? '/index.html' : pathname}`);
        if (!file.startsWith(`${root}${sep}`) || !statSync(file, { throwIfNoEntry: false })?.isFile()) { next(); return; }
        response.setHeader('Content-Type', BUNDLE_CONTENT_TYPES[extname(file)] ?? 'application/octet-stream'); response.end(readFileSync(file));
      });
    },
  };
}
const DEFAULT_CACHE_DIR = '.cache/vite';
// Pre-bundled at server start: lazy discovery in a cold cache reloads the page in the middle of a browser test.
const PREBUNDLED_DEPENDENCIES = ['react', 'react/jsx-runtime', 'react/jsx-dev-runtime', 'react-dom', 'react-dom/client'];
const bundle = process.env.CHRONICLE_BROWSER_BUNDLE;
export default defineConfig({
  cacheDir: process.env.CHRONICLE_VITE_CACHE_DIR === undefined ? DEFAULT_CACHE_DIR : process.env.CHRONICLE_VITE_CACHE_DIR,
  optimizeDeps: bundle === undefined ? { include: PREBUNDLED_DEPENDENCIES } : { noDiscovery: true, include: [] },
  plugins: bundle === undefined ? [react(), sharedAssets()] : [prebuiltBundle(bundle), react(), sharedAssets()],
  resolve: { dedupe: ['react', 'react-dom'] },
  server: { fs: { allow: ['..', sharedRoot('UI_WEB_ROOT', '../../shared/ui-web/'), join(sharedRoot('ACCOUNT_WEB_ROOT', '../../shared/account-web/'), 'account-ueba.js'), join(sharedRoot('MODELS_WEB_ROOT', '../../shared/models-web/'), 'models-ueba.js')] } },
});

import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";
import { readFileSync } from "node:fs";
import { fileURLToPath, pathToFileURL } from "node:url";
import { join } from "node:path";

interface SharedAsset { readonly name: string; readonly contentType: string; read(): Promise<string | Uint8Array> }
interface IconModule { iconSprite(): string }

function sharedRoot(variable: string, fallback: string): string {
  const value = process.env[variable];
  return value === undefined ? fileURLToPath(new URL(fallback, import.meta.url)) : value;
}

/** The shared account module, Models view and design system, served in development and emitted beside the bundle (as
 * Haystack's). */
const APP_ENTRY = fileURLToPath(new URL("./src/main.tsx", import.meta.url));

function sharedAssets(): Plugin {
  const account = sharedRoot("ACCOUNT_WEB_ROOT", "../../shared/account-web/");
  const models = sharedRoot("MODELS_WEB_ROOT", "../../shared/models-web/");
  const ui = sharedRoot("UI_WEB_ROOT", "../../shared/ui-web/");
  const file = (root: string, path: string, name: string, contentType: string): SharedAsset => ({ name, contentType, read: async () => readFileSync(join(root, path)) });
  const assets: readonly SharedAsset[] = [
    file(account, "account.js", "account.js", "text/javascript"),
    file(account, "account-client.js", "account-client.js", "text/javascript"),
    file(account, "account-ueba.js", "account-ueba.js", "text/javascript"),
    file(account, "account.css", "account.css", "text/css"),
    file(models, "models.js", "models.js", "text/javascript"),
    file(models, "models-client.js", "models-client.js", "text/javascript"),
    file(models, "models-ueba.js", "models-ueba.js", "text/javascript"),
    file(models, "models.css", "models.css", "text/css"),
    file(ui, "tokens.css", "ui/tokens.css", "text/css"),
    file(ui, "components.css", "ui/components.css", "text/css"),
    file(ui, "theme-init.js", "ui/theme-init.js", "text/javascript"),
    file(ui, "query-combobox.js", "ui/query-combobox.js", "text/javascript"),
    file(ui, "overlay-menu.js", "ui/overlay-menu.js", "text/javascript"),
    file(ui, "fonts/InterVariable.woff2", "ui/fonts/InterVariable.woff2", "font/woff2"),
    file(ui, "fonts/LICENSE.txt", "ui/fonts/LICENSE.txt", "text/plain"),
    { name: "ui/icons.svg", contentType: "image/svg+xml", read: async () => (await import(pathToFileURL(join(ui, "icons.js")).href) as IconModule).iconSprite() },
  ];
  return {
    name: "shared-assets",
    resolveId(source, importer) {
      if (source.startsWith("ui-web/")) return join(ui, source.slice("ui-web/".length));
      if (importer && importer.startsWith(ui) && (source === "react" || source.startsWith("react/"))) {
        return this.resolve(source, APP_ENTRY, { skipSelf: true });
      }
      return null;
    },
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const name = new URL(request.url!, "http://localhost").pathname.slice(1);
        const asset = assets.find((candidate) => candidate.name === name);
        if (asset === undefined) { next(); return; }
        asset.read().then((source) => { response.setHeader("Content-Type", asset.contentType); response.end(source); }, next);
      });
    },
    async generateBundle() {
      for (const asset of assets) this.emitFile({ type: "asset", fileName: asset.name, source: await asset.read() });
    },
  };
}

export default defineConfig({
  plugins: [react(), sharedAssets()],
  // The contract's codecs, as the contract suite imports them, are the generated sources themselves.
  resolve: { dedupe: ["react", "react-dom"], alias: [{ find: /^@ponygirls\/blabber-api\/(.*)\.js$/, replacement: fileURLToPath(new URL("../generated/typescript/", import.meta.url)) + "$1.ts" }] },
  cacheDir: process.env.BLABBER_VITE_CACHE_DIR ?? ".cache/vite",
  build: { outDir: process.env.BLABBER_WEB_OUT_DIR ?? "dist", emptyOutDir: true },
  server: { fs: { allow: ["..", sharedRoot("UI_WEB_ROOT", "../../shared/ui-web/")] } },
});

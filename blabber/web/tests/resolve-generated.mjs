// Node test runs resolve the contract's codec package (`@ponygirls/blabber-api/…`, as the contract suite imports it) to
// the generated TypeScript sources it is compiled from (blabber/generated/typescript), and a `.js` specifier of those
// sources to their `.ts` file. Node strips and transforms their types (`--experimental-transform-types`: the generated
// enums). The views (`.tsx`) are compiled by the bundler's own transform (rolldown, as Vite builds them), so that a case
// can render the production components.
import { registerHooks } from 'node:module';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { transformSync } from 'rolldown/experimental';
const PACKAGE = '@ponygirls/blabber-api/';
const GENERATED = new URL('../../generated/typescript/', import.meta.url);
const uiRoot = process.env.UI_WEB_ROOT ?? fileURLToPath(new URL('../../../shared/ui-web/', import.meta.url));
const uiRootUrl = pathToFileURL(uiRoot).href;
registerHooks({
  resolve(specifier, context, next) {
    if (specifier.startsWith('ui-web/')) return next(pathToFileURL(join(uiRoot, specifier.slice('ui-web/'.length))).href, context);
    if (context.parentURL?.startsWith(uiRootUrl) && (specifier === 'react' || specifier.startsWith('react/'))) {
      return next(specifier, { ...context, parentURL: import.meta.url });
    }
    if (specifier.startsWith(PACKAGE)) return next(new URL(specifier.slice(PACKAGE.length).replace(/\.js$/, '.ts'), GENERATED).href, context);
    try { return next(specifier, context); }
    catch (error) {
      if (error.code === 'ERR_MODULE_NOT_FOUND' && specifier.endsWith('.js') && context.parentURL?.startsWith(GENERATED.href)) return next(specifier.slice(0, -3) + '.ts', context);
      throw error;
    }
  },
  load(url, context, next) {
    if (!url.startsWith('file:') || !url.endsWith('.tsx')) return next(url, context);
    const path = fileURLToPath(url);
    const result = transformSync(path, readFileSync(path, 'utf8'), { lang: 'tsx', jsx: { runtime: 'automatic' } });
    if (result.errors.length > 0) throw new Error(`${path}: ${result.errors.map((error) => error.message).join('; ')}`);
    return { format: 'module', source: result.code, shortCircuit: true };
  },
});

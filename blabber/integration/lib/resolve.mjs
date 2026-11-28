// The contract's codec package (`@ponygirls/blabber-api/…`) resolves to the generated TypeScript it is compiled from
// (blabber/generated/typescript), and a `.js` specifier inside those sources to its `.ts` file, as the dashboard's and
// the contract suite's Node runs resolve it (blabber/web/tests/resolve-generated.mjs, without its `.tsx` transform).
import { registerHooks } from 'node:module';
const PACKAGE = '@ponygirls/blabber-api/';
const GENERATED = new URL('../../generated/typescript/', import.meta.url);
registerHooks({
  resolve(specifier, context, next) {
    if (specifier.startsWith(PACKAGE)) return next(new URL(specifier.slice(PACKAGE.length).replace(/\.js$/, '.ts'), GENERATED).href, context);
    try { return next(specifier, context); }
    catch (error) {
      if (error.code === 'ERR_MODULE_NOT_FOUND' && specifier.endsWith('.js') && context.parentURL?.startsWith(GENERATED.href)) return next(specifier.slice(0, -3) + '.ts', context);
      throw error;
    }
  },
});

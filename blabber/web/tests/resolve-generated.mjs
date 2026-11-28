// Node test runs resolve the contract's codec package (`@ponygirls/blabber-api/…`, as the contract suite imports it) to
// the generated TypeScript sources it is compiled from (blabber/generated/typescript), and a `.js` specifier of those
// sources to their `.ts` file. Node strips and transforms their types (`--experimental-transform-types`: the generated
// enums).
import { registerHooks } from 'node:module';
const PACKAGE = '@ponygirls/blabber-api/';
const GENERATED = new URL('../../generated/typescript/', import.meta.url);
registerHooks({ resolve(specifier, context, next) {
  if (specifier.startsWith(PACKAGE)) return next(new URL(specifier.slice(PACKAGE.length).replace(/\.js$/, '.ts'), GENERATED).href, context);
  try { return next(specifier, context); }
  catch (error) {
    if (error.code === 'ERR_MODULE_NOT_FOUND' && specifier.endsWith('.js') && context.parentURL?.startsWith(GENERATED.href)) return next(specifier.slice(0, -3) + '.ts', context);
    throw error;
  }
} });

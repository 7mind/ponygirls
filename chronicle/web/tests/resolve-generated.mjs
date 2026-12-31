import { registerHooks } from 'node:module';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
const uiRoot = process.env.UI_WEB_ROOT ?? fileURLToPath(new URL('../../../shared/ui-web/', import.meta.url));
const accountRoot = process.env.ACCOUNT_WEB_ROOT ?? fileURLToPath(new URL('../../../shared/account-web/', import.meta.url));
const modelsRoot = process.env.MODELS_WEB_ROOT ?? fileURLToPath(new URL('../../../shared/models-web/', import.meta.url));
registerHooks({ resolve(specifier, context, next) {
  if (specifier === 'account-web/account-ueba.js') return next(pathToFileURL(join(accountRoot, 'account-ueba.js')).href, context);
  if (specifier === 'models-web/models-ueba.js') return next(pathToFileURL(join(modelsRoot, 'models-ueba.js')).href, context);
  if (specifier.startsWith('ui-web/')) return next(pathToFileURL(join(uiRoot, specifier.slice('ui-web/'.length))).href, context);
  try { return next(specifier, context); }
  catch (error) {
    if (error.code === 'ERR_MODULE_NOT_FOUND' && specifier.endsWith('.js') && (context.parentURL?.includes('/generated/typescript/') || context.parentURL?.includes('/protocol/typescript/'))) return next(specifier.slice(0, -3) + '.ts', context);
    throw error;
  }
} });

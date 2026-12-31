import { registerHooks } from 'node:module';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
const project = process.env.LIVE_CODEC_PROJECT;
if (typeof project !== 'string' || project.length === 0) throw new Error('LIVE_CODEC_PROJECT required');
const generated = pathToFileURL(resolve(project, 'generated/typescript') + '/').href;
registerHooks({ resolve(specifier, context, next) {
  if (context.parentURL?.startsWith(generated)) {
    // The declaration and snapshot cover .ts only. Never prefer an adjacent unbound .js file.
    const source = new URL(specifier.replace(/\.js$/, '.ts'), context.parentURL);
    if (!source.href.startsWith(generated) || !source.href.endsWith('.ts')) throw new Error('unbound codec import');
    return next(source.href, context);
  }
  return next(specifier, context);
} });

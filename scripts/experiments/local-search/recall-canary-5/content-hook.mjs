/**
 * A resolve hook of Node, registered by `register-content.mjs`: the second recall canary's `services.mjs` asks for
 * its `./content.mjs` and is given this canary's `content.mjs`, which is that module and four sessions more.
 * Nothing else is redirected. Use: NODE_OPTIONS=--import=<this directory>/register-content.mjs before `up.sh`.
 */
export async function resolve(specifier, context, next) {
  if (specifier === './content.mjs' && context.parentURL !== undefined && context.parentURL.endsWith('/recall-canary-2/services.mjs')) return { url: new URL('./content.mjs', import.meta.url).href, shortCircuit: true };
  return next(specifier, context);
}

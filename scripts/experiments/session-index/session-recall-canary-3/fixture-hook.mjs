/**
 * A resolve hook of Node, registered by `register-fixture.mjs`: the first session recall canary's `prepare.mjs`
 * asks for its `./fixture.mjs` and is given this canary's `fixture.mjs`. Nothing else is redirected.
 * Use: NODE_OPTIONS=--import=<this directory>/register-fixture.mjs before that `prepare.mjs`.
 */
export async function resolve(specifier, context, next) {
  if (specifier === './fixture.mjs' && context.parentURL !== undefined && context.parentURL.endsWith('/session-recall-canary/prepare.mjs')) return { url: new URL('./fixture.mjs', import.meta.url).href, shortCircuit: true };
  return next(specifier, context);
}

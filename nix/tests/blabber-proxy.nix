# Blabber's proxy listener as the Home Manager stack renders it (smind.hm.services.agentic.blabber), run by an owned
# nginx in front of a recording stub on the backend's port (blabber-proxy-test.py): with the packaged web root, headless,
# and behind an edge that terminates TLS for a public origin. Placeholder hosts, invented values; no activation.
{ pkgs }:
let
  inherit (pkgs) lib;
  # Without flake inputs: every package is given, and a package default that is resolved fails.
  agenticServicesModule = import ../hm/agentic-services-server.nix { inputs = { }; };
  evaluate = stack: blabber: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ agenticServicesModule ./user-services-stub.nix ./agentic-services-legacy-config.nix
      # nginx in the sandbox has no certificate: the listener as it is rendered for plain HTTP.
      { smind.hm.services.agentic.host.scheme = lib.mkForce "http"; }
      { smind.hm.services.agentic = stack // {
          blabber = {
            enable = true;
            package = pkgs.hello;
            database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber"; passwordFile = "/run/secrets/blabber-database"; readinessUnit = null; };
          } // blabber;
        }; }
    ];
  }).config;
  # `expectPage`: the mode the case is about, declared here and checked against the rendering before any request.
  case = name: expectPage: config: publicHosts: let
    agentic = config.smind.hm.services.agentic;
    rendered = config.lib.ponygirls.agenticServices.blabberConfig.value;
  in {
    inherit name expectPage publicHosts;
    proxyConfig = "${config.lib.ponygirls.agenticServices.proxyConfig}";
    inherit (agentic) stateDirectory;
    inherit (agentic.host) hostname address;
    listenerPort = agentic.ports.blabber;
    backendPort = agentic.blabber.port;
    renderedWebRoot = rendered.webRoot;
    # The module's own setting for the live socket and the long poll, and what it must exceed.
    readTimeoutSeconds = 90;
    pullMaxWaitMs = rendered.limits.pullMaxWaitMs;
    pullMaxWaitMsBound = 50000;
  };
  cases = pkgs.writeText "blabber-proxy-cases.json" (builtins.toJSON [
    (case "page" true (evaluate { } { }) [ ])
    (case "headless" false (evaluate { } { webRoot = null; }) [ ])
    (case "edge" true (evaluate { urls.blabber = "https://chat.example"; } { }) [ "chat.example" "chat.example:443" ])
  ]);
  generated = ../../blabber/generated/typescript;
in pkgs.runCommand "blabber-proxy" {
  nativeBuildInputs = [ pkgs.python3 pkgs.nodejs ];
  # Not NGINX: nginx reads that variable as inherited sockets.
  NGINX_EXECUTABLE = "${pkgs.nginx}/bin/nginx";
} ''
  mkdir "$out"
  python3 ${./blabber-proxy-test.py} ${cases} "$TMPDIR/counts.json" "$out/unavailable.json"
  # Every fixed 503 the listener gave, decoded with Blabber's generated Failure codec (as the dashboard and the contract
  # suite decode it). That decoder does not validate: an obsolete envelope decodes to empty members. A body is a Failure
  # when its members are strings and it encodes back to itself; the obsolete envelope is not one.
  cat > "$TMPDIR/resolve.mjs" <<'JS'
  import { registerHooks } from 'node:module';
  const GENERATED = 'file://${generated}/';
  registerHooks({ resolve(specifier, context, next) {
    if (specifier.endsWith('.js') && context.parentURL?.startsWith(GENERATED)) return next(specifier.slice(0, -3) + '.ts', context);
    return next(specifier, context);
  } });
  JS
  cat > "$TMPDIR/decode.mjs" <<'JS'
  import assert from 'node:assert/strict';
  import { readFileSync, writeFileSync } from 'node:fs';
  import { isDeepStrictEqual } from 'node:util';
  const { Failure_JsonCodec } = await import('${generated}/blabber/api/Failure.ts');
  const { BaboonCodecContext } = await import('${generated}/BaboonSharedRuntime.ts');
  const [bodies, counts] = process.argv.slice(2);
  const codec = Failure_JsonCodec.instance, context = BaboonCodecContext.Default;
  const failureOf = json => {
    const failure = codec.decode(context, json);
    if (typeof failure.code !== 'string' || typeof failure.message !== 'string' || !isDeepStrictEqual(codec.encode(context, failure), json))
      throw new Error('not a Failure of blabber.api');
    return failure;
  };
  const observed = JSON.parse(readFileSync(bodies, 'utf8'));
  assert.equal(observed.length, 8);
  for (const { body } of observed) {
    const failure = failureOf(body);
    assert.deepEqual([failure.code, failure.message, failure.reason], ['unavailable', 'service unavailable', undefined]);
  }
  assert.throws(() => failureOf({ error: { code: 'unavailable', message: 'service unavailable' } }), /not a Failure/);
  const report = JSON.parse(readFileSync(counts, 'utf8'));
  report.tests.push('generated-failure-codec-decodes-every-observed-503', 'obsolete-error-envelope-rejected');
  report.cases = report.tests.length;
  writeFileSync(counts, JSON.stringify(report, null, 2) + '\n');
  JS
  node --experimental-transform-types --import "$TMPDIR/resolve.mjs" "$TMPDIR/decode.mjs" "$out/unavailable.json" "$TMPDIR/counts.json"
  cp "$TMPDIR/counts.json" "$out/counts.json"
''

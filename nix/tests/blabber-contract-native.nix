# Behavioral-Active/Blackbox-GoodCommunication. The client contract suite's real-server world
# (blabber/contract-suite/tests/real-server.acceptance.ts, the cases file of the on-demand JVM run) against the packaged
# native executable (`bin/blabber-server` of `packages.blabber`), on the owned PostgreSQL fixture's database `blabber` as its
# role without superuser rights (nix/tests/with-owned-postgres.py), in the build sandbox without network.
#
# The start: blabber/contract-suite/tests/run-real.sh --server EXECUTABLE --owned-database --report $out, which makes
# the instance with blabber/scripts/pilot-server.sh (init on the fixture's database: the example configuration with a
# loopback listener on a free port, its own plain-HTTP origin, lexical search; add-user alice, bob, carol, operator as
# administrator, ci of type agent), then `run --server`: check-config, migrate, serve, as the deployment's units run
# them; ready at the server's own line `blabber: ready`, read through a FIFO with a deadline. The suite registers the
# same cases as in the JVM run, the same file with the same profile: the two differ only in the server (this executable
# instead of the jar) and the database (the fixture's instead of a cluster of the instance's own, whose role is a
# superuser). The JUnit report is gated: any failure, error or skip, or an empty run, fails the check (counts.json).
#
# Stand-ins: none beyond the fixture. The suite needs no name resolution (every address is 127.0.0.1) and no embedding
# endpoint (`retrieval.embedding` is null, as in the JVM run: no registered case searches by meaning); HOME is the
# build's temporary directory. Each world's people sign in through `X-Forwarded-For` from the loopback, which stands
# where the deployment's reverse proxy stands, as in the JVM run.
#
# Establishes: every case the real-server world registers (wire, credentials and browser sessions, people, the
# administrator's reads and removals, archive, search with a token and a session, the live socket with its close codes
# and settled sockets) passes against the native executable on a role without superuser rights, its configuration
# accepted by its own check-config. Does not establish: anything of the proxy (blabber-proxy), a real browser or the
# dashboard (webRoot null; blabber-browser), search by meaning against a real endpoint, imperative accounts (off), a
# secure cookie (the origin is plain HTTP, cookie blabber-dev), the Home Manager units (blabber-hm-server), and the 31
# shared cases this world does not register: those that need the service's clock, a view of its waiting pulls or a
# room's head set (blabber/contract-suite/README.md, "Not run against the real server").
{ pkgs, blabberPackage, piExtensions }:
let
  fs = pkgs.lib.fileset;
  source = fs.toSource {
    root = ../..;
    fileset = fs.unions [
      ../../blabber/contract-suite
      ../../blabber/scripts/pilot-server.sh
      ../../blabber/docs/config.example.json
      ../../scripts/junit-gate.py
    ];
  };
  executable = "${blabberPackage}/bin/blabber-server";
in pkgs.runCommand "blabber-contract-native" ({
  nativeBuildInputs = [ pkgs.python3 pkgs.nodejs pkgs.coreutils pkgs.util-linux ];
  # The build's standard output may count as a terminal: without this a failing run writes ANSI sequences into the
  # JUnit XML, which the gate cannot parse.
  NO_COLOR = "1";
} // (import ./owned-postgres-environment.nix { inherit pkgs; })) ''
  export HOME=$TMPDIR
  cp -r ${source} source
  chmod -R u+w source
  cd source
  # Toolchain-only adaptation: the sandbox has no /usr/bin/env.
  patchShebangs --build blabber/scripts/pilot-server.sh blabber/contract-suite/tests/run-real.sh
  mkdir -p blabber/contract-suite/node_modules/@ponygirls
  ln -s ${piExtensions}/node_modules/@ponygirls/blabber-api blabber/contract-suite/node_modules/@ponygirls/blabber-api
  # The fixture interlock: outside the owned fixture the runner refuses before anything starts.
  status=0
  env -u PONYGIRLS_OWNED_FIXTURE_ROOT bash blabber/contract-suite/tests/run-real.sh --server ${executable} --owned-database \
    --report "$TMPDIR/refused" >refusal.log 2>&1 || status=$?
  if [[ $status -ne 2 ]] || ! grep -qF 'run-real.sh: refused: not inside the owned PostgreSQL fixture' refusal.log; then
    printf 'runner not refused outside the fixture (exit %s)\n' "$status" >&2; cat refusal.log >&2; exit 1
  fi
  rm refusal.log
  python3 ${./with-owned-postgres.py} bash blabber/contract-suite/tests/run-real.sh --server ${executable} --owned-database --report "$out"
''

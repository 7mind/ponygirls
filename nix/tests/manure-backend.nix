# Full JVM domain/PG/FS leg. BackendFixture's administrator is ONLY the disposable
# fixture provider; no deployment service role gains CREATEDB or DB-wide CREATE.
{ pkgs, squishLib }:
let
  sources=pkgs.callPackage ../pkg/chronicle/source.nix {};
  source=sources.manureJvmTests;
  environment=pkgs.callPackage ../pkg/chronicle/sbt-environment.nix {inherit squishLib;};
  bridge=pkgs.callPackage ../pkg/manure/posix.nix {};
  postgres=pkgs.postgresql_18.withPackages (p:[p.pgvector]);
in pkgs.runCommand "manure-complete-jvm-backend-filesystem" {
  nativeBuildInputs=[environment.tools.graal pkgs.python3 postgres pkgs.coreutils];
  LANG="C.UTF-8";LC_ALL="C.UTF-8";
  MANURE_POSIX_LIBRARY="${bridge.shared}/lib/libmanure_posix.so";
} ''
  set -euo pipefail
  umask 077
  cp -r ${source} source
  chmod -R u+w source
  cd source
  cmp manure/migration/schema.sql manure/backend/src/main/resources/manure-schema.sql
  mkdir "$out"
  export JAVA_TOOL_OPTIONS="''${JAVA_TOOL_OPTIONS:-}" SBT_OPTS="''${SBT_OPTS:-}"
  ${environment.setup}
  export JAVA_TOOL_OPTIONS="''${JAVA_TOOL_OPTIONS:-} -Xmx4g -XX:ActiveProcessorCount=4"
  export MANURE_SOURCE_ROOT="$PWD"
  # Suites run in groups: one forked test JVM and one owned PostgreSQL cluster per group, one group per
  # NIX_BUILD_CORES core (at most 16). Measured on 2026-12-05, from the outputs of the 13 passing builds of this
  # check since the suites reached 53 (53 to 56 suites, 928 to 1,004 cases) and from two builds at 91141c1a3 (56
  # suites, 971 cases) of a copy of this script with time stamps and no deadline (1-minute load 51 to 139 with 16
  # groups; 41 to 63 with one group):
  # - The suites' own times sum to 326 to 731 s with 16 groups (386 s in the stamped build; the 731 s during a full
  #   verification of another tree) and to 292 s with one group.
  # - Four suites run at one time, never more, whatever the number of groups: so in each grouped build read, once a
  #   second is allowed for the reports' whole-second stamps (by the code: sbt runs no more tasks at once than its
  #   JVM has processors, and the option above gives it 4). The grouped suites therefore take about a quarter of
  #   that sum (121 s for 386 s, 202 s for 731 s), CheckConfigSuite included, which runs alone after the others
  #   (14 to 25 s, once 36 s).
  # - The rest of a build is sbt's start and the compilation of both modules: about 85 s of 208 s in the stamped
  #   build, 91 s of 384 s with one group. In the heaviest build read, 82 s of the two tasks' 287 s; sbt's start
  #   before them is not stamped there (23 s in the stamped build) and is taken as 33 s.
  # Deadline: 2.5x (sbt start and compile 115 s + 730 s of suites / the groups that run at one time (at most 4) +
  # that tail 20 s): 792 s from four groups on; the serial case (1 core) gets ~2,160 s.
  cores=''${NIX_BUILD_CORES:-0}; (( cores > 0 )) || cores=$(nproc)
  groups=$(( cores < 16 ? cores : 16 ))
  running=$(( groups < 4 ? groups : 4 ))
  tests=$(( 730 / running ))
  deadline=$(( (115 + tests + 20) * 5 / 2 ))
  base=$(mktemp -d "$TMPDIR/manure-jvm-owned.XXXXXXXX")
  read -r -a ports <<<"$(python3 -c 'import socket,sys
  s=[socket.socket() for _ in range(int(sys.argv[1]))]
  for x in s: x.bind(("127.0.0.1",0))
  print(" ".join(str(x.getsockname()[1]) for x in s))' "$groups")"
  python3 - "$base/password" <<'PY'
  import os,secrets,sys
  fd=os.open(sys.argv[1],os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
  with os.fdopen(fd,'w') as f:f.write(secrets.token_urlsafe(48)+'\n')
  PY
  starts=()
  stop_clusters() {
    for start in "''${starts[@]}"; do wait "$start" 2>/dev/null || true; done
    for data in "$base"/data*; do pg_ctl -D "$data" -m immediate -w -t 30 stop >/dev/null 2>&1 || true; done
  }
  trap stop_clusters EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  # One initdb, copied per group. The clusters are discarded with the sandbox, so they skip crash durability;
  # scram_iterations=1 keeps the verifiers of the per-case runtime roles cheap.
  fixture_settings='-c fsync=off -c synchronous_commit=off -c full_page_writes=off -c scram_iterations=1'
  initdb -D "$base/data" -U postgres -A scram-sha-256 --pwfile="$base/password" --no-locale --encoding=UTF8 > "$base/init.log"
  urls=()
  for (( i = 0; i < groups; i++ )); do
    (
      cp -a "$base/data" "$base/data$i"
      pg_ctl -D "$base/data$i" -l "$base/server$i.log" -o "-h 127.0.0.1 -p ''${ports[i]} -k $base $fixture_settings" -w -t 30 start >/dev/null
    ) &
    starts+=($!)
    urls+=("jdbc:postgresql://127.0.0.1:''${ports[i]}/postgres")
  done
  startup_failed=0
  for start in "''${starts[@]}"; do wait "$start" || startup_failed=1; done
  if (( startup_failed )); then echo 'PostgreSQL cluster startup failed' >&2; exit 1; fi
  # Every group JVM receives its own MANURE_TEST_JDBC_URL from the sbt grouping.
  export MANURE_TEST_GROUP_JDBC="''${urls[*]}"
  export MANURE_TEST_JDBC_USER=postgres MANURE_TEST_JDBC_PASSWORD_FILE="$base/password" MANURE_TEST_ALLOW_CREATEDB=1
  echo "MANURE JVM SUITES: $groups test groups, one PostgreSQL cluster each, deadline $deadline s."
  status=0
  timeout --signal=TERM --kill-after=15s "$deadline" bash scripts/backend-sbt.sh \
    'manureStorage/testFull' 'manureServer/testFull' > "$out/run.log" 2>&1 || { status=$?; cat "$out/run.log"; }
  # One gate directory per module: one module's empty run cannot hide behind the other.
  gated=()
  for module in server backend; do
    mkdir -p "$out/manure/$module/target/test-reports"
    if [[ -d manure/$module/target/test-reports ]]; then
      find manure/$module/target/test-reports -maxdepth 1 -name '*.xml' -exec cp -t "$out/manure/$module/target/test-reports" {} +
    fi
    gated+=("$out/manure/$module/target/test-reports")
  done
  python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" "''${gated[@]}"
  exit "$status"
''

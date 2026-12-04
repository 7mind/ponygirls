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
  # NIX_BUILD_CORES core (at most 16).
  # Deadline: 2.5 x (first number 145 s + max(slowest suite 50 s, serial work 375 s / groups) + tail 20 s): 537 s at 16
  # groups, 1350 s at 1 group. The four numbers:
  # - slowest suite: the largest own time of a suite (a suite's own time is what ends its line "Test run ... finished");
  # - serial work: the sum of all suites' own times;
  # - tail: from the end of the last group that runs beside others to the end of CheckConfigSuite, whose group runs
  #   alone after them;
  # - first number: the whole sbt command less the slowest suite less the tail. It holds sbt's start, the compile and
  #   manureStorage's one suite (76 to 83 s, from the command's start to the start of the first test JVM of
  #   manureServer's groups), the time for which those groups run beyond the slowest suite (46 to 59 s) and 0.3 to
  #   0.4 s after CheckConfigSuite's end. Only four groups run at a time, the others wait for a task slot: sbt admits
  #   as many tasks at once as its JVM sees processors (Tags.limitAll(EvaluateTask.SystemProcessors) in
  #   project/TestGroups.scala), and the -XX:ActiveProcessorCount=4 above reaches sbt's own JVM too. run.log shows it:
  #   a JVM writes a line "Picked up JAVA_TOOL_OPTIONS" when it starts; four such lines follow the list of
  #   manureServer's groups, and each further one follows the last suite of a group that has ended.
  # Measured on 2026-12-04 by two builds of each of two trees, each build begun when the host's last minute had shown a
  # 1-minute load below 64, less than 50 MiB/s written to the system disk and iowait below 3 %; over the four builds
  # the load was 11.5 to 37.0, a build's median written rate 15.5 to 40.0 MiB/s and its median iowait 0.3 to 1.0 %.
  # Measured at 16 groups only; with fewer groups nothing was measured. In seconds, first and second build:
  # - commit 6b982f335 (46 suites, 857 cases): whole 168.7 and 187.5; slowest suite 30.5 and 32.5; serial work 308 and
  #   328; tail 15.3 and 15.4; first number 122.9 and 139.6;
  # - that commit with the next change of Manure's suites merged (47 suites, 928 cases): whole 191.3 and 205.7; slowest
  #   suite 49.998 and 48.4; serial work 370 and 373; tail 15.1 and 14.8; first number 126.2 and 142.5.
  # Each number of the formula is the largest of its four measurements, rounded up to a multiple of 5 s. The deadline
  # at 16 groups is 2.6 times the largest whole measured.
  # How they were taken: from builds of this check in which every line of sbt's output was stamped with the time at
  # which it was written, between a stamped line at the command's start and one at its end. sbt writes a suite's lines
  # together when the suite has ended, so the stamp of its "finished" line is the suite's end and the stamp of its
  # "started" line is not its begin.
  cores=''${NIX_BUILD_CORES:-0}; (( cores > 0 )) || cores=$(nproc)
  groups=$(( cores < 16 ? cores : 16 ))
  tests=$(( 375 / groups )); (( tests > 50 )) || tests=50
  deadline=$(( (145 + tests + 20) * 5 / 2 ))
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

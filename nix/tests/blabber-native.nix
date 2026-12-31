# Behavioral-Active/Blackbox-GoodCommunication. The static ELF of the package, driven over loopback HTTP on the owned
# fixture's database `blabber` as its role without superuser rights (blabber/scripts/test-native.sh).
{ pkgs, blabberPackage }:
let
  sources = pkgs.callPackage ../pkg/chronicle/source.nix { };
  executable = "${blabberPackage.nativeArtifact}/libexec/blabber-server";
  withOwnedPostgres = "${pkgs.python3}/bin/python3 ${./with-owned-postgres.py}";
in pkgs.runCommand "blabber-native" ({
  nativeBuildInputs = [ pkgs.python3 pkgs.nodejs pkgs.coreutils pkgs.binutils ];
  BLABBER_SERVER_COMMAND = "${blabberPackage}/bin/blabber-server";
} // (import ./owned-postgres-environment.nix { inherit pkgs; })) ''
  cp -r ${sources.blabberNativeTests} source
  chmod -R u+w source
  cd source
  mkdir -p node_modules/@ponygirls
  ln -s ${pkgs.callPackage ../pkg/pi-extensions/blabber-api.nix { }} node_modules/@ponygirls/blabber-api
  readelf -lW ${executable} > headers.txt
  readelf -dW ${executable} > dynamic.txt
  # Static: no program interpreter, no needed shared object. (`! grep` would not stop the build under errexit.)
  if grep -q INTERP headers.txt || grep -q NEEDED dynamic.txt; then echo 'blabber-server is not a static ELF' >&2; exit 1; fi
  rm headers.txt dynamic.txt
  # The fixture interlock: outside the owned fixture, or with a descriptor of another database of the same cluster,
  # the runner refuses before the executable starts.
  refused() {
    local reason=$1 status=0
    shift
    "$@" >refusal.log 2>&1 || status=$?
    if [[ $status -ne 2 ]] || ! grep -qF "test-native.sh: refused: $reason" refusal.log; then
      printf 'runner not refused (exit %s): %s\n' "$status" "$*" >&2; cat refusal.log >&2; exit 1
    fi
    printf 'refused: %s\n' "$(<refusal.log)"
  }
  descriptor='{"jdbcUrl":"jdbc:postgresql://127.0.0.1:1/other","user":"other","passwordFile":"/nonexistent"}'
  refused 'not inside the owned PostgreSQL fixture' env -u PONYGIRLS_OWNED_FIXTURE_ROOT PONYGIRLS_TEST_DATABASE_BLABBER="$descriptor" \
    bash blabber/scripts/test-native.sh
  refused "PONYGIRLS_TEST_DATABASE_BLABBER does not name the fixture's own database blabber" ${withOwnedPostgres} bash -c \
    'PONYGIRLS_TEST_DATABASE_BLABBER=$PONYGIRLS_TEST_DATABASE_HAYSTACK exec bash blabber/scripts/test-native.sh'
  rm refusal.log
  # Inherited libpq settings that would point the driver's psql elsewhere (or fail it): the run passes only if psql
  # ignores them and reaches the endpoint the runner validated.
  BLABBER_REPORT_DIR="$out" ${withOwnedPostgres} env PGHOSTADDR=127.0.0.2 PGHOST=127.0.0.2 PGPORT=1 PGDATABASE=other PGUSER=other \
    PGSERVICE=absent PGSERVICEFILE=/nonexistent PGPASSFILE=/nonexistent ${pkgs.runtimeShell} blabber/scripts/test-native.sh
''

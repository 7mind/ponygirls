# The managed ClickHouse provider rehearsed on servers the build owns: nix/clickhouse/provider.py with the written
# configuration and the manifest of nix/clickhouse/policy.nix, as the adapters get them. The storage engine and
# Haystack's storage as a provisioned user are the JVM check haystack-clickhouse-provisioned-jvm.
{ pkgs }:
let
  policy = import ./provisioned-clickhouse-fixture.nix { inherit pkgs; };
in pkgs.runCommand "shared-clickhouse-provider-rehearsal" {
  nativeBuildInputs = [ pkgs.python3 pkgs.coreutils ];
  passthru = { inherit policy; };
} ''
  export CH_LANE=${./with-provisioned-clickhouse.py}
  export CH_PROVIDER=${../clickhouse/provider.py}
  export CH_POLICY=${policy.manifest}
  python3 ${./clickhouse-provider-files-test.py} ${../clickhouse/provider.py}
  python3 ${./clickhouse-provider-credential-transport-test.py} ${../clickhouse/provider.py}
  python3 ${./shared-clickhouse-test.py}
  touch "$out"
''

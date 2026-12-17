# Chronicle's PACKAGED executable natively (the owner's decisions Q674 and Q680): whole test classes in which every
# `serve` and `migrate-store` is a process of `${chroniclePackage}/libexec/chronicle-server` (the package's link to its
# static image), started by the class from the absolute path given here and witnessed by its live /proc/<pid>/exe before
# its result counts (chronicle/server/src/test/scala/chronicle/NativeAcceptanceProcess.scala). The JVM of a class seeds
# and inspects, with the production POSIX library; it runs none of the operations claimed native. The runner,
# chronicle/scripts/test-posix-native.sh, owns every server it uses and runs as one command under the private-root
# wrapper (trusted-root.nix): the service refuses the build sandbox's own root for a directory of upload bytes and for
# the transfer's scratch directory.
#   part "member": the verify member chronicle-posix-native (Q674): a directory placement served on MongoDB and on
#     ClickHouse, and both whole transfers from PostgreSQL to MongoDB with their successors served twice.
#   part "clickhouse-transfer": the on-demand check chronicle-clickhouse-native-transfer (Q680): the same runner under the
#     same wrapper for both whole transfers from PostgreSQL to ClickHouse; in no verify set.
{ pkgs, squishLib, chroniclePackage, part ? "member" }:
let
  sources = pkgs.callPackage ../pkg/chronicle/source.nix { };
  suite = pkgs.callPackage ./sbt-suite.nix { inherit squishLib; };
  trustedRoot = "${pkgs.callPackage ./trusted-root.nix { }}/bin/trusted-root";
  ownedMongod = "${pkgs.callPackage ./sandboxed-mongod.nix { }}/bin/mongod";
  library = (pkgs.callPackage ../pkg/chronicle/posix-link.nix { }).library;
  # The report directories the runner writes, one a class of the part.
  classes = {
    member = { name = "chronicle-posix-native"; reports = [ "directory-mongodb" "directory-clickhouse" "transfer-mongodb" ]; };
    clickhouse-transfer = { name = "chronicle-clickhouse-native-transfer"; reports = [ "transfer-clickhouse" ]; };
  }.${part};
in suite {
  inherit (classes) name;
  source = sources.chroniclePosixNativeTests;
  nativeBuildInputs = [ pkgs.util-linux ];
  runner = "${trustedRoot} env MONGODB_BIN=${ownedMongod} CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse CHRONICLE_POSIX_LIBRARY=${library}"
    + " bash chronicle/scripts/test-posix-native.sh ${part} ${chroniclePackage}/libexec/chronicle-server";
  reports = map (report: "chronicle/target/native-reports/${report}") classes.reports;
}

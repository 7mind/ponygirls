# ClickHouse's release decisions in the Chronicle hosting modules, and nothing else (the server's are in
# chronicle/server/.../storage/clickhouse/ClickHouseRelease.scala). nix/lib/chronicle-native-store.nix composes this file; the hosting
# modules and their checks change with it only through that composition. ClickHouse's release changes this file (and
# nix/tests/chronicle-clickhouse-expect.nix, its checks' independent expectation), never a common file.
{ lib }:
{
  # true: the server these modules ship serves storage = "clickhouse" (its leaf admits it), and the hosted acceptance, the
  # VM check below, is green: both service managers, each with the uploads in the store and in a directory, readiness, the
  # service's user, the runtime password, a restart that reads what the first process wrote, on a server whose user holds
  # the privileges the operator page names.
  released = true;
  # Options beside the shared ones that only ClickHouse's hosting has (its successor settings, validated): none yet.
  options = { };
  # Named checks of a ClickHouse selection beyond the shared ones (a feature the hosting refuses on request among them):
  # none. The modules render no backup and no standby instance for this store (the operator page says so; no option asks
  # for either). Each is { assertion; message }, evaluated only when ClickHouse is selected.
  checks = { context, cfg, ... }: { };
  # Members it adds to the rendered file of a ClickHouse selection: none yet.
  render = { cfg, ... }: { };
  # ClickHouse's on-demand VM check, `nix build .#onDemand.chronicle-clickhouse-vm` (never part of verify).
  vm = { pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }:
    import ../tests/chronicle-clickhouse-vm.nix { inherit pkgs nixpkgs chronicleModule chronicleHmModule chroniclePackage; };
}

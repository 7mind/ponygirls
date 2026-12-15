# ClickHouse's release decisions in the Chronicle hosting modules, and nothing else (the server's are in
# chronicle/server/.../storage/clickhouse/ClickHouseRelease.scala). nix/lib/chronicle-native-store.nix composes this file; the hosting
# modules and their checks change with it only through that composition. ClickHouse's release changes this file (and
# nix/tests/chronicle-clickhouse-expect.nix, its checks' independent expectation), never a common file.
{ lib }:
{
  # false: the server these modules ship refuses storage = "clickhouse" at its start, so the modules veto a host that selects
  # it. Flipped only together with the server's leaf.
  released = false;
  # Options beside the shared ones that only ClickHouse's hosting has (its successor settings, validated): none yet.
  options = { };
  # Named checks of a ClickHouse selection beyond the shared ones (a feature the hosting refuses on request among them):
  # none yet. Each is { assertion; message }, evaluated only when ClickHouse is selected.
  checks = { context, cfg, ... }: { };
  # Members it adds to the rendered file of a ClickHouse selection: none yet.
  render = { cfg, ... }: { };
  # ClickHouse's on-demand VM check, `nix build .#onDemand.chronicle-clickhouse-vm` (never part of verify): null, none yet.
  vm = { pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }: null;
}

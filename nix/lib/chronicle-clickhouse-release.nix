# ClickHouse's release decisions in the Chronicle hosting modules, and nothing else (the server's are in
# chronicle/server/.../storage/clickhouse/ClickHouseRelease.scala). nix/lib/chronicle-native-store.nix composes this file; the hosting
# modules and their checks change with it only through that composition. ClickHouse's release changes this file (and
# nix/tests/chronicle-clickhouse-expect.nix, its checks' independent expectation), never a common file.
{ lib }:
{
  # false: the server these modules ship serves storage = "clickhouse", but the hosted acceptance is missing. The VM check
  # below, on the managed ClickHouse provider, refused every start of both service managers `store-grants` (the provider
  # grants no privilege on the system tables the store's checked start reads), so the modules keep vetoing a host that
  # selects it (owner's rule, Q660). Flipped only with that VM check green.
  released = false;
  # Options beside the shared ones that only ClickHouse's hosting has (its successor settings, validated): none yet.
  options = { };
  # Named checks of a ClickHouse selection beyond the shared ones (a feature the hosting refuses on request among them):
  # none. The modules render no backup and no standby instance for this store (the operator page says so; no option asks
  # for either). Each is { assertion; message }, evaluated only when ClickHouse is selected.
  checks = { context, cfg, ... }: { };
  # Members it adds to the rendered file of a ClickHouse selection: none yet.
  render = { cfg, ... }: { };
  # ClickHouse's on-demand VM check, `nix build .#onDemand.chronicle-clickhouse-vm` (never part of verify): the hosted
  # acceptance that is still red (see `released`). Its nodes select ClickHouse, so it evaluates only with `released` flipped.
  vm = { pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }:
    import ../tests/chronicle-clickhouse-vm.nix { inherit pkgs nixpkgs chronicleModule chronicleHmModule chroniclePackage; };
}

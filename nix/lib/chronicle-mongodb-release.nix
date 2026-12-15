# MongoDB's release decisions in the Chronicle hosting modules, and nothing else (the server's are in
# chronicle/server/.../storage/mongodb/MongoRelease.scala). nix/lib/chronicle-native-store.nix composes this file; the hosting
# modules and their checks change with it only through that composition. MongoDB's release changes this file (and
# nix/tests/chronicle-mongodb-expect.nix, its checks' independent expectation), never a common file.
{ lib }:
{
  # true: the server these modules ship serves storage = "mongodb", and the hosted acceptance ran green under real service
  # managers (vm below) with the bytes in the store. A host that selects files.placement = "filesystem" is rendered as for
  # every native store; that start is refused by the server under the unit (store-binding, a named limit on the operator page).
  released = true;
  # Options beside the shared ones that only MongoDB's hosting has: none. An inherited directory (the server's
  # `inheritedFiles`) is not hosted by the modules; the operator page says so.
  options = { };
  # Named checks of a MongoDB selection beyond the shared ones: none. The modules render no backup and no standby unit
  # for a native store at all (chronicle-native-store.nix), so there is nothing to request and nothing to refuse here.
  checks = { context, cfg, ... }: { };
  # Members it adds to the rendered file of a MongoDB selection: none.
  render = { cfg, ... }: { };
  # MongoDB's on-demand VM check, `nix build .#onDemand.chronicle-mongodb-vm` (never part of verify): an authenticated
  # replica set, the system service and the Home Manager user service, their readiness, restart and directory.
  vm = { pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }:
    import ../tests/chronicle-mongodb-vm.nix { inherit pkgs nixpkgs chronicleModule chronicleHmModule chroniclePackage; };
}

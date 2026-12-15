# MongoDB's release decisions in the Chronicle hosting modules, and nothing else (the server's are in
# chronicle/server/.../storage/mongodb/MongoRelease.scala). nix/lib/chronicle-native-store.nix composes this file; the hosting
# modules and their checks change with it only through that composition. MongoDB's release changes this file (and
# nix/tests/chronicle-mongodb-expect.nix, its checks' independent expectation), never a common file.
{ lib }:
{
  # false: the server these modules ship refuses storage = "mongodb" at its start, so the modules veto a host that selects
  # it. Flipped only together with the server's leaf.
  released = false;
  # Options beside the shared ones that only MongoDB's hosting has (its successor settings, validated): none yet.
  options = { };
  # Named checks of a MongoDB selection beyond the shared ones (a feature the hosting refuses on request among them):
  # none yet. Each is { assertion; message }, evaluated only when MongoDB is selected.
  checks = { context, cfg, ... }: { };
  # Members it adds to the rendered file of a MongoDB selection: none yet.
  render = { cfg, ... }: { };
  # MongoDB's on-demand checks (nix build .#onDemand.<name>; never part of verify): none yet.
  onDemand = { pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }: { };
}

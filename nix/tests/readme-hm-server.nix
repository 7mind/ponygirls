# The root README's consumer examples, each the exact text of the README (a fixture that the README does not hold fails
# the evaluation), evaluated against the actual exported modules: the Home Manager stack on the PostgreSQL provider,
# the same stack with Haystack on the managed ClickHouse, and Haystack's NixOS module on the managed ClickHouse.
# This checks options/default constructors/graph, not live activation/runtime.
{ pkgs, inputs, ponygirls }:
let
  lib=pkgs.lib;
  readme=builtins.readFile ../../README.md;
  documented=fixture: lib.hasInfix (builtins.readFile fixture) readme;
  fixture=./fixtures/readme-hm-server.nix;
  home=example: (lib.evalModules {
    specialArgs={inherit pkgs;inputs=inputs//{inherit ponygirls;};};
    modules=[./user-services-stub.nix example];
  }).config;
  config=home fixture;
  services=config.systemd.user.services;
  # Haystack on ClickHouse, Manure on PostgreSQL: both providers, each with its service's key.
  clickhouseFixture=./fixtures/readme-clickhouse-hm.nix;
  onClickhouse=home clickhouseFixture;
  clickhouseServices=onClickhouse.systemd.user.services;
  clickhouseKey="ponygirls-clickhouse-database-haystack.service";
  haystack=onClickhouse.lib.ponygirls.agenticServices.haystackConfig.value;
  # NixOS: Haystack's module alone brings the provider's options.
  nixosFixture=./fixtures/readme-clickhouse-nixos.nix;
  system=(inputs.nixpkgs.lib.nixosSystem {
    system=pkgs.stdenv.hostPlatform.system;
    specialArgs.inputs=inputs//{inherit ponygirls;};
    modules=[nixosFixture {system.stateVersion="26.11";}];
  }).config;
  units=system.systemd.services;
  failed=evaluated: map (a: a.message) (lib.filter (a: !a.assertion) evaluated.assertions);
  store=import ../lib/service-clickhouse-options.nix {inherit lib;};
in
assert documented fixture && documented clickhouseFixture && documented nixosFixture;
assert lib.all (a: a.assertion) config.assertions;
assert services.agentic-manure-migrate.Unit.Requires==["ponygirls-database-manure.service"];
assert services.agentic-haystack-migrate.Unit.Requires==["ponygirls-database-haystack.service"];
assert config.warnings==[] && services?agentic-haystack-backup && !(services?ponygirls-clickhouse);
# The ClickHouse example: Haystack waits for its key of the ClickHouse provider, Manure for its database of PostgreSQL.
assert failed onClickhouse==[];
assert clickhouseServices.agentic-haystack-migrate.Unit.Requires==[clickhouseKey] && clickhouseServices.agentic-manure-migrate.Unit.Requires==["ponygirls-database-manure.service"];
assert clickhouseServices?ponygirls-clickhouse && clickhouseServices?ponygirls-clickhouse-database-haystack && clickhouseServices?ponygirls-postgres;
assert !(clickhouseServices?ponygirls-database-haystack) && !(clickhouseServices?agentic-haystack-backup) && onClickhouse.systemd.user.timers=={};
assert haystack.storage=="clickhouse" && !(haystack?database);
assert onClickhouse.warnings==[(store.backupWarning {context="smind.hm.services.agentic.haystack";unit="agentic-haystack.service";})];
# The NixOS example: set-up waits for the key's unit.
assert lib.filter (message: lib.hasPrefix "smind.services.haystack" message || lib.hasInfix "ClickHouse" message) (failed system)==[];
assert units.haystack-setup.requires==[clickhouseKey] && units.haystack-setup.after==[clickhouseKey];
assert !system.services.postgresql.enable && !(units?haystack-backup);
assert builtins.elem (store.backupWarning {context="smind.services.haystack";unit="haystack.service";}) system.warnings;
pkgs.runCommand "readme-home-manager-server-consumer-example" {} "touch $out"

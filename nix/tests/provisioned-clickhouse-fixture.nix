# The provider's policy (nix/clickhouse/policy.nix) for the checks' disposable servers: its written configuration, its
# manifest and its scripts as the adapters get them, for four keys. The places are placeholders: the fixture
# (with-provisioned-clickhouse.py) moves the state root and the password files into a private directory and the port to
# a free one. One key has a database and a user named otherwise than the key.
{ pkgs }:
import ../clickhouse/policy.nix {
  inherit (pkgs) lib;
  inherit pkgs;
  cfg = {
    package = pkgs.clickhouse;
    stateDirectory = "/unused-evaluation-path";
    port = 18123;
    logLevel = "information";
    databases = builtins.mapAttrs (key: names: names // { passwordFile = "/unused/${key}"; createPassword = true; }) {
      haystack = { name = "haystack"; user = "haystack"; };
      manure = { name = "manure"; user = "manure"; };
      chronicle = { name = "chronicle_store"; user = "chronicle_service"; };
      blabber = { name = "blabber"; user = "blabber"; };
    };
  };
}

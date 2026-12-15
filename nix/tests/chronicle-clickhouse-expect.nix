# What the two module checks (chronicle-modules.nix, chronicle-hm-server.nix) expect of a ClickHouse selection, written here
# and not read from nix/lib/chronicle-clickhouse-release.nix: a check that took its expectation from the leaf would pass
# whatever the leaf said. ClickHouse's release changes this file beside its leaf.
{
  # A valid ClickHouse deployment is refused by ClickHouse's release veto, and by nothing else.
  vetoed = true;
}

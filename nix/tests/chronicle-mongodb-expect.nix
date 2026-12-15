# What the two module checks (chronicle-modules.nix, chronicle-hm-server.nix) expect of a MongoDB selection, written here
# and not read from nix/lib/chronicle-mongodb-release.nix: a check that took its expectation from the leaf would pass
# whatever the leaf said. MongoDB's release changes this file beside its leaf.
{
  # A valid MongoDB deployment is refused by MongoDB's release veto, and by nothing else.
  vetoed = true;
}

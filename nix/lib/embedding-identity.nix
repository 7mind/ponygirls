# The two kinds of identity a block of nix/lib/embedding-options.nix states, as Haystack, Manure and Blabber read them
# where they read their configuration. Declared: the block states every member of the embedding space. Reported: it
# states `manifestUrl` alone, where the embedding service publishes its manifest. A service refuses a block of both
# kinds and a block of neither; the modules refuse it at evaluation and render no key of the kind a block is not of
# (Haystack's and Blabber's servers take a key with the value null for a stated key).
{ lib }:
let
  reportedKey = "manifestUrl";
  # The members of the embedding space, which a declared block states.
  declaredKeys = [ "model" "revision" "dimensions" "sendDimensions" "queryPrefix" "documentPrefix" "normalization" ];
  stated = embedding: key: embedding.${key} != null;
in
rec {
  isReported = embedding: stated embedding reportedKey && !(lib.any (stated embedding) declaredKeys);
  isDeclared = embedding: !(stated embedding reportedKey) && lib.all (stated embedding) declaredKeys;
  # No endpoint, or a block of exactly one kind.
  holds = embedding: embedding == null || isReported embedding || isDeclared embedding;
  # What an assertion says after the option's name: it names the options and no value.
  rule = "states either ${reportedKey} (the embedding service reports its identity) or all of ${lib.concatStringsSep ", " (lib.init declaredKeys)} and ${lib.last declaredKeys} (the configuration declares it), never both and never neither.";
  # The block as its service reads it: without the declared keys when it states `manifestUrl`, without `manifestUrl`
  # otherwise.
  render = embedding: builtins.removeAttrs embedding (if stated embedding reportedKey then declaredKeys else [ reportedKey ]);
}

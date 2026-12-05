# Optional explicit profile, no ambient credentials/models or automatic failover. A block states the identity of what
# its endpoint serves in one of two ways, declared (every one of model, revision, dimensions, sendDimensions,
# queryPrefix, documentPrefix and normalization) or reported (manifestUrl alone): nix/lib/embedding-identity.nix has
# the rule, which each module asserts, and the rendering.
{ lib, extraOptions ? { } }:
let inherit (lib) mkOption types;
in mkOption {
  default = null;
  type = types.nullOr (types.submodule { options = {
    operationUrl = mkOption { type = types.str; description = "Full embedding operation URL, including /v1/embeddings if required."; };
    manifestUrl = mkOption { type = types.nullOr types.str; default = null; description = "Address of the embedding service's manifest (embedding-manifest-v1), for an identity the embedding service reports: set it alone, with model, revision, dimensions, sendDimensions, documentPrefix, queryPrefix and normalization left null. It has the scheme, host and port of operationUrl (the operation's credential is sent to it); the service refuses another origin. The service asks it at every start and while it runs: it holds embedding while the embedding service reports another identity, and its next start adopts that identity and embeds everything again. The managed embedding server of nix/nixos/chronicle-models.nix publishes its manifest at <operationUrl>/manifest. Null: the identity is declared by those seven options, all of them."; };
    model = mkOption { type = types.nullOr types.str; default = null; };
    revision = mkOption { type = types.nullOr types.str; default = null; description = "Operator-pinned immutable revision of a declared identity. A service adopts a changed identity at its next start and embeds everything again. The text names an embedding space: the weights and what changes the vectors by design (the data type, the pooling, the input limit, text only or not, the width). It does not name the version of the runtime that serves them, and an unchanged text does not show that a later runtime computes vectors that fit the index an earlier one built: what covers an upgrade of the runtime is the comparison of the two runtimes (chronicle/scripts/compare-embedding-runtimes.py). A text in use is the name of its space and is not changed for an upgrade that comparison covers, also where the text names a runtime's version."; };
    dimensions = mkOption { type = types.nullOr (types.ints.between 1 4000); default = null; };
    sendDimensions = mkOption { type = types.nullOr types.bool; default = null; };
    documentPrefix = mkOption { type = types.nullOr types.str; default = null; };
    queryPrefix = mkOption { type = types.nullOr types.str; default = null; };
    normalization = mkOption { type = types.nullOr (types.enum [ "cosine" ]); default = null; };
    credentialFile = mkOption { type = types.str; description = "Explicit runtime file. Empty regular file means no Authorization; absent/unreadable is an error."; };
    deadlineMs = mkOption { type = types.ints.between 1 3600000; };
    maxResponseBytes = mkOption { type = types.ints.positive; };
    maxBatch = mkOption { type = types.ints.positive; };
    maxInputBytes = mkOption { type = types.ints.positive; };
    maxRequestBytes = mkOption { type = types.ints.positive; };
  } // extraOptions; });
}

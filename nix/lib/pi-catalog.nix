let
  # Model IDs come from the vendored model-data snapshot — the same catalog
  # the built pi loads at runtime (refresh procedure in
  # nix/pkg/pi-coding-agent/package.nix). Reading piBase.src here would be
  # import-from-derivation, which nix flake check forbids during evaluation.
  catalogPath = ../pkg/pi-coding-agent/model-data/openai-codex.json;
  catalogText = builtins.readFile catalogPath;
  latestFamilyModel = family: source: text:
    let
      ids = builtins.concatLists (builtins.filter builtins.isList (builtins.split "\"(gpt-[0-9.]+-${family})\"" text));
      versionOf = id: builtins.head (builtins.match "gpt-([0-9.]+)-${family}" id);
      newest = builtins.foldl' (best: id: if best == null || builtins.compareVersions (versionOf id) (versionOf best) > 0 then id else best) null ids;
    in
    if newest == null then throw "no gpt-*-${family} model in ${source}; refresh model-data (see nix/pkg/pi-coding-agent/package.nix) or set programs.pi.historian.model explicitly" else newest;
  latestSolModel = latestFamilyModel "sol";
in
{
  inherit catalogPath catalogText latestSolModel latestFamilyModel;
  latestCodexSolModel = latestSolModel catalogPath catalogText;
  latestCodexLunaModel = latestFamilyModel "luna" catalogPath catalogText;
}

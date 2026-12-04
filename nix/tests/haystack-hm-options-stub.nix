{ llmEnableDefault }:
{ lib, ... }: {
  options.assertions = lib.mkOption {
    type = lib.types.listOf lib.types.attrs;
    default = [ ];
  };
  # Minimal stand-ins for the real HM options this client
  # module contributes to (programs.mcp/codex, yolo vars,
  # home.packages, home.username).
  options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
  options.programs.codex.settings = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
  options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = llmEnableDefault; };
  options.smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
  options.smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption { type = lib.types.attrsOf lib.types.attrs; default = { }; };
  options.smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
  options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
  options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
}

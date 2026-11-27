# Blabber client module: the exact blabber.json, the sandbox projection, the
# refusals of bad values. Real registry/Pi/yolo composition with stubbed Home
# Manager leaves; placeholder hosts and paths, no token anywhere.
#
# The build step hands every rendered blabber.json to the extension's own
# settings parser: what the module accepts, the extension accepts; the
# endpoints in `refusedUrls`, the extension refuses too.
{ pkgs, nixpkgs, inputs }:
let
  lib = nixpkgs.lib;
  system = "x86_64-linux";
  agentDir = "/home/alice/.pi/agent";
  tokenFile = "/run/user/1000/secrets/blabber.token";

  evaluateWith = llmEnable: extraModules: blabber: (lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { inherit system; }; inherit inputs; };
    modules = [
      (import ../hm/tools.nix { inherit inputs; })
      ../hm/codex.nix
      ../hm/pi.nix
      (import ../hm/yolo.nix { inherit inputs; })
      ../hm/blabber.nix
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.programs.mcp = lib.mkOption {
          type = lib.types.submodule {
            freeformType = lib.types.attrsOf lib.types.anything;
            options.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
          };
          default = { };
        };
        options.programs.codex = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
        options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
        options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
        options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
        options.xdg.stateHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.local/state"; };
        options.xdg.configHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.config"; };
      })
      {
        smind.hm.dev.llm.enable = llmEnable;
        smind.hm.dev.llm.blabber = blabber;
      }
    ] ++ extraModules;
  }).config;
  evaluate = llmEnable: evaluateWith llmEnable [ ];

  enabled = settings: evaluate true ({ enable = true; url = "https://blabber.example/chat"; inherit tokenFile; } // settings);
  rendered = config: config.home.file."${agentDir}/blabber.json".text;
  failures = config: map (a: a.message) (lib.filter (a: !a.assertion) config.assertions);
  refusedWith = pattern: config: failures config != [ ]
    && lib.all (message: builtins.match "smind[.]hm[.]dev[.]llm[.]blabber.*" message != null) (failures config)
    && lib.any (message: builtins.match pattern message != null) (failures config);

  main = enabled { };
  disabled = evaluate true { enable = false; };

  acceptedUrls = [
    { url = "http://127.0.0.1:8448"; }
    { url = "http://[::1]:8448/"; }
    { url = "http://LOCALHOST"; }
    { url = "http://blabber.localhost:8080/api/"; }
    { url = "http://blabber.example:8080"; allowInsecureHttp = true; }
    { url = "HTTPS://Blabber.Example:443/a/b-c_d.e~f"; }
    { url = "https://192.0.2.10:65535"; }
    { url = "https://blabber.example."; }
    { url = "https://xn.example/xn--a"; }
    { url = "https://axn--a.example"; }
    { url = "https://blabber.example/${lib.concatStrings (lib.replicate 2020 "a")}"; }
  ];
  accepted = map enabled acceptedUrls ++ acceptedTokenFiles;

  credentials = "credentials";
  queryOrFragment = "a query or a fragment";
  percent = "a percent sign";
  shape = "http[(]s[)] URL";
  plainHttp = "plain http";
  refusedUrls = [
    { pattern = plainHttp; url = "http://blabber.example"; }
    { pattern = plainHttp; url = "http://127.0.0.2:8448"; }
    { pattern = plainHttp; url = "http://localhost.:8448"; }
    { pattern = credentials; url = "https://alice:secret@blabber.example"; }
    { pattern = credentials; url = "https://alice@blabber.example"; }
    { pattern = queryOrFragment; url = "https://blabber.example/?room=a"; }
    { pattern = queryOrFragment; url = "https://blabber.example/#a"; }
    { pattern = queryOrFragment; url = "https://blabber.example?"; }
    { pattern = percent; url = "https://blabber.example/a%2Fb"; }
    { pattern = percent; url = "https://blabber.example/%zz"; }
    { pattern = shape; url = "ftp://blabber.example"; }
    { pattern = shape; url = "blabber.example"; }
    { pattern = shape; url = "https://blabber.example:65536"; }
    { pattern = shape; url = "https://999.1.1.1"; }
    { pattern = shape; url = "https://blabber.0x1"; }
    { pattern = shape; url = "https://blabber.example/a b"; }
    { pattern = shape; url = "https://blabber.example/a\\b"; }
    { pattern = shape; url = "https://blabber.example/ü"; }
    { pattern = shape; url = "https://blabber.example/a{b}"; }
    { pattern = shape; url = "https://blabber.example/${lib.concatStrings (lib.replicate 2030 "a")}"; }
  ];
  refused = map (c: { inherit (c) pattern; config = enabled { inherit (c) url; }; }) refusedUrls;
  # Refused by the module's narrower grammar only: the URL parser of the
  # extension's Node accepts these, others refuse invalid IDNA labels.
  refusedByModuleOnly = map (url: enabled { inherit url; }) [ "https://xn--a.example" "https://blabber.XN--a.example" ];

  absoluteOutsideStore = ".*tokenFile must be an absolute runtime file path outside /nix/store.*";
  normalForm = ".*tokenFile must be in normal form.*";
  storeContext = ".*tokenFile carries Nix store context.*";
  underNix = ".*tokenFile must not be under /nix.*";
  placeholder = pkgs.writeText "blabber-placeholder" "";
  refusedTokenFiles = [
    { pattern = absoluteOutsideStore; path = "relative/blabber.token"; }
    { pattern = absoluteOutsideStore; path = ""; }
    { pattern = absoluteOutsideStore; path = "/run/user/1000/a\nb"; }
    { pattern = absoluteOutsideStore; path = "/run/user/1000/a\tb"; }
    { pattern = absoluteOutsideStore; path = "/nix/store/0000-blabber.token"; }
    { pattern = underNix; path = "/nix/store"; }
    { pattern = underNix; path = "/nix"; }
    { pattern = underNix; path = "/nix/credentials/blabber.token"; }
    { pattern = underNix; path = "/nix//store/0000-blabber.token"; }
    { pattern = normalForm; path = "/run//user/1000/blabber.token"; }
    { pattern = normalForm; path = "/run/user/1000/./blabber.token"; }
    { pattern = normalForm; path = "/run/user/1000/../1000/blabber.token"; }
    { pattern = normalForm; path = "/run/user/1000/secrets/"; }
    { pattern = normalForm; path = "/"; }
    { pattern = storeContext; path = "/run/user/1000/secrets/blabber.token${lib.substring 0 0 "${placeholder}"}"; }
    { pattern = storeContext; path = "${placeholder}"; }
  ];
  refusedByTokenFile = map (c: { inherit (c) pattern; config = enabled { tokenFile = c.path; }; }) refusedTokenFiles;
  acceptedTokenFiles = map (path: enabled { tokenFile = path; }) [
    "/run/user/1000/secrets/blabber..token"
    "/run/user/1000/secrets/.blabber.token"
    "/run/user/1000/nix/store/blabber.token"
    "/nixos/blabber.token"
  ];

  # A list of shared Pi assets that leaves the settings file out.
  withoutSharedFile = evaluateWith true [ { smind.hm.dev.llm.yolo.piSharedAssets = [ "settings.json" ]; } ]
    { enable = true; url = "https://blabber.example"; inherit tokenFile; };
  withSharedFile = evaluateWith true [ { smind.hm.dev.llm.yolo.piSharedAssets = [ "settings.json" "blabber.json" ]; } ]
    { enable = true; url = "https://blabber.example"; inherit tokenFile; };

  withoutLlm = evaluate false { enable = true; url = "https://blabber.example"; inherit tokenFile; };

  devLlmImports = (import ../hm/dev-llm.nix { inherit inputs; }).imports;

  acceptedFiles = pkgs.writeText "blabber-accepted.json" (builtins.toJSON (map rendered ([ main ] ++ accepted)));
  refusedFiles = pkgs.writeText "blabber-refused.json" (builtins.toJSON (map (c: rendered c.config) refused));
  checkScript = pkgs.writeText "check-blabber-defaults.mjs" ''
    import { readFileSync } from "node:fs";
    const [settingsModule, acceptedPath, refusedPath] = process.argv.slice(2);
    const { resolveConnection } = await import(settingsModule);
    let failed = 0;
    for (const text of JSON.parse(readFileSync(acceptedPath, "utf8"))) {
      const result = resolveConnection(text, {});
      if (result.kind !== "ready") { failed += 1; console.error(`refused by the extension: ''${text} -> ''${JSON.stringify(result)}`); }
    }
    for (const text of JSON.parse(readFileSync(refusedPath, "utf8"))) {
      const result = resolveConnection(text, {});
      if (result.kind !== "error") { failed += 1; console.error(`accepted by the extension: ''${text}`); }
    }
    if (failed > 0) process.exit(1);
  '';
in
# The exact file of the main configuration, and nothing else from this module.
assert rendered main == ''{"allowInsecureHttp":false,"endpoint":"https://blabber.example/chat","tokenFile":"${tokenFile}","version":1}'';
assert failures main == [ ];
assert main.smind.hm.dev.llm.yolo.validatedSessionVariables == { BLABBER_TOKEN_FILE = tokenFile; };
assert !(main.smind.hm.dev.llm.yolo.sessionVariables ? BLABBER_URL);
assert !(main.home.sessionVariables ? BLABBER_TOKEN_FILE);
assert !(main.programs.mcp.servers ? blabber);
# Sandbox projection: named profiles share the file read-only.
assert builtins.elem "blabber.json" main.smind.hm.dev.llm.yolo.piSharedAssets;
# The aggregator imports the module.
assert builtins.elem ../hm/blabber.nix devLlmImports;
# Disabled: no file, no registration.
assert !(disabled.home.file ? "${agentDir}/blabber.json");
assert disabled.smind.hm.dev.llm.yolo.validatedSessionVariables == { };
assert failures disabled == [ ];
assert builtins.fromJSON (rendered (builtins.elemAt accepted 4)) == {
  version = 1; endpoint = "http://blabber.example:8080"; inherit tokenFile; allowInsecureHttp = true;
};
assert lib.all (c: failures c == [ ]) accepted;
assert lib.all (c: refusedWith ".*${c.pattern}.*" c.config) refused;
assert lib.all (refusedWith ".*${shape}.*") refusedByModuleOnly;
assert lib.all (c: refusedWith c.pattern c.config) refusedByTokenFile;
assert refusedWith ".*piSharedAssets.*blabber[.]json.*no endpoint.*" withoutSharedFile;
assert failures withSharedFile == [ ];
assert refusedWith ".*requires dev[.]llm[.]enable.*" withoutLlm;
pkgs.runCommandLocal "blabber-hm-eval-test" { nativeBuildInputs = [ pkgs.nodejs ]; } ''
  node ${checkScript} ${../pkg/pi-extensions/ponygirls-blabber/src/settings.ts} ${acceptedFiles} ${refusedFiles}
  touch $out
''

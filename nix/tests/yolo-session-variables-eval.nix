{ pkgs, nixpkgs, yoloHmModule }:
let
  lib = nixpkgs.lib;
  stub = { lib, ... }: {
    options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
    options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
    options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = true; };
    options.smind.hm.dev.llm.memorySections = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
    config.smind.hm.dev.llm.yolo.codegraph = null;
  };
  evaluate = system: settings: (lib.evalModules {
    specialArgs.pkgs = import nixpkgs { inherit system; config.allowUnfree = true; };
    modules = [ stub yoloHmModule ] ++ map (value: { smind.hm.dev.llm.yolo = value; }) settings;
  }).config;
  profileValue = "a='b' $HOME";
  profiles = {
    "".sessionVariables.EDITOR = "nano";
    "work.v2".sessionVariables.EDITOR = "nvim";
  };
  wrapperHasEnvironment = system:
    let
      config = evaluate system [
        { inherit profiles; sessionVariables.EDITOR = "vim"; }
        { profiles."work.v2".sessionVariables.EXAMPLE = profileValue; }
      ];
      yolo = lib.findFirst (p: p.name == "yolo") (throw "yolo wrapper not installed") config.home.packages;
      expected = builtins.toJSON {
        "".EDITOR = "nano";
        "work.v2" = { EDITOR = "nvim"; EXAMPLE = profileValue; };
      };
    in lib.hasInfix "export YOLO_SESSION_VARS=${lib.escapeShellArg "EDITOR=vim"}" yolo.text
      && lib.hasInfix "export YOLO_PROFILE_SESSION_VARS_JSON=${lib.escapeShellArg expected}" yolo.text;
  rejects = profiles:
    let config = evaluate "x86_64-linux" [{ inherit profiles; }];
    in !(builtins.tryEval (builtins.deepSeq config.smind.hm.dev.llm.yolo.profiles true)).success;
in
assert wrapperHasEnvironment "x86_64-linux";
assert wrapperHasEnvironment "aarch64-darwin";
assert rejects { "..".sessionVariables.EDITOR = "vim"; };
assert rejects { work.sessionVariables."INVALID=NAME" = "value"; };
assert rejects { work.sessionVariables.EDITOR = "first\nsecond"; };
assert rejects { work.sessionVariables.YOLO_SECRETS_FILE = "/dev/null"; };
pkgs.runCommandLocal "yolo-session-variables-eval-test" { } "touch $out"

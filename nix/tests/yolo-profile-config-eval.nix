# yolo per-profile configuration Home Manager eval test.
#
# Pure evaluation of nix/hm/yolo.nix `profiles`: the complete launcher document
# of a declared profile (the profile-wide settings with the profile's own
# entries layered on top), the runtime-token keys the launcher scrubs before
# the flags are parsed, and the fail-fast refusals of collisions. Linux +
# Darwin parity: both wrappers receive the same document.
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
  wrapperOf = system: settings:
    let
      config = evaluate system settings;
      yolo = lib.findFirst (p: p.name == "yolo") (throw "yolo wrapper not installed") config.home.packages;
    in
    {
      inherit config;
      text = yolo.text;
    };

  # The launcher's per-profile document: the member names and shapes both
  # launchers select by profile name.
  document = config: sessionVars: secretVars: validatedVars: ownMounts: ownPrompts: {
    mounts = map (m: { inherit (m) path access tags instruction; }) (config.smind.hm.dev.llm.yolo.mounts ++ ownMounts);
    prompts = map (e: { inherit (e) target tags prompt; }) (lib.filter (e: e.when) (config.smind.hm.dev.llm.yolo.promptExtensions ++ ownPrompts));
    inherit secretVars validatedVars sessionVars;
  };
  exported = name: value: "export ${name}=${lib.escapeShellArg value}";
  failedWith = needle: config: lib.any (a: !a.assertion && lib.hasInfix needle a.message) config.assertions;

  sharedPrompt = "profile-wide fragment supplied by the test";
  playqPrompt = "playq fragment supplied by the test";
  # The module's own lists are submodule values; the entries the test layers on
  # top carry the same members.
  playqMount = { path = "/srv/playq"; access = "rw"; tags = [ ]; instruction = null; };
  playqFragment = { prompt = playqPrompt; target = "*"; tags = [ ]; when = true; };
  layeredSettings = [
    {
      sessionVariables.EDITOR = "vim";
      sessionVariables.MODE = "global";
      secretSessionVariables.OVERRIDDEN = "/run/agenix/shared-overridden";
      secretSessionVariables.SHARED_SECRET = "/run/agenix/shared";
      validatedSessionVariables.HAYSTACK_TOKEN = "/run/secrets/haystack";
      validatedSessionVariables.OVERRIDDEN_TOKEN = "/run/secrets/shared-overridden";
      mounts = [{ path = "/srv/shared"; access = "ro"; }];
      promptExtensions = [{ prompt = sharedPrompt; }];
    }
    {
      profiles.playq = {
        sessionVariables.MODE = "playq";
        secretSessionVariables.OVERRIDDEN = "/run/agenix/playq-overridden";
        secretSessionVariables.PLAYQ_SECRET = "/run/agenix/playq";
        validatedSessionVariables.OVERRIDDEN_TOKEN = "/run/secrets/playq-overridden";
        validatedSessionVariables.PLAYQ_TOKEN = "/run/secrets/playq";
        mounts = [ playqMount ];
        promptExtensions = [ playqFragment ];
      };
    }
  ];
  layeredLinux = wrapperOf "x86_64-linux" layeredSettings;
  layeredDarwin = wrapperOf "aarch64-darwin" layeredSettings;
  # The module's own fragments differ by platform, so the expected document is
  # built from the evaluated configuration of each system.
  expectedPlayq = wrapper: builtins.toJSON {
    playq = document wrapper.config
      { EDITOR = "vim"; MODE = "playq"; }
      {
        OVERRIDDEN = "/run/agenix/playq-overridden";
        PLAYQ_SECRET = "/run/agenix/playq";
        SHARED_SECRET = "/run/agenix/shared";
      }
      [
        "HAYSTACK_TOKEN=/run/secrets/haystack"
        "OVERRIDDEN_TOKEN=/run/secrets/playq-overridden"
        "PLAYQ_TOKEN=/run/secrets/playq"
      ]
      [ playqMount ]
      [ playqFragment ];
  };
  sharedSecrets = "OVERRIDDEN=/run/agenix/shared-overridden\nSHARED_SECRET=/run/agenix/shared";
  sharedValidated = "HAYSTACK_TOKEN=/run/secrets/haystack\nOVERRIDDEN_TOKEN=/run/secrets/shared-overridden";
  captureKeys = "HAYSTACK_TOKEN\nOVERRIDDEN_TOKEN\nPLAYQ_TOKEN";

  # Only the profile registers forge tokens: they ride its secret map and bring
  # the confidentiality fragment with them.
  profileForge = wrapperOf "x86_64-linux" [
    {
      profiles.playq.forgeTokens = [
        {
          account = "playq-bot";
          forge = "github";
          tokenFile = "/run/agenix/playq-bot";
          operations = [ "read" ];
        }
      ];
    }
  ];
  forgeCollision = evaluate "x86_64-linux" [
    {
      forgeTokens = [
        {
          account = "shared-bot";
          forge = "github";
          tokenFile = "/run/agenix/shared-bot";
          operations = [ "read" ];
        }
      ];
    }
    {
      profiles.playq.forgeTokens = [
        {
          account = "playq-bot";
          forge = "github";
          tokenFile = "/run/agenix/playq-bot";
          envVar = "GH_SHARED_BOT_TOKEN";
          operations = [ "read" ];
        }
      ];
    }
  ];
  secretNameCollision = evaluate "x86_64-linux" [
    {
      profiles.playq = {
        forgeTokens = [
          {
            account = "playq-bot";
            forge = "github";
            tokenFile = "/run/agenix/playq-bot";
            operations = [ "read" ];
          }
        ];
        secretSessionVariables.GH_PLAYQ_BOT_TOKEN = "/run/agenix/other";
      };
    }
  ];
  validatedCollision = evaluate "x86_64-linux" [
    { validatedSessionVariables.PLAYQ_TOKEN = "/run/secrets/playq"; }
    {
      profiles.playq.forgeTokens = [
        {
          account = "playq-bot";
          forge = "github";
          tokenFile = "/run/agenix/playq-bot";
          envVar = "PLAYQ_TOKEN";
          operations = [ "read" ];
        }
      ];
    }
  ];

  evaluates = text: (builtins.tryEval (builtins.deepSeq text true)).success;
  rejectsProfiles = profiles:
    !(builtins.tryEval (builtins.deepSeq (evaluate "x86_64-linux" [{ inherit profiles; }]).smind.hm.dev.llm.yolo.profiles true)).success;
in
# A declared profile's document: own entries override by name, lists follow the
# profile-wide ones, and both wrappers receive it.
assert lib.hasInfix (exported "YOLO_PROFILE_CONFIG_JSON" (expectedPlayq layeredLinux)) layeredLinux.text;
assert lib.hasInfix (exported "YOLO_PROFILE_CONFIG_JSON" (expectedPlayq layeredDarwin)) layeredDarwin.text;
# The profile-wide inputs carry no entry of the profile, so an undeclared
# profile name keeps exactly them.
assert lib.hasInfix (exported "YOLO_SECRET_VARS" sharedSecrets) layeredLinux.text;
assert lib.hasInfix (exported "YOLO_VALIDATED_VARS" sharedValidated) layeredLinux.text;
assert lib.hasInfix (exported "YOLO_SECRET_VARS" sharedSecrets) layeredDarwin.text;
assert lib.hasInfix (exported "YOLO_VALIDATED_VARS" sharedValidated) layeredDarwin.text;
# Every runtime-token key of every profile is handed to the launcher for the
# scrub it performs before the flags are parsed.
assert lib.hasInfix (exported "YOLO_TOKEN_CAPTURE_KEYS" captureKeys) layeredLinux.text;
assert lib.hasInfix (exported "YOLO_TOKEN_CAPTURE_KEYS" captureKeys) layeredDarwin.text;
assert lib.all (a: a.assertion) layeredLinux.config.assertions;
assert lib.all (a: a.assertion) layeredDarwin.config.assertions;
# A profile's own forge tokens: its secret map and the confidentiality fragment.
assert lib.hasInfix ''"secretVars":{"GH_PLAYQ_BOT_TOKEN":"/run/agenix/playq-bot"}'' profileForge.text;
assert lib.hasInfix ''"tags":["forge"]'' profileForge.text;
assert lib.all (a: a.assertion) profileForge.config.assertions;
# Fail-fast: a profile cannot shadow a profile-wide token, name a forge token's
# variable through its secret map, or collide with a validated variable.
assert failedWith "env var collides with a profile-wide forgeTokens entry" forgeCollision;
assert failedWith "name collides with a forgeTokens env var" secretNameCollision;
assert failedWith "collides with validatedSessionVariables" validatedCollision;
# Fail-fast: a newline in a profile's validated fallback path would read as a
# second registration; a single-line path evaluates.
assert !(evaluates (wrapperOf "x86_64-linux" [{ profiles.playq.validatedSessionVariables.PLAYQ_TOKEN = "/run/secrets/a\nb"; }]).text);
assert evaluates (wrapperOf "x86_64-linux" [{ profiles.playq.validatedSessionVariables.PLAYQ_TOKEN = "/run/secrets/a"; }]).text;
# Profile names and session-variable names keep their validation.
assert rejectsProfiles { "..".sessionVariables.EDITOR = "vim"; };
assert rejectsProfiles { work.sessionVariables."INVALID=NAME" = "value"; };
assert rejectsProfiles { work.sessionVariables.EDITOR = "first\nsecond"; };
assert rejectsProfiles { work.sessionVariables.YOLO_SECRETS_FILE = "/dev/null"; };
pkgs.runCommandLocal "yolo-profile-config-eval-test" { } "touch $out"

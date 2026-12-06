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
  scratch = {
    path = "/srv/build scratch";
    access = "rw";
    tags = [ "scratch" ];
    instruction = "Use for build intermediates.\nKeep deliverables in the worktree.";
  };
  plain = { path = "/srv/docs"; access = "ro"; };
  device = { path = "/dev/render"; access = "device"; tags = [ "gpu" "amd" ]; };
  fixture.smind.hm.dev.llm = {
    llmSshKeyPath = "/run/example/worker-key";
    yolo.mounts = [ device scratch ];
  };
  secondModule.smind.hm.dev.llm.yolo.mounts = lib.mkAfter [ plain ];
  evalFor = system: modules: (lib.evalModules {
    specialArgs.pkgs = import nixpkgs { inherit system; config.allowUnfree = true; };
    modules = [ stub yoloHmModule ] ++ modules;
  }).config;
  expected = [
    { path = "/run/example/worker-key"; access = "ro"; tags = [ ]; instruction = null; }
    (device // { instruction = null; })
    scratch
    (plain // { instruction = null; tags = [ ]; })
  ];
  wrapperHasMounts = system:
    let
      config = evalFor system [ fixture secondModule ];
      yolo = lib.findFirst (p: p.name == "yolo") (throw "yolo wrapper not installed") config.home.packages;
    in lib.hasInfix "export YOLO_MOUNTS_JSON=${lib.escapeShellArg (builtins.toJSON expected)}" yolo.text;
  rejects = mount:
    let config = evalFor "x86_64-linux" [{ smind.hm.dev.llm.yolo.mounts = [ mount ]; }];
    in !(builtins.tryEval (builtins.deepSeq config.smind.hm.dev.llm.yolo.mounts true)).success;
in
assert wrapperHasMounts "x86_64-linux";
assert wrapperHasMounts "aarch64-darwin";
assert rejects { path = "/srv/scratch"; };
assert rejects (plain // { access = "append"; });
assert lib.all (path: rejects (plain // { inherit path; })) [ "relative" "/" "/srv/../scratch" "/srv//scratch" "/srv/scratch/" "/srv/invalid\tpath" ];
assert rejects { path = "/dev/punctuated,name"; access = "device"; };
pkgs.runCommandLocal "yolo-mounts-eval-test" { } "touch $out"

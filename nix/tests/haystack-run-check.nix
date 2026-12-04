# haystack-run wrapper: exact-byte accept/reject behavior.
{ pkgs, nixpkgs, haystackModule }:
let
  evalWithToken = tokenFile: (nixpkgs.lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { system = "x86_64-linux"; }; osConfig = null; };
    modules = [
      haystackModule
      (import ./haystack-hm-options-stub.nix { llmEnableDefault = false; })
      ({ ... }: {
        config.smind.hm.dev.llm.haystack = {
          enable = true;
          url = "http://127.0.0.1:47328";
          inherit tokenFile;
          userId = "workstation-agent";
          tokenId = "default";
          activityProjectId = "agent-activity";
        };
      })
    ];
  });
  good43 = nixpkgs.lib.concatStringsSep "" (builtins.genList (_: "A") 43);
  # A valid token file in the Nix store: the helper refuses it.
  storeTok = pkgs.writeText "haystack-store-token" good43;
  runFor = file: builtins.head (builtins.filter
    (p: (p.pname or p.name) == "haystack-run")
    (evalWithToken file).config.home.packages);
  storeRun = runFor storeTok;
  missingRun = runFor "/run/does-not-exist";
in
pkgs.runCommandLocal "haystack-run-test"
  { nativeBuildInputs = [ pkgs.coreutils pkgs.ripgrep ]; }
  ''
    # Runtime token files outside the store, in the build directory.
    printf '%s' '${good43}' > tok43
    printf '%s\n' '${good43}' > tok44
    printf 'short' > tokBad
    run=${missingRun}/bin/haystack-run
    if HAYSTACK_TOKEN_FILE=$PWD/tok43 $run > no-command.out 2> no-command.err; then echo 'unexpected: haystack-run without a command succeeded' >&2; exit 1; fi
    test ! -s no-command.out
    if grep -q "${good43}" no-command.err; then echo 'unexpected: the token in the stderr of haystack-run without a command' >&2; exit 1; fi
    HAYSTACK_TOKEN_FILE=$PWD/tok43 $run true
    HAYSTACK_TOKEN_FILE=$PWD/tok43 $run sh -c 'test "$HAYSTACK_TOKEN" = "${good43}"'
    HAYSTACK_TOKEN_FILE=$PWD/tok44 $run sh -c 'test "$HAYSTACK_TOKEN" = "${good43}"'
    if HAYSTACK_TOKEN_FILE=$PWD/tokBad $run true; then echo 'unexpected: haystack-run accepted a malformed token file' >&2; exit 1; fi
    if $run true; then echo 'unexpected: haystack-run accepted a missing token file' >&2; exit 1; fi
    HAYSTACK_TOKEN="${good43}" $run true
    if env HAYSTACK_TOKEN="${good43}" HAYSTACK_TOKEN_FILE=$PWD/tok43 $run true; then echo 'unexpected: haystack-run accepted both HAYSTACK_TOKEN and HAYSTACK_TOKEN_FILE' >&2; exit 1; fi
    # A configured token file in the Nix store is refused.
    if ${storeRun}/bin/haystack-run true 2> store.err; then echo 'unexpected: haystack-run accepted a token file in the Nix store' >&2; exit 1; fi
    grep -q -x 'runtime-token: HAYSTACK_TOKEN: token file resolves into the Nix store' store.err
    # The wrapper embeds the token FILE path, never its content.
    if rg -q "${good43}" ${storeRun}; then echo 'unexpected: the token content in the haystack-run package' >&2; exit 1; fi
    touch $out
  ''

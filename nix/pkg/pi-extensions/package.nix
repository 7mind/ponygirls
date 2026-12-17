# The ponygirls pi extensions as one tree, so each extension resolves the
# shared libraries through ./node_modules and pi lists the
# extensions by their own names instead of store-path hashes.
{ lib, runCommand, runCommandCC, stdenv, typescript, callPackage, pi-coding-agent, ponygirls-pi-ui, ponygirls-pi-settings, ponygirls-pi-search }:
let
  chronicleApi = import ./chronicle-api.nix { inherit runCommand typescript; };
  blabberApi = import ./blabber-api.nix { inherit runCommand typescript; };
  reinsApi = import ./reins-api.nix { inherit runCommand typescript; };
  inboxPostgres = callPackage ../pi-inbox-postgres/package.nix { };
  chroniclePrivacy = import ./chronicle-privacy.nix { inherit runCommand typescript; };
in
(if stdenv.hostPlatform.isDarwin then runCommandCC else runCommand) "ponygirls-pi-extensions" {
  src = lib.cleanSourceWith {
    src = ./.;
    filter = path: _type: !(lib.hasSuffix "/node_modules" path) && !(builtins.elem (baseNameOf path) [ "ponygirls-pi-ui" "ponygirls-pi-settings" "ponygirls-pi-search" ]);
  };
} ''
  cp -r $src $out
  chmod -R u+w $out
  ${lib.optionalString stdenv.hostPlatform.isDarwin ''
    $CC -O2 -Wall -Wextra -Werror $src/ponygirls-subagents/darwin-process-info.c -o $out/ponygirls-subagents/darwin-process-info
  ''}
  mkdir -p $out/node_modules/@ponygirls
  ln -s ${pi-coding-agent}/lib/node_modules/pi-monorepo/node_modules/ws $out/node_modules/ws
  ln -s ${inboxPostgres}/node_modules/pg $out/node_modules/pg
  ln -s ${ponygirls-pi-ui} $out/node_modules/@ponygirls/pi-ui
  ln -s ${ponygirls-pi-settings} $out/node_modules/@ponygirls/pi-settings
  ln -s ${ponygirls-pi-search} $out/node_modules/@ponygirls/pi-search
  ln -s ${chronicleApi} $out/node_modules/@ponygirls/chronicle-api
  ln -s ${blabberApi} $out/node_modules/@ponygirls/blabber-api
  ln -s ${reinsApi} $out/node_modules/@ponygirls/reins-api
  ln -s ${chroniclePrivacy} $out/node_modules/@ponygirls/chronicle-privacy
''

# @ponygirls/pi-search is compiled to JS so every extension uses the same
# package boundary as @ponygirls/pi-settings. The SDK supplies the declaration
# types of Node only; the JavaScript imports Node builtins and, when a vector
# graph is opened, the USearch addon, which is linked beside it.
{ lib, runCommand, nodejs, typescript, pi-coding-agent, usearch-node }:
let
  sdk = "${pi-coding-agent}/lib/node_modules/pi-monorepo";
in
runCommand "ponygirls-pi-search" {
  nativeBuildInputs = [ nodejs typescript ];
  src = lib.cleanSourceWith {
    src = ./.;
    filter = path: _type: !(lib.hasSuffix "/node_modules" path) && !(lib.hasSuffix "/dist" path);
  };
} ''
  cp -r $src build
  chmod -R u+w build
  cd build
  mkdir -p node_modules
  ln -s ${sdk}/node_modules/@types node_modules/@types
  ln -s ${usearch-node} node_modules/usearch
  tsc -p tsconfig.build.json
  mkdir -p $out/node_modules
  cp -r dist package.json $out/
  ln -s ${usearch-node} $out/node_modules/usearch
''

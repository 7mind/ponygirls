# Both yolo packages serialise validatedSessionVariables as NAME=path lines: a
# fallback path containing a newline would read as a second registration, so
# evaluating such a package must fail; a valid registration must evaluate.
{ pkgs, nixpkgs }:
let
  linux = vars: pkgs.callPackage ../pkg/yolo/default.nix { validatedSessionVariables = vars; };
  # The macOS package is evaluated (never built) here; its sandbox tool is a stub.
  darwin = vars: pkgs.callPackage ../pkg/yolo-darwin/default.nix {
    claude-code-sandbox = pkgs.writeShellScriptBin "claude-sandbox" "exit 1";
    validatedSessionVariables = vars;
  };
  evaluates = package: (builtins.tryEval package.drvPath).success;
  valid = { HAYSTACK_TOKEN = "/run/secrets/haystack-token"; };
  injected = { HAYSTACK_TOKEN = "/run/secrets/haystack-token\nMANURE_TOKEN_FILE=/run/secrets/other"; };
in
assert evaluates (linux valid);
assert !(evaluates (linux injected));
assert evaluates (darwin valid);
assert !(evaluates (darwin injected));
pkgs.runCommandLocal "yolo-token-registrations-eval-test" { } "touch $out"

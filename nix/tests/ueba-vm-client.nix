# Keep only the guest's codecs, preserving the relative imports of ueba_fixture.mjs.
{ pkgs, name, client, service ? null, account ? false, pythonPath ? [ ] }:
let
  lib = pkgs.lib;
  source = lib.fileset.toSource {
    root = ../..;
    fileset = lib.fileset.unions ([ ../../scripts/ueba_fixture.py ../../scripts/ueba_fixture.mjs ]
      ++ lib.optionals (service != null) [ ../../${service}/generated/typescript ./ueba_vm_client.py ]
      ++ lib.optional account ../../shared/account-web/account-ueba.js);
  };
  paths = [ "${source}/scripts" ] ++ lib.optional (service != null) "${source}/nix/tests" ++ pythonPath;
in pkgs.writeShellScriptBin name ''
  export PATH="${pkgs.nodejs_24}/bin:$PATH"
  export PYTHONPATH="${lib.concatStringsSep ":" paths}"
  exec ${pkgs.python3}/bin/python3 ${client} "$@"
''

{ pkgs }:
pkgs.runCommand "provider-strict-private-and-systemd-ACL-contract" {nativeBuildInputs=[pkgs.python3];} ''
  python3 ${./provider-credential-transport-test.py} ${../postgres/provider.py}
  touch "$out"
''

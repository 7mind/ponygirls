# On demand: linkNew under the kernel's hard-link protection, on an owned VM (not a member of verify).
# Root prepares a sticky world-writable directory on the guest's local root file system holding a file of another user
# that the test user can neither read nor write, and a sentinel. The unprivileged test user runs the extension driver
# (shared/posix-jni/native-tests/PosixExtensionsProbe.java) on the PRODUCED shared library: its same-owner link group
# in its own temporary tree, then `protected`, which requires the lawful link of the user's own file to succeed and
# the link of the foreign file to fail with NativeFailure(EPERM, "linkNew"). The test prints fs.protected_hardlinks as
# the guest kernel reports it and requires 1 (it does not set it), and requires the foreign file and the sentinel
# unchanged and no name in the directory but the user's own two.
{ pkgs }:
let
  lib = pkgs.lib;
  source = (pkgs.callPackage ../pkg/chronicle/source.nix { }).posixJniExtensions;
  tools = pkgs.callPackage ../pkg/chronicle/toolchain.nix { };
  bridge = pkgs.callPackage ../pkg/manure/posix.nix { };
  classes = pkgs.runCommand "posix-jni-extensions-classes" { nativeBuildInputs = [ tools.graal ]; } ''
    mkdir -p "$out"
    javac -Xlint:all -Werror -d "$out" \
      ${source}/shared/posix-jni/src/main/java/manure/storage/NativeFailure.java \
      ${source}/shared/posix-jni/src/main/java/manure/storage/PosixNative.java \
      ${source}/shared/posix-jni/native-tests/PosixExtensionsProbe.java
  '';
  driver = pkgs.writeShellScript "posix-jni-extensions-driver" ''
    set -euo pipefail
    export PATH=${lib.makeBinPath [ pkgs.coreutils pkgs.python3 ]}
    exec timeout 300 ${tools.graal}/bin/java --enable-native-access=ALL-UNNAMED -Xcheck:jni -cp ${classes} \
      manure.storage.PosixExtensionsProbe --shared ${bridge.shared}/lib/libmanure_posix.so "$@"
  '';
in pkgs.testers.runNixOSTest {
  name = "posix-jni-extensions-protected-hardlinks";
  defaults = { lib, ... }: {
    virtualisation.useNixStoreImage = true;
    virtualisation.writableStore = true;
    virtualisation.writableStoreUseTmpfs = true;
    virtualisation.mountHostNixStore = false;
    virtualisation.useHostCerts = false;
    virtualisation.sharedDirectories = lib.mkForce { };
    virtualisation.vlans = lib.mkForce [ ];
    virtualisation.interfaces = lib.mkForce { };
  };
  sshBackdoor.enable = false;
  requiredFeatures.kvm = false;
  qemu.forceAccel = false;
  nodes.machine = { ... }: {
    system.stateVersion = "26.11";
    virtualisation.memorySize = 2048;
    users.users.alice = { isNormalUser = true; uid = 1000; };
    users.users.bob = { isNormalUser = true; uid = 1001; };
    environment.etc."posix-jni-extensions-driver".source = driver;
  };
  testScript = ''
    machine.start()
    machine.wait_for_unit("multi-user.target")
    setting = machine.succeed("sysctl -n fs.protected_hardlinks").strip()
    print(f"fs.protected_hardlinks={setting} (as the guest kernel reports it)")
    assert setting == "1", f"fs.protected_hardlinks is {setting}, not 1"
    machine.succeed("install -d -m 1777 -o root -g root /srv/shared")
    print("file system of /srv/shared: " + machine.succeed("findmnt -no FSTYPE,SOURCE -T /srv/shared").strip())
    machine.succeed("printf foreign-bytes > /srv/shared/foreign && chown bob /srv/shared/foreign && chmod 0600 /srv/shared/foreign")
    machine.succeed("printf sentinel-bytes > /srv/shared/sentinel && chmod 0644 /srv/shared/sentinel")
    facts = "stat -c '%n %d %i %u %g %a %h %s %Y %Z' /srv/shared/foreign /srv/shared/sentinel && sha256sum /srv/shared/foreign /srv/shared/sentinel"
    before = machine.succeed(facts)
    print(before)
    print("test user: " + machine.succeed("runuser -u alice -- id").strip())
    same_owner = machine.succeed("runuser -u alice -- /etc/posix-jni-extensions-driver link 2>&1")
    print(same_owner)
    assert "PASS PosixExtensionsProbe group=link " in same_owner, same_owner
    protected = machine.succeed("runuser -u alice -- /etc/posix-jni-extensions-driver protected /srv/shared foreign 2>&1")
    print(protected)
    assert "PASS PosixExtensionsProbe group=protected " in protected, protected
    after = machine.succeed(facts)
    print(after)
    assert before == after, "foreign file or sentinel changed"
    names = sorted(machine.succeed("ls -A /srv/shared").split())
    assert names == ["foreign", "own", "own-link", "sentinel"], names
    print(machine.succeed("stat -c '%n %u %i %h' /srv/shared/own /srv/shared/own-link"))
  '';
}

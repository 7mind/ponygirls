# What the power-loss acceptance of shared/clickhouse-runtime needs besides the server (nix/tests/with-power-loss-clickhouse.py):
# lklfuse, which runs Linux's ext4 in user space over an image file and serves it through FUSE; mkfs.ext4 for that image;
# and the switch that is preloaded into lklfuse and takes the power away at a write or a flush of the image (blockcut.c).
{ pkgs }:
let
  blockcut = pkgs.runCommandCC "ponygirls-blockcut" { } ''
    mkdir -p "$out/lib"
    $CC -O2 -Wall -Wextra -Werror -fPIC -shared ${./blockcut.c} -o "$out/lib/libblockcut.so"
  '';
in
pkgs.runCommand "clickhouse-power-loss-tools" { } ''
  mkdir -p "$out/bin" "$out/lib"
  ln -s ${pkgs.lib.getBin pkgs.lkl}/bin/lklfuse "$out/bin/lklfuse"
  ln -s ${pkgs.lib.getBin pkgs.e2fsprogs}/bin/mkfs.ext4 "$out/bin/mkfs.ext4"
  ln -s ${pkgs.lib.getBin pkgs.e2fsprogs}/bin/e2fsck "$out/bin/e2fsck"
  ln -s ${blockcut}/lib/libblockcut.so "$out/lib/libblockcut.so"
''

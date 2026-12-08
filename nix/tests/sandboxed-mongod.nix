# `mongod` for the Nix build sandbox, as `bin/mongod`. The allocator of MongoDB 8 (tcmalloc-google) reads
# /sys/devices/system/cpu/possible when the process starts and aborts where it cannot
# ("CHECK in NumPossibleCPUsNoCache: cpus.has_value()"), before the server opens its log; the build sandbox has no
# /sys. Where that file is not readable this wrapper gives the server a root that is the caller's own with that one
# file added, in a user and mount namespace of its own, and then becomes the server: the same process, so the
# server's signals and exit status are the caller's to send and to read. Where the file is readable it is the server
# and nothing else. The file names the processors up to the highest one that is online (/proc/stat): the allocator
# sizes its per-processor state by it, and the server runs on no other.
{ writeShellScriptBin, runtimeShell, mongodb-ce, util-linux, coreutils, gawk }:
writeShellScriptBin "mongod" ''
  set -eu
  possible=/sys/devices/system/cpu/possible
  if [ -r "$possible" ]; then exec ${mongodb-ce}/bin/mongod "$@"; fi
  exec ${util-linux}/bin/unshare --user --map-root-user --mount ${runtimeShell} -eu -c '
    possible=$1; shift
    root=$(${coreutils}/bin/mktemp -d)
    ${util-linux}/bin/mount -t tmpfs tmpfs "$root"
    for entry in /*; do
      ${coreutils}/bin/mkdir "$root$entry"
      ${util-linux}/bin/mount --rbind "$entry" "$root$entry"
    done
    ${coreutils}/bin/mkdir -p "$root''${possible%/*}"
    ${gawk}/bin/awk '"'"'/^cpu[0-9]/ { n = substr($1, 4) + 0; if (n > last) last = n } END { print "0-" last }'"'"' /proc/stat > "$root$possible"
    exec ${coreutils}/bin/chroot "$root" ${mongodb-ce}/bin/mongod "$@"
  ' sandboxed-mongod "$possible" "$@"
''

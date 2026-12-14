# `trusted-root COMMAND…`: runs a suite runner where the root directory belongs to the runner's own user.
#
# Chronicle opens a directory of upload bytes only if every directory from the filesystem root down to it belongs to
# the service's user or to the superuser (chronicle/server/src/main/scala/chronicle/storage/files/ByteFileRoot.scala,
# `checkAncestry`). The Nix build sandbox maps the build user alone into its user namespace: the root directory and
# /tmp belong to the host's superuser there and read as the unmapped user 65534, so the service refuses, rightly,
# every directory of the sandbox. Suites that start the shipped process on a directory can therefore not pass there.
#
# Where the root directory belongs neither to the superuser nor to the caller, this wrapper gives its command a user
# and mount namespace of its own: the root is a new directory of the caller's, every entry of the old root is bound
# into it, and /tmp is a new directory of the caller's under the build directory. The caller keeps its user and group.
# Elsewhere (a development shell on a host) it is the command and nothing else. nix/tests/sandboxed-mongod.nix gives
# `mongod` a root of its own in the same way, for another reason.
{ writeShellScriptBin, bubblewrap, coreutils }:
writeShellScriptBin "trusted-root" ''
  set -eu
  owner=$(${coreutils}/bin/stat -c %u /)
  user=$(${coreutils}/bin/id -u)
  if [ "$owner" = 0 ] || [ "$owner" = "$user" ]; then exec "$@"; fi
  tmp=$(${coreutils}/bin/mktemp -d)
  ${coreutils}/bin/chmod 1777 "$tmp"
  mounts=(--bind "$tmp" /tmp)
  for entry in /*; do
    case "$entry" in
      /tmp) ;;
      /proc) mounts+=(--proc /proc) ;;
      /dev) mounts+=(--dev-bind /dev /dev) ;;
      *) mounts+=(--bind "$entry" "$entry") ;;
    esac
  done
  exec ${bubblewrap}/bin/bwrap --unshare-user --uid "$user" --gid "$(${coreutils}/bin/id -g)" --die-with-parent \
    "''${mounts[@]}" --chdir "$PWD" -- "$@"
''

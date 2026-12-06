# shellcheck shell=bash
# Check the actual bwrap namespace: a later mount through a symlink may have
# a different spelling from the destination it replaces.
set -euo pipefail

stat="$1" findmnt="$2"
shift 2
notes=""
while [[ "$1" != -- ]]; do
  access="$1" path="$2" expected="$3" description="$4"
  shift 4
  actual="$("$stat" -Lc '%d:%i' -- "$path" 2>/dev/null)" || continue
  [[ "$actual" == "$expected" ]] || continue
  flags="$("$findmnt" -nr -o VFS-OPTIONS -T "$path" 2>/dev/null)" || continue
  case "$access" in
    ro) [[ ",$flags," == *,ro,* ]] || continue ;;
    rw) [[ ",$flags," == *,rw,* ]] || continue ;;
    device) [[ ",$flags," != *,nodev,* ]] || continue ;;
    *) exit 2 ;;
  esac
  notes+="${notes:+$'\n\n'}$description"
done
shift

# yolo inserted this slot before the user's arguments, even if it is empty.
command=("$@")
for i in "${!command[@]}"; do
  [[ "${command[i]}" == --append-system-prompt ]] || continue
  prompt="${command[i+1]}"
  [[ -z "$notes" ]] || prompt+="${prompt:+$'\n\n'}$notes"
  if [[ -n "$prompt" ]]; then
    command[i+1]="$prompt"
  else
    unset 'command[i]' 'command[i+1]'
  fi
  exec "${command[@]}"
done
printf '%s\n' 'yolo: mount instructions require a managed prompt slot' >&2
exit 2

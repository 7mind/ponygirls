# shellcheck shell=bash

# Decode declarations once; keep instruction text as data, including newlines.
load_mounts() {
  MOUNT_ACCESS=() MOUNT_PATHS=() MOUNT_INSTRUCTIONS=()
  [[ -n "${YOLO_MOUNTS_JSON:-}" && "$YOLO_MOUNTS_JSON" != '[]' ]] || return 0
  local disabled access path instruction
  disabled="$(disabled_tags_json)" || return 1
  while IFS= read -r -d '' access; do
    [[ "$access" == done ]] && return 0
    IFS= read -r -d '' path && IFS= read -r -d '' instruction || return 1
    MOUNT_ACCESS+=("$access") MOUNT_PATHS+=("$path") MOUNT_INSTRUCTIONS+=("$instruction")
  done < <(
    "$YOLO_JQ" -j --argjson disabled "$disabled" '
      if type != "array" then error("expected a mount list") else .[] end
      | select((.tags - $disabled) == .tags)
      | if (.access == "ro" or .access == "rw" or .access == "device")
          and (.path | type == "string" and length > 0 and index("\u0000") == null and index("\n") == null)
          and ((.instruction // "") | type == "string" and index("\u0000") == null)
        then .access, "\u0000", .path, "\u0000", (.instruction // ""), "\u0000"
        else error("invalid mount declaration") end
    ' <<< "$YOLO_MOUNTS_JSON" && printf 'done\0'
  )
  # The marker is emitted only after jq successfully decodes the whole list.
  return 1
}

mount_covers() {
  local parent="$1" path="$2"
  [[ "$parent" == / || "$path" == "$parent" || "$path" == "$parent"/* ]]
}

mount_instruction() {
  local access="$1" path="$2" instruction="$3" label
  case "$access" in
    ro) label='read-only' ;;
    rw) label='read-write' ;;
    device) label='device access' ;;
    *) return 1 ;;
  esac
  printf 'Sandbox grant (%s): %s\n%s' "$label" "$path" "$instruction"
}

#!/usr/bin/env bash
# Until PostgresToMongoRegistryTest exists, this lane has no positive end-to-end case through the default importer.
# The authority-only positive replaces the extra family list with none; the enabled-user refusal uses the default.
set -euo pipefail
dir=$(dirname -- "$0")
exec bash "$dir/test-transfer-pair.sh" mongodb "$@"

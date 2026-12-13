#!/usr/bin/env bash
# Until PostgresToMongoRegistryTest exists, this lane has no positive end-to-end case through the default importer.
# The authority-only positive replaces the extra family list with none; the enabled-user refusal uses the default.
# Add PostgresToMongoRegistryTest under the same prefix: use default open and TransferPairSupport.capture
# with authority plus registry kinds (1–17), then copy, fill and verify.
set -euo pipefail
dir=$(dirname -- "$0")
exec bash "$dir/test-transfer-pair.sh" mongodb "$@"

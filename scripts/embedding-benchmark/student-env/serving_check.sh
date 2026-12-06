#!/usr/bin/env bash
# The serving check of the chosen checkpoint (the plan's A10; ../student_serving.py): the public texts, the
# launcher's weights directory of the delivered directory under the identity made for the check, the harness's
# vectors, one start of the campaign's model server for each of 768, 256 and 128 dimensions, and the comparison.
# A reported figure without a threshold. Everything is written under student/serving/<name>/; vLLM's socket is in a
# directory of the user's runtime directory (a short path, in memory).
# Usage: serving_check.sh <gpu 1..7> <port> <name>     (start it detached; about a quarter of an hour on one GPU)
set -uo pipefail
GPU=$1 PORT=$2 NAME=$3
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
# The campaign's line, which holds unit U2's correction of the launcher, and the packaged runtime of its record.
L=/home/pavel/work/flakes/ponygirls/.worktrees/wt-ponygirls-embedding-models
RUNTIME=/nix/store/81z4gsid9px6gz7vp13dg7rqsnlq9b12-chronicle-embedding-runtime-0.34.0/bin/chronicle-embedding-runtime
# The commit whose tracked Markdown gives the 303 texts of unit U2's record.
COMMIT=ec328fbf316038fd062bbdf617b27ffa556ca1e0
export PYTHONDONTWRITEBYTECODE=1 TMPDIR=$S/tmp
CHOSEN=$(python3 -c "import json; print(json.load(open('$S/choice.json'))['chosen']['run'])")
D=$S/serving/$NAME
T=/run/user/$(id -u)/b3-serving
[[ -e $D ]] && { echo "refused: $D exists" >&2; exit 1; }
mkdir -p -m 700 "$S/serving" "$D" "$D/drivers" "$D/work" "$T"
for lib in libcuda.so.1 libnvidia-ml.so.1 libnvidia-ptxjitcompiler.so.1; do ln -s "/lib/x86_64-linux-gnu/$lib" "$D/drivers/$lib"; done
step() { echo "$(date -u +%FT%TZ) $*" >> "$D/steps.log"; }
stop() { step "STOPPED at $1"; rmdir "$T" 2>/dev/null; exit 1; }
SERVING="$W/student_serving.py"
step "launcher $(git -C "$L" rev-parse HEAD) scripts $(git -C "$W" rev-parse HEAD)"
step texts
CUDA_VISIBLE_DEVICES= bash "$B/env/python.sh" quality -B "$SERVING" texts --repository "$W/../.." --commit "$COMMIT" --tokenizer-dir "$S/$CHOSEN/delivered" --out "$D/texts.json" > "$D/texts.out" 2> "$D/texts.err" || stop texts
step provision
python3 "$SERVING" provision --delivered "$S/$CHOSEN/delivered" --record "$S/$CHOSEN/delivered.json" --weights-root "$D/weights" --out "$D/spec.json" > "$D/provision.out" 2> "$D/provision.err" || stop provision
step harness
CUDA_VISIBLE_DEVICES=$GPU bash "$B/env/python.sh" quality -B "$SERVING" harness --model-path "$S/$CHOSEN/delivered" --texts "$D/texts.json" --out "$D/harness.json" > "$D/harness.out" 2> "$D/harness.err" || stop harness
served=()
for width in 768 256 128; do
  step "served $width"
  python3 "$SERVING" served --launcher "$L/nix/pkg/chronicle/model-runtime.py" --middleware "$L/nix/pkg/chronicle/embedding_manifest.py" --runtime "$RUNTIME" --weights-root "$D/weights" \
    --spec "$D/spec.json" --width "$width" --gpu "$GPU" --port "$PORT" --work "$D/work" --driver-lib "$D/drivers" --temporary "$T" --texts "$D/texts.json" --out "$D/served-$width.json" \
    > "$D/served-$width.out" 2> "$D/served-$width.err" || stop "served $width"
  served+=(--served "$D/served-$width.json")
done
step compare
python3 "$SERVING" compare --harness "$D/harness.json" "${served[@]}" --texts "$D/texts.json" --out "$D/compare.json" > "$D/compare.out" 2> "$D/compare.err" || stop compare
rmdir "$T" 2>/dev/null
step done

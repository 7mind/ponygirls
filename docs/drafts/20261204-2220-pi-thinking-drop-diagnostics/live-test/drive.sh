#!/usr/bin/env bash
# One arm of the live test of the stale-thinking rule: one pi session of scripted prompts over generated files,
# one prompt per process (print mode, --continue), with only a provider extension and one build of the
# context-archive extension loaded. Every prompt makes the model think and call `read` twice, so a turn has three
# requests, each answered with a thinking block. The project's thresholds are set low, so that archive passes
# happen after a few turns.
#
# usage: PROVIDER_EXT=<provider extension's index.ts> MODEL=<provider/model id> \
#        drive.sh <root dir> <arm name> <context-archive extension dir> <turns>
# It calls the model provider: about three requests per turn. Results: <root>/<arm>/sessions/*.jsonl (read it with
# show.py and live-trace.mjs), replies and stderr under <root>/<arm>/log.
set -uo pipefail
root=$1/$2 arm=$2 ext=$3 turns=$4
here=$(cd "$(dirname "$0")" && pwd)
work=$root/work; sd=$root/sessions; log=$root/log
mkdir -p "$work/.pi" "$sd" "$log"
python3 "$here/gen.py" "$work" "$turns"
printf '{"version":1,"thresholds":{"highWatermark":%s,"lowWatermark":%s}}\n' "${HIGH:-0.12}" "${LOW:-0.02}" > "$work/.pi/context-archive.json"
cd "$work"
for i in $(seq 1 "$turns"); do
  n=$(printf '%02d' "$i"); A=$((13 + i * 7)); B=$((11 + i * 3)); C=$((5 + i))
  prompt="Work in three steps and think before each one. Step 1: compute r = (A * B + C) mod 2 for A=$A, B=$B, C=$C. If r is 0 read lines 1-200 of notes-$n.txt, otherwise read lines 201-400 (one read call with offset and limit; do not read the whole file). Each line has the form 'entry N: words | weight W'. Step 2: add up the weights of the first 12 entries you read and call the total T. Step 3: let k = T mod 150; read the other half of the file with a second read call and find the weight of the (k+1)-th entry of that half. Step 4: add that weight to the weights of the four entries that follow it in that half, call the result U, and work out whether T + U is a prime number. Then reply with one short sentence giving r, T, U and whether T + U is prime."
  cont=(); [ "$i" -gt 1 ] && cont=(--continue)
  t0=$(date +%s)
  timeout 600 pi -p --no-extensions --no-skills --no-prompt-templates --no-context-files --no-mcp \
    -e "$PROVIDER_EXT" -e "$ext" --model "$MODEL" --thinking "${THINKING:-high}" --session-dir "$sd" "${cont[@]}" "$prompt" \
    > "$log/turn-$n.out" 2> "$log/turn-$n.err"
  s=$?
  echo "$arm turn $n: exit $s, $(( $(date +%s) - t0 )) s, reply $(wc -c < "$log/turn-$n.out") bytes"
  [ "$s" -ne 0 ] && { tail -5 "$log/turn-$n.err" | cut -c1-300; break; }
done
echo "$arm: done at $(date -u +%H:%M:%S) UTC"

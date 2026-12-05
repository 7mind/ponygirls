#!/usr/bin/env bash
# Produces unpublished.out: corrections K1 and K2 on the fixture fixture-unpublished.sql.
# Environment as reset.sh: SCR, PGH, W, B. Usage: ./unpublished-run.sh <database> > unpublished.out 2>&1
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); db=$1
"$here/reset.sh" "$db" fixture-unpublished.sql
p() { "$PGH/bin/psql" -h "$SCR" -U c0 -d "$db" -X -q -v ON_ERROR_STOP=1 "$@"; }
walk() { for s in "${@:2}"; do echo "-- the job of the head of '$s' under $1"; p -v source="$s" -v profile="$1" -f "$here/decision-read.sql"; done; }
retarget() { p -v profile="$1" -c 'BEGIN' -f "$here/retarget.sql" -c 'COMMIT'; }
echo "== K1. A published reference with the genuine input hash of its window that names a decision of another input (reference-names-another-input.sql)"
p -f "$here/decision-read.sql" -v source=ref -v profile=P1 >/dev/null
p -f "$here/reference-names-another-input.sql"
echo "== K2. Before: the jobs of the heads"
p -f "$here/continuations-report.sql"
echo "== the retargeting to P2 (retarget.sql)"
retarget P2
echo "== after: each job that stands in the place of an unfinished or failed one continues the run that job had"
p -f "$here/continuations-report.sql"
echo "== what the job under P2 takes, window by window (decision-read.sql)"
walk P2 ref mid app
echo "-- two runs hold a decision for the input m3 of 'mid': what the lookup by content key alone would take first, and what the run that the job continues holds"
p <<'SQL'
SELECT k.value::jsonb #>> '{}' AS decision_for_m3,
  row_number() OVER (ORDER BY j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part)=1 AS first_by_content_key,
  k.run_id=x_id('r mid 2 P1') AS held_by_the_run_that_the_job_continues
FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id
WHERE j.session_id=x_id('mid') AND k.stage='Annotation' AND k.content_hash=h_content(j.profile,'m3') ORDER BY 2 DESC;
SQL
echo "-- 'moved': the job that the start replaced had not run; the decisions are in the run of the job it superseded"
walk P2 moved
echo "-- 'cut' and 'v1': the failure was carried; the walk is what the job takes after its owner's retry, which keeps the run"
walk P2 cut v1 'v1 only'
echo "== a third space. The job of 'mid' under P2 had taken windows 0 and 1 (two references of its own run) when the service changed again"
p <<'SQL'
INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
SELECT j.id,j.run_id,'Annotation',v.w,0,h_key(j.run_id,j.profile,r.binding_id,r.snapshot->>'digest',v.input),k.job_id,k.run_id,'Annotation',k.window_ordinal,0,k.output_hash
FROM ch_jobs j JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision CROSS JOIN (VALUES(0,'m0'),(1,'m1')) v(w,input)
  JOIN ch_index_checkpoints k ON k.job_id=x_id('j mid 1 P1') AND k.run_id=x_id('r mid 1 P1') AND k.stage='Annotation' AND k.window_ordinal=v.w AND k.part=0
WHERE j.session_id=x_id('mid') AND j.revision=2 AND j.profile='P2';
UPDATE ch_jobs SET state='Running' WHERE session_id=x_id('mid') AND revision=2 AND profile='P2';
SQL
retarget P3
p -f "$here/continuations-report.sql"
walk P3 mid app
echo "== the return to P1: the job of the head under P1 is written again with another run, which continues the run of the job under P3"
retarget P1
p -f "$here/continuations-report.sql"
walk P1 mid

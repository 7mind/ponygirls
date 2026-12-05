#!/usr/bin/env bash
# Produces retarget.out: the retargeting of a start on the fixture fixture-retarget.sql, one source for each situation.
# Environment as reset.sh: SCR, PGH, W, B. Usage: ./retarget-run.sh <database> > retarget.out 2>&1
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); db=$1
"$here/reset.sh" "$db" fixture-retarget.sql
p() { "$PGH/bin/psql" -h "$SCR" -U c0 -d "$db" -X -q -v ON_ERROR_STOP=1 "$@"; }
retarget() { p -v profile="$1" -c 'BEGIN' -f "$here/retarget.sql" -c 'COMMIT'; }
changes() { p -c "SELECT id,profile,earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped FROM ch_embedding_space_changes ORDER BY id"; }
echo "== before"; p -f "$here/retarget-report.sql"
echo "== the embedding parts before (retarget-parts.sql)"; p -f "$here/retarget-parts.sql"
echo "== the retargeting to P2 (retarget.sql)"; retarget P2
echo "== after"; p -f "$here/retarget-report.sql"
echo "== the embedding parts after"; p -f "$here/retarget-parts.sql"
echo "== the member of the rebuild"
p -c "SELECT j.state,j.run_id=m.run_id AS job_has_the_members_run,t.epoch=m.target_epoch AS target_epoch_is_the_members FROM ch_reindex_members m JOIN ch_jobs j ON j.id=m.job_id JOIN ch_owner_targets t ON t.owner=m.owner"
echo "== the record of the retargeting (U7.R8)"; changes
echo "== a second retargeting to P2 finds nothing"; retarget P2; changes
echo "== the return to P1 (retarget.sql with the profile P1): what still exists is not embedded again"; retarget P1
p -f "$here/retarget-report.sql"; changes

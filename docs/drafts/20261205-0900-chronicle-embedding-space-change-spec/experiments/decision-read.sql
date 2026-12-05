-- The read of a window's decision (U7.R10, U7.R11, U7.R30) in reference form over the stand-in hashes of
-- fixture-unpublished.sql. Three functions and one statement. Every job that the fixture walks is a job of
-- another space or of a source that is not published, so the statement asks the published decision at every
-- window. A job of its publication's own profile is never asked it (U7.R11): same-profile.sql shows what such a
-- job takes where one embedding space is registered.
-- x_verified: a stored decision is verified for an input and a claim when its job is of the claim's session and of a
--   registered profile of the claim's policy and descriptor, and its stored input hash is the one recomputed for the
--   run that holds it: that run, its job's profile, its job's revision's binding and digest, and the input.
CREATE OR REPLACE FUNCTION x_verified(k ch_index_checkpoints,input text,session uuid,profile text) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT EXISTS(SELECT 1 FROM ch_jobs j JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision
      JOIN ch_index_profiles kp ON kp.profile=j.profile JOIN ch_index_profiles cp ON cp.profile=$4
    WHERE j.id=($1).job_id AND j.session_id=$3 AND kp.policy=cp.policy AND kp.descriptor=cp.descriptor
      AND ($1).input_hash=h_key(($1).run_id,j.profile,r.binding_id,coalesce(r.envelope->>'digest',r.snapshot->>'digest'),$2)) $$;
-- x_held: the decision that a run holds at a window for an input: its own row when that is verified; or, when it
--   has no row there, the row that its reference names, when the reference's input hash is the one recomputed for
--   the run that holds the reference, the named row holds the output the reference recorded, and the named row is
--   verified. `first_version` is U7.R10 as the first version of the specification had it: for a reference, its own
--   input hash and the named row's output hash, and nothing about the named row's input.
CREATE OR REPLACE FUNCTION x_held(job uuid,run uuid,w integer,input text,session uuid,profile text,first_version boolean DEFAULT false)
RETURNS TABLE(how text,named_job uuid,named_run uuid,named_window integer,value text) LANGUAGE sql STABLE AS $$
  SELECT 'own row',k.job_id,k.run_id,k.window_ordinal,k.value::jsonb #>> '{}' FROM ch_index_checkpoints k
  WHERE k.job_id=$1 AND k.run_id=$2 AND k.stage='Annotation' AND k.window_ordinal=$3 AND k.part=0 AND x_verified(k,$4,$5,$6)
  UNION ALL
  SELECT 'reference',k.job_id,k.run_id,k.window_ordinal,k.value::jsonb #>> '{}'
  FROM ch_index_checkpoint_refs r JOIN ch_jobs hj ON hj.id=r.job_id JOIN ch_revisions hr ON hr.session_id=hj.session_id AND hr.revision=hj.revision
    JOIN ch_index_checkpoints k ON k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage AND k.window_ordinal=r.source_window AND k.part=r.source_part
  WHERE r.job_id=$1 AND r.run_id=$2 AND r.stage='Annotation' AND r.window_ordinal=$3 AND r.part=0
    AND NOT EXISTS(SELECT 1 FROM ch_index_checkpoints o WHERE o.job_id=$1 AND o.run_id=$2 AND o.stage='Annotation' AND o.window_ordinal=$3 AND o.part=0)
    AND r.input_hash=h_key($2,hj.profile,hr.binding_id,coalesce(hr.envelope->>'digest',hr.snapshot->>'digest'),$4)
    AND k.output_hash=r.output_hash AND ($7 OR x_verified(k,$4,$5,$6)) $$;
-- x_by_content: today's lookup by content key (IndexCheckpoints.reusable), over the jobs of the session under every
--   registered profile of the claim's policy and descriptor: the key is computed with each candidate's own job's
--   profile, and a candidate of another profile than the claim's is verified as well. The order is today's without
--   its first criterion (no source of this fixture that reaches this lookup is published): the newest revision,
--   then the ids.
CREATE OR REPLACE FUNCTION x_by_content(input text,session uuid,profile text,claim_job uuid,claim_run uuid)
RETURNS TABLE(how text,named_job uuid,named_run uuid,named_window integer,value text) LANGUAGE sql STABLE AS $$
  SELECT 'content key',k.job_id,k.run_id,k.window_ordinal,k.value::jsonb #>> '{}'
  FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id JOIN ch_index_profiles kp ON kp.profile=j.profile JOIN ch_index_profiles cp ON cp.profile=$3
  WHERE k.stage='Annotation' AND j.session_id=$2 AND kp.policy=cp.policy AND kp.descriptor=cp.descriptor AND k.content_hash=h_content(j.profile,$1)
    AND (k.job_id,k.run_id)<>($4,$5) AND (j.profile=$3 OR x_verified(k,$1,$2,$3))
  ORDER BY j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part LIMIT 1 $$;
-- The statement: for the job of the head of source :source under profile :profile, window by window (x_inputs):
--   the first source that holds a decision for the window's input, in the order of U7.R11:
--   1. the published decision: the decision that the run of the governing version of the published lineage holds;
--   2. only for a window that is not of published content: the decision that a run this run continues holds, the
--      nearest first. The runs are those of ch_run_continuations from the job's own run on, each followed once
--      (U7.R30: nothing else stops the walk; every decision is checked by x_verified, whoever names it);
--   3. only for such a window: the lookup by content key.
--   A window of published content without a published decision fails the job; any other window without a decision
--   goes to the annotation model. (The run's own accepted work, which comes before all of these, is empty here:
--   the job has not run.)
-- psql variables: source (a name of x_names), profile.
WITH RECURSIVE claim AS (
  SELECT j.id AS job,j.run_id AS run,j.session_id,j.profile,g.id AS published,g.lineage,g.lineage_version
  FROM ch_sources s JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=:'profile'
    LEFT JOIN ch_generations g ON g.id=s.published
  WHERE s.id=x_id(:'source')),
continued(depth,job,run) AS (
  SELECT 1,c.ended_job,c.ended_run FROM claim JOIN ch_run_continuations c ON c.job_id=claim.job AND c.run_id=claim.run
  UNION ALL
  SELECT p.depth+1,c.ended_job,c.ended_run FROM continued p JOIN ch_run_continuations c ON c.job_id=p.job AND c.run_id=p.run)
  CYCLE job,run SET followed_before USING followed,
chain AS (
  SELECT coalesce(g.lineage_version,0) AS version,CASE WHEN l.parent IS NULL THEN 0 ELSE pl.last_window END AS first_window,j.id AS job,g.run_id AS run
  FROM claim p JOIN ch_generations g ON g.id=p.published OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
    LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
    LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile)
SELECT i.w AS window,i.input,i.expected AS published_content,
  coalesce(taken.source||', '||taken.how||' of '||n.name||' revision '||tj.revision||' '||tj.profile,
    CASE WHEN i.expected THEN 'UNMATCHED: the job fails annotation-decision-unmatched' ELSE 'nothing: the annotation model decides' END) AS taken,
  coalesce(taken.value,'') AS decision
FROM claim CROSS JOIN LATERAL (SELECT * FROM x_inputs WHERE name=:'source') i
  LEFT JOIN LATERAL (
    SELECT x.* FROM (
      SELECT 1 AS place,0 AS depth,'published, version '||g.version AS source,h.*
      FROM (SELECT * FROM chain c WHERE c.first_window<=i.w ORDER BY c.version DESC LIMIT 1) g CROSS JOIN LATERAL x_held(g.job,g.run,i.w,i.input,claim.session_id,claim.profile) h
      UNION ALL
      SELECT 2,c.depth,'the run it continues'||CASE WHEN c.depth>1 THEN ', '||c.depth||' back' ELSE '' END,h.*
      FROM continued c CROSS JOIN LATERAL x_held(c.job,c.run,i.w,i.input,claim.session_id,claim.profile) h WHERE NOT c.followed_before AND NOT i.expected
      UNION ALL
      SELECT 3,0,'another run',h.* FROM x_by_content(i.input,claim.session_id,claim.profile,claim.job,claim.run) h WHERE NOT i.expected) x
    ORDER BY x.place,x.depth LIMIT 1) taken ON true
  LEFT JOIN ch_jobs tj ON tj.id=taken.named_job LEFT JOIN x_names n ON n.id=tj.session_id
ORDER BY i.w;

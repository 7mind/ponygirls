-- The statements of the operation Purge (Auth.scala:526) for source :s, in its order, without the one on ch_uploads.
-- After each deletion: its SQLSTATE and the seconds since the purge began.
\set since 'SELECT round(extract(epoch FROM clock_timestamp()-:''t0''::timestamptz)::numeric,1) AS at'
SELECT clock_timestamp() AS t0 \gset
BEGIN;
UPDATE ch_sources SET tombstone=true,published=NULL WHERE id=:'s';
DELETE FROM ch_chunks WHERE generation IN(SELECT id FROM ch_generations WHERE session_id=:'s');
\set e :SQLSTATE
:since \gset
\echo purge: ch_chunks :e at :at s
DELETE FROM ch_generations WHERE session_id=:'s';
\set e :SQLSTATE
:since \gset
\echo purge: ch_generations :e at :at s
DELETE FROM ch_jobs WHERE session_id=:'s';
\set e :SQLSTATE
:since \gset
\echo purge: ch_jobs :e at :at s
DELETE FROM ch_revisions WHERE session_id=:'s';
\set e :SQLSTATE
:since \gset
\echo purge: ch_revisions :e at :at s
END;
\echo purge: end of the transaction

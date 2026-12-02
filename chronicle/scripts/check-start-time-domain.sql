-- Stored session start times outside the domain of search's time rule (owner decision Q282; run by the operator; read-only).
--   psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/check-start-time-domain.sql      (or the same file on standard input)
-- From the release that carries this script on, an ingest and the open of an upload refuse a start
-- (`metadata.startedAt`) that the time filters of search cannot compare, and those filters read such a start, where an
-- earlier release stored one, as no start: no read fails for it (SearchPolicy.places; SearchIndex, "Times"). This script
-- counts what the earlier releases stored. Nothing has to be repaired and nothing is changed: one read-only transaction
-- of one snapshot, with a statement timeout and a lock timeout. Counts only: no id, no owner and no stored text is printed.
-- Run it after the deployment and once more an hour later: an upload attempt that the earlier release opened with
-- such a start (`uploads.open.outside`) still commits within its lease, an hour that each part renews, and its revision
-- is then one of those counted here.
-- Prints `STD.<key>|<count>` lines and, as the last line, `STD.result|complete` (exit 0); it refuses (exit 3) a database
-- in which its tables do not resolve.
--   revisions, heads, published: the stored revisions that have their archive projection (every revision of a started
--     server has; `revisions.without_projection` counts the others, whose start is not judged); of them the head
--     revisions of the sources; and the revisions of published generations, whose starts are the ones the time filters
--     compare. A purged source has no revision left.
--   <set>.with_start: of them, those with a start.
--   <set>.outside: of those, the starts outside the domain: a text that PostgreSQL's cast to timestamptz, the definition
--     of the time rule, does not read, or that is not an instant's text.
--   <set>.outside.year, .offset, .second_60, .other: the same by kind, each start under the first that applies. `year`: an
--     instant's text with a year not written as the four digits 0001 to 9999 (the year 0000, a year with a sign).
--     `offset`: with an offset of 16 hours or more. `second_60`: with a second 60 (refused with a fraction of a
--     microsecond or more). `other`: any other, which is no instant's text as the releases admitted them
--     (java.time.Instant.parse) and was written by other means; the filters of PostgreSQL compare such a text where the
--     cast reads it (a date alone, an unsigned year of five digits, a second 60 that is not 23:59:60), and it is
--     counted here all the same.
--   owners.outside, owners.outside.heads, owners.outside.published: the owners of the sources of each set's starts outside
--     the domain.
--   uploads.open.outside: the upload attempts that can still commit (phase Open, the lease not ended) whose declared
--     start is outside the domain (see above).
--   info.revisions.second_60_placed: the starts inside the domain with a second 60 (no fraction of a microsecond): the
--     time filters read one as the start of the next minute, the archive's last timestamp as the second 59.
-- Tested by chronicle/server/src/test/scala/chronicle/StartTimeDomainCheckTest.scala: an empty database, one with
-- planted starts of every kind, and a database without the service's tables.
\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on
\pset fieldsep '|'
-- Resolve every table in the service's schema whatever the session's search_path (the operator runs this as postgres),
-- and refuse instead of counting when an expected table does not resolve there.
SET search_path = pg_catalog, public;
SELECT coalesce(string_agg(format('%I.%I', 'public', t), ',' ORDER BY t), '') AS std_missing, count(*) > 0 AS std_has_missing
FROM unnest(string_to_array('ch_generations ch_revision_info ch_revisions ch_sources ch_uploads', ' ')) t WHERE to_regclass(format('%I.%I', 'public', t)) IS NULL \gset
\if :std_has_missing
\echo STD.missing|:std_missing
\echo STD.result|refused-missing-objects
SELECT set_config('std.missing', :'std_missing', false) \gset std_ignored_
DO $$ BEGIN RAISE EXCEPTION 'start time check refused: expected tables do not resolve (%), so nothing is counted: wrong database, schema or role', current_setting('std.missing'); END $$;
\endif
SET default_transaction_read_only = on;
SET statement_timeout = '120s';
SET lock_timeout = '5s';
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
SELECT 'STD.database', current_database();
-- `kind` of a start: NULL for none, 'placed' inside the domain, else the first kind that applies. An instant's text is
-- what java.time.Instant.parse reads: a year of four digits, or of four to ten after a minus, or of five to ten after
-- a plus; a date; T; a time with its seconds, a second 60 only as 23:59:60, and at most nine digits of a fraction; Z
-- or an offset with minutes and, optionally, seconds; the letters in either case. The form below admits every such
-- text and some that are none (a date or a time out of range, a year beyond the instants'): those the cast does not
-- read, so none of them is 'placed'. Nested CASE: SQL does not fix the order in which AND evaluates, CASE does.
WITH starts AS MATERIALIZED (
  SELECT 'revision' AS source, s.owner, s.revision = i.revision AS head,
         g.id IS NOT NULL AND g.revision = i.revision AS published, i.metadata->>'startedAt' AS started
  FROM ch_revision_info i JOIN ch_sources s ON s.id = i.session_id LEFT JOIN ch_generations g ON g.id = s.published
  UNION ALL
  SELECT 'upload', u.owner, false, false, u.declaration #>> '{metadata,startedAt}' FROM ch_uploads u WHERE u.phase = 'Open' AND u.expires_at > clock_timestamp()
), judged AS MATERIALIZED (
  SELECT v.*, CASE
      WHEN v.started IS NULL THEN NULL
      WHEN v.started ~ '^([0-9]{4}|-[0-9]{4,10}|\+[0-9]{5,10})-[0-9]{2}-[0-9]{2}[Tt]([0-9]{2}:[0-9]{2}:[0-5][0-9]|23:59:60)(\.[0-9]{0,9})?([Zz]|[+-][0-9]{2}:[0-9]{2}(:[0-9]{2})?)$' THEN
        CASE
          WHEN pg_input_is_valid(v.started, 'timestamptz') THEN 'placed'
          WHEN v.started !~ '^[0-9]{4}-' OR v.started ~ '^0000-' THEN 'year'
          WHEN v.started ~ '[+-](1[6-9]|[2-9][0-9]):[0-9]{2}(:[0-9]{2})?$' THEN 'offset'
          WHEN v.started ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt][0-9]{2}:[0-9]{2}:60' THEN 'second_60'
          ELSE 'other'
        END
      ELSE 'other'
    END AS kind
  FROM starts v
)
SELECT
  count(*) FILTER (WHERE source = 'revision') AS revisions,
  count(*) FILTER (WHERE source = 'revision' AND kind IS NOT NULL) AS revisions_with_start,
  count(*) FILTER (WHERE source = 'revision' AND kind <> 'placed') AS revisions_outside,
  count(*) FILTER (WHERE source = 'revision' AND kind = 'year') AS revisions_year,
  count(*) FILTER (WHERE source = 'revision' AND kind = 'offset') AS revisions_offset,
  count(*) FILTER (WHERE source = 'revision' AND kind = 'second_60') AS revisions_second_60,
  count(*) FILTER (WHERE source = 'revision' AND kind = 'other') AS revisions_other,
  count(*) FILTER (WHERE head) AS heads,
  count(*) FILTER (WHERE head AND kind IS NOT NULL) AS heads_with_start,
  count(*) FILTER (WHERE head AND kind <> 'placed') AS heads_outside,
  count(*) FILTER (WHERE head AND kind = 'year') AS heads_year,
  count(*) FILTER (WHERE head AND kind = 'offset') AS heads_offset,
  count(*) FILTER (WHERE head AND kind = 'second_60') AS heads_second_60,
  count(*) FILTER (WHERE head AND kind = 'other') AS heads_other,
  count(*) FILTER (WHERE published) AS published,
  count(*) FILTER (WHERE published AND kind IS NOT NULL) AS published_with_start,
  count(*) FILTER (WHERE published AND kind <> 'placed') AS published_outside,
  count(*) FILTER (WHERE published AND kind = 'year') AS published_year,
  count(*) FILTER (WHERE published AND kind = 'offset') AS published_offset,
  count(*) FILTER (WHERE published AND kind = 'second_60') AS published_second_60,
  count(*) FILTER (WHERE published AND kind = 'other') AS published_other,
  count(DISTINCT owner) FILTER (WHERE source = 'revision' AND kind <> 'placed') AS owners_outside,
  count(DISTINCT owner) FILTER (WHERE head AND kind <> 'placed') AS owners_heads,
  count(DISTINCT owner) FILTER (WHERE published AND kind <> 'placed') AS owners_published,
  count(*) FILTER (WHERE source = 'upload' AND kind <> 'placed') AS uploads_outside,
  count(*) FILTER (WHERE source = 'revision' AND kind = 'placed' AND started ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt][0-9]{2}:[0-9]{2}:60') AS second_60_placed,
  (SELECT count(*) FROM ch_revisions r WHERE NOT EXISTS (SELECT 1 FROM ch_revision_info i WHERE i.session_id = r.session_id AND i.revision = r.revision)) AS without_projection
FROM judged \gset std_
COMMIT;
\echo STD.revisions|:std_revisions
\echo STD.revisions.without_projection|:std_without_projection
\echo STD.revisions.with_start|:std_revisions_with_start
\echo STD.revisions.outside|:std_revisions_outside
\echo STD.revisions.outside.year|:std_revisions_year
\echo STD.revisions.outside.offset|:std_revisions_offset
\echo STD.revisions.outside.second_60|:std_revisions_second_60
\echo STD.revisions.outside.other|:std_revisions_other
\echo STD.heads|:std_heads
\echo STD.heads.with_start|:std_heads_with_start
\echo STD.heads.outside|:std_heads_outside
\echo STD.heads.outside.year|:std_heads_year
\echo STD.heads.outside.offset|:std_heads_offset
\echo STD.heads.outside.second_60|:std_heads_second_60
\echo STD.heads.outside.other|:std_heads_other
\echo STD.published|:std_published
\echo STD.published.with_start|:std_published_with_start
\echo STD.published.outside|:std_published_outside
\echo STD.published.outside.year|:std_published_year
\echo STD.published.outside.offset|:std_published_offset
\echo STD.published.outside.second_60|:std_published_second_60
\echo STD.published.outside.other|:std_published_other
\echo STD.owners.outside|:std_owners_outside
\echo STD.owners.outside.heads|:std_owners_heads
\echo STD.owners.outside.published|:std_owners_published
\echo STD.uploads.open.outside|:std_uploads_outside
\echo STD.info.revisions.second_60_placed|:std_second_60_placed
\echo STD.result|complete

-- One unit of a superseded range's retirement as the release before E2 has it (PassageStorage.scala:366, :368), for
-- the range [1,4) of generation g. Its two statements, then its table locks before its commit.
BEGIN;
SELECT 'range row: piece_hi '||piece_hi FROM ch_search_retirements WHERE origin=:'g' AND piece_lo=1 FOR UPDATE;
\echo first statement: sqlstate :SQLSTATE
DELETE FROM ch_search_chunks WHERE id IN(SELECT id FROM ch_chunks WHERE generation=:'g' AND ordinal>=1 AND ordinal<4);
\echo second statement: sqlstate :SQLSTATE
\i own-locks.sql
END;

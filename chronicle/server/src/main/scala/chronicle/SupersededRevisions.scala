package chronicle

import java.sql.Connection
import java.util.UUID

/** The marks of superseded revisions (migration 045; unit FR, "the filter's relation"): `ch_revision_info.superseded`,
  * which says of a revision's row that a later revision of its session is the published one. The index of the rows
  * that are not marked ([[Database.projectIndex]]) holds one row for most sessions where the table holds one for
  * every revision that a session ever had.
  *
  * '''The invariant.''' A row may be marked only while its session has a published generation, the row that the
  * session's `published` names in `ch_generations`, and that generation's revision is greater than the row's. Never
  * marked: the row of the published generation's revision; a row of a later revision (a head ahead of its
  * publication); any row of a session without a published generation. Read as a count, which is 0 in every state
  * that the server reaches:
  * {{{
  * SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id LEFT JOIN ch_generations g ON g.id=s.published
  *  WHERE r.superseded AND (g.id IS NULL OR r.revision>=g.revision)
  * }}}
  *
  * '''Why a right mark stays right.''' A session's `published` is set by a publication's switch alone, which
  * publishes a generation of its claim's revision and has refused a claim whose revision is below the published
  * generation's while it holds the source's row (PostgresArchive.switch: "Publication is monotonic"): so the
  * published revision of a session never falls. It is cleared by a purge alone, in the transaction that deletes the
  * session's revisions, and their rows here go with them. A generation's revision is written at its insertion and
  * never again, and a published generation's row is deleted by a purge alone. So a marking needs nothing to hold
  * still: it reads `published` in its statement's own snapshot and locks neither the source nor the generation, and
  * whatever commits beside it leaves its marks right. A mark that is late or missing is no fault: the row is one
  * more that is not marked.
  *
  * '''Who marks.''' The worker's retirement, for its claim's session, right after its switch
  * (PostgresArchive.retire), and the maintenance pass, for every session ([[PostgresMaintenance]], `tune`): what an
  * earlier release published, and what a worker that stopped between its switch and its retirement left. Both by
  * [[mark]]; migration 045 itself marks nothing. Nothing unmarks a row.
  *
  * '''Which statements read a mark.''' Under a filter, two relations of the agents' search ([[PostgresSearch]],
  * `unmarked`): the relation of the sessions that a search by meaning admits, and the relation `corpus` of the
  * lexical statement for many matches, of the facets and of the tag catalog. Each joins the row of a session's
  * published revision where it is not marked, and can so reach the rows through their index. That row is never
  * marked, by the invariant, so no answer depends on a mark; a published revision's row that were marked wrongly
  * would take its session out of both relations under every filter, and out of nothing without a filter, where
  * no statement reads a mark. And the marking: [[mark]] looks for the rows that are not marked, and may read them
  * through their index. */
private[chronicle] object SupersededRevisions {
  /** One marking statement: at most `rows` rows that are not marked and lie below the revision of their session's
    * published generation are marked; of `session` alone, or of every session. Returns how many it marked: fewer than
    * `rows` when no more are left, or when it passed some over.
    *
    * It selects the rows with their locks (`FOR NO KEY UPDATE`, the lock that the update itself takes) and passes
    * over a row that another transaction holds (`SKIP LOCKED`: another marking, a purge that is deleting the row):
    * a marking never waits for a row while it holds one, so two of them, in one process or in two, form no
    * deadlock, and what one passes over the other marks or the next pass does. A statement that finds nothing
    * to mark locks no row and writes none.
    *
    * Its tables. A start of another process locks `ch_revision_info`, `ch_generations` and `ch_sources`
    * exclusively, in that order, and keeps each to the end of its transaction (migrations 006, 008 and 009;
    * StartLockOrderTest's StartLocks). The statement names the three in that order, so it asks for their locks in
    * that order, and the caller's transaction names no other table before it: it waits for a start while it holds
    * nothing, or a start waits for it at the first of the three.
    *
    * Its bound is part of its text, as the bounds of the maintenance's other statements are
    * (PostgresMaintenance.rowsPerStatement), and no argument: the statement of every session has no argument at
    * all, so PostgreSQL plans it knowing how many rows it is to find, whether the driver has prepared it or not.
    * Planned without that number, on the trial archive of the unit's measurement, it probed every session's rows
    * by their key, the marked ones too, where the plan that knows the number reads the rows that are not marked
    * once. */
  def mark(c: Connection,session: Option[UUID],rows: Int): Int = {
    val of=session.fold("")(_ => " AND s.id=?")
    Sql.exec(c,s"""WITH batch AS MATERIALIZED(SELECT r.session_id,r.revision FROM ch_revision_info r,ch_generations g,ch_sources s
        WHERE s.id=r.session_id AND g.id=s.published AND r.revision<g.revision AND NOT r.superseded$of LIMIT $rows FOR NO KEY UPDATE OF r SKIP LOCKED)
      UPDATE ch_revision_info r SET superseded=true FROM batch b WHERE r.session_id=b.session_id AND r.revision=b.revision""",session.toList*)
  }
}

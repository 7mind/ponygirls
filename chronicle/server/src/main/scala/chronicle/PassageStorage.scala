package chronicle

import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import scala.util.Using

trait PassageReader {
  def passages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassagesResult
  def passageSpans(reader: String,id: UUID,passageId: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassageSpansResult
}
/** Where a staged generation's run continues (migration 026): its phase and the first step whose rows are not all
  * written; from P2 on also the publication's counts; `invalid`: phase W discarded embedding parts since chunks were
  * written, so they are written again; `lineageTags`: a root whose every batch this release wrote (migration 028), so its
  * lineage tag counts are complete (a release before 028 rewrites the resume point without it); `parent`: an incremental
  * publication's parent (spec §5.6.2), None for a root; `horizon`: the metadata horizon its pieces, tag counts and cut
  * follow (None: staged by a release before the horizon). */
enum StagedPhase { case Passages,Pieces }
final case class StagedGeneration(generation: UUID,phase: StagedPhase,step: Int,counts: Option[ProblemRows.Counts],invalid: Boolean=false,lineageTags: Boolean=false,parent: Option[UUID]=None,horizon: Option[Int]=None)
object PassageStorage {
  /** A staged generation's rows are written in committed batches of at most this many rows and bytes (spec §5.2.4). */
  val rowsPerBatch = 500
  val bytesPerBatch: Long = 8L*1024*1024
  /** Parallel search-row writers of the process (spec D15): two to three times one writer's HNSW insertions. They share
    * the connection pool (8 by default) with everything else, so all publications together use at most these. */
  val searchRowWriters = 4
  /** Rows a statement deleting a generation's rows touches (rows of an abandoned staged one, the rows of a generation
    * that an explicit rebuild retired, tag rows). */
  val rowsPerStatement = 10000
  /** The bound of a unit of a retirement of search rows, in which each chunk loses its search row and, in the same
    * statement, its vector or, in a space of the form `text`, its reference (`unserve`). A generation's unit
    * (`retireStep` without payload) takes at most this many
    * chunks. A range's unit (`retireRangeStep`) takes at most this many consecutive ordinals of its origin, which is as
    * many chunks while the origin's ordinals are unique. The writer keeps them so: a piece's ordinal is a counter that
    * goes up by one a piece, its chunk's id is the name-based UUID of its run and that ordinal (ProblemPassages.applied),
    * a generation is staged for one run (`stage`, `stageIncremental`), and ch_chunks.id is the primary key. The schema
    * does not enforce it: ch_chunks (generation, ordinal) is not unique, and migration 001 gives the ordinal 0 to every
    * chunk of a table that lacked the column (vector-retention spec E2.R8 says what was read of that on the team's
    * database). Where an origin's ordinals are not unique a range's unit is larger than the units measured: it runs
    * under the statement timeout of the server's connections, a unit that exceeds it is rolled back and leaves its
    * range as it was, and the rule of `unserve` decides every chunk of it whatever their number. No guard is added for
    * that state: `deleteAbandonedStep` bounds itself by ordinals in the same way, as this unit did before 039.
    *
    * Clearing a vector writes a new version of the chunk's row and an entry in each of the three indexes of ch_chunks,
    * whose keys are spread over the whole table (a piece's id is a name-based UUID). A generation's unit takes its
    * chunks in the order of their ids, which is not the order in which they lie: in a generation much larger than a
    * unit each chunk of the unit is on pages of its own, in every table the unit changes. Measured on rows of
    * production's average sizes, a unit right after a checkpoint (vector-retention spec E2.R8, which computed 2,500
    * chunks for chunks that lie together and lowers the bound where a unit writes more than 96 MB of WAL): 2,500 chunks
    * of a generation of 50,000 took ≈ 0.45 s and 97 to 106 MB; 1,250 take ≈ 0.2 s and 55 to 60 MB, and 1,250 chunks
    * that are a whole generation ≈ 0.17 s and 32 MB. */
  val vectorRowsPerStatement = 1250
  /** A unit of a retirement of search rows from its CTE `holding` on (migration 039; vector-retention spec E2.R6, E2.R7,
    * E2.R17, E2.R18). The unit's statement defines `todo` before it: the chunks of the unit, all of one generation, that
    * still have a vector or a search row, each with its ordinal. The fragment takes that generation three times as a
    * parameter, after the parameters of `todo`.
    *
    * The rule of every erasure (E2.R18): on the statement's snapshot, nothing of a chunk is changed while its
    * generation is staged, or while a source's published generation holds it: as its own chunk (a source's `published`
    * names the unit's generation), or through a piece segment of its lineage. `holding` are the ordinals [lo, hi) of
    * the unit's generation that published generations hold through segments, read once a statement as a reader reaches
    * a piece: from the sources' `published` pointers to their generations, then to the piece segments of each one's
    * lineage that are valid at its version and name the unit's generation as their origin (found through
    * ch_lineage_segments (origin, ...)). Nothing is assumed of the source that a generation, the origin of a segment or
    * a published generation belongs to: `ch_sources.published` has no foreign key, and a segment names any two
    * generations. `kept` are the chunks of `todo` that the rule holds back. The statement does not lock them, and they
    * keep their search rows and their vectors. The server queues a retirement only for what a switch replaced, so
    * `kept` is empty unless a retirement was queued for what it must not name: the unit erases nothing for that, and
    * the call that ran it returns the retirement and the number (`Kept`).
    *
    * `held` are the other chunks of `todo` that the statement could lock, `taken` the search rows of the held chunks
    * that it could lock, `free` the held chunks that then have no search row (theirs is taken, or they had none). The
    * taken search rows are deleted (their word lists go with them by the foreign key) and the free chunks lose their
    * vectors, in the one statement: at no commit has a chunk a search row and no vector. A chunk or a search row that
    * another transaction holds is passed over (`SKIP LOCKED`), so the statement waits for no row lock, and a unit, which
    * holds its retirement's row by then, is in no cycle of row locks: not with a purge, not with the operator's script
    * chronicle/scripts/clear-unserved-vectors.sql, not with another unit. The chunks passed over are those of `todo`
    * that are not in `free`, the kept ones among them: they keep their search rows and their vectors. A chunk that has
    * neither is not in `todo`, and is neither locked nor written.
    *
    * All of this is said of a space of the form `piece`. Where it says a chunk's vector, a space of the form `text`
    * has the chunk's reference to its owner's vector of its text: `todo` selects by it ([[holds]]), and the last
    * clause deletes it, which leaves its key in the queue of the vectors to erase (`unserve(stored)` below;
    * docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R16, SV.R18). The rule, the locks and what
    * is passed over are the same in both forms. */
  private val unserve = """holding AS MATERIALIZED(SELECT m.lo,m.hi FROM ch_sources s JOIN ch_generations p ON p.id=s.published
        JOIN ch_lineage_segments m ON m.lineage=p.lineage AND m.kind='piece' AND m.since<=p.lineage_version AND (m.until IS NULL OR m.until>p.lineage_version)
      WHERE m.origin=?),
    kept AS MATERIALIZED(SELECT t.id FROM todo t WHERE EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=?)
      OR EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=?)
      OR EXISTS(SELECT 1 FROM holding h WHERE t.ordinal>=h.lo AND t.ordinal<h.hi)),
    held AS MATERIALIZED(SELECT ch.id FROM ch_chunks ch JOIN todo t ON t.id=ch.id WHERE NOT EXISTS(SELECT 1 FROM kept k WHERE k.id=ch.id) FOR NO KEY UPDATE OF ch SKIP LOCKED),
    taken AS MATERIALIZED(SELECT s.id FROM ch_search_chunks s JOIN held h ON h.id=s.id FOR UPDATE OF s SKIP LOCKED),
    free AS MATERIALIZED(SELECT h.id FROM held h WHERE EXISTS(SELECT 1 FROM taken t WHERE t.id=h.id) OR NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=h.id)),
    deleted AS(DELETE FROM ch_search_chunks s USING taken t WHERE s.id=t.id),
    """
  /** The form of the space of the generation that a unit retires, read in the unit's transaction
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R16): the form of the generation's own space,
    * whatever the configured one is, so that after a change of the embedding space a generation of the earlier space
    * is retired as that space stores its vectors. A generation whose profile has no row of the registry is retired
    * as one of the form `piece`: it has no table of references and so no reference.
    *
    * The read stands before the unit's statement, which is built from the form, and names ch_generations and the
    * registry. Before it the unit asks, by a statement of its own, for the tables that its statement (`todo` and
    * [[unserve]]) asks for before ch_generations, in that statement's order: ch_chunks, ch_search_chunks,
    * ch_sources. So the unit asks for the tables that a start locks in the order in which the release before the
    * forms asked for them, and holds ch_chunks when it reads the registry (that specification's section 17, A10; the
    * rule is [[StoredVector]]'s). A start of another process locks ch_chunks exclusively before ch_generations and
    * the registry's profiles, at every start: a unit that read the form first would hold those two while it waits
    * for ch_chunks, and the start, which holds ch_chunks, would wait for the unit. */
  private def form(c: Connection,generation: UUID): StoredVector = {
    Sql.exec(c,"LOCK TABLE ch_chunks,ch_search_chunks,ch_sources IN ACCESS SHARE MODE")
    StoredVector.ofGeneration(c,generation).getOrElse(StoredVector.Piece)
  }
  /** The test by which `todo` selects a chunk `ch` beside "it has a search row": it still has what a unit takes
    * from a chunk that it frees. Of the form `piece` a vector in its row; of the form `text` a reference. */
  private def holds(stored: StoredVector): String = stored match {
    case StoredVector.Piece => "ch.embedding IS NOT NULL"
    case text: StoredVector.Text => s"EXISTS(SELECT 1 FROM ${text.pieces} r WHERE r.chunk=ch.id)"
  }
  /** [[unserve]] with its last clause, what the unit takes from the chunks that it frees. Of the form `piece` their
    * vectors are set to NULL, by the text of the release before the form `text`. Of the form `text` their
    * references are deleted, each of which leaves its key in the queue through the reference table's trigger
    * (SV.R18): at no commit has a chunk a search row and no reference. Nothing else of the unit differs. */
  private def unserve(stored: StoredVector): String = unserve+(stored match {
    case StoredVector.Piece => "cleared AS(UPDATE ch_chunks ch SET embedding=NULL FROM free f WHERE ch.id=f.id AND ch.embedding IS NOT NULL)"
    case text: StoredVector.Text => s"cleared AS(DELETE FROM ${text.pieces} r USING free f WHERE r.chunk=f.id)"
  })
  /** Segment rows of the latest version of a lineage (parameters: lineage, kind, major, ordinal) whose ranges end after
    * (major, ordinal): open (`until` NULL) and switched (`since` set). Read through ch_lineage_segments_open, so the switch
    * examines the rows its own ranges (which extend to the end) overlap, never the lineage's history (closed rows, the
    * runs before its rewrite region). */
  private val openSegments = "lineage=? AND kind=? AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(?,?)"
  /** The latest version's piece rows of a lineage that may overlap [from, until) (parameters: `pieceRangeArgs`): those
    * ending in (from, until] and the first one ending after `until` (it may start at or after it: filter `lo<until`), two
    * bounded range scans of ch_lineage_segments_open. A read of one window of an open passage examines the rows inside
    * it, not every row after it (the runs an open passage whose metadata stayed accumulates, one per version). Statements
    * read it as a materialized CTE: the scans run once, whatever join order the planner chooses for the chunks. */
  private val pieceRanges = """(SELECT origin,lo,hi FROM ch_lineage_segments WHERE lineage=? AND kind=? AND since IS NOT NULL AND until IS NULL
    AND (hi_major,hi)>(0,?) AND (hi_major,hi)<=(0,?) UNION ALL (SELECT origin,lo,hi FROM ch_lineage_segments WHERE lineage=? AND kind=?
    AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,?) ORDER BY hi_major,hi LIMIT 1))"""
  private def pieceRangeArgs(lineage: UUID,from: Long,until: Long): List[Sql.Param] =
    List(lineage,GenerationRows.Kind.Piece.sql,from,until,lineage,GenerationRows.Kind.Piece.sql,until)
  /** The lineage of `generation`, which must be its latest version (an incremental publication's parent: one job per source,
    * and the switch requires it to be published). */
  private def latest(c: Connection,generation: UUID): UUID =
    Sql.one(c,"SELECT g.lineage FROM ch_generations g WHERE g.id=? AND g.lineage_version=(SELECT max(v.lineage_version) FROM ch_generations v WHERE v.lineage=g.lineage)",generation)(_.getObject(1,classOf[UUID]))
      .getOrElse(throw DomainError("stale-claim","the parent is no longer its lineage's latest version"))
  def requirePolicy(c: Connection,profile: String,expected: IndexPolicy): Unit = {
    IndexProfiles.registered(c,profile)
    Check(Sql.one(c,"SELECT policy FROM ch_index_profiles WHERE profile=?",profile)(_.getString(1)).contains(expected.toString),"invalid","publication payload does not match profile policy")
  }
  def info(passage: ProblemPassages.Passage): PassageInfo = {
    def point(value: ProblemPassages.SourcePoint): PassagePoint = PassagePoint(value.messageId,value.messagePosition,value.byteOffset)
    PassageInfo(passage.id,passage.ordinal,passage.summary,passage.tags,point(passage.start),point(passage.end),passage.sourceBytes,passage.spanCount,passage.pieceCount)
  }
  private def batch(c: Connection,sql: String,rows: Iterable[Seq[Sql.Param]]): Unit = if(rows.nonEmpty) Using.resource(c.prepareStatement(sql)) { p =>
    rows.foreach { row => Sql.bind(p,row); p.addBatch() }
    p.executeBatch(); ()
  }

  private def resumeJson(staged: StagedGeneration): String =
    io.circe.Json.obj(("step"->io.circe.Json.fromInt(staged.step))::staged.counts.toList.flatMap(value => List("steps"->io.circe.Json.fromInt(value.steps),"passages"->io.circe.Json.fromInt(value.passages),"pieces"->io.circe.Json.fromInt(value.pieces)))++
      Option.when(staged.invalid)("invalid"->io.circe.Json.True)++Option.when(staged.lineageTags)("lineageTags"->io.circe.Json.True)++
      staged.parent.map(value => "parent"->io.circe.Json.fromString(value.toString))++staged.horizon.map(value => "horizon"->io.circe.Json.fromInt(value))*).noSpaces
  /** The staged generation of the job's run, locked against the sweep for the caller's transaction. */
  def staged(c: Connection,jobId: UUID,runId: UUID): Option[StagedGeneration] =
    Sql.one(c,"SELECT generation,phase,resume FROM ch_staged_generations WHERE job_id=? AND run_id=? AND run_id<>generation FOR NO KEY UPDATE",jobId,runId) { r =>
      val resume=Sql.json(r,"resume").hcursor
      def field(name: String): Option[Int] = resume.get[Int](name).toOption
      val counts=for { steps <- field("steps"); passages <- field("passages"); pieces <- field("pieces") } yield ProblemRows.Counts(steps,passages,pieces)
      StagedGeneration(r.getObject(1,classOf[UUID]),StagedPhase.valueOf(r.getString(2)),field("step").getOrElse(throw DomainError("internal","invalid staged generation resume point")),counts,
        resume.get[Boolean]("invalid").getOrElse(false),resume.get[Boolean]("lineageTags").getOrElse(false),resume.get[String]("parent").toOption.map(UUID.fromString),resume.get[Int]("horizon").toOption)
    }
  /** P0: a new staged generation of the claim's run, no row written yet. It is a root (spec §5.6.2): the first version
    * of its own lineage, whose segments hold all its own rows, invisible (`since` NULL) until its switch. */
  def stage(c: Connection,claim: Claim,horizon: Int,annotator: Option[(String,String,String)] = None): StagedGeneration = {
    val generation=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,annotator_model,annotator_revision,annotator_policy) VALUES(?,?,?,?,?,0,?,?,?,?,?)",
      generation,claim.sessionId,claim.revision,claim.profile,PassageFormat.ContextAwareProblems.toString,claim.runId,generation,
      annotator.map(_._1).orNull,annotator.map(_._2).orNull,annotator.map(_._3).orNull)
    batch(c,"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by) VALUES(?,?,?,NULL,NULL,0,0,?,?,?)",
      GenerationRows.Kind.values.toList.map(kind => List(generation,generation,kind.sql,GenerationRows.openMajor,GenerationRows.openEnd,generation)))
    val staged=StagedGeneration(generation,StagedPhase.Passages,0,None,lineageTags=true,horizon=Some(horizon))
    Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages',?::jsonb)",generation,claim.jobId,claim.runId,resumeJson(staged))
    staged
  }
  /** P0 of an incremental publication (spec §5.6.2): the next version of the parent's lineage, labeled as a lineage
    * generation, without a version until its switch; its segment rows are written by its switch. */
  def stageIncremental(c: Connection,claim: Claim,parent: PublicationParent,horizon: Int,annotator: Option[(String,String,String)] = None): StagedGeneration = {
    val generation=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,annotator_model,annotator_revision,annotator_policy) VALUES(?,?,?,?,?,0,?,?,?,?,?)",
      generation,claim.sessionId,claim.revision,claim.profile,GenerationRows.lineageFormat,claim.runId,parent.lineage,
      annotator.map(_._1).orNull,annotator.map(_._2).orNull,annotator.map(_._3).orNull)
    val staged=StagedGeneration(generation,StagedPhase.Passages,0,None,parent=Some(parent.generation),horizon=Some(horizon))
    Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages',?::jsonb)",generation,claim.jobId,claim.runId,resumeJson(staged))
    staged
  }
  /** Records where the run continues; false when the run no longer owns the staged generation (abandoned or gone). */
  def resume(c: Connection,claim: Claim,staged: StagedGeneration): Boolean =
    Sql.exec(c,"UPDATE ch_staged_generations SET phase=?,resume=?::jsonb WHERE generation=? AND job_id=? AND run_id=?",staged.phase.toString,resumeJson(staged),staged.generation,claim.jobId,claim.runId)==1
  /** The run's staged chunks are written again from step 0 (phase W discarded embedding parts they may come from). */
  def invalidatePieces(c: Connection,claim: Claim): Unit = {
    Sql.exec(c,"""UPDATE ch_staged_generations SET resume=jsonb_set(resume,'{step}','0'::jsonb)||'{"invalid":true}'::jsonb WHERE job_id=? AND run_id=? AND run_id<>generation AND phase='Pieces'""",claim.jobId,claim.runId); ()
  }
  /** A lineage generation's lineage row, written with its last passage batch: its parent (None for a root), piece count and
    * the cut its lineage's next version continues from (None: it is never a parent). A generation staged by a release
    * before 028 (no lineage) has none. */
  def writeLineage(c: Connection,generation: UUID,parent: Option[UUID],cut: Option[ProblemRows.Cut],pieces: Int): Unit = {
    // NULLIF: an absent parent or cut is stored as NULL.
    Sql.exec(c,"""INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) SELECT ?,NULLIF(?,'')::uuid,NULLIF(?,-1),NULLIF(?,'')::jsonb,? WHERE EXISTS(SELECT 1 FROM ch_generations WHERE id=? AND lineage IS NOT NULL)
      ON CONFLICT(generation) DO UPDATE SET parent=excluded.parent,last_window=excluded.last_window,cut=excluded.cut,pieces=excluded.pieces""",
      generation,parent.fold("")(_.toString),cut.fold(-1)(_.window),cut.fold("")(value => ProblemRows.Cut.json(value).noSpaces),pieces.toLong,generation); ()
  }
  /** A root's switch (spec §5.6.2): version 0 of its lineage, its segments valid from it; the lineage of the generation it
    * replaces is retired afterwards (`retireLineage`). At most four segment rows change. A generation staged by a release
    * before 028 has no lineage: it is published as it was staged, holding its own rows. A root that such a release wrote
    * batches of (`lineageTags` false: its tag counts miss those batches' chunks) is published without a lineage too: its
    * segment and lineage rows go, its tag rows are retired afterwards; it is never a parent. */
  def switchRoot(c: Connection,generation: UUID,previous: Option[UUID],lineageTags: Boolean): Unit = {
    if(lineageTags) {
      Sql.exec(c,"UPDATE ch_generations SET lineage_version=0 WHERE id=? AND lineage=id AND lineage_version IS NULL",generation)
      Sql.exec(c,"UPDATE ch_lineage_segments SET since=0 WHERE lineage=? AND staged_by=? AND since IS NULL",generation,generation)
    } else if(Sql.exec(c,"UPDATE ch_generations SET lineage=NULL WHERE id=? AND lineage=id",generation)==1) {
      Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=? AND origin=?",generation,generation)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",generation)
      Sql.exec(c,"INSERT INTO ch_lineage_retirements(lineage) VALUES(?) ON CONFLICT DO NOTHING",generation)
    }
    previous.foreach(id => Sql.exec(c,"INSERT INTO ch_lineage_retirements(lineage) SELECT lineage FROM ch_generations WHERE id=? AND lineage IS NOT NULL AND lineage<>? ON CONFLICT DO NOTHING",id,generation))
  }
  /** The switch of an incremental publication (spec §5.6.2 step 3, "Membership of a partly unchanged R"): version v+1 of
    * the parent's lineage (the parent is version v). Per kind its own ranges replace what version v held there: B's
    * passage row and the passages after it, B's last span and the spans after it, the Context spans from the cut, and its
    * pieces (the runs of rewritten windows before the cut and every piece from the cut's window on). Each segment row valid
    * at v that overlaps them is closed (until = v+1) and its parts outside them are inserted again with their origin,
    * valid from v+1 (so a window whose metadata stayed keeps its rows and ids); its own rows are valid from v+1. The
    * parent's pieces it supersedes are queued for search-row retirement; its staged tag changes are applied to the
    * lineage's counts (a count that reaches 0 goes). Returns the segment rows closed and inserted. */
  def switchIncremental(c: Connection,session: UUID,generation: UUID,parent: PublicationParent): (Int,Int) = {
    import scala.math.Ordering.Implicits.*
    import PublicationRules.Point
    val cut=parent.cut; val version=parent.version; val next=version+1
    Check(latest(c,parent.generation)==parent.lineage,"internal","an incremental publication's parent is not of its lineage")
    Check(Sql.exec(c,"UPDATE ch_generations SET lineage_version=? WHERE id=? AND lineage=? AND lineage_version IS NULL",next,generation,parent.lineage)==1,"internal","an incremental publication is not a staged version of its parent's lineage")
    // The windows before the cut whose pieces of the open passage it wrote again, each whole (Replay.pieces): a probe of
    // each window's first one, not a read of every rewritten piece (under the default horizon, all of the passage's).
    val windows=PublicationRules.rewriteWindows(cut)
    val written=if(windows.isEmpty) Set.empty[Long] else Sql.rows(c,"SELECT o FROM unnest(?::int[]) o WHERE EXISTS(SELECT 1 FROM ch_chunks WHERE generation=? AND ordinal=o)",
      windows.map(_._1).mkString("{",",","}"),generation)(_.getLong(1)).toSet
    val rewritten=windows.filter((lo,_) => written(lo)).toList
    val own=PublicationRules.ownRanges(cut,rewritten)
    val parentPieces=Sql.one(c,"SELECT pieces FROM ch_generation_lineage WHERE generation=?",parent.generation)(_.getLong(1)).getOrElse(throw DomainError("internal","the parent has no lineage row"))
    var closed=0; var inserted=0
    def insert(kind: GenerationRows.Kind,origin: UUID,lo: Point,hi: Point,stagedBy: Option[UUID]): Unit = {
      Sql.exec(c,"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by) VALUES(?,?,?,?,NULL,?,?,?,?,NULLIF(?,'')::uuid)",
        parent.lineage,origin,kind.sql,next,lo._1,lo._2,hi._1,hi._2,stagedBy.fold("")(_.toString))
      inserted+=1
    }
    own.foreach { (kind,ranges) =>
      val start=ranges.head._1
      val query=tailSegments(parent.lineage,kind,start)
      val valid=Sql.rows(c,query.sql,query.args*) { r =>
        (r.getString(1),r.getObject(2,classOf[UUID]),(r.getInt(3),r.getLong(4)): Point,(r.getInt(5),r.getLong(6)): Point,Option(r.getObject(7,classOf[UUID])))
      }
      valid.foreach { (ctid,origin,lo,hi,stagedBy) =>
        val overlapping=ranges.filter((from,until) => from<hi && lo<until)
        if(overlapping.nonEmpty) {
          Sql.exec(c,"UPDATE ch_lineage_segments SET until=? WHERE ctid=?::tid",next,ctid); closed+=1
          // The parts of the row outside this version's own ranges stay members.
          val (kept,last)=overlapping.foldLeft((List.empty[(Point,Point)],lo)) { case ((parts,from),(ownFrom,ownUntil)) =>
            (if(from<ownFrom) (from,ownFrom)::parts else parts,if(ownUntil>from) ownUntil else from)
          }
          ((if(last<hi) (last,hi)::kept else kept).reverse).foreach((from,until) => insert(kind,origin,from,until,stagedBy))
          if(kind==GenerationRows.Kind.Piece) overlapping.foreach { (ownFrom,ownUntil) =>
            val superseded=(math.max(lo._2,ownFrom._2),math.min(math.min(hi._2,ownUntil._2),parentPieces))
            if(superseded._1<superseded._2) Sql.exec(c,"INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) VALUES(?,?,?,?)",session,origin,Math.toIntExact(superseded._1),Math.toIntExact(superseded._2))
          }
        }
      }
      ranges.foreach((from,until) => insert(kind,generation,from,until,Some(generation)))
    }
    Sql.exec(c,"""MERGE INTO ch_lineage_tags t USING (SELECT tag,delta FROM ch_lineage_tag_deltas WHERE generation=?) d ON t.lineage=? AND t.tag=d.tag
      WHEN MATCHED AND t.pieces+d.delta=0 THEN DELETE WHEN MATCHED THEN UPDATE SET pieces=t.pieces+d.delta WHEN NOT MATCHED THEN INSERT(lineage,tag,pieces) VALUES(?,d.tag,d.delta)""",
      generation,parent.lineage,parent.lineage)
    Sql.exec(c,"DELETE FROM ch_lineage_tag_deltas WHERE generation=?",generation)
    (closed,inserted)
  }
  /** Marks a staged generation abandoned: no run resumes it, and its rows go in bounded statements. A staged generation
    * whose job has none of its run's chances left (`job` absent): its job ended, was retried as another run or is gone. */
  def abandon(c: Connection,generation: UUID): Unit = { Sql.exec(c,"UPDATE ch_staged_generations SET run_id=generation WHERE generation=?",generation); () }
  /** Staged generations whose job no longer runs or will run them: not Queued or Running with their run. */
  def stale(c: Connection): List[UUID] =
    Sql.rows(c,"SELECT st.generation FROM ch_staged_generations st JOIN ch_jobs j ON j.id=st.job_id WHERE st.run_id<>st.generation AND (j.state NOT IN('Queued','Running') OR j.run_id<>st.run_id) ORDER BY st.generation")(_.getObject(1,classOf[UUID]))
  /** Under the job row's share lock, so a retry that makes the run live again waits and then finds it abandoned. */
  def abandonIfStale(c: Connection,generation: UUID): Boolean =
    Sql.one(c,"SELECT j.state NOT IN('Queued','Running') OR j.run_id<>st.run_id FROM ch_staged_generations st JOIN ch_jobs j ON j.id=st.job_id WHERE st.generation=? AND st.run_id<>st.generation FOR SHARE OF j",generation)(_.getBoolean(1)).contains(true) && { abandon(c,generation); true }
  /** The job's staged generations of other runs, marked abandoned, with those marked before: a retry of a job that is
    * not Complete keeps its run, whose chunk ids a staged generation of it holds until it is deleted. */
  def abandonOtherRuns(c: Connection,claim: Claim): List[UUID] = {
    Sql.exec(c,"UPDATE ch_staged_generations SET run_id=generation WHERE job_id=? AND run_id<>? AND run_id<>generation",claim.jobId,claim.runId)
    Sql.rows(c,"SELECT generation FROM ch_staged_generations WHERE job_id=? AND run_id=generation ORDER BY generation",claim.jobId)(_.getObject(1,classOf[UUID]))
  }
  def abandoned(c: Connection): List[UUID] = Sql.rows(c,"SELECT generation FROM ch_staged_generations WHERE run_id=generation ORDER BY generation")(_.getObject(1,classOf[UUID]))
  /** One bounded statement deleting an abandoned staged generation's rows (chunks take their search rows and pieces with
    * them, passages their spans), the generation itself last; false once nothing is left. */
  def deleteAbandonedStep(c: Connection,generation: UUID): Boolean = {
    val abandoned=Sql.one(c,"SELECT 1 FROM ch_staged_generations WHERE generation=? AND run_id=generation FOR UPDATE",generation)(_ => true).contains(true)
    abandoned && {
      val first=Sql.one(c,"SELECT min(ordinal) FROM ch_chunks WHERE generation=?",generation)(r => Option(r.getObject(1)).map(_ => r.getInt(1))).flatten
      def bounded(table: String,column: String): Int =
        Sql.exec(c,s"DELETE FROM $table WHERE ctid=ANY(ARRAY(SELECT ctid FROM $table WHERE $column=? LIMIT $rowsPerStatement))",generation)
      first match {
        case Some(from) => Sql.exec(c,"DELETE FROM ch_chunks WHERE generation=? AND ordinal>=? AND ordinal<?",generation,from,from+rowsPerStatement); true
        case None =>
          // A staged root's lineage tags are its own (lineage = generation); its segments and lineage row go with it.
          List("ch_problem_spans"->"generation","ch_problem_passages"->"generation","ch_context_spans"->"generation","ch_generation_tags"->"generation",
            "ch_lineage_tags"->"lineage","ch_lineage_tag_deltas"->"generation").exists((table,column) => bounded(table,column)>0) ||
            { Sql.exec(c,"DELETE FROM ch_generations WHERE id=?",generation); false }
      }
    }
  }

  /** An abandoned staged generation deleted, a bounded statement per transaction. */
  def deleteAbandoned(db: Database,generation: UUID): Unit = while(db.transaction(deleteAbandonedStep(_,generation))) {}
  /** A retired generation's search rows deleted with the vectors of their chunks, or its derived rows, a bounded statement
    * per transaction. The call ends when the retirement is done, or when a unit passed a chunk over: the retirement's row
    * then stays, and the next call (the worker's next retirement of the source, the next maintenance pass) starts from
    * the generation's first chunk again, reading the chunks that are done and locking none of them. Returns what the
    * unit that ended the call kept for a staged or a published generation (`Kept`): None unless the retirement names
    * what it must not, which the caller is to report. */
  def retire(db: Database,generation: UUID): Option[Kept] = {
    var step=Step(Option(Retirement.start),None)
    while(step.next.nonEmpty) step=db.transaction(retireStep(_,generation,step.next.get))
    step.kept
  }
  /** Where a retirement continues: after chunk id `after`, valid for the kind of retirement (`payload`) it was taken in. */
  final case class Retirement(after: UUID,payload: Boolean)
  object Retirement { val start: Retirement = Retirement(new UUID(0L,0L),false) }
  /** What a unit of a retirement of search rows kept (vector-retention spec E2.R18): `chunks` of the unit are of a staged
    * generation or held by a source's published generation (`unserve`); the number is of that one unit. The unit
    * changed nothing of them, their retirement stays queued, and no later call gets past them. `origin` and `pieces`
    * are the retirement's key as it stays: a generation's (no `pieces`), or the range [lo, hi) of an origin's pieces.
    * No writer of the server queues such a retirement, so each one is a fault of whatever queued it, which the pass
    * that ran the unit makes visible (`warn`). */
  final case class Kept(origin: UUID,pieces: Option[(Int,Int)],chunks: Long)
  /** The one line with which the pass that ran a unit says, for the retirement, that it is left queued: its key and
    * the number of the chunks kept, ids and counts only; `job` is the claim's job, of the worker's retirement. */
  def warn(logger: logstage.IzLogger,kept: Kept,job: Option[UUID]): Unit = {
    val chunks=kept.chunks
    (kept.pieces,job) match {
      case (None,None) =>
        val generation=kept.origin
        logger.warn(s"search row retirement left queued: it names chunks that a staged or a published generation holds generation=$generation chunks=$chunks")
      case (None,Some(jobId)) =>
        val generation=kept.origin
        logger.warn(s"search row retirement left queued: it names chunks that a staged or a published generation holds generation=$generation chunks=$chunks jobId=$jobId")
      case (Some((pieceLo,pieceHi)),None) =>
        val origin=kept.origin
        logger.warn(s"search row retirement left queued: it names chunks that a staged or a published generation holds origin=$origin pieceLo=$pieceLo pieceHi=$pieceHi chunks=$chunks")
      case (Some((pieceLo,pieceHi)),Some(jobId)) =>
        val origin=kept.origin
        logger.warn(s"search row retirement left queued: it names chunks that a staged or a published generation holds origin=$origin pieceLo=$pieceLo pieceHi=$pieceHi chunks=$chunks jobId=$jobId")
    }
  }
  /** What a unit of a retirement returns: `next`, where the call continues (None: the call ends, because the retirement
    * is done or the unit passed a chunk over); `kept`, set when chunks that the unit passed over are kept. */
  final case class Step[+A](next: Option[A],kept: Option[Kept])

  /** P1 rows of a batch, in the order their references need. */
  def writePassages(c: Connection,generation: UUID,rows: Seq[ProblemRows.Passages]): Unit = {
    def passage(value: ProblemPassages.Passage): Seq[Sql.Param] =
      List(generation,value.id,value.ordinal,value.initialSummary,Wire.encode(PassageInfo.codecJson,info(value)).noSpaces,value.spanCount)
    batch(c,"INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count) VALUES(?,?,?,?,?::jsonb,?) ON CONFLICT DO NOTHING",rows.flatMap(_.opened).map(passage))
    batch(c,"INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count) VALUES(?,?,?,?,?::jsonb,?) ON CONFLICT(generation,id) DO UPDATE SET value=excluded.value,span_count=excluded.span_count",rows.flatMap(_.closed).map(passage))
    batch(c,"INSERT INTO ch_generation_tags(generation,tag) VALUES(?,?) ON CONFLICT DO NOTHING",rows.flatMap(_.closed).flatMap(_.tags).distinct.map(tag => List(generation,tag)))
    batch(c,"INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte) VALUES(?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",
      rows.flatMap(_.spans).map(span => List(generation,span.passageId,span.ordinal,span.span.messageId,span.span.messagePosition,span.span.start,span.span.end)))
    batch(c,"INSERT INTO ch_context_spans VALUES(?,?,?,?,?,?) ON CONFLICT DO NOTHING",rows.flatMap(_.context).map((ordinal,span) => List(generation,ordinal,span.messageId,span.messagePosition,span.start,span.end)))
  }
  /** The owner's lock of a space of the form `text`, taken in share mode for the caller's transaction
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R29): a publication's batch holds it from
    * before it reads or writes a vector row or a reference of the space to its end, and the unit that erases an
    * owner's unreferenced vectors takes it exclusively. So no vector row of the owner is deleted while a batch lasts,
    * and a key that the batch found or inserted stays. The transaction must be READ COMMITTED, so that a statement
    * after the lock sees what was committed before the lock was granted: a connection of another level is refused,
    * `internal`, before the lock is asked for. */
  private def shareOwnerLock(c: Connection,text: StoredVector.Text,owner: String): Unit = {
    Check(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"internal","a batch of a space of the form text is written in a read-committed transaction")
    Sql.exec(c,"SELECT pg_advisory_xact_lock_shared(hashtextextended(?,0))",text.lock(owner)); ()
  }
  /** The vector rows and the references of a batch's pieces in a space of the form `text`, after the batch's chunks
    * (SV.R6's statements 3 to 5, SV.R8), under the owner's lock ([[shareOwnerLock]]).
    *
    * A piece written again takes the reference of the parent's chunk that it is written from: its owner and its key,
    * whatever the piece's own text hashes to. Where the parent's chunks have fewer references than the batch has
    * such pieces, a parent's piece has lost its own reference, and the batch fails as a whole ([[unserved]]): that
    * another piece, or a row not yet erased, keeps the same key present does not stand for it. The count is of the
    * parents' references and not of the rows inserted, so a batch written again counts the same.
    *
    * For the pieces with a newly accepted vector: one statement inserts a vector row for each distinct key of theirs
    * that the owner has none for, with the vector of the batch's first piece of that text, the keys in ascending
    * order; then their references. So the first vector committed for an owner's text is that text's vector for that
    * owner, and a later piece of it refers to that row whatever its own request returned. A batch that inserts a key
    * which another batch of the same owner has inserted and not committed waits there for that batch's end, holding
    * only smaller keys of its own, so no chain of such waits returns to its start; it then inserts nothing for the
    * key. Batches of two owners have no key in common. Every statement is written to be run again.
    *
    * A vector is stored as the space converts one ([[StoredVector.Text.unit]]: its unit vector, by the conversion
    * of a query's vector; SV.R4 as the specification's section 17 amends it, A14): the statement is given the text
    * of that value, and casts it to the stored type. */
  private def writeReferences(c: Connection,claim: Claim,text: StoredVector.Text,pieces: Seq[ProblemRows.Piece],parent: Option[PublicationParent]): Unit = {
    def array(values: Iterable[String]): String = values.mkString("{",",","}")
    val rewritten=pieces.collect { case ProblemRows.Piece(_,_,chunk,ProblemRows.Embedded.Rewritten(from,_),_) => chunk.id -> from }
    if(rewritten.nonEmpty) {
      val referred=Sql.one(c,s"""WITH written AS(SELECT * FROM unnest(?::uuid[],?::uuid[]) AS w(chunk,parent)),
        found AS(SELECT w.chunk,r.owner,r.text_key FROM written w JOIN ${text.pieces} r ON r.chunk=w.parent),
        inserted AS(INSERT INTO ${text.pieces}(chunk,owner,text_key) SELECT chunk,owner,text_key FROM found ON CONFLICT(chunk) DO NOTHING)
        SELECT count(*) FROM found""",array(rewritten.map(_._1.toString)),array(rewritten.map(_._2.toString)))(_.getInt(1)).get
      if(referred<rewritten.size) unserved(c,parent.getOrElse(throw DomainError("internal","a root publication writes no piece again")).generation,claim.sessionId,"reference")
    }
    val accepted=pieces.collect { case ProblemRows.Piece(_,_,chunk,ProblemRows.Embedded.Accepted(vector),_) => (chunk.id,StoredVector.key(chunk.text),vector) }
    if(accepted.nonEmpty) {
      val first=accepted.groupBy(_._2).toList.map((key,of) => key -> of.head._3).sortBy(_._1)
      Sql.exec(c,s"""INSERT INTO ${text.vectors}(owner,text_key,embedding) SELECT ?,decode(k.key,'hex'),k.embedding::${text.parameter}
        FROM unnest(?::text[],?::text[]) AS k(key,embedding) ORDER BY decode(k.key,'hex') ON CONFLICT(owner,text_key) DO NOTHING""",
        claim.owner,array(first.map(_._1)),array(first.map((_,vector) => text.unit(vector).mkString("\"[",",","]\""))))
      Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) SELECT p.chunk,?,decode(p.key,'hex') FROM unnest(?::uuid[],?::text[]) AS p(chunk,key) ON CONFLICT(chunk) DO NOTHING",
        claim.owner,array(accepted.map(_._1.toString)),array(accepted.map(_._2)))
    }
  }
  /** P2 rows: chunks as the in-memory publication stored them (its JSON and vector text; the old `document` column
    * gets no value, which no search reads: word-search specification R24) and their pieces, the
    * generation tags of a root (the distinct tags of its chunks, as the in-memory publication stored them), and the tag
    * counts of the chunks this batch inserts (a resumed step writes rows again that an earlier batch committed with their
    * counts): a root's lineage tag counts (pieces per tag), an incremental publication's staged changes of its lineage's
    * counts (spec §5.6.2: + the tags of its pieces, - those of the parent's pieces they replace). A generation staged by a
    * release before 028 (no lineage) has no counts.
    *
    * `stored` is the form of the space of the claim's profile, read in this transaction, and decides where a piece's
    * vector goes (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R5, SV.R6, SV.R22). Of the form
    * `piece`: into the chunk's row, by the statement of the release before the form `text`; every piece carries one.
    * Of the form `text`: the batch first takes its owner's lock in share mode ([[shareOwnerLock]]); its chunks have
    * no vector in their rows; and after them come the vector rows that the owner's texts lack and each piece's
    * reference ([[writeReferences]]). The owner is the claim's, which is the owner of the claim's session. */
  def writePieces(c: Connection,claim: Claim,generation: UUID,pieces: Seq[ProblemRows.Piece],parent: Option[PublicationParent],stored: StoredVector): Unit = if(pieces.nonEmpty) {
    stored match {
      case text: StoredVector.Text => shareOwnerLock(c,text,claim.owner)
      case StoredVector.Piece => ()
    }
    val ordinals=pieces.map(_.ordinal)
    val present=Sql.rows(c,"SELECT id FROM ch_chunks WHERE generation=? AND ordinal>=? AND ordinal<=?",generation,ordinals.min,ordinals.max)(_.getObject(1,classOf[UUID])).toSet
    stored match {
      case StoredVector.Piece =>
        batch(c,"INSERT INTO ch_chunks(id,generation,value,embedding,ordinal) VALUES(?,?,?::jsonb,?::vector,?) ON CONFLICT DO NOTHING",pieces.map { piece =>
          val chunk=piece.chunk
          List(chunk.id,generation,Wire.encode(Chunk.codecJson,chunk).noSpaces,piece.vector.getOrElse(throw DomainError("internal","a piece of a space of the form piece without its vector")).mkString("[",",","]"),piece.ordinal)
        })
      case _: StoredVector.Text =>
        batch(c,"INSERT INTO ch_chunks(id,generation,value,embedding,ordinal) VALUES(?,?,?::jsonb,NULL,?) ON CONFLICT DO NOTHING",pieces.map { piece =>
          val chunk=piece.chunk
          List(chunk.id,generation,Wire.encode(Chunk.codecJson,chunk).noSpaces,piece.ordinal)
        })
    }
    batch(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?) ON CONFLICT DO NOTHING",pieces.map(piece => List(generation,piece.chunk.id,piece.passageOrdinal,piece.ordinal)))
    stored match {
      case text: StoredVector.Text => writeReferences(c,claim,text,pieces,parent)
      case StoredVector.Piece => ()
    }
    val inserted=pieces.filterNot(piece => present(piece.chunk.id))
    def counts(tags: Seq[List[String]]): Map[String,Long] = tags.flatMap(_.distinct).groupMapReduce(identity)(_ => 1L)(_+_)
    parent match {
      case None =>
        batch(c,"INSERT INTO ch_generation_tags(generation,tag) VALUES(?,?) ON CONFLICT DO NOTHING",pieces.flatMap(_.chunk.tags).distinct.map(tag => List(generation,tag)))
        batch(c,"INSERT INTO ch_lineage_tags(lineage,tag,pieces) SELECT ?,?,? WHERE EXISTS(SELECT 1 FROM ch_generations WHERE id=? AND lineage=id) ON CONFLICT(lineage,tag) DO UPDATE SET pieces=ch_lineage_tags.pieces+excluded.pieces",
          counts(inserted.map(_.chunk.tags)).toList.sortBy(_._1).map((tag,count) => List(generation,tag,count,generation)))
      case Some(value) if inserted.nonEmpty =>
        val replacing=inserted.map(_.ordinal).toSet
        val (from,until)=(replacing.min.toLong,replacing.max.toLong+1)
        val query=replacedQuery(latest(c,value.generation),from,until)
        val replaced=Sql.rows(c,query.sql,query.args*)(r => (r.getInt(1),Wire.parse(r.getString(2)).as[List[String]].getOrElse(throw DomainError("internal","invalid stored chunk tags"))))
          .collect { case (ordinal,tags) if replacing(ordinal) => tags }
        val delta=(counts(inserted.map(_.chunk.tags)).toList++counts(replaced).toList.map((tag,count) => (tag,-count))).groupMapReduce(_._1)(_._2)(_+_).filter(_._2!=0L)
        batch(c,"INSERT INTO ch_lineage_tag_deltas(generation,tag,delta) VALUES(?,?,?) ON CONFLICT(generation,tag) DO UPDATE SET delta=ch_lineage_tag_deltas.delta+excluded.delta",
          delta.toList.sortBy(_._1).map((tag,count) => List(generation,tag,count)))
      case Some(_) => ()
    }
  }
  /** The parent's pieces (its member chunks) with ordinals in [from, until), in ordinal order, with their passage ordinals
    * and source positions (an epoch revision's message positions), each as a piece that an append writes again from
    * that chunk (ProblemRows.Embedded.Rewritten). `stored` is the form of the parent's space, the space of the
    * claim's profile. Of the form `piece` a piece comes with its chunk's vector, and one without a vector
    * (`unserved`) ends the read. Of the form `text` no vector is read: the piece written again takes its parent's
    * chunk's reference when it is written, and a missing one fails that batch ([[writeReferences]]). */
  def members(c: Connection,parent: UUID,session: UUID,revision: Int,from: Long,until: Long,stored: StoredVector): Vector[ProblemRows.Piece] = {
    val query=membersQuery(latest(c,parent),session,revision,from,until,stored)
    Sql.rows(c,query.sql,query.args*) { r =>
      val chunk=Wire.decode(Chunk.codecJson,Sql.json(r,"value"))
      val vector=stored match {
        case StoredVector.Piece => Some(Option(r.getString(3)).getOrElse(unserved(c,parent,session,"vector")).stripPrefix("[").stripSuffix("]").split(',').toVector.map(_.toDouble))
        case _: StoredVector.Text => None
      }
      val span=chunk.spans match { case List(value) => value; case _ => throw DomainError("internal","a stored piece without its one source span") }
      ProblemRows.Piece(r.getInt(4),r.getInt(1),chunk,ProblemRows.Embedded.Rewritten(chunk.id,vector),ProblemPassages.SourceSpan(span.messageId,r.getInt(5),span.start,span.end))
    }.toVector
  }
  /** A piece that `members` selected has no vector (migration 039), or, in a space of the form `text`, a parent's
    * piece that a batch writes again has no reference (`lost` names which): a retirement took it with the piece's
    * search row, so search no longer serves the piece. The source's published generation, read in the caller's
    * transaction, tells which of two states that is. It is no longer the parent: the parent was replaced, and the
    * attempt ends `stale-claim`, as when the parent is no longer its lineage's latest version (`latest`); the job's
    * next attempt chooses its parent again. It is still the parent: a piece that search serves has lost its vector or
    * its reference, which no statement of this release does, an internal fault. */
  private def unserved(c: Connection,parent: UUID,session: UUID,lost: String): Nothing = {
    val published=Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(r => Option(r.getObject(1,classOf[UUID]))).flatten
    throw (if(published.contains(parent)) DomainError("internal",s"a published piece has no $lost") else DomainError("stale-claim","the parent is no longer its source's published generation"))
  }
  /** The summary and tags of the parent's pieces (its member chunks) at `ordinals`, in their order. */
  def carried(c: Connection,parent: UUID,ordinals: Vector[Long]): Vector[ProblemRows.Final] = if(ordinals.isEmpty) Vector.empty else {
    val query=carriedQuery(latest(c,parent),ordinals)
    val found=Sql.rows(c,query.sql,query.args*) { r =>
      val chunk=Wire.decode(Chunk.codecJson,Sql.json(r,"value")); r.getLong(1) -> ProblemRows.Final(chunk.summary,chunk.tags)
    }.toMap
    ordinals.map(ordinal => found.getOrElse(ordinal,throw DomainError("internal","the parent's piece is not its member")))
  }
  /** `carried`'s statement: per ordinal the latest version's piece row of `lineage` holding it (the first ending after it),
    * a point lookup each, in a materialized CTE: one lookup per ordinal, whatever join order the planner chooses for the
    * chunks (joined first, other generations' chunks at the same ordinals would repeat it). */
  private[chronicle] def carriedQuery(lineage: UUID,ordinals: Vector[Long]): ReadSources.Query =
    ReadSources.Query("""WITH m AS MATERIALIZED (SELECT o,s.origin FROM unnest(?::bigint[]) o CROSS JOIN LATERAL (SELECT origin,lo FROM ch_lineage_segments
      WHERE lineage=? AND kind=? AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,o) ORDER BY hi_major,hi LIMIT 1) s WHERE s.lo<=o)
      SELECT m.o,ch.value FROM m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal=m.o""",List(ordinals.mkString("{",",","}"),lineage,GenerationRows.Kind.Piece.sql))
  /** The statement of `writePieces`' replaced tags: the tags of the latest version's pieces of `lineage` in [from, until). */
  private[chronicle] def replacedQuery(lineage: UUID,from: Long,until: Long): ReadSources.Query =
    ReadSources.Query(s"""WITH m AS MATERIALIZED $pieceRanges SELECT ch.ordinal,ch.value->'tags' FROM m JOIN ch_chunks ch ON ch.generation=m.origin
      AND ch.ordinal>=greatest(m.lo,?) AND ch.ordinal<least(m.hi,?) WHERE m.lo<?""",pieceRangeArgs(lineage,from,until)++List(from,until,until))
  /** `members`' statement: the latest version of `lineage`. Of the form `piece` it reads each chunk's vector, by the
    * text of the release before the form `text`; of the form `text` it reads none. */
  private[chronicle] def membersQuery(lineage: UUID,session: UUID,revision: Int,from: Long,until: Long,stored: StoredVector): ReadSources.Query = {
    val vector=stored match { case StoredVector.Piece => "ch.embedding::text"; case _: StoredVector.Text => "NULL::text" }
    ReadSources.Query(s"""WITH m AS MATERIALIZED $pieceRanges SELECT ch.ordinal,ch.value,$vector,pc.passage_ordinal,em.position FROM m
      JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=greatest(m.lo,?) AND ch.ordinal<least(m.hi,?)
      JOIN ch_problem_pieces pc ON pc.generation=ch.generation AND pc.chunk_id=ch.id
      JOIN ch_revisions r ON r.session_id=? AND r.revision=?
      JOIN ch_epoch_messages em ON em.epoch=r.epoch AND em.message_id=ch.value->'spans'->0->>'messageId'
      WHERE m.lo<? ORDER BY ch.ordinal""",pieceRangeArgs(lineage,from,until)++List(from,until,session,revision,until))
  }
  /** The switch's statement for the segment rows of `kind` of the latest version of `lineage` ending after `start`. */
  private[chronicle] def tailSegments(lineage: UUID,kind: GenerationRows.Kind,start: (Int,Long)): ReadSources.Query =
    ReadSources.Query(s"SELECT ctid::text,origin,lo_major,lo,hi_major,hi,staged_by FROM ch_lineage_segments WHERE $openSegments",List(lineage,kind.sql,start._1,start._2))
  /** The tag counts of the staged generation's chunks deleted, a bounded statement: a root's lineage tag counts, an
    * incremental publication's staged changes; false once none is left (its chunks are written again). */
  def deleteLineageTagsStep(c: Connection,generation: UUID): Boolean =
    Sql.exec(c,s"DELETE FROM ch_lineage_tags WHERE ctid=ANY(ARRAY(SELECT ctid FROM ch_lineage_tags WHERE lineage=? LIMIT $rowsPerStatement))",generation)>0 ||
      Sql.exec(c,s"DELETE FROM ch_lineage_tag_deltas WHERE ctid=ANY(ARRAY(SELECT ctid FROM ch_lineage_tag_deltas WHERE generation=? LIMIT $rowsPerStatement))",generation)>0
  /** Final summaries and tags of the staged passages from ordinal `from` on. */
  def finals(c: Connection,generation: UUID,from: Int,limit: Int): Vector[ProblemRows.Final] =
    Sql.rows(c,"SELECT value FROM ch_problem_passages WHERE generation=? AND ordinal>=? AND ordinal<? ORDER BY ordinal",generation,from,from+limit) { r =>
      val value=Wire.decode(PassageInfo.codecJson,Sql.json(r,"value")); ProblemRows.Final(value.summary,value.tags)
    }.toVector
  /** P3: the search rows of the staged chunks with ordinals in [from, until), today's statement without the old
    * `document` column: a search row gets no value there, whatever its chunk has. */
  def writeSearchRows(c: Connection,generation: UUID,from: Int,until: Int): Unit = {
    Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING",generation,from,until)
    ()
  }

  /** Lineages a root's switch superseded (ch_lineage_retirements): of one source, or all. */
  def retiringLineages(c: Connection,session: Option[UUID]): List[UUID] = session match {
    case Some(id) => Sql.rows(c,"SELECT r.lineage FROM ch_lineage_retirements r JOIN ch_generations g ON g.id=r.lineage WHERE g.session_id=? ORDER BY r.lineage",id)(_.getObject(1,classOf[UUID]))
    case None => Sql.rows(c,"SELECT lineage FROM ch_lineage_retirements ORDER BY lineage")(_.getObject(1,classOf[UUID]))
  }
  /** A superseded lineage, a bounded statement per transaction: its generations' search rows are queued for retirement
    * (`retire`), then its tag rows deleted, then its retirement row. */
  def retireLineage(db: Database,lineage: UUID): Unit = while(db.transaction(retireLineageStep(_,lineage))) {}
  /** One bounded statement of a lineage's retirement; false when done. A lineage whose generation is published again
    * (never by this release) keeps its rows. */
  def retireLineageStep(c: Connection,lineage: UUID): Boolean =
    Sql.one(c,"SELECT NOT EXISTS(SELECT 1 FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE g.lineage=r.lineage) FROM ch_lineage_retirements r WHERE r.lineage=? FOR UPDATE",lineage)(_.getBoolean(1)) match {
      case None => false
      case Some(retired) =>
        val more=retired && (Sql.exec(c,s"""INSERT INTO ch_generation_retirements(generation,payload) SELECT g.id,false FROM ch_generations g WHERE g.lineage=?
            AND NOT EXISTS(SELECT 1 FROM ch_generation_retirements r WHERE r.generation=g.id) AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=g.id)
            ORDER BY g.id LIMIT $rowsPerStatement ON CONFLICT DO NOTHING""",lineage)>0 ||
          Sql.exec(c,s"DELETE FROM ch_lineage_tags WHERE ctid=ANY(ARRAY(SELECT ctid FROM ch_lineage_tags WHERE lineage=? LIMIT $rowsPerStatement))",lineage)>0)
        if(!more) Sql.exec(c,"DELETE FROM ch_lineage_retirements WHERE lineage=?",lineage)
        more
    }
  /** Superseded ranges of an origin's search rows (ch_search_retirements): of one source, or all; (origin, first piece). */
  def retiringRanges(c: Connection,session: Option[UUID]): List[(UUID,Int)] = session match {
    case Some(id) => Sql.rows(c,"SELECT origin,piece_lo FROM ch_search_retirements WHERE session_id=? ORDER BY origin,piece_lo",id)(r => (r.getObject(1,classOf[UUID]),r.getInt(2)))
    case None => Sql.rows(c,"SELECT origin,piece_lo FROM ch_search_retirements ORDER BY origin,piece_lo")(r => (r.getObject(1,classOf[UUID]),r.getInt(2)))
  }
  /** A superseded range's search rows deleted with the vectors of their chunks, `vectorRowsPerStatement` ordinals per
    * transaction. The call ends when the range is done, or when a unit passed a chunk over: the range's row then stays as
    * that unit found it, and the next call starts from it again. Returns what the unit that ended the call kept for a
    * staged or a published generation (`Kept`): None unless the range names what it must not, which the caller is to
    * report. */
  def retireRange(db: Database,origin: UUID,lo: Int): Option[Kept] = {
    var step=Step(Option(lo),None)
    while(step.next.nonEmpty) step=db.transaction(retireRangeStep(_,origin,step.next.get))
    step.kept
  }
  /** One unit of a superseded range's retirement: the origin's pieces [lo, lo+vectorRowsPerStatement) inside the pending
    * range starting at `lo` (found through ch_chunks (generation, ordinal)) lose their search rows and their vectors
    * (`unserve`; in a space of the form `text`, their references); the range shrinks, or goes once empty. The unit is
    * bounded by that interval of ordinals, not by a
    * number of rows: `vectorRowsPerStatement` says when the two are the same and what happens when they are not.
    * Returns where the call continues; None when the range is done (its row deleted), and when the unit passed a chunk
    * over: the range's row then stays as it was, neither shrunk nor deleted, for the next call. A range has no guard of
    * its own: what keeps a range that names pieces of a staged generation, or pieces that a published generation holds,
    * from erasing them is the rule of `unserve`, of whose chunks the unit changes nothing and returns the number. */
  def retireRangeStep(c: Connection,origin: UUID,lo: Int): Step[Int] =
    Sql.one(c,"SELECT piece_hi FROM ch_search_retirements WHERE origin=? AND piece_lo=? FOR UPDATE",origin,lo)(_.getInt(1)).fold(Step(Option.empty[Int],None)) { hi =>
      val until=math.min(hi.toLong,lo.toLong+vectorRowsPerStatement).toInt
      // The chunks of the unit that it passed over, and those of them that it kept for a staged or a published generation.
      val stored=form(c,origin)
      val (passedOver,kept)=Sql.one(c,s"""WITH todo AS MATERIALIZED(SELECT ch.id,ch.ordinal FROM ch_chunks ch WHERE ch.generation=? AND ch.ordinal>=? AND ch.ordinal<?
          AND (${holds(stored)} OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id))),
        ${unserve(stored)} SELECT (SELECT count(*) FROM todo)-(SELECT count(*) FROM free),(SELECT count(*) FROM kept)""",origin,lo,until,origin,origin,origin)(r => (r.getLong(1),r.getLong(2))).get
      if(passedOver>0) Step(None,Option.when(kept>0)(Kept(origin,Some((lo,hi)),kept)))
      else if(until<hi) { Sql.exec(c,"UPDATE ch_search_retirements SET piece_lo=? WHERE origin=? AND piece_lo=?",until,origin,lo); Step(Some(until),None) }
      else { Sql.exec(c,"DELETE FROM ch_search_retirements WHERE origin=? AND piece_lo=?",origin,lo); Step(None,None) }
    }
  /** Generations being retired (ch_generation_retirements): of one source, or all. */
  def retiring(c: Connection,session: Option[UUID]): List[UUID] = session match {
    case Some(id) => Sql.rows(c,"SELECT r.generation FROM ch_generation_retirements r JOIN ch_generations g ON g.id=r.generation WHERE g.session_id=? ORDER BY r.generation",id)(_.getObject(1,classOf[UUID]))
    case None => Sql.rows(c,"SELECT generation FROM ch_generation_retirements ORDER BY generation")(_.getObject(1,classOf[UUID]))
  }
  /** One unit of a retirement. Of a search-row retirement: the next `vectorRowsPerStatement` chunks of the generation
    * after the cursor lose their search rows and their vectors (`unserve`; in a space of the form `text`, their
    * references); a chunk whose search row an earlier release's unit deleted loses its vector too. Of an explicit
    * rebuild's retirement (`payload`): the next `rowsPerStatement` chunks
    * are deleted themselves (their search rows and pieces with them); once no chunk is left, the passages' spans, the
    * passages, Context spans and tags, `rowsPerStatement` at a time. A cursor taken in a search-row retirement that a
    * rebuild has since made a payload retirement starts again from the first chunk (the chunks behind it still exist).
    * Returns where the call continues; None when the retirement is done (its row deleted), and when a unit of a
    * search-row retirement passed a chunk over: the retirement's row then stays for the next call. So the row of a
    * search-row retirement is deleted only by a call that walked every chunk of the generation and passed over none. A
    * generation that is published again (never by this release) or staged is not retired: no row of it is changed, and
    * its retirement's row goes. That guard is of the generation itself. The rule of `unserve` adds, in the statement
    * that erases, what the guard does not ask: whether a published generation of the same or of another lineage or
    * source still holds pieces of this one through a segment (a published descendant holds its parent's pieces so).
    * Of such pieces the unit changes nothing; it returns their number (`Kept`), and the retirement's row stays. */
  def retireStep(c: Connection,generation: UUID,cursor: Retirement): Step[Retirement] =
    Sql.one(c,"SELECT r.payload,NOT EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=r.generation) AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=r.generation) FROM ch_generation_retirements r WHERE r.generation=? FOR UPDATE",generation)(r => (r.getBoolean(1),r.getBoolean(2))) match {
      case None => Step(None,None)
      case Some((payload,retired)) =>
        val after=if(cursor.payload==payload) cursor.after else Retirement.start.after
        // The last chunk of the unit's batch, the chunks of it that the unit passed over, and those of them that it kept
        // for a staged or a published generation.
        val (last,passedOver,kept)=if(!retired) (None,0L,0L)
          else if(payload) (Sql.one(c,s"""WITH batch AS MATERIALIZED(SELECT id FROM ch_chunks WHERE generation=? AND id>? ORDER BY id LIMIT $rowsPerStatement),
            deleted AS(DELETE FROM ch_chunks t USING batch b WHERE t.id=b.id) SELECT id FROM batch ORDER BY id DESC LIMIT 1""",generation,after)(_.getObject(1,classOf[UUID])),0L,0L)
          else {
            val stored=form(c,generation)
            Sql.one(c,s"""WITH batch AS MATERIALIZED(SELECT id FROM ch_chunks WHERE generation=? AND id>? ORDER BY id LIMIT $vectorRowsPerStatement),
            todo AS MATERIALIZED(SELECT ch.id,ch.ordinal FROM ch_chunks ch JOIN batch b ON b.id=ch.id WHERE ${holds(stored)} OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id)),
            ${unserve(stored)} SELECT (SELECT id FROM batch ORDER BY id DESC LIMIT 1),(SELECT count(*) FROM todo)-(SELECT count(*) FROM free),(SELECT count(*) FROM kept)""",generation,after,generation,generation,generation)(r =>
            (Option(r.getObject(1,classOf[UUID])),r.getLong(2),r.getLong(3))).get
          }
        def rest: Boolean = retired && payload && List("ch_problem_spans","ch_problem_passages","ch_context_spans","ch_generation_tags").exists(table =>
          Sql.exec(c,s"DELETE FROM $table WHERE ctid=ANY(ARRAY(SELECT ctid FROM $table WHERE generation=? LIMIT $rowsPerStatement))",generation)>0)
        if(passedOver>0) Step(None,Option.when(kept>0)(Kept(generation,None,kept)))
        else Step(last.orElse(Option.when(rest)(after)).map(Retirement(_,payload)).orElse { Sql.exec(c,"DELETE FROM ch_generation_retirements WHERE generation=?",generation); None },None)
    }

  /** Generated tags are derived content: a visible publication that is not retired and not in a current format (a
    * leftover) refuses the whole read, as Database.selectView refuses a view of it. */
  def requireCurrentPublications(c: Connection,visible: String,reader: String): Unit =
    Check(Sql.one(c,s"SELECT 1 FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE ($visible) AND NOT g.retired AND (g.passage_format IS NULL OR g.passage_format NOT IN ${GenerationRows.formatsSql}) LIMIT 1",
      reader,reader,reader)(_ => true).isEmpty,"unavailable","a visible publication is not in the current passage format")
  /** `view` comes from Database.selectView, which admits a generation only in a current format. The passages it holds
    * with ordinals in [offset, offset+limit). */
  def passages(c: Connection,view: ContentView,offset: Int,limit: Int): PassagesResult = view.generationId match {
    case None => PassagesResult(view,PassageFormat.Unindexed,Nil,0,offset)
    case Some(generation) =>
      val total=Sql.one(c,"SELECT passage_count FROM ch_generations WHERE id=?",generation)(_.getLong(1)).getOrElse(throw DomainError("not-found","content view not found"))
      val rows=Sql.rows(c,s"SELECT p.value FROM (${GenerationRows.members(GenerationRows.Kind.Passage)}) m JOIN ch_problem_passages p ON p.generation=m.origin AND p.ordinal>=greatest(m.lo,?) AND p.ordinal<least(m.hi,?) ORDER BY p.ordinal LIMIT ?",
        generation,offset.toLong,offset.toLong+limit,limit)(r => Wire.decode(PassageInfo.codecJson,Sql.json(r,"value")))
      PassagesResult(view,PassageFormat.ContextAwareProblems,rows,total,offset)
  }
  /** The spans of the passage the generation holds with that id, with ordinals in [offset, offset+limit). */
  def spans(c: Connection,view: ContentView,passageId: UUID,offset: Int,limit: Int): PassageSpansResult = {
    val generation=view.generationId.getOrElse(throw DomainError("invalid","passage spans require an indexed content view"))
    val (ordinal,total)=Sql.one(c,s"SELECT p.ordinal,p.span_count FROM (${GenerationRows.members(GenerationRows.Kind.Passage)}) m JOIN ch_problem_passages p ON p.generation=m.origin AND p.id=? AND p.ordinal>=m.lo AND p.ordinal<m.hi",
      generation,passageId)(r => (r.getInt(1),r.getLong(2))).getOrElse(throw DomainError("not-found","passage not found"))
    val values=Sql.rows(c,s"""SELECT sp.message_id,sp.message_position,sp.start_byte,sp.end_byte FROM (${GenerationRows.members(GenerationRows.Kind.Span)}) m
      JOIN ch_problem_spans sp ON sp.generation=m.origin AND sp.passage_id=? AND sp.ordinal>=? AND sp.ordinal<? AND (?,sp.ordinal)>=(m.lo_major,m.lo) AND (?,sp.ordinal)<(m.hi_major,m.hi) ORDER BY sp.ordinal LIMIT ?""",
      generation,passageId,offset.toLong,offset.toLong+limit,ordinal,ordinal,limit)(r => PassageSourceSpan(r.getString(1),r.getInt(2),r.getInt(3),r.getInt(4)))
    PassageSpansResult(view,passageId,values,total,offset)
  }
}

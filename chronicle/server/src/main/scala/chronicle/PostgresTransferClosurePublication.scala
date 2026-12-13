package chronicle

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind, Position, Record, SegmentKind}
import PostgresFrozenTransferPublicationSql.{Retention, generation as sourceGeneration, retention, stage as sourceStage}
import PostgresFrozenTransferRead.{Ordered, Query, requireOrders}
import PostgresTransferFence.ReadSession
import PostgresTransferPreparation.RootBorrow
import java.util.UUID
import scala.util.control.NonFatal

/** Closure of the publication facts of a frozen source: visible intervals with their resolved density, and the binding
  * of vectors and lexical evidence to the pieces that carry them. It proves what is STORED. Obligations are derived
  * from generation rows, lineage rows, version chains and the parent's stored cut, never from the exporter's order
  * index, and are matched against the actual native rows in both directions. Stored vector components and native
  * posting words are carried, not recomputed: a component is compared with the donor row the product reuses
  * (a piece's search row) where one exists, otherwise only its width and its reference are proved.
  *
  * A lineage root that a release before migration 028 published without activating it (no version, no stage, its four
  * segment rows hidden and its own) holds its own rows, published or superseded, and is proved as a flat generation is.
  *
  * It does NOT close the search index (heads, installations, admission): that is a later unit. A caller must not read
  * this check as covering search.
  *
  * Bounds, and a DEVIATION from the brief's "no full lineage in memory": a lineage is materialized whole, its
  * versions and interval rows, with one payload duty per visible row, carried across the checked units of that lineage. No bounded native path walks interval rows in version order (no index on
  * (lineage, since)), so the transition sweep holds the lineage; it is capped at 16,384 versions and 16,384 interval
  * rows, and a lineage beyond a cap refuses `Limit` before anything is reserved. Production's largest lineage holds
  * 5,554 intervals (PRODUCTION-SHAPE.md, count 30). The passage headers are read in pages of `PassagePage`. No cap is placed
  * on passages: a cap would be a new limit on what a source may hold. The memory is one Long (8 bytes) a passage of
  * ONE flat generation, or of the newest version of ONE lineage plus those of ONE origin at a time (dropped when the
  * walk leaves the origin). Taking a passage as holding at least one piece, the largest publication measured in
  * production (80,096 piece links, 12 December 2026) has at most 80,096 passages: at most 641 KB for each vector, under a megabyte
  * and 1.3 MB with the origin's. The `Evidence` that `check` returns reports the largest number held. Payload windows and page reads of every unit are bounded by constants, and the planning
  * unit of a lineage or flat generation is its own unit whose statements grow with its rows and passage pages.
  * Not proved: the end of an OPEN range of context spans (no stored fact gives it; only contiguity from its start
  * is checked), and the content of a shared text vector's components. Every unit is one checked read: placement
  * and root are revalidated before and after, and a payload unit ends after at most `UnitStatements` statements. */
private[chronicle] object PostgresTransferClosurePublication {
  val MaxLineageRows = 16384
  val MaxLineageVersions = 16384
  val PassagePage = 2048
  val CutBatch = 256
  val WrittenProbe = 2048
  val PieceWindow = 256
  val PassageWindow = 64
  val UnitStatements = 40
  val UnitOrdinals = 8192L
  val PageRows = 128
  val SearchPage = 64

  private type Pt = (Int,Long)
  private val Open: Pt = (GenerationRows.openMajor,GenerationRows.openEnd)
  private val Start: Pt = (0,0L)
  private val Piece = 0
  private val Passage = 1
  private val Span = 2
  private val Context = 3
  private val kindNames = Vector("piece","passage","span","context")
  private val segmentKinds = Vector(SegmentKind.Piece,SegmentKind.Passage,SegmentKind.Span,SegmentKind.Context)

  private val generations = "ch_generations"
  private val stages = "ch_staged_generations"
  private val intervals = "ch_lineage_segments"
  private val lineageRows = "ch_generation_lineage"
  private val chunks = "ch_chunks"
  private val passages = "ch_problem_passages"
  private val spans = "ch_problem_spans"
  private val contexts = "ch_context_spans"
  private val links = "ch_problem_pieces"
  private val searchChunks = "ch_search_chunks"
  private val searchWords = "ch_search_words"
  private val retirements = "ch_search_retirements"

  private final case class Version(id: UUID, session: UUID, profile: String, revision: Int, retired: Boolean, version: Option[Int],
    passages: Long, staged: Boolean, hasRow: Boolean, parent: Option[UUID], pieces: Long, hasCut: Boolean)
  private final case class Seg(kind: Int, since: Option[Int], until: Option[Int], lo: Pt, hi: Pt, origin: UUID, by: Option[UUID])
  private final case class OpenPassage(ordinal: Int, spanCount: Long, pieceCount: Long)
  private final case class CutFacts(nextPiece: Long, nextPassage: Int, open: Option[OpenPassage], context: Long, firstPieces: Vector[Long])
  /** A resolved or flat row range whose actual payload must be dense. `end` is the proved end of an open range. */
  private final case class Duty(kind: Int, origin: UUID, revision: Int, lo: Pt, hi: Pt, end: Option[Long], held: Boolean,
    versioned: Boolean, linked: Boolean)
  private final case class Space(form: String, text: Option[StoredVector.Text], width: Int, vector: String)
  /** `newest(q)` is the first piece ordinal that the stored passage headers' cumulative pieceCount gives passage q in the
    * newest version of a lineage, or in a flat generation (`flat`: the origin's own starts). None in a plan: a flat stage,
    * whose links are checked against their chunks only. */
  private final case class Starts(newest: Vector[Long], flat: Boolean, pieces: Long)
  private final case class Plan(session: UUID, profile: String, owner: String, space: Space, starts: Option[Starts], duties: Vector[Duty])
  /** The binding of one origin's pieces: its first passage and its own starts, or none where the origin has no passage row. */
  private final case class Bound(origin: UUID, first: Int, starts: Option[Vector[Long]])
  private final case class Resume(plan: Plan, duty: Int, at: Long, bound: Option[Bound])
  private final class Tally {
    var largest = 0L
    def held(starts: Int): Unit = largest = math.max(largest,starts.toLong)
  }
  /** What a completed check reports of its own cost: the largest number of passage starts (one Long each) that one
    * planning unit held at once. */
  final case class Evidence(largestStartsHeld: Long)

  private sealed trait State
  private final case class Lineages(after: Option[UUID], resume: Option[Resume]) extends State
  private final case class SegmentOwners(after: Option[UUID]) extends State
  private final case class Flats(after: Option[UUID], resume: Option[Resume]) extends State
  private final case class SearchRows(after: Option[UUID]) extends State
  private final case class WordRows(after: Option[UUID]) extends State
  private final case class References(space: Option[String], after: Option[UUID]) extends State

  private final class Budget {
    var statements = 0
    var ordinals = 0L
    def spent: Boolean = statements >= UnitStatements || ordinals >= UnitOrdinals
    def used(n: Long): Unit = { statements += 1; ordinals += n }
  }
  private final class Binder {
    private val values = Vector.newBuilder[Sql.Param]
    def apply(value: Sql.Param): String = { values += value; "?" }
    def result: Seq[Sql.Param] = values.result()
  }

  private def fail(code: Refusal, kind: Kind = Kind.Interval): Nothing = throw TransferFailure(code,Some(kind))
  private def need(ok: Boolean, code: Refusal, kind: Kind = Kind.Interval): Unit = if (!ok) fail(code,kind)
  private def quote(name: String): String = "\"" + name.replace("\"","\"\"") + "\""
  private def uuid(r: java.sql.ResultSet, column: Int): UUID = r.getObject(column,classOf[UUID])
  private def optInt(r: java.sql.ResultSet, column: Int): Option[Int] = { val n = r.getInt(column); if (r.wasNull()) None else Some(n) }
  private def rows[A](s: ReadSession, q: Query)(decode: java.sql.ResultSet => A): Vector[A] = Sql.rows(s.connection,q.sql,q.args*)(decode).toVector
  private def one[A](s: ReadSession, q: Query)(decode: java.sql.ResultSet => A): Option[A] = Sql.one(s.connection,q.sql,q.args*)(decode)
  private def array(values: Iterable[String]): String = values.mkString("{",",","}")
  /** A stored whole number given as the text of its JSON value; anything else is the malformed stored value `code` names. */
  private def whole(text: String, code: Refusal, kind: Kind): Long = text.toLongOption.getOrElse(fail(code,kind))
  private def narrow(value: Long): Int = if (value >= Int.MinValue && value <= Int.MaxValue) value.toInt else fail(Refusal.InvalidInterval)
  /** A strict keyset predicate and its arguments; the first page has none (no sentinel key is excluded). */
  private def after(column: String, last: Option[UUID]): (String,Seq[Sql.Param]) =
    (last.fold("")(_ => s"WHERE $column>?"),last.toSeq)

  private val baseOrders = Vector(Ordered("ch_generations",Vector("id")),Ordered("ch_generations",Vector("lineage","lineage_version")),
    Ordered("ch_sources",Vector("id")),Ordered("ch_chunks",Vector("id")),Ordered("ch_search_chunks",Vector("id")),
    Ordered("ch_search_words",Vector("id")),Ordered("ch_problem_passages",Vector("generation","ordinal")),
    Ordered("ch_problem_pieces",Vector("generation","piece_ordinal")),Ordered("ch_context_spans",Vector("generation","ordinal")),
    Ordered("ch_problem_spans",Vector("generation","passage_id","ordinal")),Ordered("ch_embedding_spaces",Vector("id")),
    Ordered("ch_index_profiles",Vector("profile")))

  /** The entrance for the sealing unit. Call it with the exact Frozen witness and root before preparation or sealing.
    * It checks nothing of the search index. Refusals are typed: `InvalidInterval`, `InvalidDensity`, `MissingLink`,
    * `InvalidPosting`, `InvalidRecord`, `Duplicate`, `Limit`, `UnrepresentableStaging`, `SourceLayout`. */
  def check(fence: PostgresTransferFence, frozen: Frozen, root: Option[RootBorrow]): IO[Evidence] =
    IO.delay(new Tally).flatMap { tally =>
      cats.Monad[IO].tailRecM[State,Unit](Lineages(None,None)) { state =>
        PostgresTransferClosureRead.checked(fence,frozen,root) { s =>
          requireOrders(s,baseOrders)
          step(s,state,tally)
        }.map {
          case Some(next) => Left(next)
          case None => Right(())
        }
      }.map(_ => Evidence(tally.largest))
    }

  private def step(s: ReadSession, state: State, tally: Tally): Option[State] = state match {
    case Lineages(last,Some(resume)) => Some(Lineages(last,run(s,resume,tally)))
    case Lineages(last,None) =>
      one(s,lineageSeek(s,last))(uuid(_,1)) match {
        case None => Some(SegmentOwners(None))
        case Some(l) => Some(Lineages(Some(l),planLineage(s,l,tally).map(Resume(_,0,0L,None))))
      }
    case SegmentOwners(last) =>
      val (where,args) = after("lineage",last)
      one(s,Query(s"SELECT lineage FROM ONLY ${s.table(intervals)} $where ORDER BY lineage LIMIT 1",args))(uuid(_,1)) match {
        case None => Some(Flats(None,None))
        case Some(l) =>
          // A lineage's rows are examined with its versions; here only the reverse direction: rows whose lineage is not a root.
          need(one(s,Query(s"SELECT lineage=id FROM ONLY ${s.table(generations)} WHERE id=?",Seq(l)))(_.getBoolean(1)).contains(true),Refusal.InvalidInterval)
          Some(SegmentOwners(Some(l)))
      }
    case Flats(last,Some(resume)) => Some(Flats(last,run(s,resume,tally)))
    case Flats(last,None) => flats(s,last,tally)
    case SearchRows(last) => searchRows(s,last)
    case WordRows(last) => wordRows(s,last)
    case References(space,last) => references(s,space,last)
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Lineages: versions, interval rows, cut-derived transitions, resolved tiling

  /** The next lineage after `last` among the generations: one descent of the (lineage, version) index. */
  private[chronicle] def lineageSeek(s: ReadSession, last: Option[UUID]): Query = {
    // NULL sorts last: a flat generation has no lineage and is not a key of this walk.
    val (where,args) = if (last.isEmpty) ("WHERE lineage IS NOT NULL",Seq.empty[Sql.Param]) else after("lineage",last)
    Query(s"SELECT lineage FROM ONLY ${s.table(generations)} $where ORDER BY lineage LIMIT 1",args)
  }
  /** All interval rows of one lineage, bounded by the lineage cap. */
  private[chronicle] def segmentsQuery(s: ReadSession, lineage: UUID): Query =
    Query(s"SELECT kind,since,until,lo_major,lo,hi_major,hi,origin,staged_by FROM ONLY ${s.table(intervals)} WHERE lineage=? LIMIT ?",Seq(lineage,MaxLineageRows+1))

  private def versions(s: ReadSession, lineage: UUID): Vector[Version] = {
    val all = rows(s,Query(s"""SELECT g.id,g.session_id,g.profile,g.revision,g.retired,g.lineage_version,g.passage_count,
        EXISTS (SELECT 1 FROM ONLY ${s.table(stages)} st WHERE st.generation=g.id),l.generation IS NOT NULL,l.parent,l.pieces,l.cut IS NOT NULL
      FROM ONLY ${s.table(generations)} g LEFT JOIN ONLY ${s.table(lineageRows)} l ON l.generation=g.id
      WHERE g.lineage=? ORDER BY g.lineage_version NULLS LAST LIMIT ?""",Seq(lineage,MaxLineageVersions+1))) { r =>
      Version(uuid(r,1),uuid(r,2),r.getString(3),r.getInt(4),r.getBoolean(5),optInt(r,6),r.getLong(7),r.getBoolean(8),r.getBoolean(9),
        Option(uuid(r,10)),r.getLong(11),r.getBoolean(12))
    }
    need(all.size <= MaxLineageVersions,Refusal.Limit)
    all
  }

  private def segments(s: ReadSession, lineage: UUID): Vector[Seg] = {
    val all = rows(s,segmentsQuery(s,lineage)) { r =>
      val kind = kindNames.indexOf(r.getString(1))
      need(kind >= 0,Refusal.InvalidInterval)
      Seg(kind,optInt(r,2),optInt(r,3),(r.getInt(4),r.getLong(5)),(r.getInt(6),r.getLong(7)),uuid(r,8),Option(uuid(r,9)))
    }
    need(all.size <= MaxLineageRows,Refusal.Limit)
    all
  }

  private def cutFacts(s: ReadSession, ids: Vector[UUID]): Vector[Option[CutFacts]] = {
    val cut = "l.cut->'state'"
    val open = s"$cut->'open'->'passage'"
    val q = Query(s"""SELECT x.i,l.cut IS NOT NULL,$cut->>'nextPieceOrdinal',$cut->>'nextPassageOrdinal',$open->>'ordinal',$open->>'spanCount',
        $open->>'pieceCount',l.cut->>'context',l.cut->'firstPieces'
      FROM pg_catalog.unnest(?::uuid[]) WITH ORDINALITY AS x(g,i)
      LEFT JOIN ONLY ${s.table(lineageRows)} l ON l.generation=x.g ORDER BY x.i""",Seq(array(ids.map(_.toString))))
    def long(r: java.sql.ResultSet, c: Int): Option[Long] = Option(r.getString(c)).map(v => try v.toLong catch { case NonFatal(_) => fail(Refusal.InvalidInterval) })
    val got = rows(s,q) { r =>
      val i = r.getInt(1)
      val facts = Option.when(r.getBoolean(2)) {
        val ordinal = long(r,5)
        // Parsed whether or not an open passage is named: a malformed value is refused wherever it is selected.
        val spanCount = long(r,6); val pieceCount = long(r,7)
        val passage = ordinal.map(o => OpenPassage(narrow(o),spanCount.getOrElse(fail(Refusal.InvalidInterval)),pieceCount.getOrElse(fail(Refusal.InvalidInterval))))
        // The list is a JSON array of whole numbers, or absent.
        val first = Option(r.getString(9)).map { text =>
          io.circe.parser.parse(text).toOption.flatMap(_.asArray).getOrElse(fail(Refusal.InvalidInterval))
            .map(v => v.asNumber.flatMap(_.toLong).getOrElse(fail(Refusal.InvalidInterval)))
        }.getOrElse(Vector.empty)
        CutFacts(long(r,3).getOrElse(fail(Refusal.InvalidInterval)),narrow(long(r,4).getOrElse(fail(Refusal.InvalidInterval))),passage,
          long(r,8).getOrElse(fail(Refusal.InvalidInterval)),first)
      }
      i -> facts
    }
    need(got.map(_._1) == ids.indices.map(_ + 1).toVector,Refusal.SourceChanged)
    got.map(_._2)
  }

  private def writtenWindows(s: ReadSession, probes: Vector[(UUID,Long)]): Set[Int] = {
    if (probes.isEmpty) return Set.empty
    Vector.from(probes.grouped(WrittenProbe)).zipWithIndex.flatMap { (group,n) =>
      val q = Query(s"""SELECT x.i FROM ROWS FROM (pg_catalog.unnest(?::uuid[]),pg_catalog.unnest(?::bigint[])) WITH ORDINALITY AS x(g,o,i)
        WHERE EXISTS (SELECT 1 FROM ONLY ${s.table(chunks)} WHERE generation=x.g AND ordinal=x.o)""",
        Seq(array(group.map(_._1.toString)),array(group.map(_._2.toString))))
      rows(s,q)(r => r.getInt(1)-1+n*WrittenProbe)
    }.toSet
  }

  private def windows(cut: CutFacts): Vector[(Long,Long)] = {
    val bFirst = cut.open.fold(cut.nextPiece)(o => cut.nextPiece-o.pieceCount)
    cut.firstPieces.zip(cut.firstPieces.drop(1)).map((lo,hi) => (math.max(lo,bFirst),hi)).filter((lo,hi) => lo < hi)
  }

  /** What the child version holds as its own, derived from the PARENT's stored cut (and which rewritten windows it
    * wrote): the passage open at the cut or the next one onward, its last span onward, the context from the cut on,
    * and the pieces of the rewritten windows and from the cut's window on. */
  private def own(kind: Int, cut: CutFacts, written: Vector[(Long,Long)]): Vector[(Pt,Pt)] = kind match {
    case Piece =>
      val ranges = written.map((lo,hi) => ((0,lo): Pt,(0,hi): Pt)) :+ ((0,cut.nextPiece): Pt,Open)
      ranges.foldLeft(Vector.empty[(Pt,Pt)]) { (done,range) =>
        done.lastOption match {
          case Some((lo,hi)) if hi == range._1 => done.init :+ ((lo,range._2))
          case _ => done :+ range
        }
      }
    case Passage => Vector(((0,cut.open.fold(cut.nextPassage)(_.ordinal).toLong): Pt,Open))
    case Span => Vector((cut.open.fold((cut.nextPassage,0L): Pt)(o => (o.ordinal,o.spanCount-1)),Open))
    case _ => Vector(((0,cut.context): Pt,Open))
  }

  private def subtract(row: Seg, ranges: Vector[(Pt,Pt)]): Vector[(Pt,Pt)] = {
    import scala.math.Ordering.Implicits.*
    var cursor = row.lo
    val out = Vector.newBuilder[(Pt,Pt)]
    ranges.filter((a,b) => a < row.hi && row.lo < b).sortBy(_._1).foreach { (a,b) =>
      if (cursor < a) out += ((cursor,a))
      if (b > cursor) cursor = b
    }
    if (cursor < row.hi) out += ((cursor,row.hi))
    out.result()
  }

  private def tiles(active: Vector[Seg]): Unit = {
    import scala.math.Ordering.Implicits.*
    val sorted = active.sortBy(r => (r.lo,r.hi))
    need(sorted.nonEmpty && sorted.head.lo == Start && sorted.last.hi == Open,Refusal.InvalidInterval)
    sorted.zip(sorted.drop(1)).foreach { (a,b) => need(a.hi == b.lo && a.hi != Open,Refusal.InvalidInterval) }
  }

  private def planLineage(s: ReadSession, lineage: UUID, tally: Tally): Option[Plan] = {
    import scala.math.Ordering.Implicits.*
    val all = versions(s,lineage)
    val root = all.find(_.id == lineage).getOrElse(fail(Refusal.MissingLink))
    if (root.retired) {
      // A rebuild retires every earlier generation together; a live version below a retired root would lose its intervals.
      need(all.forall(_.retired),Refusal.InvalidInterval)
      return None
    }
    // A root that a release before migration 028 published: no version, no stage, its segment rows hidden and staged by itself.
    // It holds its own rows, as a generation without a lineage does, and is proved by the same duties.
    val unactivated = root.version.isEmpty && !root.staged
    val published = all.filter(_.version.nonEmpty)
    all.filter(_.version.isEmpty).foreach(v => need(v.staged || v.id == lineage,Refusal.UnrepresentableStaging))
    need(published.map(_.version.get) == published.indices.toVector,Refusal.InvalidInterval)
    published.zipWithIndex.foreach { (v,i) =>
      need(!v.staged,Refusal.UnrepresentableStaging)
      need(!v.retired && v.hasRow && v.session == root.session && v.profile == root.profile && v.pieces >= 0 && v.passages >= 0,Refusal.InvalidInterval)
      need(if (i == 0) v.id == lineage && v.parent.isEmpty else v.parent.contains(published(i-1).id),Refusal.InvalidInterval)
    }
    val m = published.size-1
    val byVersion = published.map(v => v.id -> v.version.get).toMap
    val segs = segments(s,lineage)
    val (visible,hidden) = segs.partition(_.since.nonEmpty)
    def record(r: Seg): Record.Interval = Record.Interval(lineage,segmentKinds(r.kind),r.since,r.by,Position(r.lo._1,r.lo._2),r.origin,r.until,Position(r.hi._1,r.hi._2))
    hidden.foreach(r => need(r.by.exists(b => all.exists(g => g.id == b && (g.staged || (unactivated && g.id == lineage)))) && r.until.isEmpty,Refusal.InvalidInterval))
    Manifest.validateIntervals(hidden.map(record))
    if (unactivated) {
      // Its own rows: one row of each kind, all of the root's own range. Nothing is visible, and no version follows.
      need(hidden.filter(_.by.contains(lineage)).map(r => (r.kind,r.origin,r.lo,r.hi)).groupMapReduce(identity)(_ => 1)(_ + _) ==
        (0 until 4).map(k => (k,lineage,Start,Open) -> 1).toMap,Refusal.InvalidInterval)
      need(published.isEmpty && visible.isEmpty,Refusal.InvalidInterval)
      return Some(flatPlan(s,sourceGeneration(s,lineage,Kind.Piece),Retention.Published,tally))
    }
    need(m >= 0 || visible.isEmpty,Refusal.InvalidInterval)
    visible.foreach { r =>
      val since = r.since.get
      need(since <= m && r.until.forall(u => u > since && u <= m) && r.lo < r.hi,Refusal.InvalidInterval)
      need(r.kind == Span || (r.lo._1 == 0 && (r.hi == Open || r.hi._1 == 0)),Refusal.InvalidInterval)
      need(byVersion.get(r.origin).exists(_ <= since) && r.by.forall(b => byVersion.get(b).exists(_ <= since)),Refusal.InvalidInterval)
    }
    Manifest.validateIntervals(visible.map(record))
    if (m < 0) return None

    val addedAt = visible.groupBy(r => (r.kind,r.since.get)).withDefaultValue(Vector.empty)
    val removedAt = visible.filter(_.until.nonEmpty).groupBy(r => (r.kind,r.until.get)).withDefaultValue(Vector.empty)
    val active = Array.fill(4)(Vector.empty[Seg])
    (0 until 4).foreach { k =>
      need(addedAt((k,0)).map(r => (r.origin,r.by,r.lo,r.hi)) == Vector((lineage,Some(lineage),Start,Open)),Refusal.InvalidInterval)
      active(k) = addedAt((k,0))
      tiles(active(k))
    }
    // Versions 1..m, in batches of parents.
    (1 to m).grouped(CutBatch).foreach { batch =>
      val cuts = cutFacts(s,batch.map(v => published(v-1).id).toVector)
      val facts = cuts.map(_.getOrElse(fail(Refusal.InvalidInterval)))
      val probes = batch.zip(facts).flatMap((v,c) => windows(c).map(w => published(v).id -> w._1)).toVector
      val found = writtenWindows(s,probes)
      var cursor = 0
      batch.zip(facts).foreach { (v,c) =>
        val all = windows(c)
        val written = all.zipWithIndex.collect { case (w,i) if found(cursor+i) => w }
        cursor += all.size
        val generation = published(v).id
        (0 until 4).foreach { k =>
          val ranges = own(k,c,written)
          val previous = active(k)
          val gone = previous.filter(r => ranges.exists((a,b) => a < r.hi && r.lo < b))
          need(removedAt((k,v)).toSet == gone.toSet,Refusal.InvalidInterval)
          val expected = ranges.map((a,b) => (generation,Option(generation),a,b)) ++
            gone.flatMap(r => subtract(r,ranges).map((a,b) => (r.origin,r.by,a,b)))
          val actual = addedAt((k,v)).map(r => (r.origin,r.by,r.lo,r.hi))
          need(expected.groupMapReduce(identity)(_ => 1)(_ + _) == actual.groupMapReduce(identity)(_ => 1)(_ + _),Refusal.InvalidInterval)
          active(k) = previous.filterNot(gone.toSet) ++ addedAt((k,v))
          tiles(active(k))
        }
      }
    }
    need(visible.forall(_.since.get <= m),Refusal.InvalidInterval)

    val (owner,head) = one(s,Query(s"SELECT owner,published FROM ONLY ${s.table("ch_sources")} WHERE id=?",Seq(root.session)))(r => r.getString(1) -> Option(uuid(r,2)))
      .getOrElse(fail(Refusal.MissingLink))
    val headVersion = head.flatMap(byVersion.get)
    val space = spaceOf(s,root.profile)
    val byId = published.map(v => v.id -> v).toMap
    val duties = visible.map { r =>
      val last = r.until.fold(m)(_ - 1)
      val lifetime = (r.since.get to last).map(published)
      val end = Option.when(r.hi == Open && r.kind != Context) {
        val counts = lifetime.map(v => if (r.kind == Piece) v.pieces else v.passages).distinct
        need(counts.size == 1 && (if (r.kind == Span) r.lo._1.toLong else r.lo._2) <= counts.head,Refusal.InvalidDensity)
        counts.head
      }
      val held = headVersion.exists(h => r.since.get <= h && r.until.forall(_ > h))
      Duty(r.kind,r.origin,byId(r.origin).revision,r.lo,r.hi,end,held,true,false)
    }
    val last = published(m)
    val headers = active(Passage).sortBy(_.lo).map(r => (r.origin,r.lo._2,if (r.hi == Open) last.passages else r.hi._2))
    val (newest,_) = passageStarts(s,headers,last.passages,Some(last.pieces))
    tally.held(newest.size)
    Some(Plan(root.session,root.profile,owner,space,Some(Starts(newest,false,last.pieces)),duties.sortBy(d => (d.origin.toString,d.kind,d.lo))))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Flat generations

  private def flats(s: ReadSession, last: Option[UUID], tally: Tally): Option[State] = {
    val (where,args) = after("id",last)
    val page = rows(s,Query(s"SELECT id,lineage IS NULL FROM ONLY ${s.table(generations)} $where ORDER BY id LIMIT ?",args :+ PageRows))(r => uuid(r,1) -> r.getBoolean(2))
    if (page.isEmpty) Some(SearchRows(None))
    else {
      var statements = 0
      var found = Option.empty[State]
      val ids = page.iterator
      while (found.isEmpty && ids.hasNext && statements < UnitStatements) {
        val (id,flat) = ids.next()
        found = Some(Flats(Some(id),None))
        if (flat) {
          val g = sourceGeneration(s,id,Kind.Piece)
          val keep = retention(g,sourceStage(s,g,Kind.Piece),Kind.Piece)
          statements += 3
          if (keep == Retention.Published || keep == Retention.FlatStage) found = Some(Flats(Some(id),Some(Resume(flatPlan(s,g,keep,tally),0,0L,None))))
          else if (!ids.hasNext || statements >= UnitStatements) found = Some(Flats(Some(id),None))
          else found = None
        } else if (!ids.hasNext || statements >= UnitStatements) found = Some(Flats(Some(id),None))
        else found = None
      }
      found.orElse(Some(Flats(page.lastOption.map(_._1),None)))
    }
  }

  /** Passage starts from the stored headers, in bounded pages: the cumulative pieceCount of the passages in order.
    * The headers must be dense from passage 0 and their sum must be the stored piece count. */
  private def passageStarts(s: ReadSession, ranges: Vector[(UUID,Long,Long)], passageCount: Long, pieces: Option[Long]): (Vector[Long],Long) = {
    val kind = Kind.Passage
    val starts = Vector.newBuilder[Long]
    var next = 0L
    var total = 0L
    ranges.foreach { (origin,lo,hi) =>
      need(lo == next && hi >= lo,Refusal.InvalidDensity,kind)
      var a = lo
      while (a < hi) {
        val page = rows(s,Query(s"""SELECT ordinal,value->>'pieceCount' FROM ONLY ${s.table(passages)}
          WHERE generation=? AND ordinal>=? AND ordinal<? ORDER BY ordinal LIMIT ?""",Seq(origin,a,hi,PassagePage)))(r => (r.getLong(1),r.getString(2)))
        // No passage row at all where the stored headers say passages exist is a missing link; a hole is a density fault.
        need(page.nonEmpty || a > lo,Refusal.MissingLink,kind)
        need(page.nonEmpty && page.map(_._1) == (a until a+page.size).toVector,Refusal.InvalidDensity,kind)
        page.foreach { (_,text) =>
          need(text != null,Refusal.InvalidRecord,kind)
          val count = whole(text,Refusal.InvalidRecord,kind)
          need(count >= 0,Refusal.InvalidRecord,kind)
          starts += total
          total += count
        }
        a += page.size
      }
      next = hi
    }
    need(next == passageCount && pieces.forall(_ == total),Refusal.InvalidDensity,kind)
    (starts.result(),total)
  }

  /** The starts of one origin's own passages. Its first passage q0 starts where the (never rewritten) passages before it
    * end in the newest version; its later passages follow by the origin's own stored headers. Older versions' passages
    * after a rewrite differ from the newest version's, so the newest version's starts cannot judge them. */
  private def originStarts(s: ReadSession, origin: UUID, newest: Vector[Long], pieces: Long): Option[(Int,Vector[Long])] = {
    val kind = Kind.PieceLink
    // An origin with no passage row of its own (an all-Context root, a version that only grew Context spans) has no
    // start to read, and no link of it can be bound.
    val firstRow = one(s,Query(s"SELECT min(ordinal) FROM ONLY ${s.table(passages)} WHERE generation=?",Seq(origin)))(r => Option(r.getObject(1)).map(_ => r.getInt(1))).flatten
    if (firstRow.isEmpty) return None
    val first = firstRow.get
    // The passages before the origin's first are never rewritten, so the newest version holds them all: where it has exactly
    // that many, the origin's pieces start at its total (a version that re-annotated the origin's passages as Context).
    need(first >= 0 && first <= newest.size,Refusal.MissingLink,kind)
    val starts = Vector.newBuilder[Long]
    var total = if (first == newest.size) pieces else newest(first)
    var a = first.toLong
    var more = true
    while (more) {
      val page = rows(s,Query(s"""SELECT ordinal,value->>'pieceCount' FROM ONLY ${s.table(passages)}
        WHERE generation=? AND ordinal>=? ORDER BY ordinal LIMIT ?""",Seq(origin,a,PassagePage)))(r => (r.getLong(1),r.getString(2)))
      need(page.map(_._1) == (a until a+page.size).toVector,Refusal.InvalidDensity,Kind.Passage)
      page.foreach { (_,text) =>
        need(text != null,Refusal.InvalidRecord,Kind.Passage)
        val count = whole(text,Refusal.InvalidRecord,Kind.Passage)
        need(count >= 0,Refusal.InvalidRecord,Kind.Passage)
        starts += total
        total += count
      }
      a += page.size
      more = page.size == PassagePage
    }
    Some((first,starts.result()))
  }

  private def flatPlan(s: ReadSession, g: PostgresFrozenTransferPublicationSql.Generation, keep: Retention, tally: Tally): Plan = {
    val (owner,head) = one(s,Query(s"SELECT owner,published FROM ONLY ${s.table("ch_sources")} WHERE id=?",Seq(g.session)))(r => r.getString(1) -> Option(uuid(r,2)))
      .getOrElse(fail(Refusal.MissingLink))
    val space = spaceOf(s,g.profile)
    if (keep == Retention.FlatStage) {
      // A flat stage is represented by its linked payload only: dense links, each bound to its chunk. Chunks that the
      // abandoned writer left beyond the links are scratch and satisfy nothing. The links are walked in windows.
      Plan(g.session,g.profile,owner,space,None,Vector(Duty(Piece,g.id,g.revision,Start,Open,None,true,false,true)))
    } else {
      need(g.count >= 0,Refusal.InvalidDensity,Kind.Passage)
      // The count of pieces is independent of the chunk rows: the passage headers state each passage's piece count.
      val (starts,pieces) = passageStarts(s,Vector((g.id,0L,g.count)),g.count,None)
      tally.held(starts.size)
      val held = head.contains(g.id)
      Plan(g.session,g.profile,owner,space,Some(Starts(starts,true,pieces)),Vector(
        Duty(Piece,g.id,g.revision,Start,Open,Some(pieces),held,false,false),
        Duty(Passage,g.id,g.revision,Start,Open,Some(g.count),held,false,false),
        Duty(Span,g.id,g.revision,Start,Open,Some(g.count),held,false,false),
        Duty(Context,g.id,g.revision,Start,Open,None,held,false,false)))
    }
  }

  private def spaceOf(s: ReadSession, profile: String): Space = {
    val (id,form,width) = one(s,Query(s"""SELECT e.id,e.vector_form,(e.descriptor->>3)::integer FROM ONLY ${s.table("ch_index_profiles")} p
      JOIN ONLY ${s.table("ch_embedding_spaces")} e ON e.id=p.embedding_space WHERE p.profile=?""",Seq(profile)))(r => (r.getString(1),r.getString(2),r.getInt(3)))
      .getOrElse(fail(Refusal.MissingLink,Kind.Piece))
    need(width >= 1 && width <= ponygirls.retrieval.Vectors.maxDimensions,Refusal.InvalidRecord,Kind.Piece)
    val namespace = one(s,Query("SELECT n.nspname FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='vector'",Seq.empty))(_.getString(1))
      .getOrElse(fail(Refusal.SourceLayout,Kind.Piece))
    val text = form match {
      case StoredVector.Piece.form => None
      case StoredVector.Text.form =>
        Some(try StoredVector.Text(id,width) catch { case NonFatal(_) => fail(Refusal.InvalidRecord,Kind.Piece) })
      case _ => fail(Refusal.SourceLayout,Kind.Piece)
    }
    Space(form,text,width,quote(namespace))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Payload: actual dense ordinals, links, vectors and posting identities

  private def binding(s: ReadSession, plan: Plan, origin: UUID, tally: Tally): Bound = plan.starts match {
    case Some(Starts(newest,true,_)) => tally.held(newest.size); Bound(origin,0,Some(newest))
    case Some(Starts(newest,false,pieces)) => originStarts(s,origin,newest,pieces) match {
      case Some((first,own)) => tally.held(newest.size+own.size); Bound(origin,first,Some(own))
      case None => Bound(origin,0,None)
    }
    case None => Bound(origin,0,None)
  }

  private def run(s: ReadSession, resume: Resume, tally: Tally): Option[Resume] = {
    val budget = new Budget
    var index = resume.duty
    var at = resume.at
    var bound = resume.bound
    while (index < resume.plan.duties.size) {
      val duty = resume.plan.duties(index)
      if (budget.spent) return Some(Resume(resume.plan,index,at,bound))
      // One origin's starts at a time: dropped when the walk leaves the origin.
      if (duty.kind == Piece && !duty.linked && !bound.exists(_.origin == duty.origin)) bound = Some(binding(s,resume.plan,duty.origin,tally))
      payload(s,resume.plan,duty,at,budget,bound) match {
        case Some(next) => return Some(Resume(resume.plan,index,next,bound))
        case None => index += 1; at = 0L
      }
    }
    None
  }

  /** Examines one range from `at`; returns where to resume, or None when it is complete (including its tail). */
  private def payload(s: ReadSession, plan: Plan, d: Duty, at: Long, budget: Budget, bound: Option[Bound]): Option[Long] = d.kind match {
    case Piece if d.linked && d.end.isEmpty =>
      // A flat stage has no stored end: walk its links in windows until one is short, and refuse a link beyond that.
      var a = math.max(at,d.lo._2)
      var done = false
      while (!done && !budget.spent) {
        val (n,min,max) = one(s,Query(s"""SELECT count(*),coalesce(min(piece_ordinal),-1),coalesce(max(piece_ordinal),-1) FROM ONLY ${s.table(links)}
          WHERE generation=? AND piece_ordinal>=? AND piece_ordinal<?""",Seq(d.origin,a,a+PieceWindow)))(r => (r.getLong(1),r.getLong(2),r.getLong(3))).get
        need(n == 0 || (min == a && max == a+n-1),Refusal.InvalidDensity,Kind.PieceLink)
        if (n > 0) pieceWindow(s,plan,d,a,a+n,bound)
        budget.used(math.max(n,1L))
        a += n
        if (n < PieceWindow) { tail(s,d,links,"piece_ordinal",a,Kind.PieceLink,Refusal.InvalidDensity); done = true }
      }
      if (done) None else Some(a)
    case Piece =>
      val end = d.end.getOrElse(d.hi._2)
      var a = math.max(at,d.lo._2)
      while (a < end && !budget.spent) {
        val b = math.min(end,a+PieceWindow)
        pieceWindow(s,plan,d,a,b,bound)
        budget.used(b-a)
        a = b
      }
      if (a < end) Some(a)
      else {
        if (d.hi == Open && !d.linked) tail(s,d,chunks,"ordinal",end,Kind.Piece,Refusal.InvalidDensity)
        if (d.hi == Open) tail(s,d,links,"piece_ordinal",end,Kind.PieceLink,Refusal.MissingLink)
        None
      }
    case Passage =>
      val end = d.end.getOrElse(d.hi._2)
      var a = math.max(at,d.lo._2)
      while (a < end && !budget.spent) {
        val b = math.min(end,a+PassageWindow)
        passageWindow(s,d,a,b)
        budget.used(b-a)
        a = b
      }
      if (a < end) Some(a)
      else { if (d.hi == Open) tail(s,d,passages,"ordinal",end,Kind.Passage,Refusal.InvalidDensity); None }
    case Span =>
      val last = if (d.hi == Open) d.end.get-1 else if (d.hi._2 > 0) d.hi._1.toLong else d.hi._1.toLong-1
      var a = math.max(at,d.lo._1.toLong)
      while (a <= last && !budget.spent) {
        val b = math.min(last+1,a+PassageWindow)
        spanWindow(s,d,a,b)
        budget.used(b-a)
        a = b
      }
      if (a <= last) Some(a) else None
    case _ => contextRange(s,d,math.max(at,d.lo._2),budget)
  }

  private def tail(s: ReadSession, d: Duty, relation: String, column: String, end: Long, kind: Kind, code: Refusal): Unit =
    need(one(s,Query(s"SELECT 1 FROM ONLY ${s.table(relation)} WHERE generation=? AND $column>=? LIMIT 1",Seq(d.origin,end)))(_ => true).isEmpty,code,kind)

  private def passageWindow(s: ReadSession, d: Duty, a: Long, b: Long): Unit = {
    val kind = Kind.Passage
    val got = rows(s,Query(s"""SELECT w.o,n.n FROM pg_catalog.generate_series(?::int,?::int) AS w(o)
      CROSS JOIN LATERAL (SELECT count(*)::int AS n FROM (SELECT 1 FROM ONLY ${s.table(passages)} WHERE generation=? AND ordinal=w.o LIMIT 2) t) n
      ORDER BY w.o""",Seq(a.toInt,(b-1).toInt,d.origin)))(r => r.getInt(1) -> r.getInt(2))
    need(got.map(_._1) == (a until b).map(_.toInt).toVector && got.forall(_._2 == 1),Refusal.InvalidDensity,kind)
  }

  private def spanWindow(s: ReadSession, d: Duty, a: Long, b: Long): Unit = {
    val kind = Kind.Span
    val closed = d.hi != Open
    val bind = new Binder
    val q = s"""SELECT w.o,n.n,p.span_count,a.cnt,a.dist,a.mn,a.mx
      FROM pg_catalog.generate_series(${bind(a.toInt)}::int,${bind((b-1).toInt)}::int) AS w(o)
      CROSS JOIN LATERAL (SELECT count(*)::int AS n FROM (SELECT 1 FROM ONLY ${s.table(passages)} WHERE generation=${bind(d.origin)} AND ordinal=w.o LIMIT 2) t) n
      LEFT JOIN LATERAL (SELECT id,span_count FROM ONLY ${s.table(passages)} WHERE generation=${bind(d.origin)} AND ordinal=w.o LIMIT 1) p ON true
      LEFT JOIN LATERAL (SELECT count(*) AS cnt,count(DISTINCT ordinal) AS dist,min(ordinal) AS mn,max(ordinal) AS mx FROM ONLY ${s.table(spans)}
        WHERE generation=${bind(d.origin)} AND passage_id=p.id AND ordinal>=(CASE WHEN w.o=${bind(d.lo._1)} THEN ${bind(d.lo._2)}::bigint ELSE 0::bigint END)
        AND ordinal<(CASE WHEN ${bind(closed && d.hi._2 > 0)} AND w.o=${bind(d.hi._1)} THEN ${bind(d.hi._2)}::bigint ELSE 9223372036854775807::bigint END)) a ON true
      ORDER BY w.o"""
    val got = rows(s,Query(q,bind.result)) { r => (r.getInt(1),r.getInt(2),r.getLong(3),r.getLong(4),r.getLong(5),r.getLong(6),r.getLong(7)) }
    need(got.map(_._1) == (a until b).map(_.toInt).toVector && got.forall(_._2 == 1),Refusal.InvalidDensity,kind)
    got.foreach { (o,_,count,actual,distinct,min,max) =>
      val lo = if (o == d.lo._1) d.lo._2 else 0L
      val partial = closed && d.hi._2 > 0 && o == d.hi._1
      val hi = if (partial) d.hi._2 else count
      val wanted = hi-lo
      need(hi <= count && wanted >= 0 && actual == wanted && distinct == wanted &&
        (wanted == 0 || (min == lo && max == hi-1)),Refusal.InvalidDensity,kind)
    }
  }

  private def contextRange(s: ReadSession, d: Duty, from: Long, budget: Budget): Option[Long] = {
    val kind = Kind.Context
    var a = from
    val closed = d.hi != Open
    val end = d.hi._2
    while (!budget.spent) {
      val width = if (closed) math.min(PieceWindow.toLong,end-a) else PieceWindow.toLong
      if (width <= 0) return None
      val got = one(s,Query(s"""SELECT count(*),count(DISTINCT ordinal),min(ordinal),max(ordinal) FROM (SELECT ordinal FROM ONLY ${s.table(contexts)}
        WHERE generation=? AND ordinal>=? ORDER BY ordinal LIMIT ?) t""",Seq(d.origin,a,width.toInt)))(r => (r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4))).get
      val (count,distinct,min,max) = got
      budget.used(math.max(count,1L))
      need(count == distinct && (count == 0 || (min == a && max == a+count-1)),Refusal.InvalidDensity,kind)
      if (closed) need(count == width,Refusal.InvalidDensity,kind)
      a += count
      if (count < width || (closed && a >= end)) return None
    }
    Some(a)
  }

  private def pieceWindow(s: ReadSession, plan: Plan, d: Duty, a: Long, b: Long, bound: Option[Bound]): Unit = {
    val kind = Kind.Piece
    val ns = plan.space.vector
    val bind = new Binder
    val pick = if (d.linked) "id=l.chunk_id" else "ordinal=w.o"
    val text = plan.space.text
    val references = text.fold {
      "LEFT JOIN LATERAL (SELECT NULL::uuid AS chunk,NULL::boolean AS owner_ok,NULL::text AS key_hex) r ON true LEFT JOIN LATERAL (SELECT NULL::int AS dims) v ON true"
    } { t =>
      s"""LEFT JOIN LATERAL (SELECT chunk,owner=${bind(plan.owner)} AS owner_ok,pg_catalog.encode(text_key,'hex') AS key_hex FROM ONLY ${s.table(t.pieces)} WHERE chunk=c.id LIMIT 1) r ON true
      LEFT JOIN LATERAL (SELECT $ns.vector_dims(embedding) AS dims FROM ONLY ${s.table(t.vectors)} WHERE owner=${bind(plan.owner)} AND text_key=pg_catalog.decode(r.key_hex,'hex') LIMIT 1) v ON true"""
    }
    // The text-form reference binds come last in the statement, so they are bound after the rest.
    val head = new Binder
    val q = s"""SELECT w.o,nl.n,l.chunk_id,l.passage_ordinal,nc.n,c.id,c.generation,c.ordinal,c.shaped,c.key_hex,c.dims,
        s.id,s.bound,s.ordinal,s.dims,s.same,x.id,x.bound,x.same,r.chunk,r.owner_ok,r.key_hex,v.dims,pp.count
      FROM pg_catalog.generate_series(${head(a.toInt)}::int,${head((b-1).toInt)}::int) AS w(o)
      CROSS JOIN LATERAL (SELECT count(*)::int AS n FROM (SELECT 1 FROM ONLY ${s.table(links)} WHERE generation=${head(d.origin)} AND piece_ordinal=w.o LIMIT 2) t) nl
      LEFT JOIN LATERAL (SELECT chunk_id,passage_ordinal FROM ONLY ${s.table(links)} WHERE generation=${head(d.origin)} AND piece_ordinal=w.o LIMIT 1) l ON true
      LEFT JOIN LATERAL (SELECT value->>'pieceCount' AS count FROM ONLY ${s.table(passages)} WHERE generation=${head(d.origin)} AND ordinal=l.passage_ordinal LIMIT 1) pp ON true
      CROSS JOIN LATERAL (SELECT count(*)::int AS n FROM (SELECT 1 FROM ONLY ${s.table(chunks)} WHERE generation=${head(d.origin)} AND $pick LIMIT 2) t) nc
      LEFT JOIN LATERAL (SELECT id,generation,ordinal,value,embedding,
          (pg_catalog.jsonb_typeof(value->'text')='string' AND pg_catalog.jsonb_typeof(value->'summary')='string' AND pg_catalog.jsonb_typeof(value->'tags')='array'
            AND NOT EXISTS (SELECT 1 FROM pg_catalog.jsonb_array_elements(value->'tags') e WHERE pg_catalog.jsonb_typeof(e.value)<>'string')) AS shaped,
          CASE WHEN pg_catalog.jsonb_typeof(value->'text')='string' THEN pg_catalog.encode(pg_catalog.sha256(pg_catalog.convert_to(value->>'text','UTF8')),'hex') END AS key_hex,
          $ns.vector_dims(embedding) AS dims
        FROM ONLY ${s.table(chunks)} WHERE generation=${head(d.origin)} AND $pick LIMIT 1) c ON true
      LEFT JOIN LATERAL (SELECT id,(generation=${head(d.origin)} AND session_id=${head(plan.session)} AND revision=${head(d.revision)} AND profile=${head(plan.profile)}) AS bound,ordinal,
          $ns.vector_dims(embedding) AS dims,$ns.vector_send(embedding)=$ns.vector_send(c.embedding) AS same
        FROM ONLY ${s.table(searchChunks)} WHERE id=c.id LIMIT 1) s ON true
      LEFT JOIN LATERAL (SELECT id,(generation=${head(d.origin)} AND session_id=${head(plan.session)} AND revision=${head(d.revision)} AND profile=${head(plan.profile)} AND ordinal=w.o) AS bound,
          CASE WHEN c.shaped THEN words=${quote(s.schema)}.ch_passage_words(c.value) END AS same
        FROM ONLY ${s.table(searchWords)} WHERE id=c.id AND s.id IS NOT NULL LIMIT 1) x ON true
      $references
      ORDER BY w.o"""
    val got = rows(s,Query(q,head.result ++ bind.result)) { r =>
      val chunk = uuid(r,6)
      val inline = optInt(r,11)
      val legacy = Option(uuid(r,12)).map(_ => (r.getBoolean(13),optInt(r,14),optInt(r,15),Option(r.getObject(16)).map(_ => r.getBoolean(16))))
      val words = Option(uuid(r,17)).map(_ => (r.getBoolean(18),Option(r.getObject(19)).map(_ => r.getBoolean(19))))
      val ref = Option(uuid(r,20)).map(_ => (r.getBoolean(21),r.getString(22),optInt(r,23)))
      val headerCount = Option(r.getString(24))
      (r.getInt(1),r.getInt(2),Option(uuid(r,3)),optInt(r,4),r.getInt(5),Option(chunk),uuid(r,7),optInt(r,8),r.getBoolean(9),r.getString(10),inline,legacy,words,ref,headerCount)
    }
    need(got.map(_._1) == (a until b).map(_.toInt).toVector,Refusal.SourceChanged,kind)
    val width = plan.space.width
    got.foreach { (o,nLinks,linkChunk,linkPassage,nChunks,chunk,gen,ordinal,shaped,key,inline,legacy,words,ref,headerCount) =>
      need(nChunks == 1 && chunk.nonEmpty,Refusal.InvalidDensity,kind)
      need(gen == d.origin && ordinal.contains(o),Refusal.MissingLink,kind)
      need(nLinks == 1 && linkChunk == chunk,Refusal.MissingLink,Kind.PieceLink)
      // The linked passage's stored count is parsed on every plan: a flat stage's passage headers are carried as stored,
      // but a value that is not a whole number is a malformed record wherever the closure selects it.
      val count = headerCount.map(whole(_,Refusal.InvalidRecord,Kind.Passage))
      plan.starts.foreach { _ =>
        // The link's passage is the one whose cumulative stored pieceCount range holds the piece. A link of an origin that
        // has no passage names none.
        val origin = bound.getOrElse(fail(Refusal.MissingLink,Kind.PieceLink))
        val (first,starts) = (origin.first,origin.starts.getOrElse(fail(Refusal.MissingLink,Kind.PieceLink)))
        need(linkPassage.exists(q => q >= first && q-first < starts.size && starts(q-first) <= o && count.exists(c => o < starts(q-first)+c)),Refusal.MissingLink,Kind.PieceLink)
      }
      need(shaped && key != null,Refusal.InvalidRecord,kind)
      need(inline.forall(_ == width),Refusal.InvalidRecord,kind)
      legacy.foreach { (bound,searchOrdinal,searchDims,same) =>
        need(bound,Refusal.InvalidPosting,kind)
        // The nullable search ordinal is its own value. A lineage origin was written by a release that always stores it.
        need(if (d.versioned) searchOrdinal.contains(o) else searchOrdinal.forall(_ == o),Refusal.InvalidPosting,kind)
        if (plan.space.text.isEmpty) need(inline.nonEmpty && searchDims.contains(width) && same.contains(true),Refusal.InvalidPosting,kind)
        else need(inline.isEmpty && searchDims.isEmpty,Refusal.InvalidRecord,kind)
        need(words.exists((bound,same) => bound && same.contains(true)),Refusal.InvalidPosting,kind)
      }
      if (legacy.isEmpty) need(words.isEmpty,Refusal.InvalidPosting,kind)
      val mandatory = d.held || legacy.nonEmpty
      if (plan.space.text.isEmpty) need(!d.held || inline.nonEmpty,Refusal.MissingLink,kind)
      else {
        need(inline.isEmpty,Refusal.InvalidRecord,kind)
        need(!mandatory || ref.nonEmpty,Refusal.MissingLink,kind)
        ref.foreach { (ownerOk,referenceKey,dims) => need(ownerOk && referenceKey == key && dims.contains(width),Refusal.MissingLink,kind) }
      }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Reverse populations of the legacy projection and of the text references

  /** One page of the legacy search rows, by their primary key, each with its chunk, origin, visibility and words row. */
  private[chronicle] def searchPageQuery(s: ReadSession, last: Option[UUID]): Query = {
    val (where,args) = after("s.id",last)
    Query(s"""SELECT s.id,c.id,c.generation,c.ordinal,s.generation,s.ordinal,
        (g.session_id=s.session_id AND g.revision=s.revision AND g.profile=s.profile),g.retired,g.lineage_version IS NOT NULL,
        EXISTS (SELECT 1 FROM ONLY ${s.table(stages)} st WHERE st.generation=s.generation),
        g.lineage IS NULL OR (g.lineage_version IS NULL AND g.lineage=g.id) OR EXISTS (SELECT 1 FROM ONLY ${s.table(intervals)} m WHERE m.origin=s.generation AND m.lineage=g.lineage AND m.kind='piece'
          AND m.since IS NOT NULL AND c.ordinal>=m.lo AND c.ordinal<m.hi),
        EXISTS (SELECT 1 FROM ONLY ${s.table(retirements)} t WHERE t.origin=s.generation AND c.ordinal>=t.piece_lo AND c.ordinal<t.piece_hi),
        EXISTS (SELECT 1 FROM ONLY ${s.table(searchWords)} w WHERE w.id=s.id)
      FROM ONLY ${s.table(searchChunks)} s
      LEFT JOIN LATERAL (SELECT id,generation,ordinal FROM ONLY ${s.table(chunks)} WHERE id=s.id LIMIT 1) c ON true
      LEFT JOIN LATERAL (SELECT id,session_id,revision,profile,retired,lineage,lineage_version FROM ONLY ${s.table(generations)} WHERE id=s.generation LIMIT 1) g ON true
      $where ORDER BY s.id LIMIT ?""",args :+ SearchPage)
  }

  private def searchRows(s: ReadSession, last: Option[UUID]): Option[State] = {
    val kind = Kind.Piece
    val q = searchPageQuery(s,last)
    val page = rows(s,q) { r =>
      val id = uuid(r,1)
      need(uuid(r,2) == id && uuid(r,3) == uuid(r,5) && r.getObject(7) != null && r.getBoolean(7),Refusal.InvalidPosting,kind)
      val ordinal = optInt(r,4).getOrElse(fail(Refusal.InvalidPosting,kind))
      val retired = r.getBoolean(8); val versioned = r.getBoolean(9); val staged = r.getBoolean(10)
      if (!retired && !staged) {
        need(r.getBoolean(11) || r.getBoolean(12),Refusal.InvalidPosting,kind)
        val searchOrdinal = optInt(r,6)
        need(if (versioned) searchOrdinal.contains(ordinal) else searchOrdinal.forall(_ == ordinal),Refusal.InvalidPosting,kind)
      }
      need(r.getBoolean(13),Refusal.InvalidPosting,kind)
      id
    }
    if (page.size < SearchPage) Some(WordRows(None)) else Some(SearchRows(page.lastOption))
  }

  private def wordRows(s: ReadSession, last: Option[UUID]): Option[State] = {
    val kind = Kind.Piece
    val (where,args) = after("w.id",last)
    val page = rows(s,Query(s"""SELECT w.id,s.id,s.generation=w.generation AND s.session_id=w.session_id AND s.revision=w.revision AND s.profile=w.profile,
        c.ordinal=w.ordinal
      FROM ONLY ${s.table(searchWords)} w
      LEFT JOIN LATERAL (SELECT id,generation,session_id,revision,profile FROM ONLY ${s.table(searchChunks)} WHERE id=w.id LIMIT 1) s ON true
      LEFT JOIN LATERAL (SELECT ordinal FROM ONLY ${s.table(chunks)} WHERE id=w.id LIMIT 1) c ON true
      $where ORDER BY w.id LIMIT ?""",args :+ SearchPage)) { r =>
      val id = uuid(r,1)
      need(uuid(r,2) == id && r.getBoolean(3) && r.getBoolean(4),Refusal.InvalidPosting,kind)
      id
    }
    if (page.size < SearchPage) Some(References(None,None)) else Some(WordRows(page.lastOption))
  }

  private def references(s: ReadSession, space: Option[String], last: Option[UUID]): Option[State] = {
    val kind = Kind.Piece
    val current = space.fold(one(s,Query(s"SELECT id FROM ONLY ${s.table("ch_embedding_spaces")} WHERE vector_form=? ORDER BY id LIMIT 1",Seq(StoredVector.Text.form)))(_.getString(1))) { id =>
      Some(id)
    }
    current match {
      case None => None
      case Some(id) =>
        def nextSpace: Option[State] = one(s,Query(s"SELECT id FROM ONLY ${s.table("ch_embedding_spaces")} WHERE vector_form=? AND id>? ORDER BY id LIMIT 1",
          Seq(StoredVector.Text.form,id)))(_.getString(1)).map(n => References(Some(n),None))
        val width = one(s,Query(s"SELECT (descriptor->>3)::integer FROM ONLY ${s.table("ch_embedding_spaces")} WHERE id=?",Seq(id)))(_.getInt(1)).get
        val text = try StoredVector.Text(id,width) catch { case NonFatal(_) => fail(Refusal.InvalidRecord,kind) }
        val ns = quote(one(s,Query("SELECT n.nspname FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='vector'",Seq.empty))(_.getString(1)).get)
        val (where,args) = after("r.chunk",last)
        val q = Query(s"""SELECT r.chunk,c.id,
            pg_catalog.jsonb_typeof(c.value->'text')='string' AND r.text_key=pg_catalog.sha256(pg_catalog.convert_to(c.value->>'text','UTF8')),
            g.profile IS NOT NULL AND p.embedding_space=?,src.owner=r.owner,v.dims=?,g.retired
          FROM ONLY ${s.table(text.pieces)} r
          LEFT JOIN LATERAL (SELECT id,generation,value FROM ONLY ${s.table(chunks)} WHERE id=r.chunk LIMIT 1) c ON true
          LEFT JOIN LATERAL (SELECT session_id,profile,retired FROM ONLY ${s.table(generations)} WHERE id=c.generation LIMIT 1) g ON true
          LEFT JOIN LATERAL (SELECT owner FROM ONLY ${s.table("ch_sources")} WHERE id=g.session_id LIMIT 1) src ON true
          LEFT JOIN LATERAL (SELECT embedding_space FROM ONLY ${s.table("ch_index_profiles")} WHERE profile=g.profile LIMIT 1) p ON true
          LEFT JOIN LATERAL (SELECT $ns.vector_dims(embedding) AS dims FROM ONLY ${s.table(text.vectors)} WHERE owner=r.owner AND text_key=r.text_key LIMIT 1) v ON true
          $where ORDER BY r.chunk LIMIT ?""",Seq[Sql.Param](id,width) ++ args :+ SearchPage)
        val page = rows(s,q) { r =>
          val chunk = uuid(r,1)
          need(uuid(r,2) == chunk,Refusal.MissingLink,kind)
          // A retired origin's payload may still be waiting for collection; identity is not resurrected here.
          if (!r.getBoolean(7)) need(r.getBoolean(3) && r.getBoolean(4) && r.getBoolean(5) && r.getBoolean(6),Refusal.MissingLink,kind)
          chunk
        }
        if (page.size < SearchPage) nextSpace else Some(References(Some(id),page.lastOption))
    }
  }
}

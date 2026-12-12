package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferPublicationSql.*
import PostgresTransferFence.ReadSession
import PostgresTransferBlockSeam.Coordinate
import PostgresTransferOrderSeam.*
import java.sql.ResultSet
import java.util.UUID

/** Order metadata only. Every step is invoked under readFrozen; the caller owns the directory lifecycle. */
private[chronicle] final class PostgresFrozenTransferPublicationOrder(index: Index) {
  import PostgresFrozenTransferPublicationOrder.*

  def partition(s: ReadSession, frozen: Frozen, kind: Kind): Partition = {
    // Each partition depends on at most one physical relation. Share the locked observation within
    // this checked read only, including EOF and each dereference.
    lazy val heap = lockedHeap(s,kind)
    index.partition(frozen,kind,relation => Option.when(heap.identity.relation == relation)(heap.identity))
  }

  def prepare(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = {
    val p = partition(s,frozen,kind)
    p.state match {
      case State.Complete => true
      case state =>
        requirePoints(s,kind)
        val before = state match {
          case State.Preparing(at) => at
          case _ => Frontier.Start
        }
        val step = if (kind == Kind.Piece) preparePieces(s,before)
          else inventory(s,kind,before,p.dependencies,compare=false)
        p.prepare(step)
        step.through == Frontier.End
    }
  }

  def compare(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = {
    val p = partition(s,frozen,kind)
    val before = p.compared
    if (before == Frontier.End) true
    else {
      requirePoints(s,kind)
      val step = kind match {
        case Kind.Generation => generationCensus(s,before,p.dependencies)
        case Kind.Piece => pieceCensus(s,before)
        case _ => inventory(s,kind,before,p.dependencies,compare=true)
      }
      p.compare(step)
      step.through == Frontier.End
    }
  }

  private def inventory(s: ReadSession, kind: Kind, before: Frontier, deps: Set[Heap], compare: Boolean): Step = {
    if (kind == Kind.Interval) return physical(s,before,deps,compare)
    if (native.contains(kind)) requireNative(s,kind)
    val m = if (compare) Comparison else Preparation
    val records = if (compare && native.contains(kind)) childParents(s,kind,before)
    else if (kind == Kind.Span)
      walk(s,passages,Vector("generation","id"),before,m,kind,Ask)(r => ids(uuid(r,1),uuid(r,2)))
    else if (kind == Kind.StagedGeneration && !compare)
      walk(s,stages,Vector("generation"),before,m,kind,Ask)(r => ids(uuid(r,1)))
    else if (kind == Kind.StagedGeneration)
      walk(s,"ch_jobs",Vector("id"),before,m,kind,Ask)(r => ids(uuid(r,1)))
    else walk(s,generations,Vector("id"),before,m,kind,Ask)(r => ids(uuid(r,1)))
    val through = records.lastOption.fold(Frontier.End)(at(m,_))
    val selected = if (compare && kind == Kind.StagedGeneration) records.flatMap(jobStage(s,_)) else records
    val entries = selected.flatMap { anchor =>
      val id = firstId(anchor,kind)
      val g = generation(s,id,kind)
      val st = stage(s,g,kind)
      val keep = retention(g,st,kind)
      kind match {
        case Kind.StagedGeneration => Option.when(keep == Retention.FlatStage)(single(kind,Vector(Part.Id(id)),anchor))
        case Kind.Generation => Option.when(keep.carriesIdentity)(single(kind,Vector(Part.Id(g.session),Part.Id(id)),anchor))
        case _ =>
          Option.when(childEligible(kind,g,keep) && (compare || nonempty(s,kind,anchor,keep)))(parentEntry(kind,anchor))
      }
    }
    Step(before,through,entries,Vector.empty,Set.empty)
  }

  private def jobStage(s: ReadSession, job: Address): Option[Address] = {
    val kind = Kind.StagedGeneration
    val id = firstId(job,kind)
    val run = one(s,Query(s"SELECT run_id FROM ONLY ${s.table("ch_jobs")} WHERE id=? AND state='Queued'",Seq(id)))(uuid(_,1))
    run.flatMap { r =>
      one(s,Query(s"SELECT generation FROM ONLY ${s.table(stages)} WHERE job_id=? AND run_id=? AND generation<>run_id",Seq(id,r)))(r => ids(uuid(r,1)))
    }
  }

  /** Independent base walk: jump between actual leading keys of the child relation in reverse order.
    * Unlike preparation, this does not rely on the generation/passages scan finding each emitting parent. */
  private def childParents(s: ReadSession, kind: Kind, before: Frontier): Vector[Address] = {
    enableSeeks(s)
    val c = native(kind)
    val cols = c.columns.dropRight(1)
    val ordered = cols.map(_ + " DESC").mkString(",")
    var after = before match {
      case Frontier.Start => None
      case Frontier.At(Comparison,a,None,None) => Some(a)
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(kind))
    }
    val parents = Vector.newBuilder[Address]
    var n = 0; var more = true
    while (n < Ask && more) {
      val seek = after.fold("")(_ => s"WHERE (${cols.mkString(",")})<(${cols.map(_ => "?").mkString(",")})")
      after = one(s,Query(s"SELECT ${cols.mkString(",")} FROM ONLY ${s.table(c.table)} $seek ORDER BY $ordered LIMIT 1",
        after.toVector.flatMap(parameters))) { row =>
        ids(cols.indices.map(i => uuid(row,i+1))*)
      }
      after.foreach(parents += _)
      more = after.nonEmpty; n += 1
    }
    parents.result()
  }

  // The origin of a nonretired pin is retained once, including carried content even when the head has replaced
  // it. An explicit rebuild retires all earlier versions together and may leave an arbitrary deleted prefix.
  // Its identity is retained but its collector's remaining payload is not a publication.
  def childEligible(kind: Kind, g: Generation, keep: Retention): Boolean = {
    if (!keep.carriesChildren) false
    else if (kind == Kind.LineageTag) g.lineage.contains(g.id) && g.version.nonEmpty
    else if (kind == Kind.TagDelta) keep == Retention.FlatStage
    else true
  }

  private def walk(s: ReadSession, relation: String, columns: Vector[String], before: Frontier, mode: Int, kind: Kind, ask: Int)
    (decode: ResultSet => Address): Vector[Address] = {
    val ordered = Ordered(relation,columns)
    requireOrders(s,Vector(ordered))
    val args = before match {
      case Frontier.Start => Vector.empty
      case Frontier.At(w,a,None,None) if w == mode && a.tuple.isEmpty && a.parts.size == columns.size => parameters(a)
      case Frontier.At(w,a,None,None) if w == mode && mode >= Heads && mode <= FlatPieces && a.parts.isEmpty && a.tuple.isEmpty => Vector.empty
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(kind))
    }
    val reverse = mode == Comparison
    val op = if (reverse) "<" else ">"
    val tail = if (args.isEmpty) "" else s"WHERE (${ordered.orderBy})$op(${args.map(_ => "?").mkString(",")})"
    val order = columns.map(c => if (reverse) s"$c DESC" else c).mkString(",")
    rows(s,Query(s"SELECT ${ordered.orderBy} FROM ONLY ${s.table(relation)} $tail ORDER BY $order LIMIT ?",args :+ ask))(decode)
  }

  private def nonempty(s: ReadSession, kind: Kind, parent: Address, keep: Retention): Boolean = {
    val c = if (kind == Kind.Piece && keep == Retention.FlatStage) flatPieces else native(kind)
    val predicate = c.columns.dropRight(1).map(_ + "=?").mkString(" AND ")
    one(s,Query(s"SELECT 1 FROM ONLY ${s.table(c.table)} WHERE $predicate LIMIT 1",parameters(parent)))(_ => true).nonEmpty
  }

  private def preparePieces(s: ReadSession, before: Frontier): Step = {
    requireNative(s,Kind.Piece)
    enableSeeks(s)
    val consumed = before match {
      case Frontier.Start => None
      case Frontier.At(Preparation,a,None,None) => Some(a)
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(Kind.Piece))
    }
    val inOrigin = consumed.filter(_.parts.size == 2)
    val afterOrigin = consumed.map(a => ids(firstId(a,Kind.Piece)))
    val origin = inOrigin.map(firstId(_,Kind.Piece)).orElse {
      val from = afterOrigin.fold[Frontier](Frontier.Start)(at(Preparation,_))
      walk(s,generations,Vector("id"),from,Preparation,Kind.Piece,1)(r => ids(uuid(r,1))).headOption.map(firstId(_,Kind.Piece))
    }
    val (to,entries) = origin match {
      case None => Frontier.End -> Vector.empty
      case Some(id) =>
        val anchor = ids(id)
        val g = generation(s,id,Kind.Piece)
        val keep = retention(g,stage(s,g,Kind.Piece),Kind.Piece)
        if (!keep.carriesChildren) at(Preparation,anchor) -> Vector.empty
        else {
          val cut = inOrigin.map(a => a.parts(1) match {
            case Coordinate.Number(n) => Math.toIntExact(n)
            case _ => throw TransferFailure(Refusal.JournalDivergence,Some(Kind.Piece))
          })
          val linked = keep == Retention.FlatStage
          val candidates = rows(s,piecePrefixQuery(s,id,cut,Ask+1,linked))(r => r.getInt(1) -> uuid(r,2))
          if (linked) candidates.foreach { (ordinal,chunk) =>
            val actual = one(s,Query(s"SELECT ordinal FROM ONLY ${s.table(chunks)} WHERE id=? AND generation=?",Seq(chunk,id)))(_.getInt(1))
            requireRead(actual.contains(ordinal),Refusal.MissingLink,Kind.Piece)
          }
          requireRead(!candidates.zip(candidates.drop(1)).exists((a,b) => a._1 == b._1),Refusal.InvalidDensity,Kind.Piece)
          if (candidates.size > Ask) at(Preparation,Address(anchor.parts :+ Coordinate.Number(candidates(Ask-1)._1),None)) -> Vector.empty
          else at(Preparation,anchor) -> Option.when(candidates.nonEmpty || inOrigin.nonEmpty)(parentEntry(Kind.Piece,anchor)).toVector
        }
    }
    Step(before,to,entries,Vector.empty,Set.empty)
  }

  private def physical(s: ReadSession, before: Frontier, deps: Set[Heap], compare: Boolean): Step = {
    val kind = Kind.Interval
    val current = lockedHeap(s)
    val heap = deps.headOption.getOrElse(current)
    requireRead(deps.size <= 1 && heap.identity == current.identity,Refusal.SourceChanged,kind)
    val mode = if (compare) Comparison else Preparation
    val nextBlock = before match {
      case Frontier.Start => if (compare) heap.horizonBlocks-1 else 0L
      case Frontier.At(w,a,None,Some(h)) if w == mode && h == heap => a.parts match {
        case Vector(Coordinate.Number(n)) => n
        case _ => throw TransferFailure(Refusal.JournalDivergence,Some(kind))
      }
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(kind))
    }
    if (nextBlock < 0 || nextBlock >= heap.horizonBlocks) Step(before,Frontier.End,Vector.empty,Vector.empty,Set(heap))
    else {
      // A single heap block; no order over the relation and no cut inside the range. The fixed row layout
      // fits at most Bounds.Production.records tuples per block on this server (checked by the extra row).
      enableSeeks(s)
      val candidates = rows(s,heapBlock(s,nextBlock)) { r =>
        val row = interval(r)
        val slot = r.getInt(11)
        row -> Address(Vector.empty,Some(TupleAt(heap,nextBlock,slot)))
      }
      requireRead(candidates.size <= Bounds.Production.records,Refusal.Limit,kind)
      val entries = candidates.collect {
        case (row,loc) if (if (compare) intervalObligation(s,row) else intervalRetained(s,row,_ => ())) => single(kind,fixedParts(key(row)),loc)
      }
      val through = Frontier.At(mode,Address(Vector(Coordinate.Number(nextBlock+(if (compare) -1 else 1))),None),None,Some(heap))
      Step(before,through,entries,Vector.empty,Set(heap))
    }
  }

  /** The flat arm's existence obligation comes from an authoritative queued run and its first linked
    * child, not from chunks the abandoned/staged writer left in that generation. */
  private def pieceCensus(s: ReadSession,before: Frontier): Step = {
    val kind = Kind.Piece
    requireNative(s,kind)
    val (base,mode) = before match {
      case Frontier.At(FlatPieces,a,None,None) =>
        walk(s,"ch_jobs",Vector("id"),before,FlatPieces,kind,Ask)(r => ids(uuid(r,1))) -> FlatPieces
      case _ => childParents(s,kind,before) -> Comparison
    }
    val entries = if (mode == Comparison) base.flatMap { anchor =>
      val g = generation(s,firstId(anchor,kind),kind)
      Option.when(!g.retired && stage(s,g,kind).isEmpty)(parentEntry(kind,anchor))
    } else base.flatMap(jobStage(s,_)).flatMap { anchor =>
      val id = firstId(anchor,kind)
      val flat = one(s,Query(s"SELECT lineage IS NULL AND lineage_version IS NULL AND NOT retired FROM ONLY ${s.table(generations)} WHERE id=?",Seq(id)))(_.getBoolean(1))
      Option.when(flat.contains(true) && nonempty(s,kind,anchor,Retention.FlatStage))(parentEntry(kind,anchor))
    }
    val through = base.lastOption.map(at(mode,_)).getOrElse {
      if (mode == FlatPieces) Frontier.End else at(FlatPieces,Address(Vector.empty,None))
    }
    Step(before,through,entries,Vector.empty,Set.empty)
  }

  /** Heads and queued jobs are roots. For versioned history the child cut supplies its parent;
    * a terminal cut of a replaced lineage supplies its own pin. Flat history has no such root. */
  private def generationCensus(s: ReadSession, before: Frontier, deps: Set[Heap]): Step = {
    val kind = Kind.Generation
    val sources = s.table("ch_sources"); val gens = s.table(generations); val staged = s.table(stages)
    val arm = before match {
      case Frontier.Start => Heads
      case Frontier.At(mode,_,None,None) if mode >= Heads && mode <= History => mode
      case Frontier.At(FlatHistory,_,None,_) => return flatGenerationCensus(s,before,deps)
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(kind))
    }
    val relation = arm match { case Heads => "ch_sources"; case Jobs => "ch_jobs"; case _ => lineageRows }
    val column = if (arm == History) "generation" else "id"
    val base = walk(s,relation,Vector(column),before,arm,kind,Ask)(r => ids(uuid(r,1)))
    val entries = base.flatMap { anchor =>
      val id = firstId(anchor,kind)
      arm match {
        case Heads =>
          val head = found(s,Query(s"SELECT published FROM ONLY $sources WHERE id=?",Seq(id)),kind)(r => Option(uuid(r,1)))
          head.toVector.map { current =>
            val valid = one(s,Query(s"""SELECT NOT retired AND session_id=? AND
              NOT EXISTS (SELECT 1 FROM ONLY $staged WHERE generation=g.id) FROM ONLY $gens g WHERE id=?""",Seq(id,current)))(_.getBoolean(1))
            requireRead(valid.contains(true),Refusal.ManifestMismatch,kind)
            single(kind,Vector(Part.Id(id),Part.Id(current)),ids(current))
          }
        case Jobs => jobStage(s,anchor).toVector.flatMap { selected =>
          val g = firstId(selected,kind)
          val (session,flat,version,head) = found(s,Query(s"""SELECT g.session_id,g.lineage IS NULL AND NOT g.retired,g.lineage_version IS NOT NULL,s.published=g.id
            FROM ONLY $gens g JOIN ONLY $sources s ON s.id=g.session_id WHERE g.id=?""",Seq(g)),kind)(r => (uuid(r,1),r.getBoolean(2),r.getBoolean(3),r.getBoolean(4)))
          requireRead(!version && !head,Refusal.UnrepresentableStaging,kind)
          Option.when(flat)(single(kind,Vector(Part.Id(session),Part.Id(g)),selected)).toVector
        }
        case _ => historicalCut(s,id)
      }
    }
    val through = base.lastOption.map(at(arm,_)).getOrElse {
      at(if (arm == History) FlatHistory else arm+1,Address(Vector.empty,None))
    }
    Step(before,through,entries,Vector.empty,Set.empty)
  }

  private def historicalCut(s: ReadSession,id: UUID): Vector[Entry] = {
    val k = Kind.Generation; val g = s.table(generations); val cuts = s.table(lineageRows)
    val st = s.table(stages); val sources = s.table("ch_sources")
    val (session,lineage,version,parent,isHead,unstaged) = found(s,Query(s"""SELECT v.session_id,v.lineage,v.lineage_version,c.parent,
      src.published=v.id,NOT EXISTS (SELECT 1 FROM ONLY $st WHERE generation=v.id)
      FROM ONLY $cuts c JOIN ONLY $g v ON v.id=c.generation JOIN ONLY $sources src ON src.id=v.session_id
      WHERE c.generation=?""",Seq(id)),k,Refusal.ManifestMismatch) { r =>
      (uuid(r,1),Option(uuid(r,2)),int(r,3),Option(uuid(r,4)),r.getBoolean(5),r.getBoolean(6))
    }
    version.toVector.flatMap { v =>
      val root = lineage.getOrElse(throw TransferFailure(Refusal.ManifestMismatch,Some(k)))
      requireRead(unstaged && (if (v == 0) root == id && parent.isEmpty else parent.nonEmpty),Refusal.ManifestMismatch,k)
      val previous = parent.flatMap { idFromCut =>
        val (valid,head) = found(s,Query(s"""SELECT p.session_id=? AND p.lineage=? AND p.lineage_version=?
          AND NOT EXISTS (SELECT 1 FROM ONLY $st WHERE generation=p.id),src.published=p.id
          FROM ONLY $g p JOIN ONLY $cuts c ON c.generation=p.id JOIN ONLY $sources src ON src.id=p.session_id WHERE p.id=?""",
          Seq(session,root,v-1,idFromCut)),k,Refusal.ManifestMismatch)(r => r.getBoolean(1) -> r.getBoolean(2))
        requireRead(valid,Refusal.ManifestMismatch,k)
        Option.when(!head)(single(k,Vector(Part.Id(session),Part.Id(idFromCut)),ids(idFromCut)))
      }
      val next = if (v == Int.MaxValue) None else one(s,Query(s"""SELECT c.parent=? AND v.session_id=?
        FROM ONLY $g v LEFT JOIN ONLY $cuts c ON c.generation=v.id WHERE v.lineage=? AND v.lineage_version=?""",
        Seq(id,session,root,v+1)))(_.getBoolean(1))
      requireRead(next.forall(identity),Refusal.ManifestMismatch,k)
      previous.toVector ++ Option.when(next.isEmpty && !isHead)(single(k,Vector(Part.Id(session),Part.Id(id)),ids(id)))
    }
  }

  /** A replaced flat publication can outlive its retirement receipt and has no lineage cut. Use the same
    * bounded heap walk as intervals: independent of the preparation ID index and predicate, not of the heap. */
  private def flatGenerationCensus(s: ReadSession,before: Frontier,deps: Set[Heap]): Step = {
    val k = Kind.Generation
    val current = lockedHeap(s,k)
    val heap = deps.headOption.getOrElse(current)
    requireRead(deps.size <= 1 && heap.identity == current.identity,Refusal.SourceChanged,k)
    val block = before match {
      case Frontier.At(FlatHistory,Address(Vector(),None),None,None) => 0L
      case Frontier.At(FlatHistory,Address(Vector(Coordinate.Number(n)),None),None,Some(h)) if h == heap => n
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(k))
    }
    if (block >= heap.horizonBlocks) Step(before,Frontier.End,Vector.empty,Vector.empty,Set(heap))
    else {
      enableSeeks(s)
      val candidates = rows(s,flatHeapBlock(s,block))(r => (uuid(r,1),uuid(r,2),r.getBoolean(3)))
      requireRead(candidates.size <= Bounds.Production.records,Refusal.Limit,k)
      val entries = candidates.filter(_._3).flatMap { (id,session,_) =>
        val stageExists = one(s,Query(s"SELECT 1 FROM ONLY ${s.table(stages)} WHERE generation=?",Seq(id)))(_ => true).nonEmpty
        val isHead = found(s,Query(s"SELECT published=? FROM ONLY ${s.table("ch_sources")} WHERE id=?",Seq(id,session)),k,Refusal.ManifestMismatch)(_.getBoolean(1))
        Option.when(!stageExists && !isHead)(single(k,Vector(Part.Id(session),Part.Id(id)),ids(id)))
      }
      val through = Frontier.At(FlatHistory,Address(Vector(Coordinate.Number(block+1)),None),None,Some(heap))
      Step(before,through,entries,Vector.empty,Set(heap))
    }
  }

  /** A physical census obtains the locator, not eligibility. A real pinned version at the lower cut owns
    * the interval. Independently resolve both cuts and the origin to authoritative version rows. */
  private def intervalObligation(s: ReadSession,row: Record.Interval): Boolean = row.since.exists { since =>
    val k = Kind.Interval; val g = s.table(generations); val nativeCuts = s.table(lineageRows); val st = s.table(stages)
    def cut(version: Int): (UUID,Boolean) = found(s,Query(s"""SELECT v.session_id,v.retired FROM ONLY $g v
      JOIN ONLY $nativeCuts c ON c.generation=v.id WHERE v.lineage=? AND v.lineage_version=?
      AND NOT EXISTS (SELECT 1 FROM ONLY $st WHERE generation=v.id)""",Seq(row.lineage,version)),k,Refusal.InvalidInterval)(r => uuid(r,1) -> r.getBoolean(2))
    val (session,retired) = cut(since)
    if (retired) false
    else {
      row.until.foreach { end => requireRead(cut(end) == (session -> false),Refusal.InvalidInterval,k) }
      (Vector(row.origin) ++ row.stagedBy).distinct.foreach { id =>
        val authorized = one(s,Query(s"""SELECT NOT retired AND session_id=? AND lineage=? AND lineage_version<=?
          AND NOT EXISTS (SELECT 1 FROM ONLY $st WHERE generation=v.id) FROM ONLY $g v WHERE id=?""",Seq(session,row.lineage,since,id)))(_.getBoolean(1))
        requireRead(authorized.contains(true),Refusal.InvalidInterval,k)
      }
      true
    }
  }

  def intervalRetained(s: ReadSession,row: Record.Interval,admitMeta: Long => Unit): Boolean = {
    val k = Kind.Interval
    val root = generation(s,row.lineage,k,admitMeta)
    val origin = if (row.lineage == row.origin) root else generation(s,row.origin,k,admitMeta)
    if (row.since.isEmpty || root.retired) false // unpublished ranges; or a whole lineage retired by a rebuild
    else {
      requireRead(!origin.retired && origin.session == root.session && origin.lineage.contains(root.id) &&
        origin.version.exists(_ <= row.since.get) && root.lineage.contains(root.id) && root.version.nonEmpty,Refusal.InvalidInterval,k)
      row.stagedBy.foreach { id =>
        val staged = generation(s,id,k,admitMeta)
        requireRead(!staged.retired && staged.session == root.session && staged.lineage.contains(root.id) &&
          staged.version.exists(_ <= row.since.get),Refusal.InvalidInterval,k)
      }
      val versions = s.table(generations)
      requireRead(one(s,Query(s"SELECT 1 FROM ONLY $versions WHERE lineage=? AND lineage_version=?",Seq(root.id,row.since.get)))(_ => true).nonEmpty,
        Refusal.InvalidInterval,k)
      true
    }
  }
}

private[chronicle] object PostgresFrozenTransferPublicationOrder {
  private val Preparation = 0
  private val Comparison = 1
  private val Heads = 2
  private val Jobs = 3
  private val History = 4
  private val FlatPieces = 5
  private val FlatHistory = 6
  private val Ask = 24
  def enableSeeks(s: ReadSession): Unit = {
    Sql.exec(s.connection,"SET LOCAL enable_seqscan=off")
    Sql.exec(s.connection,"SET LOCAL enable_bitmapscan=off")
    Sql.exec(s.connection,"SET LOCAL enable_sort=off")
  }
  def parameters(a: Address): Vector[Sql.Param] = a.parts.map {
    case Coordinate.Id(u) => u
    case Coordinate.Number(n) => n
    case Coordinate.Hash(d) => d.hex
  }
  def ids(values: UUID*): Address = Address(values.map[Component](Coordinate.Id(_)).toVector,None)
  def firstId(a: Address,kind: Kind): UUID = a.parts.headOption match {
    case Some(Coordinate.Id(id)) => id
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
  }
  private def fixedParts(key: Key): Vector[FixedPart] = key.parts.map {
    case p: FixedPart => p
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(key.kind))
  }
  private def at(mode: Int, a: Address): Frontier = Frontier.At(mode,a,None,None)
  private def single(kind: Kind, parts: Vector[FixedPart], locator: Address): Entry = Entry(Span.One(Identity.Fixed(kind,parts)),locator)
  def parentEntry(kind: Kind, locator: Address): Entry = {
    import ChildColumn.*
    val suffix = kind match {
      case Kind.Passage | Kind.Piece => Vector(Number,Id)
      case Kind.Span | Kind.Context => Vector(Number)
      case Kind.PieceLink => Vector(Id)
      case Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta => Vector(Text)
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
    val parts = locator.parts.map[FixedPart] {
      case Coordinate.Id(id) => Part.Id(id)
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
    Entry(Span.Parent(Identity.Fixed(kind,parts),suffix),locator)
  }
  def start(e: Entry, kind: Kind): Key = e.span match {
    case Span.One(Identity.Fixed(k,parts)) if kind == k => Key(k,parts)
    case Span.Parent(Identity.Fixed(k,parts),_) if kind == k && e == parentEntry(kind,e.locator) => Key(k,parts)
    case _ => throw TransferFailure(Refusal.ManifestMismatch,Some(kind))
  }
  def flatHeapBlock(s: ReadSession,b: Long): Query = {
    Sql.exec(s.connection,"SET LOCAL enable_tidscan=on")
    // Do not let a discriminator predicate drive an index scan outside this block.
    Query(s"""SELECT id,session_id,lineage_version IS NULL FROM ONLY ${s.table(generations)}
      WHERE ctid >= ?::tid AND ctid < ?::tid LIMIT ?""",Seq(s"($b,0)",s"(${b+1},0)",Bounds.Production.records+1))
  }
  def heapBlock(s: ReadSession,b: Long): Query = Query(s"""SELECT $intervalColumns,
    split_part(trim(both '()' FROM ctid::text),',',2)::integer FROM ONLY ${s.table(intervals)}
    WHERE ctid >= ?::tid AND ctid < ?::tid LIMIT ?""",Seq(s"($b,0)",s"(${b+1},0)",Bounds.Production.records+1))
  def piecePrefixQuery(s: ReadSession,id: UUID,after: Option[Int],limit: Int,linked: Boolean = false): Query = {
    val (table,ordinal,idColumn) = if (linked) (pieces,"piece_ordinal","chunk_id") else (chunks,"ordinal","id")
    val range = if (after.nonEmpty) s"AND $ordinal>?" else ""
    Query(s"SELECT $ordinal,$idColumn FROM ONLY ${s.table(table)} WHERE generation=? $range ORDER BY $ordinal LIMIT ?",
      Vector[Sql.Param](id) ++ after :+ limit)
  }
  def piecePrefix(s: ReadSession,id: UUID,after: Option[Int],limit: Int): Vector[(Int,UUID)] =
    rows(s,piecePrefixQuery(s,id,after,limit))(r => r.getInt(1) -> uuid(r,2))
}

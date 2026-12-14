package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferBatch.{Admission,Candidate,Charge,Matches,NativePrefix,Obligation,Outcome,Suffix}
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

  def prepare(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = prepareReported(s,frozen,kind)._1

  def prepareReported(s: ReadSession,frozen: Frozen,kind: Kind): (Boolean,Option[PieceOrderReport]) = {
    val p = partition(s,frozen,kind)
    p.state match {
      case State.Complete => (true,None)
      case state =>
        requirePoints(s,kind)
        val before = state match {
          case State.Preparing(at) => at
          case _ => Frontier.Start
        }
        val (step,report) = kind match {
          case Kind.Piece =>
            val (batch,work) = preparePieces(s,before)
            batch -> Some(work)
          case Kind.PieceLink | Kind.Span => prepareParents(s,kind,before) -> None
          case _ => inventory(s,kind,before,p.dependencies,compare=false) -> None
        }
        p.prepare(step)
        (step.through == Frontier.End,report)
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
        case Kind.PieceLink | Kind.Span => compareParents(s,kind,before)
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

  private def ancestry(s: ReadSession, kind: Kind, before: Frontier, relation: String, columns: Vector[String], mode: Int,
    ask: Int): NativePrefix[Address] = {
    val after = logicalCut(before,mode,columns.size,kind)
    val args = after.toVector.flatMap(parameters)
    val seek = if (args.isEmpty) "" else s"WHERE (${columns.mkString(",")})>(${args.map(_ => "?").mkString(",")})"
    val order = columns.mkString(",")
    prefix(rows(s,Query(s"SELECT $order FROM ONLY ${s.table(relation)} $seek ORDER BY $order LIMIT ?",args :+ (ask+1))) { r =>
      checkedIds(r,columns.size,kind)
    },ask)
  }

  /** A loose reverse index scan, one indexed leading-key jump per iteration, not DISTINCT over children. */
  private def reverseParents(s: ReadSession, kind: Kind, before: Frontier): NativePrefix[Address] = {
    val c = native(kind)
    val columns = c.columns.dropRight(1)
    val names = columns.mkString(",")
    val table = s.table(c.table)
    val after = logicalCut(before,Comparison,columns.size,kind)
    val args = after.toVector.flatMap(parameters)
    val initial = if (args.isEmpty) "" else s"WHERE ($names)<(${args.map(_ => "?").mkString(",")})"
    val tuple = columns.map("p." + _).mkString(",")
    val order = columns.map(_ + " DESC").mkString(",")
    val q = Query(s"""WITH RECURSIVE parents($names,depth) AS (
      (SELECT $names,1 FROM ONLY $table $initial ORDER BY $order LIMIT 1)
      UNION ALL
      SELECT child.*,p.depth+1 FROM parents p CROSS JOIN LATERAL (
        SELECT $names FROM ONLY $table WHERE ($names)<($tuple) ORDER BY $order LIMIT 1
      ) child WHERE p.depth < ?
    ) SELECT $names FROM parents ORDER BY depth""",args :+ (ParentAsk+1))
    prefix(rows(s,q)(checkedIds(_,columns.size,kind)),ParentAsk)
  }

  /** Keys have already been selected. Preserve zero/one(actual)/multiple separately for each input,
    * even if a point is missing. No profile, format, stage resume JSON or child payload is returned here. */
  private def rootCandidates(s: ReadSession, kind: Kind, keys: Vector[Address]): Vector[Candidate[Root,UUID]] = {
    if (keys.isEmpty) return Vector.empty
    val requested = keys.map(firstId(_,kind))
    val values = requested.map(_ => "(?::uuid,?::int)").mkString(",")
    val bind = requested.zipWithIndex.flatMap((id,n) => Vector[Sql.Param](id,n))
    val size = charge(accountFieldBytes("profile"),accountFieldBytes("passage_format"))
    val q = Query(s"""WITH asked(id,slot) AS (VALUES $values)
      SELECT a.slot,g.id,g.retired,g.lineage,g.version,g.bytes,st.generation,g.raw,j.bytes
      FROM asked a LEFT JOIN LATERAL (
        SELECT id,retired,lineage IS NOT NULL AS lineage,lineage_version IS NOT NULL AS version,
          $size AS bytes,${textBytes("profile")}+${textBytes("passage_format")} AS raw
        FROM ONLY ${s.table(generations)} WHERE id=a.id LIMIT 2
      ) g ON true LEFT JOIN LATERAL (
        SELECT generation,job_id FROM ONLY ${s.table(stages)} WHERE generation=g.id LIMIT 2
      ) st ON true LEFT JOIN LATERAL (
        SELECT ${textBytes("profile")} AS bytes FROM ONLY ${s.table("ch_jobs")} WHERE id=st.job_id LIMIT 2
      ) j ON true""",bind)
    val evidence = rows(s,q) { r =>
      (r.getInt(1), Option(uuid(r,2)), r.getBoolean(3), r.getBoolean(4), r.getBoolean(5),
        r.getLong(6), Option(uuid(r,7)), r.getLong(8), r.getLong(9))
    }.groupBy(_._1)
    keys.zipWithIndex.map { (key,n) =>
      val obs = evidence.getOrElse(n,Vector.empty)
      val expected = requested(n)
      val root = obs.headOption match {
        case Some((_,_,retired,lineage,version,bytes,staged,raw,job)) => Root(key,retired,lineage,version,bytes,staged.nonEmpty,raw,job)
        case None => Root(key,false,false,false,0L,false,0L,0L)
      }
      val required = Obligation(expected,true,pointMatches(obs.flatMap(_._2)))
      val optional = Obligation(expected,false,pointMatches(obs.flatMap(_._7)))
      Candidate(root,Charge(root.nativeBytes,root.stagedBackend,0L),Vector(required,optional))
    }
  }

  private def admitRoots(s: ReadSession, kind: Kind, keys: Vector[Address], budget: OrderBudget): Vector[Root] = {
    val candidates = rootCandidates(s,kind,keys)
    val spare = if (kind == Kind.Piece) 4*PositionBytes else 0L
    val leading = candidates.takeWhile(c => budget.admit(c.charge,spare))
    val admitted: Admission[Root,UUID] = if (leading.nonEmpty || candidates.isEmpty) Admission.Prefix(leading)
      else Admission.Singleton(candidates.head)
    val retained = admitted match {
      case Admission.Prefix(selected) => selected
      case Admission.Singleton(first) =>
        // A singleton still proves the existing generation metadata limit, but does not load
        // its text. Reserve the stage's backend equality operands, not expanded renderer output.
        requireRead(budget.admit(Charge(0L,first.position.stagedBackend,0L),spare),Refusal.Limit,kind)
        Vector(first)
    }
    retained.map { candidate =>
      prove(candidate.obligations,kind)
      requireRead(candidate.position.nativeBytes >= 0 && candidate.position.nativeBytes <= NativeBytes,Refusal.Limit,kind)
      candidate.position
    }
  }

  private def keepRoot(s: ReadSession, root: Root, kind: Kind): Retention = {
    if (root.staged) {
      val current = checkedStage(s,root,kind)
      requireRead(!root.version,Refusal.UnrepresentableStaging,kind)
      if (!current || root.retired) Retention.Scratch
      else if (root.lineage) Retention.RedoStage else Retention.FlatStage
    } else {
      requireRead(root.lineage || !root.version,Refusal.InvalidRecord,kind)
      if (root.retired) Retention.Retired else Retention.Published
    }
  }

  /** The order-only projection of the stage proof: apply the same job/run, scope and head checks
    * as `PublicationSql.stage`, without materializing either profile in JDBC. The equality is
    * needed only for a current stage, and its operands were charged by admission. */
  private def checkedStage(s: ReadSession,root: Root,kind: Kind): Boolean = {
    val origin = firstId(root.key,kind)
    val current = "st.run_id<>st.generation AND j.run_id=st.run_id AND j.state='Queued'"
    val q = Query(s"""WITH selected AS MATERIALIZED (
      SELECT generation,job_id,run_id FROM ONLY ${s.table(stages)} WHERE generation=? LIMIT 2
    ) SELECT st.generation,g.id,st.job_id,j.id,($current),j.state='Running',h.present,
      CASE WHEN $current THEN j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile AND g.run_id=st.run_id
        ELSE false END
    FROM selected st LEFT JOIN LATERAL (
      SELECT id,session_id,revision,profile,run_id FROM ONLY ${s.table(generations)} WHERE id=st.generation LIMIT 2
    ) g ON true LEFT JOIN LATERAL (
      SELECT id,run_id,state,session_id,revision,profile FROM ONLY ${s.table("ch_jobs")} WHERE id=st.job_id LIMIT 2
    ) j ON true LEFT JOIN LATERAL (
      SELECT true AS present FROM ONLY ${s.table("ch_sources")} WHERE id=g.session_id AND published=g.id LIMIT 1
    ) h ON true""",Seq(origin))
    val proof = rows(s,q)(r => (uuid(r,1),Option(uuid(r,2)),uuid(r,3),Option(uuid(r,4)),
      r.getBoolean(5),r.getBoolean(6),r.getBoolean(7),r.getBoolean(8)))
    prove(Vector(Obligation(origin,true,pointMatches(proof.map(_._1))),
      Obligation(origin,true,pointMatches(proof.flatMap(_._2)))),kind)
    val (_,_,job,actual,isCurrent,running,published,scope) = proof.head
    prove(Vector(Obligation(job,true,pointMatches(actual.toVector))),kind)
    requireRead(!running,Refusal.LiveWork,kind)
    requireRead(!published,Refusal.UnrepresentableStaging,kind)
    requireRead(!isCurrent || scope,Refusal.InvalidRecord,kind)
    isCurrent
  }

  private def prepareParents(s: ReadSession, kind: Kind, before: Frontier): Step = {
    requireNative(s,kind)
    val budget = new OrderBudget(kind)
    val base = if (kind == Kind.Span) ancestry(s,kind,before,passages,Vector("generation","id"),Preparation,ParentAsk)
      else ancestry(s,kind,before,generations,Vector("id"),Preparation,ParentAsk)
    val selected = admitRoots(s,kind,base.positions,budget)
    val eligible = selected.filter(keepRoot(s,_,kind).carriesChildren).map(_.key)
    val entries = firstChildren(s,kind,eligible).map(parentEntry(kind,_))
    Step(before,through(Preparation,base,selected,Frontier.End),entries,Vector.empty,Set.empty)
  }

  private def firstChildren(s: ReadSession, kind: Kind, eligible: Vector[Address]): Vector[Address] = {
    if (eligible.isEmpty) return Vector.empty
    val c = native(kind)
    val columns = c.columns.dropRight(1)
    val placeholders = (Vector("?::int") ++ columns.map(_ => "?::uuid")).mkString("(",",",")")
    val values = eligible.map(_ => placeholders).mkString(",")
    val bind = eligible.zipWithIndex.flatMap((key,slot) => Vector[Sql.Param](slot) ++ parameters(key))
    val predicate = columns.map(col => s"$col=i.$col").mkString(" AND ")
    val q = Query(s"""WITH admitted(slot,${columns.mkString(",")}) AS (VALUES $values)
      SELECT i.slot,h.present FROM admitted i LEFT JOIN LATERAL (
        SELECT true AS present FROM ONLY ${s.table(c.table)} WHERE $predicate ORDER BY ${c.columns.last} LIMIT 1
      ) h ON true""",bind)
    val actual = rows(s,q)(r => r.getInt(1) -> r.getBoolean(2)).sortBy(_._1)
    requireRead(actual.map(_._1) == eligible.indices.toVector,Refusal.MissingLink,kind)
    actual.collect { case (slot,true) => eligible(slot) }
  }

  private def compareParents(s: ReadSession, kind: Kind, before: Frontier): Step = {
    requireNative(s,kind)
    val budget = new OrderBudget(kind)
    val base = reverseParents(s,kind,before)
    val selected = admitRoots(s,kind,base.positions,budget)
    val entries = selected.collect { case root if keepRoot(s,root,kind).carriesChildren => parentEntry(kind,root.key) }
    Step(before,through(Comparison,base,selected,Frontier.End),entries,Vector.empty,Set.empty)
  }

  private def preparePieces(s: ReadSession,before: Frontier): (Step,PieceOrderReport) = {
    val kind = Kind.Piece
    requireNative(s,kind)
    val budget = new OrderBudget(kind)
    val (after,cut) = pieceCut(before)
    val tail = ancestry(s,kind,after.fold[Frontier](Frontier.Start)(id => at(Preparation,ids(id))),generations,
      Vector("id"),Preparation,ParentAsk-cut.size)
    val keys = cut.map(p => ids(p.origin)).toVector ++ tail.positions
    val selected = admitRoots(s,kind,keys,budget)
    val entries = Vector.newBuilder[Entry]
    var done = 0
    var consumedOrdinals = 0
    var lastChild = Option.empty[PiecePosition]
    var partial = Option.empty[PiecePosition]
    while (done < selected.size && partial.isEmpty && budget.slots >= 2) {
      val root = selected(done)
      val saved = if (done == 0) cut else None
      val origin = firstId(root.key,kind)
      val keep = keepRoot(s,root,kind)
      requireRead(saved.isEmpty || keep.carriesChildren,Refusal.JournalDivergence,kind)
      if (!keep.carriesChildren) done += 1
      else {
        val linked = keep == Retention.FlatStage
        if (linked) requireFlatOrdinals(s,origin,budget)
        saved.foreach(p => verifyPiece(s,p,linked,budget))
        val ask = budget.slots
        val query = piecePrefixQuery(s,origin,saved.map(_.ordinal),ask,linked)
        val observed = budget.probe(ask)(readPieces(s,origin,linked,query))
        requireRead(!observed.iterator.zip(observed.iterator.drop(1)).exists((a,b) => a.ordinal == b.ordinal),Refusal.InvalidDensity,kind)
        val p = prefix(observed,ask-1)
        consumedOrdinals += p.positions.size
        p.positions.lastOption.foreach(last => lastChild = Some(last))
        p.suffix match {
          case Suffix.Exhausted =>
            if (p.positions.nonEmpty || saved.nonEmpty) entries += parentEntry(kind,root.key)
            done += 1
          case Suffix.Lookahead(_) => partial = p.positions.lastOption
        }
      }
    }
    val progress = partial.fold {
      val consumed = selected.take(done)
      requireRead(consumed.nonEmpty || keys.isEmpty,Refusal.Limit,kind)
      through(Preparation,NativePrefix(keys,tail.suffix),consumed,Frontier.End)
    }(p => at(Preparation,p.address))
    val emitted = entries.result()
    val order = Outcome(budget.examined,budget.charged,consumedOrdinals,lastChild.map(_.address),progress == Frontier.End,None,Vector.empty)
    Step(before,progress,emitted,Vector.empty,Set.empty) ->
      PieceOrderReport(keys.size + (if (tail.suffix == Suffix.Exhausted) 0 else 1),done,emitted.size,order,budget.peak)
  }

  private def requireFlatOrdinals(s: ReadSession,origin: UUID,budget: OrderBudget): Unit = {
    // The verified ascending (generation,piece_ordinal) index visits NULL first in reverse.
    // Read that edge before either seek: the strict resumed range would hide a NULL key.
    val q = Query(s"""SELECT piece_ordinal IS NULL FROM ONLY ${s.table(pieces)} WHERE generation=?
      ORDER BY piece_ordinal DESC NULLS FIRST LIMIT 1""",Seq(origin))
    requireRead(!budget.probe(1)(rows(s,q)(_.getBoolean(1))).contains(true),Refusal.MissingLink,Kind.Piece)
  }

  private def verifyPiece(s: ReadSession, cut: PiecePosition, linked: Boolean, budget: OrderBudget): Unit = {
    val (relation,ordinal,id) = if (linked) (pieces,"piece_ordinal","chunk_id") else (chunks,"ordinal","id")
    val q = Query(s"SELECT $ordinal,$id FROM ONLY ${s.table(relation)} WHERE generation=? AND $ordinal=? LIMIT 2",Seq(cut.origin,cut.ordinal))
    val actual = budget.probe(2)(readPieces(s,cut.origin,linked,q))
    requireRead(actual.size <= 1,Refusal.InvalidDensity,Kind.Piece)
    requireRead(actual == Vector(cut),Refusal.JournalDivergence,Kind.Piece)
  }

  private def readPieces(s: ReadSession, origin: UUID, linked: Boolean, q: Query): Vector[PiecePosition] = {
    val kind = Kind.Piece
    def position(r: ResultSet): PiecePosition = {
      val id = uuid(r,2)
      requireRead(id != null,Refusal.MissingLink,kind)
      val ordinal = r.getInt(1)
      if (linked) requireRead(!r.wasNull(),Refusal.MissingLink,kind)
      PiecePosition(origin,ordinal,id)
    }
    if (!linked) rows(s,q)(position)
    else {
      val matches = Query(s"""WITH selected(ordinal,id) AS MATERIALIZED (${q.sql})
        SELECT a.ordinal,a.id,m.n,m.generation,m.id,m.ordinal FROM selected a CROSS JOIN LATERAL (
          SELECT count(*)::int AS n,(array_agg(c.generation))[1] AS generation,(array_agg(c.id))[1] AS id,
            (array_agg(c.ordinal))[1] AS ordinal FROM (
            SELECT id,generation,ordinal FROM ONLY ${s.table(chunks)} WHERE generation=? AND id=a.id LIMIT 2
          ) c
        ) m ORDER BY a.ordinal""",q.args :+ origin)
      rows(s,matches) { r =>
        val wanted = position(r)
        val found = r.getInt(3) match {
          case 0 => Matches.Zero
          case 1 => Matches.One(PiecePosition(uuid(r,4),int(r,6).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(kind))),uuid(r,5)))
          case _ => Matches.Multiple
        }
        prove(Vector(Obligation(wanted,true,found)),kind)
        wanted
      }
    }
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
    val budget = new OrderBudget(kind)
    before match {
      case Frontier.At(FlatPieces,_,None,None) =>
        val base = ancestry(s,kind,before,"ch_jobs",Vector("id"),FlatPieces,ParentAsk)
        val entries = flatObligations(s,base.positions)
        val end = base.suffix match {
          case Suffix.Exhausted => Frontier.End
          case Suffix.Lookahead(_) => at(FlatPieces,base.positions.last)
        }
        Step(before,end,entries,Vector.empty,Set.empty)
      case _ =>
        val base = reverseParents(s,kind,before)
        val selected = admitRoots(s,kind,base.positions,budget)
        val entries = selected.flatMap { root =>
          if (root.retired) None
          else if (!root.staged) Some(parentEntry(kind,root.key))
          else {
            // Even a stage that is not owed by this arm must pass the established stage checks.
            val _ = checkedStage(s,root,kind)
            None
          }
        }
        Step(before,through(Comparison,base,selected,at(FlatPieces,Address(Vector.empty,None))),entries,Vector.empty,Set.empty)
    }
  }

  private def flatObligations(s: ReadSession, jobs: Vector[Address]): Vector[Entry] = {
    if (jobs.isEmpty) return Vector.empty
    val kind = Kind.Piece
    val values = jobs.map(_ => "(?::uuid,?::int)").mkString(",")
    val bind = jobs.zipWithIndex.flatMap((key,slot) => Vector[Sql.Param](firstId(key,kind),slot))
    val q = Query(s"""WITH asked(id,slot) AS (VALUES $values)
      SELECT a.slot,j.id,j.run_id,st.generation,st.job_id,st.run_id,g.id,h.generation
      FROM asked a LEFT JOIN LATERAL (
        SELECT id,run_id,state='Queued' AS queued FROM ONLY ${s.table("ch_jobs")} WHERE id=a.id LIMIT 2
      ) j ON true LEFT JOIN LATERAL (
        SELECT generation,job_id,run_id FROM ONLY ${s.table(stages)}
        WHERE j.queued AND job_id=j.id AND run_id=j.run_id AND generation<>run_id LIMIT 2
      ) st ON true LEFT JOIN LATERAL (
        SELECT id,lineage IS NULL AND lineage_version IS NULL AND NOT retired AS flat
        FROM ONLY ${s.table(generations)} WHERE id=st.generation LIMIT 2
      ) g ON true LEFT JOIN LATERAL (
        SELECT generation FROM ONLY ${s.table(pieces)} WHERE g.flat AND generation=g.id ORDER BY piece_ordinal LIMIT 1
      ) h ON true""",bind)
    val actual = rows(s,q) { r =>
      val slot = r.getInt(1)
      val job = Option(uuid(r,2)); val stage = Option(uuid(r,4)); val first = Option(uuid(r,8))
      prove(Vector(Obligation(firstId(jobs(slot),kind),true,pointMatches(job.toVector))),kind)
      stage.foreach { id =>
        requireRead(uuid(r,5) == job.get && uuid(r,6) == uuid(r,3),Refusal.MissingLink,kind)
        prove(Vector(Obligation(id,true,pointMatches(Option(uuid(r,7)).toVector)),
          Obligation(id,false,pointMatches(first.toVector))),kind)
      }
      slot -> first.map(id => parentEntry(kind,ids(id)))
    }.sortBy(_._1)
    requireRead(actual.map(_._1) == jobs.indices.toVector,Refusal.MissingLink,kind)
    actual.flatMap(_._2)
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
  private val ParentAsk = Bounds.Production.records
  private val PositionAsk = 4096
  // Fixed SQL keys, point-match metadata, JDBC/Scala copies and the bounded sort/entry scratch.
  // Reserve the entire parent probe (including its sentinel) before making any query.
  private val ParentCharge = Charge(768L,768L,512L)
  private val PositionCharge = Charge(384L,384L,256L)
  private def total(c: Charge): Long = c.native+c.backend+c.scratch
  private val PositionBytes = total(PositionCharge)
  private final class OrderBudget(kind: Kind) {
    private var native = (ParentAsk+1L)*ParentCharge.native
    private var backend = (ParentAsk+1L)*ParentCharge.backend
    private var scratch = (ParentAsk+1L)*ParentCharge.scratch
    private var max = native+backend+scratch
    private var positions = PositionAsk
    def examined: Int = PositionAsk-positions
    def charged: Charge = Charge(native,backend,scratch)
    def peak: Long = max
    private def bytes: Long = NativeBytes-native-backend-scratch
    private def debit(c: Charge, count: Int): Unit = {
      native += c.native*count
      backend += c.backend*count
      scratch += c.scratch*count
      max = math.max(max,native+backend+scratch)
    }
    def admit(c: Charge, spare: Long): Boolean = {
      val fits = c.native >= 0 && c.backend >= 0 && c.scratch >= 0 && c.native <= bytes-spare &&
        c.backend <= bytes-spare-c.native && c.scratch <= bytes-spare-c.native-c.backend
      if (fits) debit(c,1)
      fits
    }
    def slots: Int = math.min(positions.toLong,bytes/PositionBytes).toInt
    def probe[A](count: Int)(read: => Vector[A]): Vector[A] = {
      requireRead(count > 0 && count <= slots,Refusal.Limit,kind)
      debit(PositionCharge,count)
      positions -= count
      val got = read
      requireRead(got.size <= count,Refusal.InvalidDensity,kind)
      val unused = count-got.size
      debit(PositionCharge,-unused)
      positions += unused
      got
    }
  }
  private case class Root(key: Address, retired: Boolean, lineage: Boolean, version: Boolean,
    nativeBytes: Long, staged: Boolean, rawBytes: Long, jobBytes: Long) {
    def stagedBackend: Long = if (staged) 2L*(rawBytes+jobBytes) else 0L
  }
  final case class PieceOrderReport(examinedOrigins: Int,consumedOrigins: Int,parents: Int,outcome: Outcome[Address],peakReserved: Long)
  private case class PiecePosition(origin: UUID,ordinal: Int,id: UUID) {
    def address: Address = Address(Vector[Component](Coordinate.Id(origin),Coordinate.Number(ordinal),Coordinate.Id(id)),None)
  }
  private def logicalCut(before: Frontier,mode: Int,width: Int,kind: Kind): Option[Address] = before match {
    case Frontier.Start => None
    case Frontier.At(FlatPieces,Address(parts,None),None,None) if mode == FlatPieces && parts.isEmpty => None
    case Frontier.At(m,a @ Address(parts,None),None,None) if m == mode && parts.size == width && parts.forall {
      case Coordinate.Id(id) => id != null
      case _ => false
    } => Some(a)
    case _ => throw TransferFailure(Refusal.JournalDivergence,Some(kind))
  }
  private def pieceCut(before: Frontier): (Option[UUID],Option[PiecePosition]) = before match {
    case Frontier.Start => (None,None)
    case Frontier.At(Preparation,Address(Vector(Coordinate.Id(origin)),None),None,None) => (Some(origin),None)
    case Frontier.At(Preparation,Address(Vector(Coordinate.Id(origin),Coordinate.Number(n),Coordinate.Id(id)),None),None,None)
        if n >= Int.MinValue && n <= Int.MaxValue => (Some(origin),Some(PiecePosition(origin,n.toInt,id)))
    // In particular, never infer an ID for an older ordinal-only partial frontier.
    case _ => throw TransferFailure(Refusal.JournalDivergence,Some(Kind.Piece))
  }
  private def checkedIds(r: ResultSet,n: Int,kind: Kind): Address = {
    val got = (1 to n).map(uuid(r,_))
    requireRead(got.forall(_ != null),Refusal.MissingLink,kind)
    ids(got*)
  }
  private def prefix[P](examined: Vector[P],ask: Int): NativePrefix[P] =
    NativePrefix(examined.take(ask),examined.lift(ask).fold[Suffix[P]](Suffix.Exhausted)(Suffix.Lookahead(_)))
  private def through(mode: Int,base: NativePrefix[Address],consumed: Vector[Root],end: Frontier): Frontier =
    if (consumed.size == base.positions.size && base.suffix == Suffix.Exhausted) end
    else at(mode,consumed.last.key)
  private def pointMatches[I](found: Vector[I]): Matches[I] = found match {
    case Vector() => Matches.Zero
    case Vector(one) => Matches.One(one)
    case _ => Matches.Multiple
  }
  private def prove[I](obligations: Vector[Obligation[I]],kind: Kind): Unit = obligations.foreach { o =>
    val correct = o.found match {
      case Matches.Zero => !o.mandatory
      case Matches.One(actual) => actual == o.expected
      case Matches.Multiple => false
    }
    requireRead(correct,Refusal.MissingLink,kind)
  }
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

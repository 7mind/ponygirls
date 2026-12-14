package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferPublicationSql.*
import PostgresFrozenTransferPublicationOrder.{enableSeeks, firstId, start}
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferRenderSeam.Renderer
import PostgresTransferOrderSeam.{Frontier, Index}
import java.util.UUID

/** Private slice of the checked source, not an export view or a preflight guarantee on its own. */
private[chronicle] final class PostgresFrozenTransferPublication(renderer: Renderer, index: Index) extends KindReader {
  val kinds: Set[Kind] = native.keySet ++ Set(Kind.StagedGeneration,Kind.Generation,Kind.Interval)
  private val order = new PostgresFrozenTransferPublicationOrder(index)
  private val payloads = new PostgresFrozenTransferPublicationValues(renderer)
  private val nativeUnit = 24
  private val parentGroup = 8
  private val batchKinds = native.keySet - Kind.Passage

  def prepareOrder(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = order.prepare(s,frozen,kind)
  def compareOrder(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = order.compare(s,frozen,kind)

  private final case class Candidate(record: Record, fields: Vector[PreparedField])
  private final case class Pending(key: Key, load: Budget => Candidate)
  private final case class Inner(pending: Vector[Pending], visited: Int, more: Boolean)
  private def check(ok: Boolean, kind: Kind, code: Refusal = Refusal.InvalidRecord): Unit = requireRead(ok,code,kind)

  def parents(s: ReadSession, frozen: Frozen, kind: Kind, after: Option[Cursor], bounds: Bounds): ParentPage = {
    check(kinds(kind),kind)
    val snapshot = ExportWitness.Source(frozen).snapshot
    val cut = after.map { c =>
      c.check(kind,snapshot)
      c.position match {
        case CursorPosition.Keyset(k) => k
        case _ => throw TransferFailure(Refusal.InvalidCursor,Some(kind))
      }
    }
    val partition = order.partition(s,frozen,kind)
    check(partition.compared == Frontier.End,kind,Refusal.NotReady)
    if (batchKinds(kind) && (bounds.records > 1 || kind == Kind.Piece))
      return batchParents(s,kind,after,cut,bounds,snapshot,partition)
    enableSeeks(s)
    requirePoints(s,kind)
    val ask = math.min(bounds.records,nativeUnit)
    val budget = new Budget(kind,NativeBytes)
    val Inner(pending,visited,more) = if (!native.contains(kind)) {
      cut.foreach(k => check(partition.exact(k).nonEmpty,kind,Refusal.InvalidCursor))
      val selected = partition.seek(cut,ask+1)
      Inner(selected.take(ask).map(e => Pending(start(e,kind),b => { b.charge(256L); point(s,kind,e,b) })),selected.size,selected.size > ask)
    } else {
      requireNative(s,kind)
      val covering = cut.map(k => partition.covering(k).getOrElse(throw TransferFailure(Refusal.InvalidCursor,Some(kind))))
      val local = covering.map { entry =>
        val parent = start(entry,kind)
        check(cut.exists(k => k.parts.startsWith(parent.parts)),kind,Refusal.InvalidCursor)
        verifyCut(s,cut.get,parent)
        inner(s,parent,cut,ask,budget)
      }.getOrElse(Inner(Vector.empty,0,false))
      if (local.pending.nonEmpty) local.copy(more=local.more || partition.seek(Some(local.pending.last.key),1).nonEmpty)
      else partition.seek(cut,2) match {
        case Vector() => local
        case next =>
          val parent = start(next.head,kind)
          val loaded = inner(s,parent,None,ask,budget)
          check(loaded.pending.nonEmpty,kind,Refusal.ManifestMismatch)
          loaded.copy(more=next.size > 1 || loaded.more)
      }
    }
    // Record only the framed prefix. Move neither cursor nor block descriptors past an unconsumed row.
    val records = Vector.newBuilder[Record]
    val fields = Vector.newBuilder[PreparedField]
    var framed = 0L; var count = 0; var stop = false
    val candidates = pending.iterator
    while (!stop && candidates.hasNext) {
      val p = candidates.next()
      val selected = try {
        val row = p.load(budget)
        check(key(row.record) == p.key,kind,Refusal.ManifestMismatch)
        Some(row -> encode(row.record).size.toLong)
      } catch { case e: TransferFailure if e.code == Refusal.Limit && count > 0 => None }
      selected match {
        case Some((row,frame)) if frame <= bounds.bytes-framed =>
          records += row.record; fields ++= row.fields; framed += frame; count += 1
        case _ => check(count > 0,kind,Refusal.Limit); stop = true
      }
    }
    val result = records.result()
    val next = Option.when(more || count < pending.size)(Cursor(kind,snapshot,CursorPosition.Keyset(key(result.last))))
    val page = Page(result,next)
    page.check(kind,after,snapshot,bounds)
    ParentPage(ReadPage(page,visited,budget.spent,framed),fields.result())
  }

  private def batchParents(s: ReadSession,kind: Kind,after: Option[Cursor],cut: Option[Key],bounds: Bounds,snapshot: Digest,
    partition: PostgresTransferOrderSeam.Partition): ParentPage = {
    import PostgresFrozenTransferBatch.{NativePrefix, Outcome, Suffix}
    requireBatchOrders(s,kind)
    val budget = new Budget(kind,NativeBytes)
    val limit = bounds.records+1
    val probeBytes = PostgresTransferFrozenBudget.multiply(kind,BatchTupleBytes,(limit+parentGroup).toLong)
    PostgresTransferFrozenBudget.reserve(kind,probeBytes)
    budget.charge(probeBytes)
    budget.book(probeBytes,probeBytes)
    val short = kind==Kind.Span || kind==Kind.Context
    if(kind==Kind.PieceLink) budget.charge(BatchTupleBytes*bounds.records)
    val positions = if (short) shortPrefix(s,kind,cut,limit,partition,budget)
      else nativePrefix(s,kind,cut,limit,partition)
    val examined = positions.size
    val prefix = NativePrefix(positions.take(bounds.records),positions.drop(bounds.records).headOption.fold[Suffix[NativeChild]](Suffix.Exhausted)(Suffix.Lookahead(_)))
    val pending = if (kind == Kind.Piece) {
      // A real singleton keeps the independently admitted datum and vector routes.
      if (prefix.positions.size <= 1) prefix.positions.map { child =>
        val k = child.pieceKey
        Pending(k,b => b.singleton { one => one.charge(BatchTupleBytes); piece(s,k,one) })
      } else batchPieces(s,prefix.positions,budget)
    } else if (short || kind==Kind.PieceLink) batchFixed(s,kind,prefix.positions,budget)
    else batchScalars(s,kind,prefix.positions,budget)

    val records = Vector.newBuilder[Record]
    val fields = Vector.newBuilder[PreparedField]
    var framed = 0L; var consumed = 0; var stop = false
    var through = Option.empty[Key]
    val ready = pending.iterator
    while (!stop && ready.hasNext) {
      val p = ready.next()
      val loaded = try {
        val row = p.load(budget)
        check(key(row.record) == p.key,kind,Refusal.ManifestMismatch)
        Some(row -> encode(row.record).size.toLong)
      } catch { case e: TransferFailure if e.code == Refusal.Limit && consumed > 0 => None }
      loaded match {
        case Some((row,frame)) if frame <= bounds.bytes-framed =>
          records += row.record; fields ++= row.fields; framed += frame; consumed += 1
          // A native candidate can carry a tuple locator, not a logical continuation.
          through = Some(p.key)
        case _ => check(consumed > 0,kind,Refusal.Limit); stop = true
      }
    }
    val result = records.result()
    val exhausted = prefix.suffix == Suffix.Exhausted && consumed == prefix.positions.size
    val next = Option.when(!exhausted)(Cursor(kind,snapshot,CursorPosition.Keyset(key(result.last))))
    val outcome = Outcome(examined,budget.booked,consumed,through,exhausted,next,fields.result())
    val page = Page(result,outcome.emitted)
    page.check(kind,after,snapshot,bounds)
    val observed = ReadPrefix(outcome.consumed,outcome.through,outcome.exhausted,
      Some(outcome.charged.backend),Some(outcome.charged.scratch))
    ParentPage(ReadPage(page,outcome.examined,outcome.charged.native,framed,Some(observed)),outcome.fields)
  }

  private def nativePrefix(s: ReadSession,kind: Kind,cut: Option[Key],limit: Int,
    partition: PostgresTransferOrderSeam.Partition): Vector[NativeChild] = {
    val selected = Vector.newBuilder[NativeChild]
    var examined = 0
    var anchor = cut
    var first = cut.map(k => partition.covering(k).getOrElse(throw TransferFailure(Refusal.InvalidCursor,Some(kind))))
    var parents = Iterator.empty[PostgresTransferOrderSeam.Entry]
    var lastGroup = false
    while (examined < limit && (first.nonEmpty || parents.hasNext || !lastGroup)) {
      val resume = first.nonEmpty
      if (!resume && !parents.hasNext) {
        val ask = math.min(parentGroup,limit-examined)
        val group = partition.seek(anchor,ask)
        parents = group.iterator
        lastGroup = group.size < ask
      }
      if (resume || parents.hasNext) {
        val entry = first.getOrElse(parents.next()); first = None
        val parent = start(entry,kind)
        val child = childOrder(s,parent)
        val local = Option.when(resume)(cut.get)
        local.foreach { k =>
          check(k.parts.startsWith(parent.parts),kind,Refusal.InvalidCursor)
          verifyCut(s,k,parent,child)
        }
        val range = batchChildren(s,parent,child,local.map(_.parts(parent.parts.size)),limit-examined)
        check(resume || range.nonEmpty,kind,Refusal.ManifestMismatch)
        if (kind == Kind.Piece) check(!range.iterator.sliding(2).withPartial(false).exists { pair =>
          pair(0).ordinal == pair(1).ordinal
        },kind,Refusal.InvalidDensity)
        selected ++= range
        examined += range.size
        anchor = Some(parent)
      }
    }
    selected.result()
  }

  private def shortPrefix(s: ReadSession,kind: Kind,cut: Option[Key],limit: Int,
    partition: PostgresTransferOrderSeam.Partition,budget: Budget): Vector[NativeChild] = {
    val selected = Vector.newBuilder[NativeChild]
    var resumed = cut
    val parentOfCut = cut.map(k => Key(kind,k.parts.dropRight(1)))
    // UUID ordering is unsigned and discrete. Seek just before the expected parent, then prove
    // exact cover and take its successors in the same authenticated lookup. This is only an order
    // lookup key; it is neither an emitted cursor nor a durable native frontier.
    var anchor = parentOfCut.flatMap { parent =>
      val id = asId(parent.parts.last)
      val hi = id.getMostSignificantBits; val lo = id.getLeastSignificantBits
      val before = if(lo!=0) parent.parts.init :+ Part.Id(new UUID(hi,lo-1))
        else if(hi!=0) parent.parts.init :+ Part.Id(new UUID(hi-1,-1L))
        else parent.parts.init
      Option.when(before.nonEmpty)(Key(kind,before))
    }
    var examined = 0
    var more = true
    while (examined<limit && more) {
      val ask = math.min(parentGroup,limit-examined)
      val group = partition.seek(anchor,ask).map(e => start(e,kind))
      if(resumed.nonEmpty) check(group.headOption==parentOfCut,kind,Refusal.InvalidCursor)
      val parents = group.zipWithIndex.map { (parent,i) => parent -> (if(i==0) resumed else None) }
      more = group.size==ask
      if(parents.nonEmpty) {
        // The statement admits by this exact allowance before it can return a variable field.
        budget.book(budget.remaining,PostgresTransferFrozenBudget.multiply(kind,budget.remaining,4L))
        val ranges = batchShortChildren(s,kind,parents,limit-examined,budget.remaining)
        ranges.foreach { (i,range) =>
          check(range.nonEmpty || parents(i)._2.nonEmpty,kind,Refusal.ManifestMismatch)
          range.foreach { p =>
            if(p.ready.nonEmpty) budget.charge(p.bytes)
            else more = false // including the sentinel; the native suffix stays next
          }
          selected ++= range
          examined += range.size
        }
        check(ranges.size==parents.size || examined==limit,kind,Refusal.SourceChanged)
        anchor = Some(parents.last._1)
      }
      resumed = None
    }
    selected.result()
  }

  private def batchFixed(s: ReadSession,kind: Kind,positions: Vector[NativeChild],budget: Budget): Vector[Pending] = {
    val prefix = positions.takeWhile(_.ready.nonEmpty)
    if(kind==Kind.PieceLink) check(prefix.size==positions.size,kind,Refusal.SourceChanged)
    val records = if(prefix.isEmpty && positions.nonEmpty) budget.singleton { one =>
      val p = positions.head
      one.charge(p.bytes); one.charge(java.lang.Long.BYTES.toLong)
      loadBatchScalars(s,kind,Vector(p))
    } else prefix.map(_.ready.get)
    records.map(r => Pending(key(r),_ => Candidate(r,Vector.empty)))
  }

  private def batchScalars(s: ReadSession,kind: Kind,positions: Vector[NativeChild],budget: Budget): Vector[Pending] = {
    val data = if(positions.headOption.exists(_.bytes > budget.remaining)) {
      budget.singleton { one =>
        val first = positions.head
        one.charge(first.bytes)
        one.charge(java.lang.Long.BYTES.toLong)
        loadBatchScalars(s,kind,Vector(first))
      }
    } else {
      val (admitted,charged) = admit(kind,positions.map(p => p -> p.bytes).toList,budget.remaining)
      budget.charge(charged)
      budget.book(charged,PostgresTransferFrozenBudget.multiply(kind,charged,4L))
      if(admitted.isEmpty) Vector.empty else loadBatchScalars(s,kind,admitted.toVector)
    }
    data.map(r => Pending(key(r),_ => Candidate(r,Vector.empty)))
  }

  private def batchPieces(s: ReadSession,positions: Vector[NativeChild],budget: Budget): Vector[Pending] = {
    if (!payloads.supportsBatch) return positions.zipWithIndex.map { (p,i) =>
      val k = p.pieceKey
      def read(b: Budget): Candidate = { b.charge(BatchTupleBytes); piece(s,k,b) }
      Pending(k,b => if (i==0) b.independentFirst(read) else read(b))
    }
    val out = Vector.newBuilder[Pending]
    val scratch = new PostgresFrozenTransferPublicationValues.PieceScratch
    var rest = positions
    var loaded = 0
    var clipped = false
    while (!clipped && rest.nonEmpty) {
      val group = rest.takeWhile(_.parent == rest.head.parent)
      val ids = group.map(p => PieceId(asId(p.parent.parts.head),Math.toIntExact(p.ordinal),p.id.get))
      val records = try payloads.batchPieceGroup(s,ids,budget,scratch) catch {
        case f: TransferFailure if f.code==Refusal.Limit => Vector.empty
      }
      if (records.isEmpty && loaded==0) {
        val k = group.head.pieceKey
        out += Pending(k,b => b.singleton { one => one.charge(BatchTupleBytes); piece(s,k,one) })
      }
      records.zip(group).foreach { case ((record,fields),p) =>
        out += Pending(p.pieceKey,_ => Candidate(record,fields))
      }
      loaded += records.size
      clipped = records.size < group.size
      rest = rest.drop(group.size)
    }
    out.result()
  }

  private def point(s: ReadSession, kind: Kind, entry: PostgresTransferOrderSeam.Entry, budget: Budget): Candidate = {
    val k = start(entry,kind)
    if (kind == Kind.Interval) {
      val at = entry.locator.tuple.getOrElse(throw TransferFailure(Refusal.ManifestMismatch,Some(kind)))
      val actual = lockedHeap(s)
      check(actual.identity == at.heap.identity && at.block >= 0 && at.block < at.heap.horizonBlocks && at.slot > 0 && at.slot <= 0xffff,kind,Refusal.SourceChanged)
      val record = found(s,Query(s"SELECT $intervalColumns FROM ONLY ${s.table(intervals)} WHERE ctid=?::tid",Seq(s"(${at.block},${at.slot})")),kind,Refusal.ManifestMismatch)(interval)
      check(key(record) == k && order.intervalRetained(s,record,budget.charge),kind,Refusal.ManifestMismatch)
      Candidate(record,Vector.empty)
    } else {
      val id = firstId(entry.locator,kind)
      val g = generation(s,id,kind,budget.charge)
      val st = stage(s,g,kind)
      val keep = retention(g,st,kind)
      if (kind == Kind.StagedGeneration) {
        check(keep == Retention.FlatStage,kind,Refusal.ManifestMismatch)
        val staged = st.get
        val resume = payloads.semantic(s,k,ValueField.Resume,Query(s"SELECT resume FROM ONLY ${s.table(stages)} WHERE generation=?",Seq(id)),budget)
        Candidate(Record.StagedGeneration(id,staged.run,staged.phase,resume.value),resume.fields)
      } else {
        check(keep.carriesIdentity,kind,Refusal.ManifestMismatch)
        val data = g.version.map { v =>
          val (parent,last,pieces,hasCut) = found(s,Query(s"""SELECT parent,last_window,pieces,cut IS NOT NULL
            FROM ONLY ${s.table(lineageRows)} WHERE generation=?""",Seq(id)),kind)(r => (Option(uuid(r,1)),int(r,2),r.getLong(3),r.getBoolean(4)))
          val cut = Option.when(hasCut)(payloads.semantic(s,k,ValueField.Cut,Query(s"SELECT cut FROM ONLY ${s.table(lineageRows)} WHERE generation=?",Seq(id)),budget))
          Lineage(g.lineage.get,v,parent,last,cut.map(_.value),pieces) -> cut
        }
        val cut = data.flatMap(_._2)
        Candidate(Record.Generation(GenerationId(g.session,id),g.revision,g.profile,g.format,g.count,g.retired,g.run,data.map(_._1)),
          cut.toVector.flatMap(_.fields))
      }
    }
  }

  private def inner(s: ReadSession, parent: Key, after: Option[Key], max: Int,budget: Budget): Inner = {
    val kind = parent.kind
    val table = childOrder(s,parent)
    val t = s.table(table.table)
    val prefix = parent.parts.map(param)
    val column = table.columns.last
    val predicate = table.columns.dropRight(1).map(_ + "=?").mkString(" AND ")
    val suffix = after.map(_.parts(parent.parts.size))
    val resume = if (after.nonEmpty) s"AND $column>?" else ""
    val common = s"FROM ONLY $t WHERE $predicate $resume ORDER BY $column LIMIT ?"
    val args = (prefix ++ suffix.map(param)) :+ max
    kind match {
      case Kind.Passage | Kind.Piece =>
        val idColumn = if (table.table == pieces) "chunk_id" else "id"
        val selected = rows(s,Query(s"SELECT $column,$idColumn $common",args))(r => r.getInt(1) -> uuid(r,2))
        budget.charge(256L*selected.size)
        val pending = selected.map { (ordinal,id) =>
          val k = Key(kind,parent.parts ++ Vector(Part.Num(ordinal),Part.Id(id)))
          Pending(k,b => if (kind == Kind.Passage) passage(s,k,b) else piece(s,k,b))
        }
        Inner(pending,selected.size,selected.size == max)
      case Kind.Span | Kind.Context =>
        val sizes = rows(s,Query(s"SELECT ${charge(accountFieldBytes("message_id"))} $common",args))(_.getLong(1))
        budget.charge(8L*sizes.size)
        val (admitted,charged) = admit(kind,sizes.map(n => ((),n)).toList,budget.remaining)
        budget.charge(charged)
        if (admitted.isEmpty) Inner(Vector.empty,0,false)
        else {
          val data = rows(s,Query(s"SELECT ordinal,message_id,message_position,start_byte,end_byte $common",args.init :+ admitted.size)) { r =>
            val pos = r.getLong(1)
            val bytes = SpanBytes(r.getString(2),r.getInt(3),r.getInt(4),r.getInt(5))
            if (kind == Kind.Span) Record.Span(asId(parent.parts(0)),asId(parent.parts(1)),pos,bytes)
            else Record.Context(asId(parent.parts(0)),pos,bytes)
          }
          check(data.size == admitted.size,kind,Refusal.SourceChanged)
          Inner(data.map(r => Pending(key(r),_ => Candidate(r,Vector.empty))),sizes.size,
            sizes.size == max || sizes.size > data.size)
        }
      case Kind.PieceLink =>
        val data = rows(s,Query(s"SELECT chunk_id,piece_ordinal,passage_ordinal $common",args)) { r =>
          val record: Record.PieceLink = Record.PieceLink(asId(parent.parts(0)),uuid(r,1),r.getInt(2),r.getInt(3))
          Pending(key(record),_ => {
            checkLink(s,record)
            Candidate(record,Vector.empty)
          })
        }
        budget.charge(256L*data.size)
        Inner(data,data.size,data.size == max)
      case Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta =>
        val sizes = rows(s,Query(s"SELECT ${charge(accountFieldBytes("tag"))} $common",args))(_.getLong(1))
        budget.charge(8L*sizes.size)
        val (admitted,charged) = admit(kind,sizes.map(n => ((),n)).toList,budget.remaining)
        budget.charge(charged)
        if (admitted.isEmpty) Inner(Vector.empty,0,false)
        else {
          val sub = kind match { case Kind.LineageTag => ",pieces"; case Kind.TagDelta => ",delta"; case _ => "" }
          val data = rows(s,Query(s"SELECT tag$sub $common",args.init :+ admitted.size)) { r =>
            val tag = r.getString(1); val id = asId(parent.parts(0))
            kind match {
              case Kind.PublicationTag => Record.PublicationTag(id,tag)
              case Kind.LineageTag => Record.LineageTag(id,tag,r.getLong(2))
              case _ => Record.TagDelta(id,tag,r.getLong(2))
            }
          }
          check(data.size == admitted.size,kind,Refusal.SourceChanged)
          Inner(data.map(r => Pending(key(r),_ => Candidate(r,Vector.empty))),sizes.size,
            sizes.size == max || sizes.size > data.size)
        }
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
  }

  private def childOrder(s: ReadSession,parent: Key): Children =
    if (parent.kind == Kind.Piece && flatStage(s,asId(parent.parts.head))) flatPieces else native(parent.kind)

  private def verifyCut(s: ReadSession, cut: Key, parent: Key): Unit = verifyCut(s,cut,parent,childOrder(s,parent))

  private def verifyCut(s: ReadSession, cut: Key, parent: Key, table: Children): Unit = {
    val parts = parent.parts :+ cut.parts(parent.parts.size)
    val predicate = table.columns.map(_ + "=?").mkString(" AND ")
    val from = s"FROM ONLY ${s.table(table.table)} WHERE $predicate"
    val has = if (cut.kind == Kind.Piece || cut.kind == Kind.Passage) {
      val idColumn = if (table.table == pieces) "chunk_id" else "id"
      val matches = rows(s,Query(s"SELECT $idColumn $from LIMIT 2",parts.map(param)))(r => uuid(r,1))
      if (cut.kind == Kind.Piece) check(matches.size <= 1,cut.kind,Refusal.InvalidDensity)
      matches == Vector(asId(cut.parts.last))
    } else one(s,Query(s"SELECT 1 $from",parts.map(param)))(_ => true).nonEmpty
    check(has,cut.kind,Refusal.InvalidCursor)
  }

  private def passage(s: ReadSession,k: Key,budget: Budget): Candidate = {
    val origin = asId(k.parts(0)); val ordinal = asOrdinal(k.parts(1)); val id = asId(k.parts(2))
    val from = s"FROM ONLY ${s.table(passages)} WHERE generation=? AND ordinal=? AND id=?"
    val args = Seq(origin,ordinal,id)
    val count = found(s,Query(s"SELECT span_count $from",args),k.kind)(_.getLong(1))
    val summary = payloads.raw(s,k,Query(s"SELECT initial_summary $from",args),budget)
    val value = payloads.semantic(s,k,ValueField.Payload,Query(s"SELECT value $from",args),budget)
    Candidate(Record.Passage(origin,ordinal,id,summary.value,value.value,count),summary.fields ++ value.fields)
  }

  private def piece(s: ReadSession,k: Key,budget: Budget): Candidate = {
    val (id,source) = pieceSource(s,k)
    val payload = payloads.semantic(s,k,ValueField.Payload,source,budget)
    val (vector,legacy) = payloads.pieceEvidence(s,k,id,payload,budget)
    Candidate(Record.Piece(id,payload.value,vector,legacy),payload.fields)
  }

  private def pieceSource(s: ReadSession,k: Key): (PieceId,Query) = {
    val id = PieceId(asId(k.parts(0)),asOrdinal(k.parts(1)),asId(k.parts(2)))
    val t = s.table(chunks)
    val actual = found(s,Query(s"SELECT generation,ordinal FROM ONLY $t WHERE id=?",Seq(id.id)),k.kind)(r => uuid(r,1) -> r.getInt(2))
    check(actual == (id.origin -> id.ordinal),k.kind,Refusal.MissingLink)
    if (flatStage(s,id.origin)) check(one(s,Query(s"SELECT chunk_id FROM ONLY ${s.table(pieces)} WHERE generation=? AND piece_ordinal=?",Seq(id.origin,id.ordinal)))(uuid(_,1)).contains(id.id),k.kind,Refusal.MissingLink)
    id -> Query(s"SELECT value FROM ONLY $t WHERE id=?",Seq(id.id))
  }

  private def checkLink(s: ReadSession,link: Record.PieceLink): Unit = {
    val piece = one(s,Query(s"SELECT ordinal FROM ONLY ${s.table(chunks)} WHERE generation=? AND id=?",Seq(link.origin,link.id)))(_.getInt(1))
    val passage = one(s,Query(s"SELECT 1 FROM ONLY ${s.table(passages)} WHERE generation=? AND ordinal=?",Seq(link.origin,link.passageOrdinal)))(_ => true)
    check(piece.contains(link.position) && passage.nonEmpty,link.kind,Refusal.MissingLink)
  }

  def block(s: ReadSession, entry: Entry, window: Window): Bytes = {
    val k = entry.parent
    val kind = k.kind
    check(entry.locator == PostgresFrozenTransferPublicationValues.locator(k) && entry.form == valueForm(kind,entry.field),kind)
    enableSeeks(s)
    requirePoints(s,kind)
    (kind,entry.field,window) match {
      case (Kind.StagedGeneration,ValueField.Resume,Window.Datum(offset)) =>
        val id = asId(k.parts.head)
        val g = generation(s,id,kind)
        check(retention(g,stage(s,g,kind),kind) == Retention.FlatStage,kind,Refusal.MissingLink)
        payloads.semanticWindow(s,k,Query(s"SELECT resume FROM ONLY ${s.table(stages)} WHERE generation=?",Seq(id)),entry.ref,offset)
      case (Kind.Generation,ValueField.Cut,Window.Datum(offset)) =>
        val id = asId(k.parts(1)); val g = generation(s,id,kind)
        check(g.session == asId(k.parts.head) && g.version.nonEmpty && retention(g,stage(s,g,kind),kind).carriesIdentity,kind,Refusal.MissingLink)
        payloads.semanticWindow(s,k,Query(s"SELECT cut FROM ONLY ${s.table(lineageRows)} WHERE generation=?",Seq(id)),entry.ref,offset)
      case (Kind.Passage,ValueField.Summary,Window.Raw(offset)) =>
        payloads.rawWindow(s,k,passageDatum(s,k,"initial_summary"),entry.ref,offset)
      case (Kind.Passage,ValueField.Payload,Window.Datum(offset)) =>
        payloads.semanticWindow(s,k,passageDatum(s,k,"value"),entry.ref,offset)
      case (Kind.Piece,ValueField.Payload,Window.Datum(offset)) =>
        val (piece,datum) = pieceSource(s,k)
        liveOrigin(s,kind,piece.origin)
        payloads.semanticWindow(s,k,datum,entry.ref,offset)
      case _ => throw TransferFailure(Refusal.InvalidBytes,Some(kind))
    }
  }

  private def passageDatum(s: ReadSession,k: Key,column: String): Query = {
    val origin = asId(k.parts(0)); val ordinal = asOrdinal(k.parts(1)); val id = asId(k.parts(2))
    liveOrigin(s,k.kind,origin)
    Query(s"SELECT $column FROM ONLY ${s.table(passages)} WHERE generation=? AND ordinal=? AND id=?",Seq(origin,ordinal,id))
  }
  private def liveOrigin(s: ReadSession,kind: Kind,origin: UUID): Unit = {
    val g = generation(s,origin,kind)
    check(retention(g,stage(s,g,kind),kind).carriesChildren,kind,Refusal.MissingLink)
  }
  private def asId(p: Part): UUID = p match {
    case Part.Id(id) => id
    case _ => throw TransferFailure(Refusal.InvalidCursor)
  }
  private def asOrdinal(p: Part): Int = p match {
    case Part.Num(number) if number >= 0 && number <= Int.MaxValue => number.toInt
    case _ => throw TransferFailure(Refusal.InvalidCursor)
  }
  private def param(p: Part): Sql.Param = p match {
    case Part.Id(u) => u
    case Part.Num(n) => n
    case Part.Text(t) => t
    case _ => throw TransferFailure(Refusal.InvalidCursor)
  }
}

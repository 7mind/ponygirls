package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferPublicationSql.*
import PostgresFrozenTransferPublicationOrder.{ReplayProof, enableSeeks, firstId, start}
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferRenderSeam.Renderer
import PostgresTransferOrderSeam.{Frontier, Index}
import java.util.UUID

/** Private slice of the checked source, not an export view or a preflight guarantee on its own. */
private[chronicle] final class PostgresFrozenTransferPublication(renderer: Renderer, index: Index, replay: ReplayProof) extends KindReader {
  val kinds: Set[Kind] = native.keySet ++ Set(Kind.StagedGeneration,Kind.Generation,Kind.Interval)
  private val order = new PostgresFrozenTransferPublicationOrder(index,replay)
  private val payloads = new PostgresFrozenTransferPublicationValues(renderer)
  private val nativeUnit = 24

  def prepareOrder(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = order.prepare(s,frozen,kind)
  def compareOrder(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = order.compare(s,frozen,kind)

  private final case class Candidate(record: Record, fields: Vector[PreparedField])
  private final case class Pending(key: Key, nativeBytes: Long, load: Budget => Candidate)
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
    enableSeeks(s)
    val ask = math.min(bounds.records,nativeUnit)
    val Inner(pending,visited,more) = if (!native.contains(kind)) {
      cut.foreach(k => check(partition.exact(k).nonEmpty,kind,Refusal.InvalidCursor))
      val selected = partition.seek(cut,ask+1)
      Inner(selected.take(ask).map(e => Pending(start(e,kind),256L,b => point(s,kind,e,b))),selected.size,selected.size > ask)
    } else {
      requireNative(s,kind)
      val covering = cut.map(k => partition.covering(k).getOrElse(throw TransferFailure(Refusal.InvalidCursor,Some(kind))))
      val local = covering.map { entry =>
        val parent = start(entry,kind)
        check(cut.exists(k => k.parts.startsWith(parent.parts)),kind,Refusal.InvalidCursor)
        verifyCut(s,cut.get,parent)
        inner(s,parent,cut,ask)
      }.getOrElse(Inner(Vector.empty,0,false))
      if (local.pending.nonEmpty) local.copy(more=local.more || partition.seek(Some(local.pending.last.key),1).nonEmpty)
      else partition.seek(cut,2) match {
        case Vector() => local
        case next =>
          val parent = start(next.head,kind)
          val loaded = inner(s,parent,None,ask)
          check(loaded.pending.nonEmpty,kind,Refusal.ManifestMismatch)
          loaded.copy(more=next.size > 1 || loaded.more)
      }
    }
    // Record only the framed prefix. Move neither cursor nor block descriptors past an unconsumed row.
    val records = Vector.newBuilder[Record]
    val fields = Vector.newBuilder[PreparedField]
    var framed = 0L; var nativeBytes = 0L; var count = 0; var stop = false
    val candidates = pending.iterator
    while (!stop && candidates.hasNext) {
      val p = candidates.next()
      val selected = try {
        val budget = new Budget(kind,NativeBytes-nativeBytes)
        budget.charge(p.nativeBytes)
        val row = p.load(budget)
        val charged = budget.spent
        check(key(row.record) == p.key,kind,Refusal.ManifestMismatch)
        Some((row,charged,encode(row.record).size.toLong))
      } catch { case e: TransferFailure if e.code == Refusal.Limit && count > 0 => None }
      selected match {
        case Some((row,bytes,frame)) if frame <= bounds.bytes-framed =>
          records += row.record; fields ++= row.fields; nativeBytes += bytes; framed += frame; count += 1
        case _ => check(count > 0,kind,Refusal.Limit); stop = true
      }
    }
    val result = records.result()
    val next = Option.when(more || count < pending.size)(Cursor(kind,snapshot,CursorPosition.Keyset(key(result.last))))
    val page = Page(result,next)
    page.check(kind,after,snapshot,bounds)
    ParentPage(ReadPage(page,visited,nativeBytes,framed),fields.result())
  }

  private def point(s: ReadSession, kind: Kind, entry: PostgresTransferOrderSeam.Entry, budget: Budget): Candidate = {
    val k = start(entry,kind)
    if (kind == Kind.Interval) {
      val at = entry.locator.tuple.getOrElse(throw TransferFailure(Refusal.ManifestMismatch,Some(kind)))
      val actual = lockedHeap(s)
      check(actual.identity == at.heap.identity && at.block >= 0 && at.block < at.heap.horizonBlocks && at.slot > 0 && at.slot <= 0xffff,kind,Refusal.SourceChanged)
      val record = found(s,Query(s"SELECT $intervalColumns FROM ONLY ${s.table(intervals)} WHERE ctid=?::tid",Seq(s"(${at.block},${at.slot})")),kind,Refusal.ManifestMismatch)(interval)
      check(key(record) == k && order.intervalRetained(s,record),kind,Refusal.ManifestMismatch)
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

  private def inner(s: ReadSession, parent: Key, after: Option[Key], max: Int): Inner = {
    val kind = parent.kind
    val table = native(kind)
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
        val selected = rows(s,Query(s"SELECT ordinal,id $common",args))(r => r.getInt(1) -> uuid(r,2))
        val pending = selected.map { (ordinal,id) =>
          val k = Key(kind,parent.parts ++ Vector(Part.Num(ordinal),Part.Id(id)))
          Pending(k,256L,b => if (kind == Kind.Passage) passage(s,k,b) else piece(s,k,b))
        }
        Inner(pending,selected.size,selected.size == max)
      case Kind.Span | Kind.Context =>
        val sizes = rows(s,Query(s"SELECT ${charge(accountFieldBytes("message_id"))} $common",args))(_.getLong(1))
        val (admitted,_) = admit(kind,sizes.map(n => ((),n)).toList,NativeBytes)
        if (admitted.isEmpty) Inner(Vector.empty,0,false)
        else {
          val data = rows(s,Query(s"SELECT ordinal,message_id,message_position,start_byte,end_byte $common",args.init :+ admitted.size)) { r =>
            val pos = r.getLong(1)
            val bytes = SpanBytes(r.getString(2),r.getInt(3),r.getInt(4),r.getInt(5))
            if (kind == Kind.Span) Record.Span(asId(parent.parts(0)),asId(parent.parts(1)),pos,bytes)
            else Record.Context(asId(parent.parts(0)),pos,bytes)
          }
          check(data.size == admitted.size,kind,Refusal.SourceChanged)
          Inner(data.zip(sizes).map((r,n) => Pending(key(r),n,_ => Candidate(r,Vector.empty))),sizes.size,
            sizes.size == max || sizes.size > data.size)
        }
      case Kind.PieceLink =>
        val data = rows(s,Query(s"SELECT chunk_id,piece_ordinal,passage_ordinal $common",args)) { r =>
          val record: Record.PieceLink = Record.PieceLink(asId(parent.parts(0)),uuid(r,1),r.getInt(2),r.getInt(3))
          Pending(key(record),256L,_ => {
            checkLink(s,record)
            Candidate(record,Vector.empty)
          })
        }
        Inner(data,data.size,data.size == max)
      case Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta =>
        val sizes = rows(s,Query(s"SELECT ${charge(accountFieldBytes("tag"))} $common",args))(_.getLong(1))
        val (admitted,_) = admit(kind,sizes.map(n => ((),n)).toList,NativeBytes)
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
          Inner(data.zip(sizes).map((r,n) => Pending(key(r),n,_ => Candidate(r,Vector.empty))),sizes.size,
            sizes.size == max || sizes.size > data.size)
        }
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
  }

  private def verifyCut(s: ReadSession, cut: Key, parent: Key): Unit = {
    val table = native(cut.kind)
    val parts = parent.parts :+ cut.parts(parent.parts.size)
    val predicate = table.columns.map(_ + "=?").mkString(" AND ")
    val from = s"FROM ONLY ${s.table(table.table)} WHERE $predicate"
    val has = if (cut.kind == Kind.Piece || cut.kind == Kind.Passage) {
      val matches = rows(s,Query(s"SELECT id $from LIMIT 2",parts.map(param)))(r => uuid(r,1))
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

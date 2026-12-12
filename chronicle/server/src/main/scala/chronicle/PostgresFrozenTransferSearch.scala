package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferSearchNative.*
import PostgresFrozenTransferSearchEvidence.*
import PostgresTransferBlockSeam.{Coordinate, Entry as BlockEntry, KindReader, ParentPage, Window}
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.*
import PostgresTransferRenderSeam.Renderer
import java.util.UUID
import ponygirls.retrieval.Incarnation
import ponygirls.retrieval.postgres.ManifestTransferSearch as Library

/** Checked source kinds only. Integration lends a fresh session; this reader owns no transaction or volume. */
private[chronicle] final class PostgresFrozenTransferSearch(frozen: Frozen, renderer: Renderer, index: Index,
  catalog: IndexProfileCatalog, defaultIndexing: Boolean) extends KindReader {
  private val evidence = new PostgresFrozenTransferSearchEvidence(catalog,defaultIndexing)
  private val snapshot = ExportWitness.Source(frozen).snapshot
  val kinds: Set[Kind] = Set(Kind.IndexExpectation,Kind.IndexInstallation,Kind.IndexPiece,Kind.AdmissionAccount,Kind.AdmissionMember,Kind.IndexOmission)
  // Current installations have no rejected gaps. Ruling E excludes collectable predecessors even when their
  // parts survive in a current carried range. No committed product root other than a current head pins them.
  val orderKinds: Set[Kind] = kinds - Kind.IndexInstallation
  private val Empty = Address(Vector.empty,None)
  private val PreparedRows = 16
  private val PageRows = 2

  private def borrowed(w: Read): Partition = {
    val p = index.partition(frozen,w.kind,w.locked)
    w.dependOn(p.dependencies)
    p
  }
  private def read[A](s: ReadSession,kind: Kind)(f: Read => A): A = boundary(kind) {
    val w = new Read(s,kind,renderer)
    w.check(kinds(kind),Refusal.SourceLayout)
    f(w)
  }
  private def member(k: Kind): Boolean = k == Kind.AdmissionMember
  private def admKind(k: Kind): Boolean = k == Kind.AdmissionMember || k == Kind.AdmissionAccount
  private def expectKey(ns: String,id: UUID): Key = Key(Kind.IndexExpectation,Vector(Part.Text(ns),Part.Id(id)))
  private def expectationEntry(ns: String,id: UUID): Entry = Entry(Span.One(Identity.Expectation(ns,id)),Address(Vector(Coordinate.Id(id)),None))
  private def pieceEntry(i: Installed): Entry = Entry(Span.Parent(Identity.Pieces(i.id,None),Vector(ChildColumn.Number,ChildColumn.Text)),
    Address(Vector(Coordinate.Id(i.id.session)),None))
  private def omissionEntry(r: Record.IndexOmission): Entry = Entry(Span.One(Identity.Omission(r.namespace,r.session,r.candidate,r.attempt)),
    Address(Vector(Coordinate.Id(r.session),Coordinate.Id(r.candidate),Coordinate.Number(r.attempt)),None))
  private def admissionKey(kind: Kind,ns: String,account: String,group: Option[String]): Key =
    Key(kind,Vector(Part.Text(ns),Part.Text(account)) ++ group.map(Part.Text.apply))
  private def admissionEntry(kind: Kind,ns: String,account: String,group: Option[String],tuple: TupleAt): Entry = {
    val key = group.fold(Identity.Account(ns,account))(Identity.Membership(ns,account,_))
    Entry(Span.One(key),Address(Vector.empty,Some(tuple)))
  }
  private def noKey(w: Read): Nothing = throw TransferFailure(Refusal.InvalidCursor,Some(w.kind))
  private def slot(k: Key): Option[(Int,String)] = k.parts.drop(4) match {
    case Vector(Part.Num(n),Part.Text(id)) => Some(Math.toIntExact(n) -> id)
    case _ => None
  }
  private def ns(k: Key): String = k.parts.head.asInstanceOf[Part.Text].value
  private def sourceId(k: Key): UUID = k.parts(1).asInstanceOf[Part.Id].value
  private def indexId(k: Key): IndexId = IndexId(ns(k),sourceId(k),k.parts(2).asInstanceOf[Part.Subject].value,k.parts(3).asInstanceOf[Part.Text].value)

  /** A one-unit prepare or comparison step. Integration invokes this under its fresh checked read before
    * recording parents or publishing blocks respectively; true means this partition is at EOF. */
  def prepare(s: ReadSession,kind: Kind): Boolean = read(s,kind) { w =>
    val p = borrowed(w)
    p.state match {
      case State.Complete => true
      case state =>
        val at = state match {
          case State.Preparing(t) => t
          case _ => Frontier.Start
        }
        val step = if (admKind(kind)) admissionPreparation(w,at) else logicalPreparation(w,at)
        p.prepare(step)
        step.through == Frontier.End
    }
  }

  def compare(s: ReadSession,kind: Kind): Boolean = read(s,kind) { w =>
    val p = borrowed(w)
    val before = p.compared
    if (before == Frontier.End) true
    else {
      val next = if (admKind(kind)) admissionComparison(w,p,before) else sourceComparison(w,before)
      p.compare(next)
      next.through == Frontier.End
    }
  }

  private def phase(f: Frontier): Int = f match {
    case Frontier.At(walk,_,_,_) => walk
    case _ => 0
  }
  private def idAfter(f: Frontier): Option[UUID] = f match {
    case Frontier.At(_,Address(Vector(Coordinate.Id(id)),None),_,_) => Some(id)
    case _ => None
  }
  private def atId(walk: Int,id: UUID): Frontier.At = Frontier.At(walk,Address(Vector(Coordinate.Id(id)),None),None,None)
  private def advance(walk: Int): Frontier.At = Frontier.At(walk,Empty,None,None)
  private def step(before: Frontier,after: Frontier,entries: Vector[Entry] = Vector.empty): Step = Step(before,after,entries,Vector.empty,Set.empty)
  private def withAttrs(before: Frontier,after: Frontier,entries: Vector[Entry],ps: Vector[PostgresFrozenTransferSearchAttributes.Proof]): Step =
    Step(before,after,entries,ps.flatMap(_.boundaries),ps.flatMap(_.reads).toSet)

  private def expectation(w: Read,ns: String,source: Source) = evidence.expectation(w,ns,source,w.head(ns,source.id))
  private def logicalPreparation(w: Read,before: Frontier): Step = w.kind match {
    case Kind.IndexExpectation => phase(before) match {
      case 0 =>
        w.orders(Revisions -> Vector("session_id","revision"))
        w.revisionSession(idAfter(before)).fold(step(before,advance(1))) { id =>
          val src = w.need(w.source(id))
          w.check(!src.tombstone && w.revisionExists(src),Refusal.ManifestMismatch)
          withAttrs(before,atId(0,id),Vector.empty,expectation(w,heads,src).flatMap(_._2).toVector)
        }
      case 1 | 3 =>
        val ns = if (phase(before) == 1) heads else pieces
        w.orders(Library.Lives -> Vector("namespace","source_id"))
        val page = w.lib.lives(ns,idAfter(before),PreparedRows)
        page.lastOption match {
          case None => step(before,if (ns == heads) advance(2) else Frontier.End)
          case Some((id,_)) =>
            // Consume a bounded native page; discarded lives still advance the frontier.
            val entries = page.flatMap { (id,l) =>
              val src = w.need(w.source(id))
              val sparse = if (ns == heads) !w.revisionExists(src) else src.published.isEmpty
              Option.when(l != Incarnation.Initial && sparse)(expectationEntry(ns,id))
            }
            step(before,atId(phase(before),id),entries)
        }
      case 2 =>
        w.orders(Generations -> Vector("id"))
        w.generationKeys(idAfter(before),1).headOption.fold(step(before,advance(3))) { (g,id) =>
          val source = w.need(w.source(id))
          if (source.published.contains(g) && !source.tombstone) {
            val proof = w.need(expectation(w,pieces,source),Refusal.ManifestMismatch)._2
            withAttrs(before,atId(2,g),Vector(expectationEntry(pieces,id)),proof.toVector)
          } else step(before,atId(2,g))
        }
      case _ => throw TransferFailure(Refusal.JournalDivergence,Some(w.kind))
    }
    case Kind.IndexPiece =>
      w.nativeHeadOrder()
      val page = w.lib.heads(pieces,idAfter(before),PreparedRows).take(PreparedRows)
      page.lastOption.fold(step(before,Frontier.End)) { last =>
        val entries = page.map(evidence.atHead(w,pieces,_)).filter(_.head.count > 0).map(pieceEntry)
        step(before,atId(0,last.source),entries)
      }
    case Kind.IndexOmission =>
      w.orders(Attempts -> Vector("session_id","candidate","attempt"))
      val after = before match {
        case Frontier.At(_, Address(Vector(Coordinate.Id(s),Coordinate.Id(c),Coordinate.Number(n)),None),_,_) => Some((s,c,Math.toIntExact(n)))
        case _ => None
      }
      val page = evidence.attemptKeys(w,after,PreparedRows)
      page.lastOption.fold(step(before,Frontier.End)) { (s,c,n) =>
        val entries = page.flatMap { (id,g,num) =>
          w.source(id).filter(_.published.contains(g)).flatMap(evidence.omission(w,_)).filter(_.attempt == num).map(omissionEntry)
        }
        step(before,Frontier.At(0,Address(Vector(Coordinate.Id(s),Coordinate.Id(c),Coordinate.Number(n)),None),None,None),entries)
      }
    case _ => noKey(w)
  }

  private def sourceComparison(w: Read,before: Frontier): Step = {
    w.orders(Sources -> Vector("id"))
    val limit = if (w.kind == Kind.IndexExpectation) 1 else PreparedRows
    val page = w.sources(idAfter(before),limit)
    page.lastOption.fold(step(before,Frontier.End)) { last =>
      val after = atId(0,last.id)
      w.kind match {
        case Kind.IndexExpectation =>
          val found = page.flatMap(s => namespaces.flatMap(n => expectation(w,n,s)))
          val entries = found.collect { case (e,_) if e.namespace == pieces || e.policy == IndexPolicy.Absent => expectationEntry(e.namespace,e.session) }
          withAttrs(before,after,entries,found.flatMap(_._2))
        case Kind.IndexPiece =>
          val emitted = page.flatMap { s =>
            w.head(pieces,s.id).map { h =>
              val i = evidence.atHead(w,pieces,h)
              w.check(i.g.exists(w.publicationCount(_) == h.count),Refusal.InvalidDensity)
              i
            }.filter(_.head.count > 0).map(pieceEntry)
          }
          step(before,after,emitted)
        case Kind.IndexOmission => step(before,after,page.flatMap(evidence.omission(w,_)).map(omissionEntry))
        case _ => noKey(w)
      }
    }
  }

  private def admission(w: Read,ns: String,found: Library.Admission,heap: Heap): Option[Entry] = found.account.map { account =>
    if (member(w.kind)) {
      val group = w.need(found.group,Refusal.MissingLink)
      val id = UUID.fromString(group)
      w.check(id.toString == group && w.groupMember(account,id),Refusal.MissingLink)
    } else w.check(w.ownerEnabled(account) && found.group.isEmpty,Refusal.MissingLink)
    admissionEntry(w.kind,ns,account,found.group,TupleAt(heap,found.tuple.block,found.tuple.slot))
  }
  private def admissionPreparation(w: Read,before: Frontier): Step = {
    w.physicalOrder()
    val seen = w.capture(if (member(w.kind)) Library.Members else Library.Accounts)
    val existing = before match {
      case Frontier.At(_,a,_,Some(h)) =>
        w.check(h.identity == seen.identity,Refusal.SourceChanged)
        val blocks = a.parts match { case Vector(Coordinate.Number(n)) => n; case _ => 0L }
        (h,a.tuple.fold(Library.Tuple(blocks,0))(t => Library.Tuple(t.block,t.slot)))
      case _ => (seen,Library.Tuple(0L,0))
    }
    val (heap,lower) = existing
    if (lower.block >= heap.horizonBlocks) Step(before,Frontier.End,Vector.empty,Vector.empty,Set(heap))
    else {
      val pages = namespaces.map(n => n -> w.lib.admissionRange(n,member(w.kind),lower,Library.Tuple(lower.block+1,0),PreparedRows))
      val first = pages.head._2
      w.check(pages.last._2.map(_.tuple) == first.map(_.tuple),Refusal.SourceChanged)
      val entries = pages.flatMap((ns,rows) => rows.flatMap(admission(w,ns,_,heap)))
      val through = if (first.size < PreparedRows) Address(Vector(Coordinate.Number(lower.block+1)),None)
        else Address(Vector.empty,first.lastOption.map(x => TupleAt(heap,x.tuple.block,x.tuple.slot)))
      Step(before,Frontier.At(0,through,None,Some(heap)),entries,Vector.empty,Set(heap))
    }
  }
  private def derefAdmission(w: Read,expected: Key,e: Entry): Record = {
    val at = w.need(e.locator.tuple,Refusal.InvalidRecord)
    val got = w.need(w.lib.admissionAt(ns(expected),member(w.kind),Library.Tuple(at.block,at.slot)),Refusal.MissingLink)
    val a = w.need(admission(w,ns(expected),got,at.heap),Refusal.MissingLink)
    w.check(a == e,Refusal.ManifestMismatch)
    val info = expected.parts.collect { case Part.Text(t) => t }
    val row = info match {
      case Vector(ns,account) => Record.AdmissionAccount(ns,account)
      case Vector(ns,account,group) => Record.AdmissionMember(ns,account,group)
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(w.kind))
    }
    w.check(got.account.contains(info(1)) && got.group == info.lift(2),Refusal.ManifestMismatch)
    row
  }
  private def admissionComparison(w: Read,p: Partition,before: Frontier): Step = {
    val cursor = before match {
      case Frontier.At(_,_,logical,_) => logical
      case _ => None
    }
    if (member(w.kind)) {
      w.orders(Members -> Vector("group_id","user_id"))
      val after = cursor.collect { case Identity.Membership(_,a,g) => UUID.fromString(g) -> a }
      val rows = w.directoryMembers(after,PreparedRows)
      rows.lastOption.fold(step(before,Frontier.End)) { (g,a) =>
        val expected = rows.flatMap((group,account) => namespaces.map(n => admissionKey(w.kind,n,account,Some(group.toString))))
        val entries = expected.map { k => val e = w.need(p.exact(k)); derefAdmission(w,k,e); e }
        step(before,Frontier.At(0,Empty,Some(Identity.Membership(heads,a,g.toString)),None),entries)
      }
    } else {
      w.orders(Users -> Vector("id"))
      val after = cursor.collect { case Identity.Account(_,a) => a }
      val rows = w.directoryAccounts(after,PreparedRows)
      rows.lastOption.fold(step(before,Frontier.End)) { (a,_) =>
        val expected = rows.collect { case (enabled,true) => enabled }.flatMap(x => namespaces.map(n => admissionKey(w.kind,n,x,None)))
        val entries = expected.map { k => val e = w.need(p.exact(k)); derefAdmission(w,k,e); e }
        step(before,Frontier.At(0,Empty,Some(Identity.Account(heads,a)),None),entries)
      }
    }
  }

  private def leaves(w: Read,after: Option[Key]): Iterator[Key] = {
    w.orders(Revisions -> Vector("session_id","revision"))
    val p = borrowed(w)
    val native = if (after.exists(ns(_) != heads)) Iterator.empty else Iterator.unfold(Option(after.map(sourceId))) { cursor =>
      cursor.flatMap(w.revisionSession).map(n => (expectKey(heads,n),Some(Some(n))))
    }
    val prepared = p.seek(after,PageRows+1).iterator.map {
      case e @ Entry(Span.One(Identity.Expectation(ns,id)),_) =>
        w.check(e == expectationEntry(ns,id),Refusal.ManifestMismatch)
        expectKey(ns,id)
      case _ => throw TransferFailure(Refusal.ManifestMismatch,Some(w.kind))
    }
    val a = native.buffered
    val b = prepared.buffered
    Iterator.unfold(()) { _ =>
      if (!a.hasNext && !b.hasNext) None
      else if (!b.hasNext || a.hasNext && keyOrder.lt(a.head,b.head)) Some(a.next() -> ())
      else {
        w.check(!a.hasNext || a.head != b.head,Refusal.Duplicate)
        Some(b.next() -> ())
      }
    }
  }
  private def installations(w: Read,after: Option[Key]): Iterator[Installed] = {
    w.nativeHeadOrder()
    namespaces.iterator.dropWhile(n => after.exists(k => textOrder.lt(n,ns(k)))).flatMap { n =>
      val from = after.filter(k => ns(k) == n)
      from.foreach(k => checkHeadCursor(w,k))
      w.lib.heads(n,from.map(sourceId),PageRows).iterator.map(evidence.atHead(w,n,_))
    }
  }
  private def checkHeadCursor(w: Read,k: Key): Installed = {
    val n = ns(k)
    val h = w.need(w.head(n,sourceId(k)),Refusal.InvalidCursor)
    val i = evidence.atHead(w,n,h)
    w.check(i.id == indexId(k),Refusal.InvalidCursor)
    i
  }
  private def startSlot(w: Read,i: Installed,k: Key): Int = {
    val (n,id) = w.need(slot(k),Refusal.InvalidCursor)
    w.orders(Library.Verified -> Vector("namespace","token","ordinal"))
    w.check(n >= 0 && n < i.head.count && w.lib.verifiedSlot(i.id.namespace,i.head.pin.id,n).contains(id),Refusal.InvalidCursor)
    Math.incrementExact(n)
  }
  private def piecePositions(w: Read,after: Option[Key]): Iterator[(Installed,Int)] = {
    w.nativeHeadOrder()
    val p = borrowed(w)
    val h = after.filter(ns(_) == heads)
    val native = if (after.exists(ns(_) == pieces)) Iterator.empty else {
      val last = h.map(k => checkHeadCursor(w,k))
      last.iterator.flatMap(i => (startSlot(w,i,h.get) until i.head.count).iterator.map(i -> _)) ++
        w.lib.heads(heads,h.map(sourceId),PageRows).iterator.map(evidence.atHead(w,heads,_)).flatMap(i => (0 until i.head.count).iterator.map(i -> _))
    }
    def parent(e: Entry): Installed = e match {
      case Entry(Span.Parent(Identity.Pieces(id,None),Vector(ChildColumn.Number,ChildColumn.Text)),Address(Vector(Coordinate.Id(src)),None)) =>
        val i = checkHeadCursor(w,indexKey(Kind.IndexPiece,id))
        w.check(src == id.session && i.head.count > 0,Refusal.ManifestMismatch)
        i
      case _ => throw TransferFailure(Refusal.ManifestMismatch,Some(w.kind))
    }
    val cover = after.filter(ns(_) == pieces).map { k =>
      val i = parent(w.need(p.covering(k),Refusal.InvalidCursor))
      (i,startSlot(w,i,k))
    }
    native ++ cover.iterator.flatMap((i,n) => (n until i.head.count).iterator.map(i -> _)) ++
      p.seek(after,PageRows+1).iterator.map(parent).flatMap(i => (0 until i.head.count).iterator.map(i -> _))
  }

  import PostgresTransferBlockSeam.PreparedField
  private def candidates(w: Read,after: Option[Key]): Iterator[(Record,Vector[PreparedField])] = w.kind match {
    case Kind.IndexExpectation => leaves(w,after).map { k =>
      val (e,p) = w.need(expectation(w,ns(k),w.need(w.source(sourceId(k)))),Refusal.ManifestMismatch)
      w.check(key(e) == k,Refusal.ManifestMismatch)
      (e,p.flatMap(_.field).toVector)
    }
    case Kind.IndexInstallation => installations(w,after).map { i => val (e,p) = evidence.installation(w,i); (e,p.toVector) }
    case Kind.IndexPiece => piecePositions(w,after).map((i,n) => evidence.piece(w,i,n))
    case Kind.AdmissionAccount | Kind.AdmissionMember => borrowed(w).seek(after,PageRows+1).iterator.map { e =>
      val k = e.span match {
        case Span.One(Identity.Account(ns,a)) => admissionKey(w.kind,ns,a,None)
        case Span.One(Identity.Membership(ns,a,g)) => admissionKey(w.kind,ns,a,Some(g))
        case _ => throw TransferFailure(Refusal.ManifestMismatch,Some(w.kind))
      }
      (derefAdmission(w,k,e),Vector.empty)
    }
    case Kind.IndexOmission => borrowed(w).seek(after,PageRows+1).iterator.map { e =>
      val row = e match {
        case Entry(Span.One(Identity.Omission(`pieces`,s,_,_)),_) => w.need(evidence.omission(w,w.need(w.source(s))),Refusal.MissingLink)
        case _ => throw TransferFailure(Refusal.ManifestMismatch,Some(w.kind))
      }
      w.check(omissionEntry(row) == e,Refusal.ManifestMismatch)
      (row,Vector.empty)
    }
    case _ => noKey(w)
  }

  def parents(s: ReadSession,observed: Frozen,kind: Kind,after: Option[Cursor],bounds: Bounds): ParentPage = read(s,kind) { w =>
    w.check(observed == frozen,Refusal.SourceChanged)
    val last = after.map(c => {
      c.check(kind,snapshot)
      c.position match {
        case CursorPosition.Keyset(k) => w.check(namespaces.contains(ns(k)),Refusal.InvalidCursor); k
        case _ => noKey(w)
      }
    })
    val rows = Vector.newBuilder[Record]
    val fields = Vector.newBuilder[PreparedField]
    val it = candidates(w,last)
    val limit = math.min(bounds.records,PageRows)
    var framed = 0L
    var count = 0
    var more = true
    var fits = true
    var visited = 0
    while (count < limit && more && fits) {
      try {
        if (!it.hasNext) more = false
        else {
          val (r,prepared) = it.next()
          visited += 1
          val n = encode(r).size
          if (n > bounds.bytes-framed) throw TransferFailure(Refusal.Limit,Some(kind))
          framed += n
          count += 1
          rows += r
          prepared.foreach(fields += _)
        }
      } catch {
        case e: TransferFailure if e.code == Refusal.Limit && count > 0 =>
          // The next unit starts at the last emitted key, not at this inadmissible candidate.
          fits = false
      }
    }
    val done = rows.result()
    val next = Option.when(more)(Cursor(kind,snapshot,CursorPosition.Keyset(key(done.last))))
    val page = Page(done,next)
    page.check(kind,after,snapshot,bounds)
    ParentPage(PostgresFrozenTransferRead.ReadPage(page,visited,w.budget.nativeBytes,framed),fields.result())
  }

  def block(s: ReadSession,entry: BlockEntry,window: Window): Bytes = read(s,entry.parent.kind) { w =>
    val k = entry.parent
    val n = ns(k)
    w.check(namespaces.contains(n) && entry.locator == locator(k) && entry.form == valueForm(k.kind,entry.field),Refusal.InvalidRecord)
    k.kind match {
      case Kind.IndexPiece => evidence.pieceWindow(w,checkHeadCursor(w,k),entry,window)
      case Kind.IndexInstallation | Kind.IndexExpectation =>
        val (offset,pos) = window match {
          case Window.Element(o,p) => (o,p)
          case _ => throw TransferFailure(Refusal.InvalidBytes,Some(k.kind))
        }
        if (k.kind == Kind.IndexInstallation) {
          val i = checkHeadCursor(w,k)
          if (n == heads) PostgresFrozenTransferSearchAttributes.windowHead(w,w.headProjection(i.source),entry,offset,pos)
          else PostgresFrozenTransferSearchAttributes.windowInstalled(w,evidence.description(w,i),n,entry,offset,pos)
        } else {
          val src = w.need(w.source(sourceId(k)))
          val p = borrowed(w)
          val identity = Identity.Expectation(n,src.id)
          if (n == heads) {
            val held = w.need(p.boundary(BlockStart(identity,ValueField.Attributes,offset)),Refusal.InvalidBytes)
            w.check(held.position == pos,Refusal.InvalidBytes)
            PostgresFrozenTransferSearchAttributes.windowHead(w,w.headProjection(src),entry,offset,pos)
          } else {
            val g = w.need(src.published.flatMap(w.generation))
            PostgresFrozenTransferSearchAttributes.windowExpected(w,g,p,identity,entry,offset,pos)
          }
        }
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(k.kind))
    }
  }
}

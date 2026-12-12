package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferArchive.*
import PostgresFrozenTransferRead.*
import PostgresTransferBlockSeam.Coordinate
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.*
import java.util.UUID

/** The order index stores cut selectors and emitting ranges, not child rows. */
private[chronicle] final class PostgresFrozenTransferArchiveOrder(index: Index, files: PostgresFrozenTransferArchiveFiles.Reads) {
  val kinds: Set[Kind] = orderKinds
  private def borrowed(c: UnitRead, f: Frozen, k: Kind): Partition =
    index.partition(f, k, _ => None) // every walker below uses native logical keys, not heap addresses
  private def identified(kind: Kind, parts: FixedPart*): Identity = Identity.Fixed(kind, parts.toVector)
  private def address(r: RevisionId, child: Option[Int] = None): Address =
    Address(Vector[Component](Coordinate.Id(r.session), Coordinate.Number(r.revision)) ++ child.map[Component](i => Coordinate.Number(i)), None)
  private def addressId(c: UnitRead, locator: Address): RevisionId = {
    c.need(locator.tuple.isEmpty)
    locator.parts.take(2) match {
      case Vector(Coordinate.Id(id), Coordinate.Number(rev)) => RevisionId(id, c.count(rev))
      case _ => c.fail(Refusal.InvalidRecord)
    }
  }
  private def addressFile(c: UnitRead, locator: Address): Int = locator.parts match {
    case Vector(Coordinate.Id(_), Coordinate.Number(_), Coordinate.Number(file)) => c.count(file)
    case _ => c.fail(Refusal.InvalidRecord)
  }
  private def nativeRevision(c: UnitRead, at: Option[RevisionId], backwards: Boolean = false): Option[RevisionId] = {
    val tail = at.fold("")(_ => if (backwards) "WHERE (session_id,revision)<(?,?)" else "WHERE (session_id,revision)>(?,?)")
    val by = if (backwards) "DESC" else "ASC"
    c.one(Query(s"SELECT session_id,revision FROM ONLY ${c.table(Revisions)} $tail ORDER BY session_id $by,revision $by LIMIT 1",
      at.toVector.flatMap(revArgs)))(r => RevisionId(c.uuid(r, 1), r.getInt(2)))
  }
  private def epochOf(c: UnitRead, id: RevisionId): Option[UUID] =
    c.must(Query(s"SELECT epoch FROM ONLY ${c.table(Revisions)} WHERE $RevisionWhere", revArgs(id)))(c.optId(_, 1))
  private def rawPath(c: UnitRead, epoch: UUID, session: UUID): (String, Long) = {
    val predicate = s"FROM ONLY ${c.table(Epochs)} WHERE id=?"
    val native = c.must(Query(s"SELECT ${charge(accountFieldBytes("raw_path"))} $predicate", Seq(epoch)))(_.getLong(1))
    c.need(native > 0 && native <= NativeBytes, Refusal.Limit)
    c.must(Query(s"SELECT session_id,raw_path $predicate", Seq(epoch))) { r =>
      c.need(c.uuid(r, 1) == session, Refusal.MissingLink); c.text(r, 2) -> native
    }
  }
  private def walkOrders(c: UnitRead): Unit = {
    val extra = c.kind match {
      case Kind.RecordKey => Vector(EpochKeys)
      case Kind.Message => Vector(EpochMessages, LegacyPositions)
      case Kind.Origin => Vector(LegacyPositions)
      case _ => Vector.empty
    }
    val _ = c.table(Revisions)
    requireOrders(c.s, Vector(Revisions, Epochs) ++ extra)
    if (c.placement != Placement.Store) { val _ = files.root(c) }
  }
  private def step(before: Frontier, through: Frontier, entries: Vector[Entry] = Vector.empty): Step =
    Step(before, through, entries, Vector.empty, Set.empty)
  private def committed(e: Option[UUID], c: UnitRead, id: RevisionId): Boolean = e match {
    case None => true
    // Epoch reuse is consecutive within one session: ingest/append can continue only the current head's
    // epoch; replacement allocates another, and a legacy cut interrupts it. Compare independently below.
    case Some(epoch) => !nativeRevision(c, Some(id)).exists(n => n.session == id.session && epochOf(c, n).contains(epoch))
  }
  private def recordKey(c: UnitRead, epoch: UUID, end: Int, after: Option[(Int, Digest)], backwards: Boolean = false): Option[(Int, Digest)] = {
    val tail = after.fold("")(_ => " AND (record_index,record_key)>(?,decode(?,'hex'))")
    val by = if (backwards) "DESC" else "ASC"
    val args = Seq[Sql.Param](epoch, end) ++ after.toList.flatMap((n, d) => Seq(n, d.hex))
    c.one(Query(s"""SELECT record_index,record_key FROM ONLY ${c.table(EpochKeys)} WHERE epoch=? AND record_index>=0
      AND record_index<?$tail ORDER BY record_index $by,record_key $by LIMIT 1""", args))(r => r.getInt(1) -> c.digest(r, 2))
  }
  private def emissions(c: UnitRead, rev: RevisionMeta, file: Option[Int]): Vector[Entry] = {
    import Part.*
    val org: Part.Archive = Archive(rev.origin)
    def one(parts: FixedPart*): Entry = Entry(Span.One(identified(c.kind, parts*)), address(rev.id, file))
    def range(lo: Vector[FixedPart], hi: Vector[FixedPart]): Entry =
      Entry(Span.Closed(identified(c.kind, lo*), identified(c.kind, hi*)), address(rev.id, file))
    c.kind match {
      case Kind.Origin => Vector(one(org))
      case Kind.Message =>
        if (rev.prefix.nonEmpty && rev.messages > 0) Vector(range(Vector(org, Num(0)), Vector(org, Num(rev.messages - 1)))) else Vector.empty
      case Kind.RecordKey =>
        val endpoints = rev.origin match {
          case ArchiveOrigin.Epoch(epoch) =>
            val n = rev.prefix.get.recordCount
            recordKey(c, epoch, n, None).map { lo =>
              val hi = recordKey(c, epoch, n, None, backwards = true).getOrElse(c.fail(Refusal.ManifestMismatch))
              range(Vector(org, Num(lo._1), Hash(lo._2)), Vector(org, Num(hi._1), Hash(hi._2)))
            }
          case _: ArchiveOrigin.Legacy => None
        }
        endpoints.toVector
      case Kind.RevisionFile =>
        // The native first-revision seek handles positive histories. Record only the ends of zero-file
        // gaps, so an imported old zero-file run cannot turn a read or EOF into an unbounded filter.
        val followsZero = rev.files > 0 && nativeRevision(c, Some(rev.id), backwards = true).exists(p => revision(c, p).files == 0)
        Option.when(followsZero)(range(Vector(Id(rev.id.session), Num(rev.id.revision), Num(0)),
          Vector(Id(rev.id.session), Num(rev.id.revision), Num(rev.files - 1)))).toVector
      case Kind.File => Option.when(rev.files > 0)(range(Vector(org, Num(0)), Vector(org, Num(rev.files-1)))).toVector
      case Kind.FileBlock | Kind.FileExtent => file.toVector.flatMap { ordinal =>
        val cut = files.cut(c, rev, ordinal)
        if (cut.ref.length == 0) Vector.empty
        else {
          val prefix = identified(c.kind, org, Num(ordinal))
          Vector(Entry(Span.Parent(prefix, Vector(ChildColumn.Number)), address(rev.id, file)))
        }
      }
      case _ => c.fail(Refusal.SourceLayout)
    }
  }
  private def fileKind(c: UnitRead): Boolean = c.kind == Kind.FileBlock || c.kind == Kind.FileExtent
  private def noPlacement(c: UnitRead): Boolean = (c.kind, c.placement) match {
    case (Kind.FileBlock, _: Placement.Files) | (Kind.FileExtent, Placement.Store) => true
    case _ => false
  }
  private def slots(c: UnitRead, rev: RevisionMeta, prior: Int, backwards: Boolean): Option[Int] = {
    if (!fileKind(c)) None
    else {
      val next = if (backwards) prior - 1 else prior + 1
      Option.when(next >= 0 && next < rev.files)(next)
    }
  }
  private def moreSlots(c: UnitRead, f: Frontier, reverse: Boolean): Option[(RevisionMeta, Int)] = f match {
    case Frontier.At(_, loc, _, _) if fileKind(c) && loc.parts.size == 3 =>
      val rev = revision(c, addressId(c, loc)); slots(c, rev, addressFile(c, loc), reverse).map(rev -> _)
    case _ => None
  }
  private def at(walk: Int, rev: RevisionId, file: Option[Int] = None): Frontier.At = Frontier.At(walk, address(rev, file), None, None)
  private def readAddress(f: Frontier): Option[Address] = f match {
    case Frontier.At(_, loc, _, _) => Some(loc)
    case _ => None
  }
  private def produce(c: UnitRead, before: Frontier, rev: RevisionMeta, slot: Option[Int], walk: Int): Step =
    step(before, at(walk, rev.id, slot), emissions(c, rev, slot))

  private def nativeStep(c: UnitRead, before: Frontier, id: RevisionId, reverse: Boolean): Step = {
    val legacy = PostgresFrozenTransferArchiveLegacy
    val proof = Option.when(c.kind == Kind.Origin && epochOf(c, id).isEmpty)(legacy.projection(c, legacy.projectionQuery(c, id)))
    val rev = revision(c, id, proof.map(_.end))
    if (reverse && c.kind == Kind.Message) certifyLegacyEnds(c, rev)
    val slot = slots(c, rev, if (reverse) rev.files else -1, reverse)
    val through = at(if (reverse) 2 else 0, id, slot)
    val entries = proof.filter(_.renderEquivalent) match {
      case Some(p) =>
        val origin = identified(Kind.Origin, Part.Archive(ArchiveOrigin.Legacy(id)))
        Vector(Entry(Span.One(origin), address(id, Some(p.end))))
      case None => emissions(c, rev, slot)
    }
    step(before, through, entries)
  }

  def legacyEvidence(c: UnitRead, frozen: Frozen): Partition = {
    val p = borrowed(c, frozen, Kind.Origin)
    c.need(p.state == State.Complete && p.compared == Frontier.End, Refusal.NotReady)
    p
  }

  def legacyRow(c: UnitRead, p: Partition, id: RevisionId, position: Int): Boolean = legacyEnd(c, p, id).exists { end =>
    c.need(position >= 0 && position < end, Refusal.InvalidRecord)
    true
  }

  private def legacyEnd(c: UnitRead, p: Partition, id: RevisionId): Option[Int] = {
    val part: Part.Archive = Part.Archive(ArchiveOrigin.Legacy(id))
    val entry = p.exact(Key(Kind.Origin, Vector(part))).getOrElse(c.fail(Refusal.ManifestMismatch))
    val expected = address(id)
    c.need(entry.span == Span.One(identified(Kind.Origin, part)) && entry.locator.tuple.isEmpty, Refusal.ManifestMismatch)
    if (entry.locator == expected) None // no equivalent rendering proved, or completed pre-certificate directory
    else entry.locator.parts match {
      case Vector(session, rev, Coordinate.Number(end)) if Vector(session, rev) == expected.parts =>
        Some(c.count(end, Refusal.ManifestMismatch))
      case _ => c.fail(Refusal.ManifestMismatch)
    }
  }

  def prepareStep(s: ReadSession, f: Frozen, k: Kind): Boolean = {
    val c = new UnitRead(s, k, f.header.placement)
    walkOrders(c)
    val p = borrowed(c, f, k)
    val before = p.state match {
      case State.Complete => return true
      case State.Absent => Frontier.Start
      case State.Preparing(at) => at
    }
    val next = if (noPlacement(c)) step(before, Frontier.End) else moreSlots(c, before, reverse = false) match {
      case Some((r, file)) => produce(c, before, r, Some(file), 0)
      case None => nativeRevision(c, readAddress(before).map(addressId(c, _))) match {
        case None => step(before, Frontier.End)
        case Some(id) if k == Kind.RevisionFile || committed(epochOf(c, id), c, id) =>
          nativeStep(c, before, id, reverse = false)
        case Some(id) => step(before, at(0, id))
      }
    }
    p.prepare(next)
    next.through == Frontier.End
  }

  /** Independent census: epochs are enumerated by their own primary key, including unreferenced
    * scratch. Find a committed revision with the partial index; find the last cut with at most
    * log2(Int.MaxValue)+1 point probes on that source's revision PK. Do not select by message count.
    */
  private def epochSeed(c: UnitRead, epoch: UUID, session: UUID): Option[RevisionId] = {
    val valid = c.must(Query("""SELECT EXISTS(SELECT FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class t ON t.oid=i.indrelid
      JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
      JOIN pg_catalog.pg_am am ON am.oid=ix.relam WHERE n.nspname=? AND t.relname=? AND am.amname='btree'
      AND i.indisvalid AND i.indisready AND i.indnkeyatts=2 AND i.indoption[0]=0 AND i.indoption[1]=0
      AND pg_catalog.pg_get_indexdef(i.indexrelid,1,true)='epoch' AND pg_catalog.pg_get_indexdef(i.indexrelid,2,true)='message_count'
      AND pg_catalog.pg_get_expr(i.indpred,i.indrelid)='(epoch IS NOT NULL)')""", Seq(c.s.schema, Revisions.relation)))(_.getBoolean(1))
    c.need(valid, Refusal.SourceLayout)
    c.one(Query(s"SELECT session_id,revision FROM ONLY ${c.table(Revisions)} WHERE epoch=? ORDER BY message_count LIMIT 1",
      Seq(epoch))) { r =>
      c.need(c.uuid(r, 1) == session, Refusal.ManifestMismatch); RevisionId(session, r.getInt(2))
    }
  }
  private def finalCut(c: UnitRead, epoch: UUID, seed: RevisionId): RevisionMeta = {
    requireOrders(c.s, Vector(Sources))
    val head = c.must(Query(s"SELECT revision,tombstone FROM ONLY ${c.table(Sources)} WHERE id=?", Seq(seed.session))) { r =>
      c.need(!r.getBoolean(2), Refusal.ManifestMismatch); r.getInt(1)
    }
    c.need(head >= seed.revision && seed.revision > 0, Refusal.ManifestMismatch)
    var lo = seed.revision; var hi = head
    while (lo < hi) {
      val mid = (lo.toLong + (hi.toLong-lo+1)/2).toInt
      if (epochOf(c, seed.copy(revision = mid)).contains(epoch)) lo = mid else hi = mid-1
    }
    revision(c, seed.copy(revision = lo))
  }
  private def nextEpoch(c: UnitRead, after: Option[UUID]): Option[(UUID, UUID)] = {
    val predicate = after.fold("")(_ => "WHERE id>?")
    c.one(Query(s"SELECT id,session_id FROM ONLY ${c.table(Epochs)} $predicate ORDER BY id LIMIT 1", after.toSeq))(r =>
      c.uuid(r, 1) -> c.uuid(r, 2))
  }
  private def epochCensus(c: UnitRead, before: Frontier): Option[Step] = {
    val (lastEpoch, prior) = before match {
      case Frontier.Start => None -> None
      case Frontier.At(1, loc, None, None) => loc.parts.headOption match {
        case Some(Coordinate.Id(e)) => Some(e) -> Option.when(loc.parts.size > 1)(loc.copy(parts = loc.parts.tail))
        case _ => c.fail(Refusal.JournalDivergence)
      }
      case _ => return None
    }
    def through(epoch: UUID, r: Option[(RevisionId, Option[Int])]): Frontier.At =
      Frontier.At(1, Address(Vector[Component](Coordinate.Id(epoch)) ++ r.toVector.flatMap((id, i) => address(id, i).parts), None),
        None, None)
    val remaining = prior.filter(_.parts.size == 3).flatMap { loc =>
      val rev = revision(c, addressId(c, loc))
      slots(c, rev, addressFile(c, loc), backwards = true).map { i =>
        step(before, through(lastEpoch.get, Some(rev.id -> Some(i))), emissions(c, rev, Some(i)))
      }
    }
    remaining.orElse(nextEpoch(c, lastEpoch).map { (epoch, session) =>
      epochSeed(c, epoch, session) match {
        case Some(seed) =>
          val r = finalCut(c, epoch, seed)
          val file = slots(c, r, r.files, backwards = true)
          step(before, through(epoch, Some(r.id -> file)), emissions(c, r, file))
        case None => step(before, through(epoch, None))
      }
    })
  }
  private def certifyLegacyEnds(c: UnitRead, r: RevisionMeta): Unit = {
    val a = revArgs(r.id)
    val table = c.table(LegacyPositions)
    def position(order: String): Option[Int] = c.one(Query(s"SELECT position FROM ONLY $table WHERE $RevisionWhere ORDER BY position $order LIMIT 1", a))(_.getInt(1))
    val low = position("ASC"); val high = position("DESC")
    c.need(if (r.messages == 0) low.isEmpty && high.isEmpty else low.contains(0) && high.contains(r.messages-1), Refusal.InvalidDensity)
  }
  private def projectionPositions(c: UnitRead, after: Option[(RevisionId, Int)], limit: Int): Vector[(RevisionId, Int)] = {
    val q = PostgresFrozenTransferArchiveLegacy.positions(c, after, limit)
    Sql.rows(c.s.connection, q.sql, q.args*)(r => RevisionId(c.uuid(r, 1), r.getInt(2)) -> r.getInt(3)).toVector
  }
  private def projectionAt(c: UnitRead, after: Option[(RevisionId, Int)]): Option[(RevisionId, Int)] =
    projectionPositions(c, after, 1).headOption
  private def projectionCensus(c: UnitRead, before: Frontier): Step = {
    val old = before match {
      case Frontier.At(3, loc, _, _) => Some(addressId(c, loc) -> addressFile(c, loc))
      case _ => None
    }
    val rows = projectionPositions(c, old, Bounds.Production.records)
    if (rows.isEmpty) step(before, Frontier.End)
    else {
      val parents = rows.map(_._1).distinct
      val q = PostgresFrozenTransferArchiveLegacy.projectionParents(c, parents)
      val hits = Sql.rows(c.s.connection, q.sql, q.args*) { r =>
        val id = RevisionId(c.optId(r, 1).getOrElse(c.fail(Refusal.MissingLink)), r.getInt(2))
        id -> c.optId(r, 3)
      }.groupMap(_._1)(_._2)
      parents.foreach(id => hits.getOrElse(id, Nil) match {
        case epoch :: Nil => c.need(epoch.isEmpty, Refusal.InvalidDensity)
        case Nil => c.fail(Refusal.MissingLink)
        case _ => c.fail(Refusal.Duplicate)
      })
      var prior = old
      rows.foreach { case (id, n) =>
        c.need(n >= 0 && n.toLong == prior.filter(_._1 == id).fold(0L)(_._2.toLong+1), Refusal.InvalidDensity)
        prior = Some(id -> n)
      }
      val (id, n) = rows.last
      step(before, at(3, id, Some(n)))
    }
  }
  /** Walk the base revisions in reverse. The frontier is the actual successor of the next row this
    * census consumes. At a zero row, an emitting successor is an exit from that gap. Internal zero rows
    * and a trailing gap have no exit of their own. No preparation selector or predecessor probe is used.
    */
  private def revisionFileCensus(c: UnitRead, before: Frontier, successor: Option[RevisionId]): Step =
    nativeRevision(c, successor, backwards = true) match {
      case None => step(before, Frontier.End)
      case Some(id) =>
        val current = revision(c, id)
        val exits = if (current.files != 0) Vector.empty else successor.toVector.flatMap { next =>
          val exit = revision(c, next)
          if (exit.files == 0) Vector.empty else {
            val first = files.cut(c, exit, 0)
            val last = if (exit.files == 1) first else files.cut(c, exit, exit.files-1)
            def endpoint(file: PostgresFrozenTransferArchiveFiles.Cut): Identity =
              Identity.Fixed(Kind.RevisionFile, Vector(Part.Id(next.session), Part.Num(next.revision), Part.Num(file.file.file)))
            val location = Address(Vector[Component](Coordinate.Id(next.session), Coordinate.Number(next.revision)), None)
            Vector(Entry(Span.Closed(endpoint(first), endpoint(last)), location))
          }
        }
        step(before, at(2, id), exits)
    }

  def compareStep(s: ReadSession, f: Frozen, k: Kind): Boolean = {
    val c = new UnitRead(s, k, f.header.placement)
    walkOrders(c)
    val partition = borrowed(c, f, k)
    val before = partition.compared
    if (before == Frontier.End) return true
    val revCursor = before match {
      case Frontier.At(2, loc, _, _) => Some(loc)
      case _ => None
    }
    def revisionCensus: Step = {
      val back = revCursor.flatMap(loc => moreSlots(c, at(2, addressId(c, loc),
        Option.when(loc.parts.size == 3)(addressFile(c, loc))), reverse = true))
      back match {
        case Some((r, file)) => produce(c, before, r, Some(file), 2)
        case None => nativeRevision(c, revCursor.map(addressId(c, _)), backwards = true) match {
          case None => if (k == Kind.Message) projectionCensus(c, before) else step(before, Frontier.End)
          case Some(id) if epochOf(c, id).isEmpty => nativeStep(c, before, id, reverse = true)
          case Some(id) => step(before, at(2, id))
        }
      }
    }
    val next = if (noPlacement(c)) step(before, Frontier.End) else before match {
      case Frontier.At(3, _, _, _) => projectionCensus(c, before)
      case _ if k == Kind.RevisionFile => revisionFileCensus(c, before, revCursor.map(addressId(c, _)))
      case _ => epochCensus(c, before).getOrElse(revisionCensus)
    }
    partition.compare(next)
    next.through == Frontier.End
  }

  private def toKey(c: UnitRead, identity: Identity): Key = identity match {
    case Identity.Fixed(k, ps) if k == c.kind => Key(k, ps)
    case _ => c.fail(Refusal.ManifestMismatch)
  }
  private def low(c: UnitRead, span: Span): Key = toKey(c, span match {
    case Span.One(k) => k
    case Span.Closed(lo, _) => lo
    case Span.Parent(k, _) => k
  })
  private def inside(c: UnitRead, span: Span, key: Key): Boolean = span match {
    case Span.One(k) => toKey(c, k) == key
    case Span.Closed(a, b) => keyOrder.gteq(key, toKey(c, a)) && keyOrder.lteq(key, toKey(c, b))
    case Span.Parent(k, _) => key.parts.startsWith(toKey(c, k).parts)
  }
  private def message(c: UnitRead, origin: ArchiveOrigin, position: Int, cut: Option[RevisionId] = None): Candidate = {
    val k = Key(Kind.Message, Vector(Part.Archive(origin), Part.Num(position)))
    val loc = cut.fold(locator(c, k))(id => epochLocator(c, k, id))
    Candidate(k, 256L, Vector(ValueField.Message -> loc)) { proof =>
      val (value, json) = proof.head
      val id = json.hcursor.get[String]("id").fold(_ => c.fail(Refusal.InvalidRecord), identity)
      Record.Message(origin, position, id, value)
    }
  }
  def messageCandidate(c: UnitRead, pos: MessagePosition): Candidate = message(c, pos.origin, pos.position, pos.cut)

  private def archive(c: UnitRead, key: Key): ArchiveOrigin = key.parts.headOption match {
    case Some(Part.Archive(o)) => o
    case _ => c.fail(Refusal.InvalidCursor)
  }
  private def number(c: UnitRead, key: Key, pos: Int): Long = key.parts.lift(pos) match {
    case Some(Part.Num(n)) if n >= 0 => n
    case _ => c.fail(Refusal.InvalidCursor)
  }
  private def select(c: UnitRead, entry: Entry, after: Option[Key]): Option[Candidate] = {
    val first = low(c, entry.span)
    val org = archive(c, first)
    val id = addressId(c, entry.locator)
    // Epoch message pages don't touch a containing legacy snapshot or its projection.
    val r = revision(c, id)
    c.need(r.origin == org, Refusal.ManifestMismatch)
    def seq(i: Int): Long = after.map(number(c, _, i)+1).getOrElse(number(c, first, i))
    val row = c.kind match {
      case Kind.Origin =>
        val (path, charge) = org match {
          case ArchiveOrigin.Epoch(epoch) => val (path, native) = rawPath(c, epoch, id.session); Some(path) -> native
          case _: ArchiveOrigin.Legacy => None -> 0L
        }
        Option.when(after.isEmpty)(plain(Record.Origin(org, id.session, path, r.messages, r.prefix.fold(0)(_.recordCount)), charge))
      case Kind.Message =>
        val n = seq(1)
        val epoch = org match { case ArchiveOrigin.Epoch(e) => e; case _ => c.fail(Refusal.ManifestMismatch) }
        Option.when(n < r.messages) {
          c.must(Query(s"SELECT position FROM ONLY ${c.table(EpochMessages)} WHERE epoch=? AND position=?", Seq(epoch, c.count(n))))(_.getInt(1))
          message(c, org, c.count(n), Some(r.id))
        }
      case Kind.RecordKey =>
        val epoch = org match { case ArchiveOrigin.Epoch(e) => e; case _ => c.fail(Refusal.ManifestMismatch) }
        val prior = after.map(_.parts match {
          case Vector(_, Part.Num(n), Part.Hash(h)) => c.count(n, Refusal.InvalidCursor) -> h
          case _ => c.fail(Refusal.InvalidCursor)
        })
        recordKey(c, epoch, r.prefix.get.recordCount, prior).map((i,h) => plain(Record.RecordKey(org, i, h)))
      case Kind.File =>
        val n = seq(1)
        Option.when(n < r.files) {
          val selected = files.cut(c, r, c.count(n)); plain(Record.File(selected.file, selected.ref), selected.nativeBytes)
        }
      case Kind.FileBlock | Kind.FileExtent =>
        val file = addressFile(c, entry.locator)
        c.need(number(c, first, 1) == file, Refusal.ManifestMismatch)
        val cut = files.cut(c, r, file)
        val offset = after.fold(0L) { k =>
          val previous = number(c, k, 2)
          if (c.kind == Kind.FileBlock) {
            c.need(previous % BlockBytes == 0 && previous < cut.ref.length, Refusal.InvalidCursor)
            previous + (cut.ref.length - previous).min(BlockBytes)
          } else c.add(previous, files.extent(c, cut, previous).length)
        }
        Option.when(offset < cut.ref.length) {
          if (c.kind == Kind.FileBlock) {
            val size = (cut.ref.length - offset).min(BlockBytes).toInt
            plain(Record.FileBlock(cut.file, offset, files.window(c, cut, offset, size)), size.toLong)
          } else plain(files.extent(c, cut, offset))
        }
      case _ => c.fail(Refusal.SourceLayout)
    }
    row.foreach(r => c.need(inside(c, entry.span, r.key), Refusal.ManifestMismatch))
    row
  }
  private def batchPartition(c: UnitRead, f: Frozen): Partition = {
    walkOrders(c)
    val p = borrowed(c, f, c.kind)
    c.need(p.state == State.Complete, Refusal.NotReady)
    p
  }

  private final case class EpochRange(entry: Entry, epoch: UUID, id: RevisionId, first: Key, last: Key)
  private def epochRange(c: UnitRead, entry: Entry): EpochRange = entry.span match {
    case Span.Closed(a, b) =>
      val first = toKey(c, a); val last = toKey(c, b)
      val epoch = (first.parts.headOption, last.parts.headOption) match {
        case (Some(Part.Archive(ArchiveOrigin.Epoch(e))), Some(Part.Archive(ArchiveOrigin.Epoch(other)))) if e == other => e
        case _ => c.fail(Refusal.ManifestMismatch)
      }
      c.need(entry.locator.parts.size == 2, Refusal.ManifestMismatch)
      EpochRange(entry, epoch, addressId(c, entry.locator), first, last)
    case _ => c.fail(Refusal.ManifestMismatch)
  }
  private def cuts(c: UnitRead, ranges: Vector[EpochRange]): Vector[RevisionMeta] =
    epochCuts(c, ranges.map(_.id)).zip(ranges).map { (rev, range) =>
      c.need(rev.origin == ArchiveOrigin.Epoch(range.epoch), Refusal.ManifestMismatch)
      rev
    }

  private def nativePrefix[A](all: Vector[A], limit: Int): PostgresFrozenTransferBatch.NativePrefix[A] = {
    import PostgresFrozenTransferBatch.{NativePrefix, Suffix}
    NativePrefix(all.take(limit), all.lift(limit).fold[Suffix[A]](Suffix.Exhausted)(Suffix.Lookahead.apply))
  }

  // Epoch ranges name compulsory dense slots. Metadata from the bounded set of selected cuts and the exact
  // stored endpoints have to agree even if the last slot of a cut is absent from the message heap.
  def messagePrefix(c: UnitRead, f: Frozen, after: Option[Key], limit: Int):
      PostgresFrozenTransferBatch.NativePrefix[MessagePosition] = {
    val p = batchPartition(c, f)
    val origins = legacyEvidence(c, f) // also required in the epoch and EOF arms
    val room = limit + 1
    val epochPrior = after.filter(k => archive(c, k).isInstanceOf[ArchiveOrigin.Epoch])
    val continued = epochPrior.map(k => epochRange(c, p.covering(k).getOrElse(c.fail(Refusal.InvalidCursor))))
    val legacyPrior = after.flatMap(k => archive(c, k) match {
      case ArchiveOrigin.Legacy(id) => Some(id -> c.count(number(c, k, 1), Refusal.InvalidCursor))
      case _ => None
    })
    val start = epochPrior.fold(0L)(number(c, _, 1) + 1)
    val first = if (legacyPrior.nonEmpty) None else continued.orElse(p.seek(after, 1).headOption.map(epochRange(c, _)))
    def width(r: EpochRange, from: Long): Long = number(c, r.last, 1) - from + 1
    val selected = first.toVector.flatMap { range =>
      val initial = width(range, start)
      if (initial >= room) Vector(range)
      else {
        val following = p.seek(Some(range.first), (room-initial).toInt).map(epochRange(c, _))
        var remaining = room-initial
        range +: following.takeWhile { r =>
          val include = remaining > 0
          if (include) remaining -= width(r, 0)
          include
        }
      }
    }
    val revisions = cuts(c, selected)
    val previousEpoch = epochPrior.map { k =>
      val cut = revisions.head
      val n = c.count(number(c, k, 1), Refusal.InvalidCursor)
      c.need(n < cut.messages, Refusal.InvalidCursor)
      MessagePosition(cut.origin, n, Some(cut.id), provedRow = true)
    }
    var remaining = room
    val dense = selected.zip(revisions).zipWithIndex.flatMap { case ((range, r), i) =>
      c.need(number(c, range.first, 1) == 0 && number(c, range.last, 1) == r.messages.toLong - 1,
        Refusal.ManifestMismatch)
      val from = if (i == 0) start.toInt else 0
      val until = math.min(r.messages.toLong, from.toLong + remaining).toInt
      remaining -= until - from
      from.until(until).map(n => MessagePosition(r.origin, n, Some(r.id), provedRow = true))
    }
    val ends = scala.collection.mutable.Map.empty[RevisionId, Option[Int]]
    def end(id: RevisionId): Option[Int] = ends.getOrElseUpdate(id, legacyEnd(c, origins, id))
    val previousLegacy = legacyPrior.map { (id,n) =>
      val e = end(id)
      c.need(e.forall(n < _), Refusal.InvalidCursor)
      MessagePosition(ArchiveOrigin.Legacy(id), n, None, e.nonEmpty)
    }
    previousEpoch.orElse(previousLegacy).foreach { pos =>
      val q = messagePoint(c, pos)
      c.need(c.one(q)(matchesMessage(c, pos, _, 1)).contains(true), Refusal.InvalidCursor)
    }
    if (dense.size == room) nativePrefix(dense, limit)
    else {
      val legacy = projectionPositions(c, legacyPrior, room-dense.size)
      var prior = legacyPrior
      val projected = legacy.map { (id,n) =>
        val e = end(id)
        c.need(n >= 0 && n.toLong == prior.filter(_._1 == id).fold(0L)(_._2.toLong+1), Refusal.InvalidDensity)
        prior.filter(_._1 != id).foreach { (p,k) => c.need(end(p).forall(_.toLong == k.toLong+1), Refusal.InvalidDensity) }
        c.need(e.forall(n < _), Refusal.InvalidDensity)
        prior = Some(id -> n)
        MessagePosition(ArchiveOrigin.Legacy(id), n, None, e.nonEmpty)
      }
      if (legacy.size < room-dense.size)
        prior.foreach { (id,n) => c.need(end(id).forall(_.toLong == n.toLong+1), Refusal.InvalidDensity) }
      nativePrefix(dense ++ projected, limit)
    }
  }

  private def recordPosition(c: UnitRead, k: Key): (Int, Digest) = k.parts match {
    case Vector(_, Part.Num(n), Part.Hash(h)) => c.count(n, Refusal.InvalidCursor) -> h
    case _ => c.fail(Refusal.InvalidCursor)
  }

  def recordKeyPrefix(c: UnitRead, f: Frozen, after: Option[Key], limit: Int): PostgresFrozenTransferBatch.NativePrefix[Record] = {
    val p = batchPartition(c, f)
    val continued = after.map(k => epochRange(c, p.covering(k).getOrElse(c.fail(Refusal.InvalidCursor))))
    val room = limit + 1
    val following = p.seek(after, room - continued.size).map(epochRange(c, _))
    val ranges = continued.toVector ++ following
    val revisions = cuts(c, ranges)
    val lower = after.map(recordPosition(c, _))
    lower.foreach { (i,d) =>
      val r = revisions.head
      val epoch = ranges.head.epoch
      c.need(i < r.prefix.get.recordCount && c.one(Query(s"""SELECT record_index,record_key FROM ONLY ${c.table(EpochKeys)}
        WHERE epoch=? AND record_index=? AND record_key=decode(?,'hex')""", Seq(epoch, i, d.hex)))(row =>
        row.getInt(1) -> c.digest(row, 2)).contains(i -> d), Refusal.InvalidCursor)
    }
    if (ranges.isEmpty) return nativePrefix(Vector.empty, limit)
    val points = ranges.indices.map(i => s"($i,?::uuid,?::integer,?::integer,decode(?,'hex'))").mkString(",")
    val args = ranges.zip(revisions).zipWithIndex.flatMap { case ((range, r), i) =>
      val (index, digest) = lower.filter(_ => i == 0).fold(-1 -> "")((n,d) => n -> d.hex)
      Vector[Sql.Param](range.epoch, r.prefix.get.recordCount, index, digest)
    }
    // Each parent is entered only while demand remains. Its native tuple seek, including both digest
    // and index, is limited by the REMAINING demand, so the sum of child visits is bounded by room.
    val q = Query(s"""WITH RECURSIVE ranges(slot,epoch,stop,prev_index,prev_key) AS (VALUES $points),
      walk(slot,used,ii,hh) AS (
        SELECT -1,0,ARRAY[]::integer[],ARRAY[]::bytea[]
        UNION ALL
        SELECT r.slot,w.used+cardinality(a.ii),a.ii,a.hh
        FROM walk w JOIN ranges r ON r.slot=w.slot+1
        CROSS JOIN LATERAL (
          SELECT coalesce(array_agg(k.record_index ORDER BY k.record_index,k.record_key),ARRAY[]::integer[]) ii,
            coalesce(array_agg(k.record_key ORDER BY k.record_index,k.record_key),ARRAY[]::bytea[]) hh
          FROM (SELECT record_index,record_key FROM ONLY ${c.table(EpochKeys)}
            WHERE epoch=r.epoch AND record_index>=0 AND record_index<r.stop
            AND (record_index,record_key)>(r.prev_index,r.prev_key)
            ORDER BY record_index,record_key LIMIT greatest(0,?-w.used)) k
        ) a WHERE w.used<?
      ) SELECT w.slot,k.record_index,k.record_key FROM walk w
      LEFT JOIN LATERAL unnest(w.ii,w.hh) k(record_index,record_key) ON true WHERE w.slot>=0""", args ++ Vector(room, room))
    val indexed = Sql.rows(c.s.connection, q.sql, q.args*) { row =>
      val slot = row.getInt(1)
      c.need(slot >= 0 && slot < ranges.size, Refusal.ManifestMismatch)
      val n = row.getInt(2)
      slot -> Option.when(!row.wasNull()) {
        val r = Record.RecordKey(revisions(slot).origin, n, c.digest(row, 3))
        c.need(inside(c, ranges(slot).entry.span, key(r)), Refusal.ManifestMismatch)
        r
      }
    }.groupMap(_._1)(_._2)
    var used = 0
    val all = indexed.toVector.sortBy(_._1).flatMap { (slot, rows) =>
      val records = rows.flatten.toVector.sortBy(key)(using keyOrder)
      val resumed = slot == 0 && continued.nonEmpty
      // A parent that did not fill the remaining demand was read to its end: its stored keys start and end
      // exactly at the prepared endpoints (the resumed one starts at the verified predecessor).
      val edges = (if (resumed) after.toVector else Vector.empty) ++ records.map(key)
      if (!resumed) c.need(edges.headOption.contains(ranges(slot).first), Refusal.ManifestMismatch)
      if (records.size < room - used) c.need(edges.lastOption.contains(ranges(slot).last), Refusal.ManifestMismatch)
      used += records.size
      records
    }
    nativePrefix(all, limit)
  }

  private def revisionFile(c: UnitRead, p: Partition, after: Option[Key]): Option[Candidate] = {
    def at(rev: RevisionMeta, i: Int): Candidate = {
      val cut = files.cut(c, rev, i)
      plain(Record.RevisionFile(rev.id, i, cut.file, cut.path, cut.ref), cut.nativeBytes)
    }
    val id = after.map(revisionId(c, _))
    val same = id.flatMap { id =>
      val rev = revision(c, id); val n = number(c, after.get, 2)
      c.need(n < rev.files, Refusal.InvalidCursor)
      Option.when(n+1 < rev.files)(at(rev, c.count(n+1)))
    }
    same.orElse(nativeRevision(c, id).flatMap { id =>
      val r = revision(c, id)
      if (r.files > 0) Some(at(r, 0))
      else {
        // The fallback contains only the first emitting revision after a gap. Seek it with the original
        // emitted key (if any), not a newly invented cursor at the physical empty revision.
        p.seek(after, 1).headOption.map { e =>
          val id = addressId(c, e.locator); val next = revision(c, id)
          val out = at(next, 0); c.need(out.key == low(c, e.span), Refusal.ManifestMismatch); out
        }
      }
    })
  }
  def reader(c: UnitRead, f: Frozen): Option[Key] => Option[Candidate] = {
    walkOrders(c)
    val p = borrowed(c, f, c.kind)
    c.need(p.state == State.Complete, Refusal.NotReady)
    if (noPlacement(c)) _ => None
    else if (c.kind == Kind.RevisionFile) after => revisionFile(c, p, after)
    else after => {
      val continuing = after.flatMap(k => p.covering(k).flatMap(select(c, _, Some(k))))
      val ordered = continuing.orElse(p.seek(after, 1).headOption.map(entry =>
        select(c, entry, None).getOrElse(c.fail(Refusal.ManifestMismatch))))
      if (c.kind != Kind.Message) ordered
      else ordered.orElse {
        val legacyAfter = after.flatMap { k => archive(c, k) match {
          case ArchiveOrigin.Legacy(r) => Some(r -> c.count(number(c, k, 1), Refusal.InvalidCursor))
          case _ => None
        }}
        projectionAt(c, legacyAfter).map((r,n) => message(c, ArchiveOrigin.Legacy(r), n))
      }
    }
  }
  def fileCut(c: UnitRead, f: Frozen, file: FileId): PostgresFrozenTransferArchiveFiles.Cut = {
    walkOrders(c)
    val p = borrowed(c, f, Kind.File)
    val k = Key(Kind.File, Vector(Part.Archive(file.origin), Part.Num(file.file)))
    val entry = p.covering(k).getOrElse(c.fail(Refusal.MissingLink))
    val rev = revision(c, addressId(c, entry.locator))
    c.need(rev.origin == file.origin, Refusal.MissingLink)
    files.cut(c, rev, file.file)
  }
}

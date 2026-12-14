package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import ponygirls.mongodb.{Doc, Query, ReadUnit}
import ponygirls.retrieval.{Incarnation, ManifestHead, ManifestRecord, RetrievalError, StageToken, UnavailableReason}
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoManifestNamespaceBinding, MongoRetrieval}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit, SlotCount}

/** The importer's readback of what the search namespaces physically hold, beyond what the forward readers visit: the
  * stored life rows (a life without a head is a row like the rest), the ranges of each installed root to the empty
  * page after them, and for each logical window the physical address of every chunk. It consumes
  * [[Evidence.Reader]] and nothing else of the reverse side, so that the unit's one evidence account is the only
  * account; it is called from the target's own held borrows and keeps no verdict: only the continuation of a sweep
  * (the reader's opaque positions, tied to the witness's snapshot) and the ranges of the root being walked. */
private[mongodb] final class MongoTransferSearchPhysicalEvidence(spaces: Vector[MongoTransferSearchPhysicalEvidence.Space],
    reader: Evidence.Reader = Evidence.reader) {
  import MongoTransferSearchHeadsRows.{fail, need, previousSource}
  import MongoTransferSearchPhysicalEvidence.*

  private enum State {
    case Lives(space: Int, after: Option[Evidence.LifePosition])
    case Roots(space: Int, after: Option[String])
    case Ranges(space: Int, source: String, after: Option[Evidence.RangeCursor], facts: Vector[Evidence.RangeFact])
    case Windows(space: Int, source: String, starts: Set[Int], declared: Int, next: Int, last: Option[Evidence.ChunkAddress])
  }

  // A continuation is looked up again whenever a borrow is replayed, so it is kept, not consumed; the oldest are dropped.
  private val kept = new java.util.LinkedHashMap[(Digest, String), State]()
  private val serial = new AtomicLong

  private def remember(at: ExportWitness.Target, state: State): String = {
    val token = serial.incrementAndGet().toString
    kept.synchronized {
      kept.put((at.snapshot, token), state)
      while (kept.size > Retained) kept.remove(kept.keySet.iterator.next())
    }
    token
  }
  private def recall(at: ExportWitness.Target, token: String): State =
    kept.synchronized(Option(kept.get((at.snapshot, token)))).getOrElse(throw TransferFailure(Refusal.InvalidCursor, Some(Kind.IndexInstallation)))

  /** One bounded unit of the sweep inside one held borrow: `after` is the token of the step before (none at the start),
    * the answer the token of the next step, none once the last namespace's last root has been walked to its last window. */
  def step(unit: ReadUnit, at: ExportWitness.Target, after: Option[String], limits: Bounds): Option[String] =
    run(unit, after.fold[State](State.Lives(0, None))(recall(at, _)), limits).map(remember(at, _))

  private def request(rows: Int): PageRequest = PageRequest(RowLimit(rows), ByteBudget(PageBytes))
  private def evidence[A](at: Key)(read: => A): A = try read catch {
    case e: RetrievalError if e.reason.contains(UnavailableReason.Incomplete) => fail(at, Refusal.ManifestMismatch)
    case e: RetrievalError if e.reason.contains(UnavailableReason.CapacityExceeded) => fail(at, Refusal.Limit)
  }
  private def canonical(text: String): Option[UUID] = scala.util.Try(UUID.fromString(text)).toOption.filter(_.toString == text)
  private def named(space: Space, kind: Kind, id: Option[UUID]): Key =
    Key(kind, Vector[Part](Part.Text(space.retrieval.namespace)) ++ id.map(Part.Id(_)).toVector)
  private def expectation(space: Space, id: Option[UUID]): Key = named(space, Kind.IndexExpectation, id)

  /** Whether the namespace has its rule. A namespace that nothing was ever written to has none and holds no life and no
    * head (the first write binds it): it has nothing to sweep. A namespace without a rule that does hold rows is refused. */
  private def bound(unit: ReadUnit, space: Space): Boolean =
    try { MongoManifestNamespaceBinding.requireBound(unit, Vector(space.retrieval)); true } catch {
      case e: RetrievalError if e.code == "config" =>
        val ns = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(space.retrieval.namespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        val rows = Vector("l", "h").flatMap { kind =>
          val prefix = s"$kind/$ns/"
          unit.in(MongoRetrieval.Staged).first(Query(Doc("_id" ->
            Doc("$gte" -> Doc.text(prefix), "$lt" -> Doc.text(prefix.dropRight(1) + "0"))))).toVector
        }
        need(rows.isEmpty, expectation(space, None), Refusal.ManifestMismatch)
        false
    }
  /** Every stored life is one the forward walks export: they export the expectation of each source whose life is not the initial
    * one, with the epoch and liveness that the adapter reports for it by point. The stored row, read by the reverse scan, must be
    * that life; a row equal to the initial life is none that the product writes and no walk exports. */
  private def forward(unit: ReadUnit, space: Space, stored: Evidence.StoredLife): Unit =
    need(stored.incarnation != Incarnation.Initial && space.retrieval.reads(unit).incarnation(stored.source) == stored.incarnation,
      expectation(space, canonical(stored.source)), Refusal.ManifestMismatch)
  private def nextSpace(unit: ReadUnit, i: Int, limits: Bounds): Option[State] =
    if (i + 1 < spaces.size) run(unit, State.Lives(i + 1, None), limits) else None

  private def run(unit: ReadUnit, state: State, limits: Bounds): Option[State] = state match {
    case State.Lives(i, None) if !bound(unit, spaces(i)) => nextSpace(unit, i, limits)
    case State.Lives(i, after) =>
      val space = spaces(i)
      val page = evidence(expectation(space, None))(reader.lives(unit, space.retrieval, after, request(limits.records.min(LifeRows))))
      if (page.isEmpty) run(unit, State.Roots(i, None), limits)
      else {
        // A stored row of a source that is not in this archive is not the default the forward readers report. With an
        // installed head it is the orphan installation, which the page read of the installations refuses by that name.
        // A row of a source that is in it, a dead life as well as a live one, is compared with the record the forward walks
        // export for the source.
        page.foreach { life =>
          val id = canonical(life.source)
          if (!id.exists(u => Sources.collection.in(unit).get(u.toString).nonEmpty)) {
            val headed = space.retrieval.reads(unit).manifestHead(life.source).nonEmpty
            fail(named(space, if (headed) Kind.IndexInstallation else Kind.IndexExpectation, id), Refusal.MissingLink)
          }
          forward(unit, space, life)
        }
        Some(State.Lives(i, Some(page.last.position)))
      }
    case State.Roots(i, after) =>
      val space = spaces(i)
      val found = MongoTransferSearchHeadsRows.located(expectation(space, None))(space.retrieval.reads(unit).manifestRecords(after, 1).headOption)
      found match {
        case Some(record) => walk(unit, i, record, None, Vector.empty, limits)
        case None => nextSpace(unit, i, limits)
      }
    case State.Ranges(i, source, after, facts) => walk(unit, i, lookup(unit, spaces(i), source), after, facts, limits)
    case State.Windows(i, source, _, declared, next, _) if next >= declared => run(unit, State.Roots(i, Some(source)), limits)
    case State.Windows(i, source, starts, declared, next, last) =>
      val space = spaces(i)
      val count = limits.records.min(WindowSlots).min(declared - next)
      val expected = space.expected(unit, lookup(unit, space, source), next, count)
      need(expected.binding.declared.value == declared, expected.installation, Refusal.TargetChanged)
      val window = evidence(expected.installation)(reader.addresses(unit, space.retrieval, expected.binding,
        Evidence.AddressWindow(Evidence.LogicalSlot(next), SlotCount(count)), request(count)))
      discrepancy(window, next, expected.pieces.map(_._2), starts, last).foreach { slot =>
        fail(expected.pieces.lift(slot - next).fold(expected.installation)(_._1), Refusal.InvalidDensity)
      }
      Some(State.Windows(i, source, starts, declared, next + count, window.lastOption))
  }

  /** One page of the root's ranges. Only an empty page after a cover of exactly the declared count ends them; a page that
    * returned rows, a short cover and every fault of the cover are refused. */
  private def walk(unit: ReadUnit, i: Int, record: ManifestRecord, after: Option[Evidence.RangeCursor],
      facts: Vector[Evidence.RangeFact], limits: Bounds): Option[State] = {
    val space = spaces(i)
    val expected = space.expected(unit, record, 0, 0)
    val page = evidence(expected.installation)(reader.ranges(unit, space.retrieval, expected.binding, after, request(limits.records.min(RangeRows))))
    val all = facts ++ page.ranges
    page.coverage match {
      case Evidence.Coverage.Exact if page.exhausted =>
        Some(State.Windows(i, record.source, all.map(_.first.value).toSet, expected.binding.declared.value, 0, None))
      case Evidence.Coverage.Open(_) if !page.exhausted && page.cursor.nonEmpty =>
        Some(State.Ranges(i, record.source, page.cursor, all))
      case _ => fail(expected.installation, Refusal.InvalidDensity)
    }
  }

  private def lookup(unit: ReadUnit, space: Space, source: String): ManifestRecord = {
    val at = expectation(space, canonical(source))
    val id = canonical(source).getOrElse(fail(at, Refusal.InvalidRecord))
    MongoTransferSearchHeadsRows.located(at)(space.retrieval.reads(unit).manifestRecords(previousSource(id).map(_.toString), 1).headOption)
      .filter(_.source == source).getOrElse(fail(at, Refusal.MissingLink))
  }
}

private[mongodb] object MongoTransferSearchPhysicalEvidence {
  /** The importer's own expectation of one installed root: its token, whole head and declared count, the key of its
    * installation and, for the window asked for, the key and chunk id of each slot. */
  final case class Expected(binding: Evidence.RangeBinding, installation: Key, pieces: Vector[(Key, String)])
  object Expected {
    def apply(token: StageToken, head: ManifestHead, declared: Int, installation: Key, pieces: Vector[(Key, String)]): Expected =
      Expected(Evidence.RangeBinding(token, head, SlotCount(declared)), installation, pieces)
  }
  /** A namespace the importer fills and how it expects one of its installed roots (`first` and `count` name the window). */
  final case class Space(retrieval: MongoRetrieval, expected: (ReadUnit, ManifestRecord, Int, Int) => Expected)

  // Steps are bounded by these and by the bounds of the export.
  private val LifeRows = 64
  private val RangeRows = 256
  private val WindowSlots = 256
  private val PageBytes = 2L * 1024 * 1024
  private val Retained = 64

  /** The first logical slot of the window whose address is not the expected one: the chunk, the by-id marker, and within
    * one range (a slot that does not start one, `starts`) the origin and the next physical slot of the slot before it,
    * also across windows (`previous`) and through a carried range's offset. A window of another size is a short or a long one. */
  def discrepancy(window: Vector[Evidence.ChunkAddress], first: Int, chunks: Vector[String], starts: Set[Int],
      previous: Option[Evidence.ChunkAddress]): Option[Int] =
    if (window.size != chunks.size) Some(first + window.size.min(chunks.size))
    else {
      var before = previous
      window.indices.find { i =>
        val slot = first + i
        val a = window(i)
        val wrong = a.logical.value != slot || a.chunk != chunks(i) || !a.agrees ||
          (!starts(slot) && before.exists(b => b.origin != a.origin || b.physical.value + 1 != a.physical.value))
        before = Some(a)
        wrong
      }.map(first + _)
    }
}

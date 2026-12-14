package chronicle.storage.clickhouse

import chronicle.*
import chronicle.ManifestArchiveInterfaces.*
import chronicle.api.ContentView
import java.util.UUID
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Found, KeyRange, Parameter, ReadView, Record, Row, SnapshotQuery, SnapshotTable, StagedRow, StagedTable}
import ponygirls.retrieval.*
import scala.concurrent.duration.FiniteDuration

/** Evidence and delivery on the caller's single borrowed snapshot. Caches are keyed by complete identities;
  * the selected native batch is never inferred from the ordinal in a retrieval hit. */
private[clickhouse] final class ManifestArchiveClickHouseHydration(view: ReadView, reader: String, policy: IndexingPolicy,
    pieces: RetrievalReads, heads: RetrievalReads, remaining: () => Option[FiniteDuration], budget: ReadBudget,
    fetched: UUID => Unit) extends Hydration {
  import ChronicleKinds.*
  import ClickHouseManifestPayload.{evidence, one, requireProof, RevisionKey, Slot}
  import ManifestArchiveClickHouseHydration.{mismatch, uuid}
  import PiecesPreparationJournal.{Key, Origin, Receipt, State}

  // The merged payload meter owns the physical SQL envelope. Refresh the time allowance at dispatch,
  // including when it follows more than one directory/origin proof. Point/range calls on the engine
  // have no per-call timeout override; the joined borrower owns their outer deadline as well.
  private def check(): Unit = { remaining(); view.head; () }
  private def point[A](read: => A): A = { check(); val result = ClickHouseManifestPayload.bounded(evidence(read)); check(); result }
  private val native = new ReadView {
    def head: Long = view.head
    def stamp: Long = view.stamp
    def maxAnswerBytes: Long = view.maxAnswerBytes
    def get(kind: String, key: String): Option[Row] = point(view.get(kind, key))
    def range(range: KeyRange): Vector[Row] = point(view.range(range))
    def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = point(view.getAll(keys, ranges))
    def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] =
      point(view.staged(table, namespace, source, stage, from, limit))
    def select[A](q: SnapshotQuery)(decode: Record => A): Vector[A] = {
      val within = remaining().fold(q.within)(left => Some(q.within.fold(left)(_.min(left))))
      val result = view.select(q.copy(within = within))(decode)
      check()
      result
    }
  }
  private val work = new ClickHouseManifestPayload.Work(native, None)
  private val journal = ClickHousePiecesJournal.read(native)
  private lazy val restored = new ClickHouseRestoredPublicationRead(native, remaining)
  private final case class Publication(source: StoredSource, gen: StoredGeneration, life: Incarnation, pin: ManifestPin, retired: Boolean,
      restore: Option[HeldRestoreJournal.Receipt]) {
    def content: ContentView = ContentView(gen.revision, Some(gen.id))
  }
  private final case class Located(bound: Bound, slot: ClickHouseManifestPayload.Slot)
  private val installed = scala.collection.mutable.Map.empty[UUID, Publication]
  private val lifetimes = scala.collection.mutable.Map.empty[(ValueCorpus, UUID), Incarnation]
  private val locations = scala.collection.mutable.Map.empty[Address, Located]
  private val reserved = scala.collection.mutable.Map.empty[Bound, Int]
  private var collecting = false
  private val revisions = scala.collection.mutable.LinkedHashMap.empty[RevisionKey, String]
  private val slots = scala.collection.mutable.LinkedHashMap.empty[UUID, Vector[Address]]

  // Fields supply all eligible confirmations before their mixed statement and all addresses of a
  // returned row before binding that row. Nothing escapes if even a deferred revision proof fails.
  def proving[A](select: => A): A = {
    check()
    require(!collecting)
    collecting = true
    try { val result = select; proveRevisions(); result }
    finally {
      revisions.keysIterator.foreach(key => installed.remove(key.source))
      revisions.clear()
      slots.clear()
      collecting = false
    }
  }
  private def proveRevisions(): Unit = {
    revisions.toVector.grouped(SnapshotTable.MaxPrefixes).foreach { batch =>
      val held = ClickHouseManifestPayload.revisions(work, batch.map(_._1))
      batch.foreach((key, digest) => requireProof(held.get(key.key).contains(digest)))
    }
    revisions.clear()
  }
  private val boundHeads = scala.collection.mutable.Map.empty[Address, Bound]
  private def index(corpus: ValueCorpus): RetrievalReads = if (corpus == ValueCorpus.Heads) heads else pieces
  private def lifetime(corpus: ValueCorpus, session: UUID): Incarnation =
    lifetimes.getOrElseUpdate(corpus -> session, point(index(corpus).incarnation(session.toString)))

  // Src and reader/preference/owner/member are exact keys, except MemberOf's reader prefix.
  private def source(id: UUID): StoredSource = {
    val (source, _, allowed) = try evidence(Reads.source(native, reader, id, policy)) catch {
      case e: DomainError if e.code == "not-found" => mismatch()
    }
    requireProof(allowed && source.id == id)
    source
  }
  def address(corpus: ValueCorpus, session: UUID, version: String, publication: Option[String], slot: Int, id: String): Address = {
    check()
    val address = Address(corpus, session, version, publication, lifetime(corpus, session), slot, id)
    if (collecting && corpus == ValueCorpus.Publications && !locations.contains(address))
      slots(session) = slots.getOrElse(session, Vector.empty) :+ address
    address
  }

  /** Confirmation for identities that enter the mixed statement, even before seek. The journal prefix
    * is (session, generation); generation, lineage-version and revision keys are exact. */
  def confirm(id: UUID, version: String, publication: Option[String]): Unit = { selected(id, version, publication); () }
  private def selected(id: UUID, version: String, publication: Option[String]): Publication = {
    check()
    val at = installed.getOrElseUpdate(id, {
      val s = source(id)
      val pointer = s.published.filter(p => p.revision > 0 && p.revision <= s.head).getOrElse(mismatch())
      val g = evidence(CohortRetirement.generation(native, id, pointer.generation)).getOrElse(mismatch())
      requireProof(g.id == pointer.generation && g.source == id && g.published && (g.flat || g.version.exists(_ >= 0)) && g.pointer == pointer)
      val life = lifetime(ValueCorpus.Publications, id)
      val head = point(pieces.manifestHead(id.toString)).getOrElse(mismatch())
      val pin = head.pin
      requireProof(life.live && life.epoch >= 0 && pin.version == version && publication.contains(pin.id))
      val key = Key(id, g.id)
      ClickHouseRestoredPublicationRead.ordinary(key, evidence(journal.latest(key)), life, head) match {
        case Some(attempt) =>
          val binding = attempt.binding
          val indexed = binding.indexed.getOrElse(mismatch())
          val token = StageToken(SessionProjection.piecesNamespace, id.toString, life, pin.version, pin.id)
          val progress = StageProgress(g.pieces, indexed.digest)
          val origin = binding.origin match {
            case Origin.Claimed(job, run, _, _) => g.publishingJob.contains(job) && g.publishingRun.contains(run) && g.parent.forall(binding.pointer.contains)
            case Origin.PublishedFill => binding.pointer.contains(g.id)
          }
          requireProof(attempt.key == key && attempt.state == State.Sealed && attempt.reason.isEmpty && origin &&
            binding.owner == s.owner && binding.count == g.pieces && binding.revision == g.revision && binding.profile == g.profile &&
            indexed.incarnation == life && indexed.form == ManifestVectorForm.Float32 &&
            attempt.receipt.contains(Receipt.Installed(pin)) && attempt.version.contains(pin.version) && attempt.stage.contains(token) &&
            attempt.description.contains(DescriptionToken(token.namespace, token.source, life, attempt.request)) &&
            attempt.pairs == indexed.pairCount && attempt.appended == progress && attempt.checked == g.pieces)
          val status = try point(pieces.stageStatus(token)) catch { case e: RetrievalError if e.code == "stale-claim" => mismatch() }
          requireProof(status == StageStatus(progress, Some(SealProgress(g.pieces, true)), Some(pin)))
          ClickHouseManifestPayload.lineage(native, g)
          val retired = evidence(CohortRetirement.retired(native, g))
          requireProof(g.current || retired)
          val revision = RevisionKey(id, g.revision)
          val digest = binding.revisionBinding.toString
          if (collecting) revisions(revision) = digest
          else requireProof(ClickHouseManifestPayload.revision(work, id, g.revision).binding == digest)
          Publication(s, g, life, pin, retired, None)
        case None =>
          val receipt = restored.authenticate(s, g, life, head, n => ClickHouseManifestPayload.revision(work, id, n))
          Publication(s, g, life, pin, retired = false, restore = Some(receipt))
      }
    })
    requireProof(at.pin.version == version && publication.contains(at.pin.id))
    at
  }

  private def bindHead(a: Address): Bound = boundHeads.getOrElseUpdate(a, {
    val s = source(a.session)
    requireProof(s.head > 0)
    val key = RevRow.key(s.id, s.head)
    val metadata = "JSONExtractRaw(body,'envelope','metadata')"
    // ArchiveProjection.metadataValues: four required values, present optionals, then all raw tags.
    val optional = List("project", "workdir", "gitRemote", "gitBranch", "gitCommit", "model")
      .map(k => s"isNotNull(JSONExtract($metadata,'$k','Nullable(String)'))").mkString(" + ")
    val slots = s"4 + $optional + length(JSONExtract($metadata,'tags','Array(String)'))"
    val identity = "JSONExtractRaw(body,'envelope','source')"
    val required = List(metadata -> "title", metadata -> "producer", identity -> "format", identity -> "producerSessionId")
      .map((json, key) => s"isNotNull(JSONExtract($json,'$key','Nullable(String)'))").mkString(" AND ")
    val q = SnapshotQuery(s"SELECT $slots AS slots FROM head_revision WHERE key = {key:String} AND ($required)",
      List(SnapshotTable("head_revision", Rev.name, key)), List("key" -> Parameter.Text(key)))
    requireProof(a.slot >= 0 && a.slot < one(work.read(q)(_.whole("slots"))))
    val life = lifetime(ValueCorpus.Heads, s.id)
    val observed = Address(ValueCorpus.Heads, s.id, s.head.toString, None, life, a.slot, a.slot.toString)
    val current = point(heads.manifestHead(s.id.toString)).map(_.pin)
    ManifestArchiveRules.bind(a, Authority(observed, ContentView(s.head, None), current, None, None, true))
  })

  private def locate(a: Address): Located = locations.get(a).getOrElse {
    val at = selected(a.session, a.version, a.publication)
    proveRevisions()
    val g = at.gen
    val requested = (slots.remove(a.session).getOrElse(Vector.empty) :+ a).distinct
    requested.foreach { address =>
      requireProof(address.version == at.pin.version && address.publication.contains(at.pin.id) &&
        address.incarnation == at.life && address.slot >= 0 && address.slot < g.pieces)
    }
    requested.grouped(SnapshotTable.MaxPrefixes).foreach { batch =>
      val refs = batch.map(address => ManifestSearch.Ref(a.session, at.content, uuid(address.id), address.slot, 0.0))
      val measured = if (refs.size == 1) Map(refs.head.slot -> ClickHouseManifestPayload.slot(native, work, at.source, g, refs.head))
        else ClickHouseManifestPayload.slots(native, work, at.source, g, refs)
      val tied = ClickHouseManifestPayload.ties(work, at.source, g, measured)
      at.restore.foreach(receipt => restored.ties(receipt, refs.map(ref => ref -> tied(ref.slot))))
      batch.zip(refs).foreach { (address, ref) =>
        val slot = measured(ref.slot)
        val observed = Address(ValueCorpus.Publications, g.source, at.pin.version, Some(at.pin.id), at.life, slot.ordinal, ref.chunk.toString)
        val bound = ManifestArchiveRules.bind(address, Authority(observed, at.content, Some(at.pin), Some(at.pin), tied(slot.ordinal), true))
        locations(address) = Located(bound, slot)
      }
    }
    locations(a)
  }
  def bind(a: Address): Bound = {
    check()
    if (a.corpus == ValueCorpus.Heads) { proveRevisions(); bindHead(a) } else locate(a).bound
  }
  /** The row projection may hide a retired publication. Only an independently bound ref
    * can name it for error delivery by piece(). */
  def retiredView(ref: Bound): Option[ContentView] = {
    check()
    val a = ref.address
    requireProof(a.corpus == ValueCorpus.Publications && locate(a).bound == ref)
    val at = selected(a.session, a.version, a.publication)
    Option.when(at.retired)(at.content)
  }

  /** Reserve the native body envelope for the chosen places of the page, not for the
    * lookahead or discarded witnesses. Per-delivery caller admission still happens in piece. */
  def reserveDelivery(refs: Iterator[Bound]): Unit = {
    check()
    refs.foreach { ref =>
      val at = selected(ref.address.session, ref.address.version, ref.address.publication)
      val slot = locate(ref.address)
      requireProof(ref == slot.bound)
      if (!at.retired) {
        work.bodies(Iterator.single(slot.slot.bytes))
        reserved(ref) = reserved.getOrElse(ref, 0) + 1
      }
    }
  }
  def piece(ref: Bound): PieceRead = {
    check()
    val a = ref.address
    requireProof(a.corpus == ValueCorpus.Publications)
    val s = source(a.session)
    val slot = locate(a)
    val at = selected(a.session, a.version, a.publication)
    requireProof(slot.bound == ref && at.source == s)
    budget.admit(Reads.viewCharge(s, allowed = true))
    if (at.retired) PieceRead.Retired(ref)
    else {
      requireProof(at.gen.current)
      budget.admit(slot.slot.cost)
      reserved.get(ref) match {
        case Some(1) => reserved.remove(ref)
        case Some(n) => reserved(ref) = n - 1
        case None => work.bodies(Iterator.single(slot.slot.bytes))
      }
      check()
      val id = uuid(a.id)
      fetched(id)
      val body = ClickHouseManifestPayload.chunk(work, s, slot.slot)
      requireProof(body.id == id && body.sessionId == a.session)
      PieceRead.Available(body)
    }
  }
}

private[clickhouse] object ManifestArchiveClickHouseHydration {
  def mismatch(): Nothing = ManifestSearch.mismatch()
  def uuid(text: String): UUID = {
    val id = try UUID.fromString(text) catch { case _: IllegalArgumentException => mismatch() }
    if (id.toString != text) mismatch()
    id
  }
}

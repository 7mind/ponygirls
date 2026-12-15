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
  import ClickHouseManifestPayload.{evidence, one, requireProof, Revision, RevisionKey, Slot}
  import ManifestArchiveClickHouseHydration.{mismatch, uuid}
  import PiecesPreparationJournal.{Attempt, Key, Origin, Receipt, State}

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
      restore: Option[ClickHouseRestoredPublicationRead.Installed]) {
    def content: ContentView = ContentView(gen.revision, Some(gen.id))
  }
  /** What every publication shows before its revisions are read: its source, generation, life and head, and the
    * ordinary installation's attempt (none: the restore path). */
  private final case class Chosen(id: UUID, source: StoredSource, gen: StoredGeneration, life: Incarnation, head: ManifestHead, attempt: Option[Attempt])
  private final case class Located(bound: Bound, slot: ClickHouseManifestPayload.Slot)
  private val installed = scala.collection.mutable.Map.empty[UUID, Publication]
  private val lifetimes = scala.collection.mutable.Map.empty[(ValueCorpus, UUID), Incarnation]
  private val locations = scala.collection.mutable.Map.empty[Address, Located]
  private val reserved = scala.collection.mutable.Map.empty[Bound, Int]
  private var collecting = false
  private val revisions = scala.collection.mutable.LinkedHashMap.empty[RevisionKey, String]
  private val slots = scala.collection.mutable.LinkedHashMap.empty[UUID, Vector[Address]]

  private final class Contributors(facts: Facts) {
    // Fields admit and validate the fact set before confirm. Do not construct this directory on the ordinary path.
    lazy val byPublication: Map[(String, String, Option[String]), Vector[(Int, String)]] =
      (facts.words.iterator.collect {
        case w if w.corpus == ValueCorpus.Publications => (w.source, w.version, w.publication) -> (w.hit.ordinal, w.hit.chunkId)
      } ++ facts.candidates.iterator.map { c =>
        val r = c.ref
        (r.source, r.version, r.publication) -> (r.ordinal, r.chunkId)
      }).toVector.groupMap(_._1)(_._2)
  }
  private var contributors = Option.empty[Contributors]

  // Fields supply all eligible confirmations before their mixed statement and all addresses of a
  // returned row before binding that row. Nothing escapes if even a deferred revision proof fails.
  def proving[A](facts: Facts)(select: => A): A = {
    check()
    require(!collecting)
    collecting = true
    contributors = Some(new Contributors(facts))
    try { val result = select; proveRevisions(); result }
    finally {
      revisions.keysIterator.foreach(key => installed.remove(key.source))
      revisions.clear()
      slots.clear()
      contributors = None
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

  /** Fields confirm only eligible identities, all together, before issuing the mixed statement. For restores this
    * includes the locators of negated and off-page contributors, not just those the page materializes. Their
    * birth and published revisions come in one statement a hundred and twenty-eight keys, and their locators in the
    * three statements of one batch of slots (`slotsAcross`), whatever the number of publications a request
    * identifies. Keep their scalar proofs on this borrow so that delivery does not repeat the witnesses. */
  def confirm(identities: Iterable[(UUID, String, Option[String])]): Unit = {
    check()
    val fresh = identities.toVector.distinctBy(_._1).filterNot(i => installed.contains(i._1)).map((id, version, publication) => chosen(id, version, publication))
    val wanted = fresh.filter(_.attempt.isEmpty).flatMap(c => Vector(1, c.gen.revision).filter(_ > 0).distinct.map(RevisionKey(c.id, _)))
    val held = wanted.grouped(SnapshotTable.MaxPrefixes).foldLeft(Map.empty[String, Revision])((all, batch) => all ++ ClickHouseManifestPayload.revisionRows(work, batch))
    val witnesses = together(fresh.filter(_.attempt.nonEmpty).map(_.gen))
    fresh.foreach(c => installed(c.id) = adopted(c, n => held.getOrElse(RevisionKey(c.id, n).key, mismatch()), witnesses))
    val proofs = identities.toVector.flatMap { (id, version, publication) =>
      val at = selected(id, version, publication)
      Option.when(at.restore.nonEmpty) {
        val observed = contributors.flatMap(_.byPublication.get((id.toString, version, publication))).getOrElse(mismatch()).distinct
        requireProof(observed.map(_._1).distinct.size == observed.size && observed.map(_._2).distinct.size == observed.size)
        val addresses = observed.map((slot, chunk) => Address(ValueCorpus.Publications, id, version, publication, at.life, slot, chunk))
        at -> addresses.filterNot(locations.contains)
      }
    }
    proveRestored(proofs.filter(_._2.nonEmpty))
  }
  private def chosen(id: UUID, version: String, publication: Option[String]): Chosen = {
    val s = source(id)
    val pointer = s.published.filter(p => p.revision > 0 && p.revision <= s.head).getOrElse(mismatch())
    val g = evidence(CohortRetirement.generation(native, id, pointer.generation)).getOrElse(mismatch())
    requireProof(g.id == pointer.generation && g.source == id && g.published && (g.flat || g.version.exists(_ >= 0)) && g.pointer == pointer)
    val life = lifetime(ValueCorpus.Publications, id)
    val head = point(pieces.manifestHead(id.toString)).getOrElse(mismatch())
    requireProof(life.live && life.epoch >= 0 && head.pin.version == version && publication.contains(head.pin.id))
    val key = Key(id, g.id)
    Chosen(id, s, g, life, head, ClickHouseRestoredPublicationRead.ordinary(key, evidence(journal.latest(key)), life, head))
  }
  /** The rows that prove a publication, read by `read` where a proof asks for them: the lineage's version and the
    * pin's retirement marker. */
  private final class Witnesses(read: (String, String) => Option[Row]) {
    def lineage(g: StoredGeneration): Unit = ClickHouseManifestPayload.lineage(g)(read)
    def retired(g: StoredGeneration): Boolean = evidence(ClickHouseManifestPayload.retired(native, g)(read))
  }
  /** Every point on its own, as an individually selected publication reads them. */
  private lazy val separately = new Witnesses(native.get)
  /** The witnesses of the ordinary candidates of one confirmation, in the order their proofs ask for them: the first
    * proof that asks reads them together on this borrow (no earlier, so no more is sent than point by point
    * when an earlier proof fails), and every proof is still made where `adopted` made it. */
  private def together(gens: Vector[StoredGeneration]): Witnesses = {
    val plan = gens.flatMap(g => ClickHouseManifestPayload.lineageKey(g).toVector ++ ClickHouseManifestPayload.markerKey(g))
    // The borrowed view directly: `native` turns the engine's answer-too-large into a refusal, and here that
    // answer only says that these points are read one by one.
    val rows = new ClickHouseManifestPayload.Together(plan, keys => { check(); val found = view.getAll(keys, Vector.empty); check(); found }, native.get)
    new Witnesses(rows.get)
  }
  private def adopted(c: Chosen, revisionOf: Int => Revision, witnesses: Witnesses): Publication = {
    val (id, s, g, life, head) = (c.id, c.source, c.gen, c.life, c.head)
    val pin = head.pin
    val key = Key(id, g.id)
    c.attempt match {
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
          indexed.incarnation == life && indexed.form == g.pieceForm &&
          attempt.receipt.contains(Receipt.Installed(pin)) && attempt.version.contains(pin.version) && attempt.stage.contains(token) &&
          attempt.description.contains(DescriptionToken(token.namespace, token.source, life, attempt.request)) &&
          attempt.pairs == indexed.pairCount && attempt.appended == progress && attempt.checked == g.pieces)
        val status = try point(pieces.stageStatus(token)) catch { case e: RetrievalError if e.code == "stale-claim" => mismatch() }
        requireProof(status == StageStatus(progress, Some(SealProgress(g.pieces, true)), Some(pin)))
        witnesses.lineage(g)
        val retired = witnesses.retired(g)
        requireProof(g.current || retired)
        val revision = RevisionKey(id, g.revision)
        val digest = binding.revisionBinding.toString
        if (collecting) revisions(revision) = digest
        else requireProof(ClickHouseManifestPayload.revision(work, id, g.revision).binding == digest)
        Publication(s, g, life, pin, retired, None)
      case None =>
        val installation = restored.authenticate(s, g, life, head, revisionOf)
        Publication(s, g, life, pin, retired = false, restore = Some(installation))
    }
  }
  private def selected(id: UUID, version: String, publication: Option[String]): Publication = {
    check()
    val at = installed.getOrElse(id, {
      val published = adopted(chosen(id, version, publication), n => ClickHouseManifestPayload.revision(work, id, n), separately)
      installed(id) = published
      published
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
    val requested = (slots.remove(a.session).getOrElse(Vector.empty) :+ a).distinct
    proveLocations(at, requested)
    locations(a)
  }
  private def proveLocations(at: Publication, requested: Vector[Address]): Unit = {
    val g = at.gen
    requested.foreach { address =>
      requireProof(address.version == at.pin.version && address.publication.contains(at.pin.id) &&
        address.incarnation == at.life && address.slot >= 0 && address.slot < g.pieces)
    }
    requested.grouped(SnapshotTable.MaxPrefixes).foreach { batch =>
      val refs = batch.map(address => ManifestSearch.Ref(g.source, at.content, uuid(address.id), address.slot, 0.0))
      val measured = if (refs.size == 1) Map(refs.head.slot -> ClickHouseManifestPayload.slot(native, work, at.source, g, refs.head))
        else ClickHouseManifestPayload.slots(native, work, at.source, g, refs)
      val tied = at.restore match {
        case None => ClickHouseManifestPayload.ties(work, at.source, g, measured)
        case Some(installation) => restored.ties(installation, refs, measured)
      }
      batch.zip(refs).foreach { (address, ref) =>
        val slot = measured(ref.slot)
        val observed = Address(ValueCorpus.Publications, g.source, at.pin.version, Some(at.pin.id), at.life, slot.ordinal, ref.chunk.toString)
        val bound = ManifestArchiveRules.bind(address, Authority(observed, at.content, Some(at.pin), Some(at.pin), tied(slot.ordinal), true))
        locations(address) = Located(bound, slot)
      }
    }
  }
  /** The locators of the restored contributors of every publication the request identifies, in batches of at
    * most `SnapshotTable.MaxPrefixes` slots: three metered statements a batch, not three a publication. */
  private def proveRestored(wanted: Vector[(Publication, Vector[Address])]): Unit = {
    wanted.foreach { (at, requested) =>
      requested.foreach { address =>
        requireProof(address.version == at.pin.version && address.publication.contains(at.pin.id) &&
          address.incarnation == at.life && address.slot >= 0 && address.slot < at.gen.pieces)
      }
    }
    wanted.flatMap((at, requested) => requested.map(at -> _)).grouped(SnapshotTable.MaxPrefixes).foreach { batch =>
      val publications = batch.groupBy(_._1.gen.source).valuesIterator.map(items => items.head._1 -> items.map(_._2)).toVector
      val asked = publications.map { (at, addresses) =>
        ClickHouseManifestPayload.Wanted(at.source, at.gen, addresses.map(a => ManifestSearch.Ref(at.gen.source, at.content, uuid(a.id), a.slot, 0.0)))
      }
      val measured = ClickHouseManifestPayload.slotsAcross(native, work, asked)
      publications.zip(asked).zip(measured).foreach { case (((at, addresses), group), slots) =>
        val tied = restored.ties(at.restore.getOrElse(mismatch()), group.refs, slots)
        addresses.zip(group.refs).foreach { (address, ref) =>
          val slot = slots(ref.slot)
          val observed = Address(ValueCorpus.Publications, at.gen.source, at.pin.version, Some(at.pin.id), at.life, slot.ordinal, ref.chunk.toString)
          val bound = ManifestArchiveRules.bind(address, Authority(observed, at.content, Some(at.pin), Some(at.pin), tied(slot.ordinal), true))
          locations(address) = Located(bound, slot)
        }
      }
    }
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

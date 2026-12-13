package chronicle.storage.mongodb

import chronicle.*
import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{MongoFailure, MongoLimits, Query, ReadUnit, Stored}
import ponygirls.retrieval.{Incarnation, ManifestHead, ManifestVectorForm, RetrievalError, RetrievalReads, StageToken}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** Snapshot-only restore authentication and locator proof, shared by the two dark doors. Callers must
  * already have admitted the reader and checked the owner's current indexing consent. */
private[mongodb] object MongoRestoredPublicationRead {
  import ManifestSearch.mismatch
  import PiecesPreparationJournal.{Attempt, Key, Receipt}

  enum Installation { case Ordinary, Restored }

  /** A damaged stored fact isn't a missing datastore or a capacity/deadline refusal. */
  def stored[A](read: => A): A = try read catch {
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => mismatch()
  }

  /** Only a recognizably ended ordinary install may coexist with a restore of this generation.
    * Contradictory claims on the current incarnation are refused by the ordinary checks. */
  def ordinary(key: Key, attempt: Option[Attempt], life: Incarnation, head: ManifestHead): Option[Attempt] =
    attempt.flatMap { a =>
      if (a.key != key) mismatch()
      a.receipt match {
        case Some(Receipt.Installed(pin)) =>
          val ended = a.binding.indexed.exists(_.incarnation.epoch < life.epoch)
          Option.when(!ended || pin == head.pin)(a)
        case Some(_: Receipt.NotIndexed) => mismatch() // HeldRestoreSwitch cannot install over this terminal outcome.
        case None =>
          if (a.stage.exists(t => t.id == head.pin.id && t.version == head.pin.version)) mismatch()
          None
      }
    }

  /** The current publication's native facts, not values borrowed from the held checkpoint. Source and
    * generation were independently read by the door; all remaining lookups take its statement bound. */
  private def live(unit: ReadUnit, source: StoredSource, generation: StoredGeneration,
      within: () => Option[FiniteDuration]): ManifestPublicationAuthority.Live = stored {
    val g = generation
    if (g.source != source.id || !g.published || !g.current || g.retired || g.pieces < 0) mismatch()
    val lineage = source.published match {
      case Some(PublishedGeneration.Flat(id, revision)) if id == g.id && revision == g.revision && g.flat => None
      case Some(PublishedGeneration.Lineage(id, revision, line, version)) if id == g.id && revision == g.revision &&
          g.lineageId.contains(line) && g.version.contains(version) && version >= 0 && (version != 0 || line == g.id) =>
        Some(SessionProjection.LineagePin(line, version))
      case _ => mismatch()
    }
    def binding(revision: Int): UUID = {
      val c = Revisions.collection
      c.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(source.id, revision)).projected(ContentRows.only("binding")), within()))
        .map(row => ContentRows.uuid(c, "binding", Stored(c.name, row).text("binding"))).getOrElse(mismatch())
    }
    val birth = binding(1)
    val revision = if (g.revision == 1) birth else binding(g.revision)
    val registered = Registry.get(unit, g.profile, within()).getOrElse(mismatch())
    val c = Registry.spaces
    val space = c.in(unit).first(ContentRows.bounded(Query.id(registered.space).projected(ContentRows.only(Registry.Descriptor)), within()))
      .getOrElse(mismatch())
    val profile = try HeldPiecesWork.profile(g.profile, registered.space, Registry.decodeSpace(space)._3,
      registered.policy, registered.descriptor) catch { case _: HeldPiecesWork.Invalid => mismatch() }
    ManifestPublicationAuthority.Live(HeldPiecesProof.Source(source.id, birth, source.owner, g.id, g.revision, revision, lineage),
      profile, ManifestVectorForm.Float32, g.pieces)
  }

  /** The receipt and anchor each borrow one point read; stage status is a fixed sequence of point reads
    * inside a single neutral call. Those calls use the native runtime limits ([[MongoLimits.production]]:
    * 20 s per statement, 45 s per unit). Check the caller's deadline either side of each call: the caller
    * can overrun its bound by one in-flight point-witness call (at most the unit bound for status), never
    * receive evidence whose witness exceeded its bound. Native live facts take the caller's bound. */
  def authenticate(unit: ReadUnit, source: StoredSource, generation: StoredGeneration, life: Incarnation,
      head: ManifestHead, pieces: RetrievalReads, within: () => Option[FiniteDuration],
      beginWitness: () => (() => Unit)): ManifestPublicationAuthority.Installed = {
    val evidence = live(unit, source, generation, within)
    def point[A](read: => A): A = {
      val finish = beginWitness()
      try stored(read) finally finish()
    }
    def decode[A](read: => A): A = point {
      try read catch {
        case _: NoSuchElementException | _: IllegalArgumentException | _: ArithmeticException | _: HeldPiecesWork.Invalid => mismatch()
        case e: DomainError if e.code == "conflict" || e.code == "invalid" => mismatch()
      }
    }
    val reader = MongoHeldRestoreJournal.read(unit, source.id)
    val journal = new HeldRestoreJournal.Reader {
      def current = decode(reader.current)
      def anchor(l: Incarnation, version: String) = decode(reader.anchor(l, version))
    }
    val status = new RetrievalReads {
      export pieces.{accepted, requireCurrent, search, rank, members, visible, outstanding, values, facets}
      override def stageStatus(token: StageToken) = point {
        try pieces.stageStatus(token) catch {
          case e: RetrievalError if e.reason.isEmpty && Set("stale-claim", "conflict", "invalid")(e.code) => mismatch()
        }
      }
    }
    ManifestPublicationAuthority.restored(evidence, life, head, journal, status)
  }

  final case class Locator(origin: UUID, slot: Int) {
    def key: String = PieceDocs.key(origin, slot)
  }
  final case class Witness(owner: String, source: UUID, location: Locator, chunk: UUID)

  def locate(generation: StoredGeneration, slot: Int, load: UUID => StoredGeneration): Locator = stored {
    if (slot < 0 || slot >= generation.pieces) mismatch()
    val origin = Runs.ordinals(generation.holds.piece, slot.toLong, slot.toLong + 1L) match {
      case Vector(one) if one.lo == (0, slot.toLong) => one.origin
      case _ => mismatch()
    }
    val writer = if (origin == generation.id) generation else load(origin)
    val sameLineage = writer.lineageId.nonEmpty && writer.lineageId == generation.lineageId &&
      writer.version.exists(n => generation.version.exists(_ > n))
    if (writer.id != origin || writer.source != generation.source || writer.profile != generation.profile || !writer.published ||
      writer.retired || !PieceDocs.physicalOwns(writer, slot) || (origin != generation.id && !sameLineage)) mismatch()
    Locator(writer.id, slot)
  }

  /** Only locator fields, keyed by the physical writer, never by the serving child's revision.
    * Legacy ranks are independent of dense slots: absent means the slot; explicit null stays null. */
  def postings(unit: ReadUnit, batch: Vector[Witness], within: () => Option[FiniteDuration]): Map[Witness, Option[Int]] = stored {
    if (batch.isEmpty) Map.empty
    else {
      val keys = batch.map(_.location.key).distinct
      def read(collection: Collection, extra: String*): Map[String, Stored] = {
        val query = Query(Filters.in("_id", keys.asJava)).projected(ContentRows.only((Seq(SearchEntry.Owner, SearchEntry.Source,
          SearchEntry.Generation, SearchEntry.Ordinal, SearchEntry.Id, SearchDocs.Rank) ++ extra)*))
        collection.in(unit).all(ContentRows.bounded(query, within())).map(Stored(collection.name, _)).map(row => row.id -> row).toMap
      }
      val words = read(SearchDocs.words, SearchDocs.HasVector)
      val vectors = read(SearchDocs.vectors)
      def tie(row: Stored, witness: Witness): Option[Int] = {
        val at = witness.location
        if (row.text(SearchEntry.Owner) != witness.owner || row.text(SearchEntry.Source) != witness.source.toString ||
          row.text(SearchEntry.Generation) != at.origin.toString || row.int(SearchEntry.Ordinal) != at.slot) mismatch()
        val rank = if (row.document.containsKey(SearchDocs.Rank)) row.intOption(SearchDocs.Rank) else Some(at.slot)
        if (rank.exists(_ < 0)) mismatch()
        rank
      }
      batch.iterator.map { witness =>
        val word = words.getOrElse(witness.location.key, mismatch())
        val vector = vectors.getOrElse(witness.location.key, mismatch())
        val id = witness.chunk.toString
        val explicit = word.document.containsKey(SearchDocs.Rank)
        val rank = tie(word, witness)
        if (word.text(SearchEntry.Id) != id || explicit != word.document.containsKey(SearchDocs.HasVector) ||
          (explicit && !word.flag(SearchDocs.HasVector)) || vector.document.containsKey(SearchDocs.Rank) != explicit ||
          (explicit || vector.document.containsKey(SearchEntry.Id)) && vector.text(SearchEntry.Id) != id || tie(vector, witness) != rank) mismatch()
        witness -> rank
      }.toMap
    }
  }
}

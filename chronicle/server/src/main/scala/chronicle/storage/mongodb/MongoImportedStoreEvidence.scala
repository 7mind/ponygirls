package chronicle.storage.mongodb

import chronicle.{DomainError, IndexProfileCatalog}
import chronicle.storage.transfer.{Backend, CommitEvidence, JournalEntry, Phase, Refusal, Reservation, Sequence, SourceLayouts, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.Placement
import com.mongodb.MongoClientSettings
import org.bson.BsonDocument
import ponygirls.auth.mongodb.MongoAccountTransferData
import java.util.UUID
import ponygirls.mongodb.{Doc, Index, MongoEndpoint, MongoFailure, MongoInventory, MongoStore, Query, ReadUnit}
import ponygirls.retrieval.AdoptedManifest
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*

/** What the checked reopen of a completed Store import reads from the database itself ([[Completion]]) and what it
  * reads of the serving state against a trusted configuration ([[Serving]]). Nothing here writes, binds, adopts,
  * prepares a collection or opens a directory. Every refusal is [[MongoImportedStoreStart.Refused]].
  *
  * '''One observation''' ([[read]]): the physical catalogue and the store's own collection identity (the incarnation)
  * before; ONE snapshot that reads everything else (the control document, the anchor, the negative decision, the last
  * journal receipt, the layout, the ledger, and for a start the counters, the registry, each namespace's rule and the
  * installation receipt); the physical catalogue and the incarnation again. The head the snapshot read is the physical
  * head on both sides, or the observation is [[MongoImportedStoreStart.Reason.Moved]].
  *
  * '''An interrupted creation''' ([[Shell]]). On an import that holds no installation receipt, a collection that the first
  * serving makes (and the transfer does not) may be held bare: with its identity, default options, the implicit
  * `_id_` index alone and no document. It is the first statement of `Direct.ensure` without the second, and counts as not yet
  * made: it is listed among the `absent` and the serving's completion gives it its indexes. The proof of its emptiness is one
  * bounded read of `_id` inside the snapshot, for each such candidate and for nothing else; both physical observations must hold
  * the very same collection (name and identity, shape, still no document). Anything else of another shape stays [[Reason.Catalogue]].
  *
  * '''What has independent evidence and what has only the control document.''' The target incarnation, the anchor, the
  * reservation's binding digest, the last journal receipt (its generation, its nonce and the measured cost) and the head
  * rows are separate documents, written by other statements than the control row. The inspected head is therefore
  * compared with the last journal receipt. The Verified head and the Complete head (generation and nonce) are recorded
  * ONLY in the control document: nothing else holds them, and this proves only that they are distinct, successive and not
  * ahead of today's head; no event record is invented for them.
  *
  * '''Stated limit.''' A consistent rewrite of the control document, the journal receipt and the ledger before the first
  * observation cannot be detected: it is a database with another history. */
private[mongodb] object MongoImportedStoreEvidence {
  import MongoImportedStoreStart.{Reason, Refused}

  /** One completed import and none of its later life: no head (today's head moves with every serving write) and no
    * counter. The ledger's newest adoption and its ordinal are part of it, so that a ledger that moved after the probe
    * is another occurrence. */
  final case class Completion(target: TargetId, state: MongoTransferJournal.State, last: JournalEntry, ordinal: Long, adoption: AdoptedManifest) {
    override def toString: String = "Completion(<opaque>)"
  }
  /** The serving state that a start compares against its trusted configuration. `rules`: per namespace, true where the rule
    * is present and exact, false where it is absent and the namespace holds nothing that needs one. `installed`: the joined
    * installation receipt, when one exists. `absent`: the collections of the release's catalogue that this database does not
    * hold yet (the first start of a native store makes them). */
  final case class Serving(rules: Vector[(String, Boolean)], installed: Option[MongoSearchStartup.Witness], absent: Vector[String], shells: Vector[Shell])
  /** A bare, empty collection of the completion that a killed first serving left: its name and its identity. `absent` lists it too;
    * `shells` keeps it apart from a collection that is really absent, and a replaced one is another [[Shell]]. */
  final case class Shell(name: String, uuid: UUID)
  /** What a start compares: the configured profiles and the caller's resolution. */
  final case class Wanted(catalog: IndexProfileCatalog, resolved: MongoSearchStartup.Resolved)
  final class Read(val completion: Completion, val serving: Option[Serving], val saved: MongoSearchStartup.Saved, val head: Long) {
    def same(other: Read): Boolean = completion == other.completion && serving == other.serving
  }

  private def refuse(reason: Reason, detail: String): Nothing = throw Refused(reason, detail)

  private def physical(endpoint: MongoEndpoint, store: MongoStore): MongoInventory.Database = MongoInventory.read(endpoint, store.limits)

  /** The incarnation of the database: the identity of the store's own collection, never a name or an archive id. */
  private def incarnation(observed: MongoInventory.Database, endpoint: MongoEndpoint): TargetId =
    observed.runtime.flatMap(_.uuid).map(TargetId(_, endpoint.database, Backend.MongoDB))
      .filter(_ => observed.generation.nonEmpty).getOrElse(refuse(Reason.NotImported, "the database holds no store"))

  /** The observation of a completed STORE import, as described above. `wanted` None reads the completion alone (the probe). */
  def read(store: MongoStore, endpoint: MongoEndpoint, wanted: Option[Wanted]): Read = read(store, endpoint, wanted, Placement.Store)

  /** The same, for the placement the caller SELECTED (required: a Store import, or a Files import over the root the operator chose).
    * The decisions come in this order, each its own code: no reservation (`NotImported`), a reservation of the other placement or of
    * another root (`Placement`), a mode that is not Complete (`Standing`); only then, for a Files import, the extent collections the
    * transfer makes and the stored binding row (`Catalogue`, `Placement`), and the rest of the evidence. */
  def read(store: MongoStore, endpoint: MongoEndpoint, wanted: Option[Wanted], selected: Placement): Read = {
    val before = physical(endpoint, store)
    val target = incarnation(before, endpoint)
    val (completion, served, saved, head) = try store.read(unit => snapshot(unit, target, wanted, selected, () => requireExtents(before), candidates(before))) catch {
      case failure: MongoFailure if failure.kind == MongoFailure.Kind.Layout => refuse(Reason.NotImported, "the store has no head")
    }
    val after = physical(endpoint, store)
    if (incarnation(after, endpoint) != target) refuse(Reason.Moved, "the database was replaced during the observation")
    if (!before.exactHead(head) || !after.exactHead(head)) refuse(Reason.Moved, "the head moved during the observation")
    val serving = served.map { (rules, installed, proven) =>
      val names = proven.map(_.name).toSet
      val absent = judged(before, names)
      if (judged(after, names) != absent) refuse(Reason.Moved, "the catalogue changed during the observation")
      // The emptiness was read in the snapshot; the same collection, still bare and with no document, is held on the other side.
      if (candidates(after).filter(shell => names(shell.name)) != proven || after.objects.exists(obj => names(obj.name) && obj.hasDocuments))
        refuse(Reason.Moved, "a bare collection changed during the observation")
      Serving(rules, installed, absent, proven)
    }
    new Read(completion, serving, saved, head)
  }

  /** The collections the transfer itself makes for a directory-placed archive are held: each extent collection with the exact shape
    * its release declares (as [[catalogue]] judges every other collection), and the binding row as a collection with an identity.
    * Read-only: the completion of the first serving makes only what is absent and never an index of a collection that exists. The
    * others of the ordinary file catalogue (the structured upload rows and the purge queue) are made by that completion, as the
    * ordinary start makes them; they are not demanded. */
  private def requireExtents(observed: MongoInventory.Database): Unit = {
    val held = observed.objects.iterator.map(obj => obj.name -> obj).toMap
    if (!MongoExtentRows.collections.forall(c => held.get(c.name).exists(shaped(_, c.indexes))) ||
        !held.get(MongoFilePlacement.bindingRows.name).exists(obj => obj.kind == "collection" && obj.uuid.nonEmpty && !obj.options.containsKey("collation")))
      refuse(Reason.Catalogue, "the file extent collections of the transfer are incomplete or not as the release declares them")
  }

  private def snapshot(unit: ReadUnit, target: TargetId, wanted: Option[Wanted], selected: Placement, extents: () => Unit, candidates: Vector[Shell]): (Completion, Option[(Vector[(String, Boolean)], Option[MongoSearchStartup.Witness], Vector[Shell])], MongoSearchStartup.Saved, Long) = {
    val head = unit.head
    val state = MongoTransferJournal.current(unit).getOrElse {
      if (MongoTransferJournal.anchored(unit)) refuse(Reason.Evidence, "an anchor without a control document")
      else refuse(Reason.NotImported, "no transfer left a reservation here")
    }
    val reservation = state.reservation
    // Placement is known from the reservation alone and from the file kinds' rows: no directory is named or opened. The stored
    // binding row, the reservation's own root and the selection are three facts; each is compared with the selection here.
    (reservation.placement, selected) match {
      case (Placement.Store, Placement.Store) => MongoFilePlacement.requirePlacement(unit, None)
      case (_: Placement.Files, Placement.Store) => refuse(Reason.Placement, "a Files reservation")
      case (Placement.Store, _: Placement.Files) => refuse(Reason.Placement, "a Store reservation under a Files selection")
      case (Placement.Files(held), Placement.Files(pin)) =>
        if (held != pin) refuse(Reason.Placement, "the reservation's root is not the selected one")
        // The source archive the header names is the archive the selected root was reserved for.
        if (reservation.frozen.header.archive != pin.archive) refuse(Reason.Placement, "the header's source archive is not the selected root's")
    }
    if (state.mode != MongoTransferJournal.Mode.Complete) refuse(Reason.Standing, "a transfer that is not complete")
    // A Complete Files import holds the extent collections the transfer made and the binding row of the selected root.
    selected match {
      case Placement.Store => ()
      case Placement.Files(pin) => extents(); MongoFilePlacement.requireImported(unit, pin)
    }
    if (reservation.target != target) refuse(Reason.Evidence, "the reservation names another incarnation")
    MongoTransferJournal.checkAnchor(unit, reservation)
    if (MongoTransferJournal.negative(unit, reservation.id).nonEmpty) refuse(Reason.Standing, "a negative decision")
    val done = try state.completed catch {
      case TransferFailure(Refusal.RootAuthority, _, _) => selected match {
        case Placement.Store => refuse(Reason.Placement, "a hand-off")
        case _: Placement.Files => refuse(Reason.Evidence, "the completion's hand-off is missing or is not the exact one of its retirement")
      }
      case _: NoSuchElementException => refuse(Reason.Evidence, "a completion without its heads")
    }
    val progress = state.progress
    if (progress.phase != Phase.Ready || progress.sequence.value <= 0L) refuse(Reason.Evidence, "the journal does not end ready")
    // Verified and Complete are recorded in the control document only: distinct, successive, and not ahead of today's head.
    val inspected = done.verified.readHead
    val verifiedAt = done.verified.verifiedHead
    val completeAt = done.head
    val heads = Vector(inspected, verifiedAt, completeAt)
    if (!heads.forall(h => h.target == target && h.token.nonEmpty) || inspected.generation <= 0L ||
        inspected.generation + 1L != verifiedAt.generation || verifiedAt.generation + 1L != completeAt.generation ||
        heads.map(_.token).distinct.size != heads.size || completeAt.generation > head) refuse(Reason.Evidence, "the chain of the inspected, verified and complete heads")
    // The last receipt is a separate document of the journal, with its own nonce and generation.
    val previous = Sequence(progress.sequence.value - 1L)
    val last = MongoTransferJournal.entry(unit, reservation, previous).getOrElse(refuse(Reason.Evidence, "no last journal receipt"))
    last.evidence match {
      case CommitEvidence.Mongo(measured, _) if measured == inspected && last.next == progress && last.expected.sequence == previous => ()
      case _ => refuse(Reason.Evidence, "the last journal receipt is not the inspected head")
    }
    if (!Layout.held(unit).contains(Layout.Number.toString)) refuse(Reason.Registry, "the Chronicle layout")
    val (ordinal, adoption) = MongoSearchStartup.newestOn(unit).getOrElse(refuse(Reason.Adoption, "the ledger holds no adoption"))
    val saved = MongoSearchStartup.savedOn(unit)
    val serving = wanted.map { w =>
      val profile = w.catalog.preferred
      try MongoSearchStartup.requireCurrentDecision(unit, w.resolved, profile) catch {
        case error: DomainError if error.code == "config" => refuse(Reason.Declaration, "the resolution does not follow from the saved adoption")
      }
      if (Epochs.security(unit) < 0L || Epochs.indexing(unit) < 0L) refuse(Reason.Registry, "a counter")
      if (Registry.registering(unit, w.catalog.profiles).nonEmpty) refuse(Reason.Registry, "a configured profile or space is not registered as configured")
      val rules = MongoSearchStartup.rulesOn(unit, profile)
      val installed = MongoSearchStartup.installationOn(unit, w.resolved, profile, selected match {
        case Placement.Store => None
        case Placement.Files(pin) => Some(pin)
      })
      if (installed.nonEmpty && !rules.forall(_._2)) refuse(Reason.Registry, "an installation receipt without both rules")
      // One bounded read for each candidate, on a store that holds no receipt; none for anything else.
      (rules, installed, if (installed.nonEmpty) Vector.empty else candidates.filter(shell => unit.in(shell.name).first(Query.all.projected(ContentRows.only("_id"))).isEmpty))
    }
    (Completion(target, state, last, ordinal, adoption), serving, saved, head)
  }

  /** The reservation that Complete recorded is the trusted bindings': the layout the source ended at, the placement (Store, or the
    * Files root the operator selected, which `expected` carries; the layout is admitted by [[SourceLayouts]] as a COMPLETED transfer's,
    * between `released` and `current`),
    * the account key, the deployment, the adoption and the policy (never taken from the row being checked). The archive
    * identifier in the header has no trusted value here and is not compared. */
  def bound(reservation: Reservation, expected: chronicle.PostgresTransferFence.Bindings, released: Int, current: Int): Unit = {
    val header = reservation.frozen.header
    val agreed = SourceLayouts.admitted(header.sourceLayout, completed = true, released, current) && header.placement == expected.placement &&
      reservation.frozen.request.placement == expected.placement && header.freeze == reservation.id.value &&
      header.accountKeyIdentity == expected.accountKeyIdentity && header.deployment == expected.deployment &&
      header.adoption == expected.adoption && header.policy == expected.policy
    if (!agreed) refuse(Reason.Declaration, "the reservation's header is not the trusted deployment's")
  }

  // Every collection of the release that a serving store holds, by name, with its declared indexes: Chronicle's catalogue,
  // the retrieval library's, the accounts' and the three of the transfer's control. Declared once by their owners.
  private lazy val known: Map[String, Vector[Index]] = Catalogue.all.map(c => c.name -> c.indexes).toMap ++
    MongoRetrieval.Collections.map((name, indexes) => name -> indexes.toVector) ++ MongoAccountTransferData.catalogue ++
    Vector(MongoTransferJournal.control, MongoTransferJournal.journal, MongoTransferJournal.anchor).map(c => c.name -> c.indexes) ++
    Vector(Layout.collection, MongoPiecesJournalDocs.collection, MongoPiecesSweepNotices.collection, MongoHeldPiecesJournal.collection,
      MongoHeldRestoreJournal.collection).map(c => c.name -> c.indexes)

  private def matches(listed: BsonDocument, name: String, key: BsonDocument, unique: Boolean): Boolean = {
    val expected = Doc("name" -> Doc.text(name), "key" -> key)
    if (unique) expected.append("unique", Doc.flag(true))
    // Ignore only the server-added version. BSON document equality does not check compound key order.
    val options = listed.clone()
    options.remove("v")
    options == expected && options.getDocument("key").entrySet().asScala.toVector == key.entrySet().asScala.toVector
  }

  /** A held collection is a plain collection with an identity, and its indexes are `_id_` and each declared one, exactly. */
  private def shaped(obj: MongoInventory.Object, declared: Vector[Index]): Boolean = {
    val codecs = MongoClientSettings.getDefaultCodecRegistry
    val indexes = obj.indexes.iterator.map(index => index.getString("name").getValue -> index).toMap
    obj.kind == "collection" && obj.uuid.nonEmpty && !obj.options.containsKey("collation") &&
      indexes.get("_id_").exists(matches(_, "_id_", Doc("_id" -> Doc.int(1)), false)) &&
      declared.forall(index => indexes.get(index.name).exists(matches(_, index.name, index.keys.toBsonDocument(classOf[BsonDocument], codecs), index.unique)))
  }

  /** What the first serving makes and no transfer does, on either placement. `UploadRows.messageIds` and the queue of the purged sources,
    * made by the completion (the transfer's families, the accounts, the authority and the extent rows are made, with their indexes, by the
    * transfer and keep the strict rule; the structured rows and the external purge queue declare no index). And `retrieval_sources`, which
    * the joined preparation makes before the receipt is written, on a Store import and on a Files import alike (no transfer family makes it;
    * of the joined start's other collections the retrieval and journal ones that declare no index are shaped as they are made, and the rest are
    * the transfer's). */
  private lazy val completionMade: Map[String, Vector[Index]] = Vector(UploadRows.messageIds, PurgedSources.queue).map(c => c.name -> c.indexes).toMap
  private lazy val activationMade: Map[String, Vector[Index]] = MongoRetrieval.Collections.collect { case (name, indexes) if name == MongoRetrieval.Sources => name -> indexes.toVector }.toMap
  private lazy val eligible: Map[String, Vector[Index]] = completionMade ++ activationMade

  /** The collections held bare, as an interrupted creation leaves them, among those the first serving makes: a plain collection with
    * an identity, default options and the implicit `_id_` index alone. Whether one is empty is read in the snapshot, not here. */
  private def candidates(observed: MongoInventory.Database): Vector[Shell] = observed.objects.flatMap { obj =>
    eligible.get(obj.name).filter(declared => declared.nonEmpty && obj.kind == "collection" && obj.options.isEmpty && obj.indexes.size == 1 &&
      obj.indexes.forall(matches(_, "_id_", Doc("_id" -> Doc.int(1)), false))).flatMap(_ => obj.uuid.map(Shell(obj.name, _)))
  }.sortBy(_.name)

  /** Each collection of [[known]] that this database holds has exactly its declared shape (a collection of another
    * shape is [[Reason.Catalogue]]); the names it does not hold yet, sorted, are the answer. */
  def catalogue(observed: MongoInventory.Database): Vector[String] = judged(observed, Set.empty)

  /** [[catalogue]], where the `bare` ones are proven shells of an interrupted creation: not yet made, so listed as absent. */
  private def judged(observed: MongoInventory.Database, bare: Set[String]): Vector[String] = {
    val held = observed.objects.iterator.map(obj => obj.name -> obj).toMap
    known.toVector.sortBy(_._1).flatMap { (name, declared) =>
      held.get(name) match {
        case None => Some(name)
        case Some(_) if bare(name) => Some(name)
        case Some(obj) =>
          if (!shaped(obj, declared)) refuse(Reason.Catalogue, s"the collection $name is not as the release declares it")
          None
      }
    }
  }
}

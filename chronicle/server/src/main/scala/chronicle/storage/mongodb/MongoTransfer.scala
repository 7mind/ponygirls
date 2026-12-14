package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{DeclaredUser, IndexProfileCatalog}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.bson.BsonDocument
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, MeasuredResult, MeasuredWrite, MongoEndpoint, MongoFailure, MongoLimits, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** Import-only capability: it prepares the runtime, never Chronicle's ordinary bootstrap. The source's witnesses
  * are the runner's authority. The database, reservation, catalogues and progress are verified here, independently. */
private[mongodb] final class MongoTransfer(store: MongoStore, endpoint: MongoEndpoint, config: MongoTransfer.Deployment, runBounds: Bounds, seam: MongoTransfer.Seam, extra: Vector[MongoTransferKindSeam])
    extends StoreImport {
  import MongoTransfer.*
  import MongoTransferJournal.*
  import MongoTransferAuthority.{requireThat, unsupported}
  import MongoTransferStage.{collection as stage, id as stageId}

  private val authority = new MongoTransferAuthority(config.users.map(u => u.id -> u).toMap, config.accountKeyId)
  private val families = (authority +: extra).sortBy(_.family.ordinal)
  private val byKind = families.flatMap(f => f.kinds.map(_ -> f)).toMap
  private val firstCopy = families.flatMap(_.firstCopy)
  require(families.map(_.family).distinct == families.map(_.family))
  require(byKind.size == families.map(_.kinds.size).sum && families.forall(f => f.kinds.forall(k => ImportClosure.family(k).contains(f.family))))
  private def supported(k: Kind) = (byKind.contains(k) && k != Kind.FileExtent) || k == Kind.ValueBlock
  private def owner(k: Kind): MongoTransferKindSeam = byKind.getOrElse(k, unsupported(k))
  private val inventory = new MongoTransferInventory(store, endpoint, families.flatMap(_.collections).distinct)
  // Admission itself is not a durable write. A crash before reserve can redo preflight; after it, the certificate
  // and binding are durable and do not depend on the process that took preflight.
  private final case class Pending(admission: Admission, certificate: Map[Kind, Certificate], admitted: Admitted)
  private val pending = new AtomicReference[Option[Pending]](None)
  private val prepared = new AtomicReference[Option[(Reservation, Digest)]](None)
  private lazy val identity = inventory.identity(inventory.inspect())
  def targetId: IO[TargetId] = backend()(identity)

  private def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
  private def backend[A](kind: Option[Kind] = None)(work: => A): IO[A] = IO.blocking(work).adaptError {
    case error: StorageFailure if error.failureClass == StorageFailureClass.UnitTooLarge || error.failureClass == StorageFailureClass.UnitTooLong =>
      TransferFailure(Refusal.Limit, kind)
    case error: StorageFailure if error.failureClass == StorageFailureClass.ConflictWithWriter => TransferFailure(Refusal.TargetChanged, kind)
    case error: StorageFailure if error.failureClass == StorageFailureClass.OutcomeUnknown => TransferFailure(Refusal.Interrupted, kind)
    case error: MongoFailure if error.server.contains(DuplicateKey) => TransferFailure(Refusal.Duplicate, kind)
  }
  private def newHead(unit: ReadUnit): NativeHead = {
    val nonce = UUID.randomUUID()
    NativeHead(identity, Math.incrementExact(unit.head), ByteBuffer.allocate(16).putLong(nonce.getMostSignificantBits).putLong(nonce.getLeastSignificantBits).array().toVector)
  }
  private def matching(unit: ReadUnit, r: Reservation): State = {
    check(r.target == identity, Refusal.WrongReservation)
    val state = current(unit).getOrElse {
      val code = if (anchored(unit) || namesReservation(unit, r)) Refusal.TargetChanged else Refusal.WrongReservation
      throw TransferFailure(code)
    }
    check(state.reservation == r, Refusal.WrongReservation)
    checkRun(state)
    state
  }
  private def observedHead(unit: ReadUnit, state: State): NativeHead = state.head.copy(generation = unit.head)
  private def boundHead(unit: ReadUnit, state: State): Unit = check(observedHead(unit, state) == state.head, Refusal.TargetChanged)
  private def writable(unit: ReadUnit, r: Reservation): State = {
    val state = matching(unit, r)
    check(state.mode != Mode.Disabled, Refusal.Disabled)
    check(state.mode == Mode.Reserved, Refusal.NotImporting)
    boundHead(unit, state)
    state
  }

  private def viewOf(unit: ReadUnit, state: State): TargetStanding = state.mode match {
    case Mode.Reserved => TargetStanding.Reserved(state.reservation, state.progress)
    case Mode.Disabled => TargetStanding.Disabled(negative(unit, state.reservation.id).get._2)
    case Mode.Verified => TargetStanding.Verified(state.verified)
    case Mode.Complete => TargetStanding.Complete(state.completed)
  }
  private def standingIn(unit: ReadUnit, freeze: Option[FreezeId]): Option[TargetStanding] =
    freeze.flatMap(negative(unit, _)).map(n => TargetStanding.Disabled(n._2)).orElse {
      val found = current(unit)
      if (found.isEmpty) check(!anchored(unit) && !freeze.exists(namesFreeze(unit, _, identity)), Refusal.TargetChanged)
      found.map { state =>
        check(state.reservation.target == identity, Refusal.TargetChanged)
        viewOf(unit, state)
      }
    }

  def standing(freeze: Option[FreezeId]): IO[TargetStanding] = backend() {
    store.read(standingIn(_, freeze)).getOrElse {
      seam.after(Step.Standing)
      val observed = inventory.inspect()
      // Do not turn another handle's intervening reservation into an Occupied answer about its inventory.
      store.read { unit =>
        standingIn(unit, freeze).getOrElse {
          observed.generation.foreach { generation =>
            val head = try unit.head catch {
              case error: MongoFailure if error.kind == MongoFailure.Kind.Layout => throw TransferFailure(Refusal.TargetChanged)
            }
            check(head == generation, Refusal.TargetChanged)
          }
          try {
            val empty = inventory.empty(observed)
            empty.requireEmpty()
            TargetStanding.Empty(empty)
          } catch { case TransferFailure(Refusal.TargetOccupied, _, _) => TargetStanding.Occupied }
        }
      }
    }
  }

  // A file placement is admitted only where the caller has proved the exact hand-off of the Verified standing it completes.
  private def checkDeployment(header: Header): Unit = checkDeployment(header, files = false)
  private def checkDeployment(header: Header, files: Boolean): Unit = {
    check(config.sourceLayouts(header.sourceLayout), Refusal.SourceLayout)
    check(header.placement == Placement.Store || files, Refusal.Placement)
    check(header.accountKeyIdentity == config.accounts, Refusal.AccountKey)
    check(header.deployment == config.declaration && header.adoption == config.adoption && header.policy == config.policy, Refusal.Deployment)
  }
  private lazy val declarationIdentity = Digest.hash(canonicalJson(Json.arr(Json.fromValues(families.map(f => Json.arr(Json.fromString(f.family.toString), Json.fromValues(f.kinds.toVector.sortBy(_.id).map(k => Json.fromInt(k.id)))))), Json.fromValues(config.users.sortBy(_.id)(using textOrder).map { user =>
    Json.arr(Json.fromString(user.id), Json.fromString(user.login), Json.fromBoolean(user.enabled), Json.fromBoolean(user.admin),
      Json.fromString(Digest.hash(utf8(user.credential)).hex))
  }), Json.fromBoolean(config.indexingDefault), Json.fromString(config.profiles.preferred.profile),
    Json.fromValues(config.profiles.profiles.sortBy(_.profile)(using textOrder).map { profile =>
      Json.arr(Json.fromString(profile.profile), Json.fromString(profile.policy.toString), profile.embedding.json, profile.descriptor)
    }))))
  private lazy val accountIdentity = Digest.hash(canonicalJson(config.accountKeyId.fold(Json.Null)(Json.fromString)))
  private def checkRun(state: State): Unit = check(state.admitted.bounds == runBounds, Refusal.Deployment)
  private def checkDeployment(state: State, files: Boolean = false): Unit = {
    checkRun(state)
    checkDeployment(state.reservation.frozen.header, files)
    check(state.admitted.declaration == declarationIdentity, Refusal.Deployment)
    check(state.admitted.accountKey == accountIdentity, Refusal.AccountKey)
  }
  private def checkLinkLimits(state: State): Unit =
    check(state.admitted.linkDocuments <= store.limits.unitDocuments && state.admitted.linkKeys <= store.limits.unitIndexEntries, Refusal.Limit)

  def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = for {
    admission <- backend() {
      r.matches(manifest)
      checkDeployment(manifest.header)
      check(source.witness == ExportWitness.Source(r.frozen) && r.target == identity, Refusal.WrongReservation)
      manifest.kinds.foreach { s =>
        if (s.count != 0 && !supported(s.kind)) throw TransferFailure(Refusal.UnrepresentableStaging, Some(s.kind), Some(s.ranges.head.range))
      }
      requireThat(manifest.kinds.find(_.kind == Kind.Epochs).exists(_.count == 1), Refusal.MissingLink, Kind.Epochs)
      check(store.read(unit => negative(unit, r.id).isEmpty), Refusal.Disabled)
      val visible = inventory.empty(inventory.inspect())
      visible.requireEmpty()
      Admission(r, visible)
    }
    walk = new MongoTransferPreflight(r, source, owner, store.limits, runBounds, firstCopy)
    observed <- ExportView.scan(walk.view, runBounds)
    _ <- IO {
      manifest.requireSame(observed)
      val (cert, docs, keys) = walk.totals
      pending.set(Some(Pending(admission, cert, Admitted(declarationIdentity, accountIdentity, docs, keys, runBounds))))
    }
  } yield admission

  def reserve(admission: Admission): IO[TargetStanding] = backend() {
    val r = admission.reservation
    check(r.target == identity, Refusal.WrongReservation)
    val found = store.read { unit =>
      check(negative(unit, r.id).isEmpty, Refusal.Disabled)
      val state = current(unit)
      if (state.isEmpty) check(!anchored(unit), Refusal.TargetChanged)
      state.map { state => check(state.reservation == r, Refusal.WrongReservation); checkRun(state); state }
    }
    val state = found.getOrElse {
      val observed = inventory.empty(inventory.inspect())
      observed.requireEmpty()
      admission.inventory.requireEmpty()
      check(observed.head == admission.inventory.head, Refusal.TargetChanged)
      seam.after(Step.AdmissionInventory)
      store.write { unit =>
        check(negative(unit, r.id).isEmpty, Refusal.Disabled)
        current(unit) match {
          case Some(state) => check(state.reservation == r, Refusal.WrongReservation); checkRun(state); state
          case None =>
            check(unit.head == observed.head.generation, Refusal.TargetChanged)
            check(!anchored(unit), Refusal.TargetChanged)
            val admitted = pending.get().filter(_.admission == admission).getOrElse(throw TransferFailure(Refusal.NotReady))
            val state = State(r, Progress.Initial, newHead(unit), Mode.Reserved, admitted.certificate, admitted.admitted)
            unit.admit(3, 3)
            put(unit, state)
            anchorReservation(unit, r)
            seam.before(Step.Reserve)
            state
        }
      }
    }
    if (found.isEmpty) seam.after(Step.Reserve)
    if (state.mode == Mode.Reserved) inspectReserved(state)
    store.read(unit => viewOf(unit, matching(unit, r)))
  }

  private def inspectReserved(state: State): ponygirls.mongodb.MongoInventory.Database = {
    val r = state.reservation
    val initial = state.progress == Progress.Initial
    val observed = inventory.inspect()
    state.catalogue.foreach(digest => check(inventory.catalogue(observed) == digest, Refusal.TargetChanged))
    inventory.requireReserved(observed, r.target, state.head.generation, initial = initial)
    if (initial) store.read { unit =>
      val current = writable(unit, r)
      check(current == state, Refusal.TargetChanged)
      checkInitialControl(unit, r)
    }
    observed
  }

  /** The command's read-only reopen of a Reserved standing it has just observed. It matches the saved control state
    * (reservation, progress, bounds, head, anchor), the deployment and the account key, and inspects the native
    * layout exactly as an import unit would before it writes; it then reads the standing and the collection's
    * incarnation again before it delivers either. It never reserves, prepares a catalogue or repairs anything: a
    * disagreement is a typed refusal, and a Reserved standing without its native evidence is not delivered. */
  def checkedReopen(reservation: Reservation, progress: Progress): IO[(TargetId, TargetStanding.Reserved)] = backend() {
    val state = store.read { unit =>
      val held = writable(unit, reservation)
      check(held.progress == progress, Refusal.TargetChanged)
      checkAnchor(unit, reservation)
      checkDeployment(held)
      held
    }
    val observed = inspectReserved(state)
    val seen = inventory.identity(observed)
    check(seen == reservation.target && seen == identity, Refusal.TargetChanged)
    val expected = TargetStanding.Reserved(reservation, progress).asInstanceOf[TargetStanding.Reserved]
    check(store.read(unit => standingIn(unit, Some(reservation.id))).contains(expected), Refusal.TargetChanged)
    check(inventory.identity(inventory.inspect()) == seen, Refusal.TargetChanged)
    seen -> expected
  }

  /** The command's read-only check of a Verified standing against its own witnesses: the saved verification, the
    * head it produced and the catalogue it was read at. As `complete` does, it admits unowned empty collections. */
  def checkedVerified(v: Verified): IO[TargetId] = backend() {
    val held = store.read { unit =>
      val state = matching(unit, v.reservation)
      check(state.mode == Mode.Verified && state.verified == v, Refusal.TargetChanged)
      boundHead(unit, state)
      checkAnchor(unit, v.reservation)
      checkDeployment(state)
      state
    }
    val observed = inventory.inspect()
    checkCatalogue(held, observed)
    inventory.requireReserved(observed, v.reservation.target, v.verifiedHead.generation, afterRetirement = true)
    check(inventory.identity(observed) == v.reservation.target, Refusal.TargetChanged)
    identity
  }

  /** The command's read-only check of a Complete standing against the decision that was saved with it. A serving
    * write moves today's head and the catalogue; neither is part of that decision, and neither is compared. */
  def checkedComplete(c: Complete): IO[TargetId] = backend() {
    store.read { unit =>
      val state = matching(unit, c.verified.reservation)
      check(state.mode == Mode.Complete && state.completed == c, Refusal.TargetChanged)
      checkAnchor(unit, c.verified.reservation)
      checkDeployment(state)
    }
    identity
  }

  private def ensurePrepared(r: Reservation): Digest = prepared.get().collect { case (`r`, digest) => digest }.getOrElse {
    val seen = store.read { unit =>
      val state = writable(unit, r)
      checkDeployment(state)
      state
    }
    val observed = inspectReserved(seen)
    val catalogue = seen.catalogue.getOrElse {
      check(seen.progress == Progress.Initial, Refusal.TargetChanged)
      inventory.prepareReserved()
      inventory.catalogue(inspectReserved(seen))
    }
    // Re-inspect every attempt until its first copy committed with the catalogue identity.
    if (seen.catalogue.nonEmpty) prepared.set(Some(r -> catalogue))
    catalogue
  }

  private[mongodb] def coverageOrder: Vector[ImportClosure.FamilyOrder] = families.map(_.family)

  def journal(r: Reservation): IO[Progress] = backend()(store.read(unit => matching(unit, r).progress))
  private def previousEntry(unit: ReadUnit, state: State, sequence: Sequence): Option[JournalEntry] =
    if (sequence.value < state.progress.sequence.value) entry(unit, state.reservation, sequence) else None
  def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = backend() {
    store.read(unit => previousEntry(unit, matching(unit, r), sequence))
  }

  private def advance(unit: WriteUnit, held: State, expected: Progress, next: Progress, digest: Digest, step: Step): MeasuredWrite.Record[(Progress, Digest, NativeHead)] = {
    val head = newHead(unit)
    put(unit, held.copy(progress = next, head = head))
    seam.before(step)
    MeasuredWrite.Record(MongoTransferJournal.journal.name, marker(held.reservation, expected, next, digest, head), (next, digest, head))
  }

  private def runUnit(r: Reservation, expected: Progress, step: Step, kind: Option[Kind], maxBytes: Long)(
    replay: JournalEntry => Unit)(run: (WriteUnit, State) => MeasuredWrite.Record[(Progress, Digest, NativeHead)]): IO[JournalEntry] = backend(kind) {
    // A cold handle can recover a committed unit without preparing schema or applying its deployment.
    val prior = if (prepared.get().exists(_._1 == r)) None else store.read { unit =>
      previousEntry(unit, writable(unit, r), expected.sequence)
    }
    prior match {
      case Some(found) =>
        check(found.expected == expected, Refusal.JournalDivergence)
        replay(found)
        found
      case None => executeUnit(r, expected, step, maxBytes)(replay)(run)
    }
  }

  private def executeUnit(r: Reservation, expected: Progress, step: Step, maxBytes: Long)(replay: JournalEntry => Unit)(
    run: (WriteUnit, State) => MeasuredWrite.Record[(Progress, Digest, NativeHead)]): JournalEntry = {
    val catalogue = ensurePrepared(r)
    val result = ponygirls.mongodb.BoundedMeasuredWrite[Either[JournalEntry, (Progress, Digest, NativeHead)]](store, maxBytes) { unit =>
      val held = writable(unit, r)
      previousEntry(unit, held, expected.sequence) match {
        case Some(found) =>
          check(found.expected == expected, Refusal.JournalDivergence)
          replay(found)
          MeasuredWrite.Observed(Left(found))
        case None =>
          check(held.progress.sequence == expected.sequence, Refusal.JournalGap)
          check(held.progress == expected, Refusal.JournalDivergence)
          checkDeployment(held)
          if (step != Step.Copy) checkLinkLimits(held)
          check(held.catalogue.forall(_ == catalogue), Refusal.TargetChanged)
          val record = run(unit, held.copy(catalogue = Some(catalogue)))
          MeasuredWrite.Record(record.collection, record.marker, Right(record.answer))
      }
    }
    result match {
      case MeasuredResult.Observed(Left(found)) => found
      case MeasuredResult.Recorded(Right((next, sum, head)), charge) =>
        prepared.set(Some(r -> catalogue))
        seam.after(step)
        if (step == Step.Validate && next.phase.isInstanceOf[Phase.Link] && MongoTransferControl.position(next.phase.asInstanceOf[Phase.Link].after).promoting) seam.after(Step.Validated)
        JournalEntry(r, expected, next, sum, evidence(head, charge))
      case _ => throw new IllegalStateException("invalid measured import result")
    }
  }

  def commit(copy: ImportUnit): IO[JournalEntry] = IO.defer {
    copy.check(runBounds)
    val kind = copy.expected.phase match {
      case Phase.Copy(k, _) => k
      case _ => throw TransferFailure(Refusal.NotImporting)
    }
    if (copy.page.records.nonEmpty && !supported(kind)) unsupported(kind)
    runUnit(copy.reservation, copy.expected, Step.Copy, Some(kind), runBounds.bytes) { old =>
      check(old.digest == copy.digest && old.next == copy.next, Refusal.JournalDivergence)
    } { (unit, held) =>
      val staging = new MongoTransferStage(held.reservation.binding, owner)
      if (copy.expected == Progress.Initial) firstCopy.foreach(_.initialize(unit))
      copy.page.records.foreach { row =>
        val staged = staging.document(row)
        row match {
          case b: Record.ValueBlock => MongoTransferBlocks.copy(unit, staging.binding, b)
          case _ => ImportClosure.obligations(staging.binding, row).foreach(MongoTransferBlocks.start(unit, _))
        }
        stage.in(unit).insert(staged)
      }
      advance(unit, held, copy.expected, copy.next, copy.digest, Step.Copy)
    }
  }

  private def maint(unit: WriteUnit, held: State, expected: Progress, nextPosition: Option[Bytes], rowProof: Bytes, step: Step): MeasuredWrite.Record[(Progress, Digest, NativeHead)] = {
    val next = Progress.maintained(expected, nextPosition)
    val sum = TheJournal.maintenanceDigest(held.reservation, expected, nextPosition, Digest.hash(rowProof))
    advance(unit, held, expected, next, sum, step)
  }

  def fill(r: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = IO.defer {
    val step = progress.phase match {
      case Phase.Link(p) => if (MongoTransferControl.position(p).promoting) Step.Link else Step.Validate
      case Phase.Fill(_) => Step.Fill
      case _ => throw TransferFailure(Refusal.NotImporting)
    }
    check(bounds == runBounds, Refusal.Deployment)
    runUnit(r, progress, step, None, runBounds.bytes)(_ => ()) { (unit, held) =>
      val staging = new MongoTransferStage(r.binding, owner)
      val view = new staging.View(unit, bounds)
      def fail(): Nothing = throw TransferFailure(Refusal.TargetChanged)
      step match {
        case Step.Validate | Step.Link =>
          val at = MongoTransferControl.position(progress.phase.asInstanceOf[Phase.Link].after)
          at.coverage match {
            case Some(f) =>
              val i = families.indexWhere(_.family == f); check(i >= 0, Refusal.UnrepresentableStaging)
              val more = families(i).coverage(view, at.more)
              val next = if (more.nonEmpty) at.copy(more = more) else families.lift(i + 1)
                .fold(MongoTransferControl.Position(true,"",None))(next => at.copy(coverage = Some(next.family), more = None))
              maint(unit, held, progress, Some(next.bytes), utf8(f.toString), step)
            case None =>
              val document = if (at.more.nonEmpty || at.group) Some(view.byId(at.last).getOrElse(fail())) else view.after(at.last)
              document match {
                case Some(doc) =>
                  val row = staging.restore(doc); val k = key(row); val kind = row.kind
                  def advanceRow(more: Option[Bytes], evidence: Bytes) = {
                    val next = at.copy(last = stageId(k), more = more)
                    maint(unit, held, progress, Some(next.bytes), evidence, step)
                  }
                  if (step == Step.Validate) {
                    val next = MongoTransferClosure.run(unit, staging, view, held, row, doc, at, owner)
                    maint(unit, held, progress, Some(next.bytes), encode(row), step)
                  } else {
                    val (more, proof) = MongoTransferPromotion.run(unit, view, row, at.more, owner, () => seam.after(Step.Products))
                    advanceRow(more, proof)
                  }
                case None if step == Step.Validate =>
                  val previous = validation(unit)
                  held.certificate.keysIterator.find(k => !previous.get(k).contains(held.certificate(k))).foreach { k =>
                    throw TransferFailure(Refusal.ManifestMismatch, Some(k))
                  }
                  check(previous == held.certificate, Refusal.ManifestMismatch)
                  maint(unit, held, progress, Some(MongoTransferControl.Position(false, "", None, Some(families.head.family)).bytes), Vector.empty, step)
                case None => maint(unit, held, progress, None, Vector.empty, step)
              }
          }
        case Step.Fill =>
          check(stage.in(unit).first(Query.all).isEmpty, Refusal.NotReady)
          MongoAccounts.initializeLayout(unit)
          maint(unit, held, progress, None, Vector.empty, step)
        case _ => throw TransferFailure(Refusal.NotImporting)
      }
    }
  }

  def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = backend() {
    val endpoint = identity
    store.read(unit => negative(unit, id).map { (c,d) =>
      check(c.frozen.request.id == id && d.id == id && c.frozen.request.successor == endpoint && d.target == endpoint, Refusal.Disabled)
      NegativeDecision(c,d)
    })
  }
  def disable(cancelling: Cancelling): IO[Disabled] = backend() {
    val f = cancelling.frozen
    check(f.request.successor == identity, Refusal.WrongReservation)
    val result = store.write { unit =>
      negative(unit, f.request.id) match {
        case Some((before, disabled)) => check(before == cancelling, Refusal.WrongReservation); disabled -> false
        case None =>
          val state = current(unit)
          if (state.isEmpty) check(!anchored(unit), Refusal.TargetChanged)
          check(state.forall(s => s.reservation.frozen == f && s.mode != Mode.Complete), Refusal.WrongReservation)
          state.foreach(checkRun)
          val disabled = Disabled(f.request.id, identity, UUID.randomUUID())
          val documents = 2L + state.size
          unit.admit(documents, documents)
          MongoTransferJournal.disable(unit, cancelling, disabled)
          state.foreach(s => put(unit, s.copy(mode = Mode.Disabled, head = newHead(unit))))
          seam.before(Step.Disable)
          disabled -> true
      }
    }
    if (result._2) seam.after(Step.Disable)
    result._1
  }

  private def checkCatalogue(state: State, observed: ponygirls.mongodb.MongoInventory.Database): Unit =
    check(state.catalogue.contains(inventory.catalogue(observed)), Refusal.TargetChanged)

  def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = backend() {
    val (at, state) = store.read { unit =>
      val state = current(unit).getOrElse(throw TransferFailure(if (anchored(unit)) Refusal.TargetChanged else Refusal.NotImporting))
      check(state.reservation.target == identity, Refusal.TargetChanged)
      check(state.mode != Mode.Disabled && state.progress.phase == Phase.Ready, Refusal.NotReady)
      checkDeployment(state)
      ExportWitness.Target(state.reservation, observedHead(unit, state)) -> state
    }
    checkCatalogue(state, inventory.inspect())
    at -> state
  }.flatMap { (at, captured) =>
    def held[A](f: ReadUnit => A): IO[A] = backend() {
      store.read { unit =>
        val state = matching(unit, at.reservation)
        check(state.mode != Mode.Disabled && observedHead(unit, state) == at.head && state.progress.phase == Phase.Ready, Refusal.TargetChanged)
        f(unit)
      }
    }
    def pageOf(kind: Kind, after: Option[Cursor]): IO[Page] =
      byKind.get(kind).traverse_(_.preparePage(at, kind, after, bounds)(held[Boolean])) *> held { unit =>
      after.foreach(_.check(kind, at.snapshot))
      val p = byKind.get(kind).fold(Page(Vector.empty, None))(_.page(unit, at, kind, after, bounds))
      p.check(kind, after, at.snapshot, bounds); p
    }
    def buildDirectory: IO[MongoTransferControl.Directory] = IO.defer {
      val directory = new MongoTransferControl.Directory
      byKind.keys.toVector.sortBy(_.id).traverse_ { k =>
        def loop(after: Option[Cursor]): IO[Unit] = pageOf(k, after).flatMap { page =>
          IO(page.records.foreach(row => ImportClosure.obligations(at.reservation.binding, row).sortBy(_.field.ordinal).foreach(directory.add))) *>
            page.next.traverse_(c => IO.defer(loop(Some(c))))
        }
        loop(None)
      }.as(directory)
    }
    buildDirectory.memoize.flatMap { directory => work(new ExportView {
      def witness: ExportWitness = at
      def requireUnchanged: IO[Unit] = held(_ => ()) *> backend()(checkCatalogue(captured, inventory.inspect()))
      def validateClosure: IO[Unit] = families.traverse_ { family =>
        def loop(after: Option[Bytes]): IO[Unit] = held(family.checkProducts(_, at, after, bounds)).flatMap {
          case Some(c) if !after.contains(c) => IO.defer(loop(Some(c)))
          case None => IO.unit
          case _ => IO.raiseError(TransferFailure(Refusal.InvalidCursor))
        }
        loop(None)
      } *> directory.void
      def page(kind: Kind, after: Option[Cursor]): IO[Page] = if (kind != Kind.ValueBlock) pageOf(kind, after) else directory.flatMap { order =>
        held { unit =>
          after.foreach(_.check(kind, at.snapshot))
          val rows = order.select(after).toVector.map { (o, offset) =>
            val bytes = owner(o.parent.kind).productBlock(unit, at, o, offset)
            requireThat(bytes.size == (o.ref.length - offset).min(BlockBytes), Refusal.InvalidBytes, kind)
            Record.ValueBlock(o.parent, o.field, offset, bytes)
          }
          val p = Page(rows, rows.lastOption.map(b => Cursor(kind, at.snapshot, CursorPosition.Keyset(key(b)))))
          p.check(kind, after, at.snapshot, bounds); p
        }
      }
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = held { unit =>
        byKind.get(Kind.File) match {
          case Some(reader: MongoTransferKindSeam.FileWindows) => reader.fileWindow(unit, at, file, offset, length)
          case _ => throw TransferFailure(Refusal.InvalidBytes, Some(Kind.File))
        }
      }
    }) }
  }

  def verifyAt(r: Reservation, witness: ReadbackWitness): IO[Verified] = backend() {
    check(witness.reservation == r, Refusal.WrongReservation)
    val found = store.read { unit => matching(unit, r) }
    if (found.mode == Mode.Reserved) {
      checkDeployment(found)
      val observed = inventory.inspect()
      checkCatalogue(found, observed)
      inventory.requireReserved(observed, r.target, witness.readHead.generation)
    } else if (found.mode == Mode.Verified) {
      // A lost Verified reply is read-only recovery, but cannot bless a catalogue lost before its recovery.
      checkCatalogue(found, inventory.inspect())
    }
    val (answer, wrote) = store.write { unit =>
      val held = matching(unit, r)
      check(held.mode != Mode.Disabled, Refusal.Disabled)
      if (held.mode == Mode.Verified) {
        check(held.verified.readHead == witness.readHead, Refusal.TargetChanged)
        held.verified -> false
      } else {
        check(held.mode == Mode.Reserved && held.progress.phase == Phase.Ready, Refusal.NotReady)
        checkDeployment(held)
        val observed = observedHead(unit, held)
        check(observed == witness.readHead, Refusal.TargetChanged)
        val result = held.copy(mode = Mode.Verified, inspected = Some(observed), verifiedAt = Some(newHead(unit)))
        val next = result.copy(head = result.verified.verifiedHead)
        unit.admit(2, 2)
        put(unit, next)
        seam.before(Step.Verify)
        next.verified -> true
      }
    }
    if (wrote) seam.after(Step.Verify)
    answer
  }

  def complete(v: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = backend() {
    check(retirement.verified == v && retirement.reservation == v.reservation, Refusal.WrongRetirement)
    // The exact hand-off of this retirement, in full: deriving it proves no commit, the decision below does.
    check(v.reservation.placement match {
      case Placement.Store => root.isEmpty
      case Placement.Files(binding) => root.contains(RootAuthority.handoff(binding, retirement))
    }, Refusal.RootAuthority)
    val found = store.read(unit => matching(unit, v.reservation))
    if (found.mode == Mode.Verified && found.verified == v) {
      checkDeployment(found, files = true)
      val observed = inventory.inspect()
      checkCatalogue(found, observed)
      inventory.requireReserved(observed, v.reservation.target, v.verifiedHead.generation, afterRetirement = true)
    }
    val (answer, wrote) = store.write { unit =>
      val held = matching(unit, v.reservation)
      check(held.mode != Mode.Disabled, Refusal.Disabled)
      if (held.mode == Mode.Complete) {
        // The stored decision, with its own head, is the answer: no other decision, no live data, not today's head.
        val saved = held.completed
        check(saved.verified == v && saved.retirement == retirement && saved.handoff == root, Refusal.WrongRetirement)
        saved -> false
      } else {
        check(held.mode == Mode.Verified && held.verified == v && held.head == v.verifiedHead, Refusal.WrongRetirement)
        checkDeployment(held, files = true)
        boundHead(unit, held)
        val next = held.copy(mode = Mode.Complete, head = newHead(unit), transition = Some(retirement.transition), handoff = root.map(_.transition))
        unit.admit(3, 3)
        Layout.write(unit)
        put(unit, next)
        seam.before(Step.Complete)
        next.completed -> true
      }
    }
    if (wrote) seam.after(Step.Complete)
    answer
  }
}

private[mongodb] object MongoTransfer {
  final case class Deployment(sourceLayouts: Set[Int], declaration: Digest, accounts: Digest, adoption: Digest, policy: Digest,
    users: List[DeclaredUser], accountKeyId: Option[String], indexingDefault: Boolean, profiles: IndexProfileCatalog)
  enum Step { case Standing, AdmissionInventory, Reserve, Copy, Validate, Validated, Products, Link, Fill, Disable, Verify, Complete }
  trait Seam {
    def before(step: Step): Unit = ()
    def after(step: Step): Unit = ()
  }
  object Seam { val none: Seam = new Seam {} }
  private val DuplicateKey = 11000

  private val installed: Vector[Bounds => MongoTransferKindSeam] = Vector(
    bounds => new MongoTransferRegistryImport(bounds),
    bounds => new MongoTransferArchiveImport(bounds),
    bounds => new MongoTransferWorkImport(bounds),
    bounds => new MongoTransferPublicationImport(bounds),
    bounds => new MongoTransferSearchAdmission(bounds),
  )
  private[mongodb] lazy val installedKinds: Set[Kind] = installed.flatMap(_(Bounds.Production).kinds).toSet - Kind.FileExtent

  def open(endpoint: MongoEndpoint, limits: MongoLimits, config: Deployment, bounds: Bounds, seam: Seam = Seam.none): Resource[IO, MongoTransfer] =
    open(endpoint, limits, config, bounds, seam, installed.map(_(bounds)).map {
      case search: MongoTransferSearchAdmission => search.configured(config)
      case other => other
    })

  /** The bytes a joined origin may name in the directory (the sum of its objects' lengths, one more for each) and the
    * objects one page of the readback may hash. Stated after one origin was measured at exactly this size. */
  private[mongodb] val FilesPhysicalBytes: Long = 256L * BlockBytes

  /** STUB of the red commit: the Files entrance does not exist yet, and a Files archive is refused like today. */
  def openFiles(endpoint: MongoEndpoint, limits: MongoLimits, config: Deployment, bounds: Bounds, seam: Seam,
    files: chronicle.TransferCommandBindings.FilesPlacement): Resource[IO, MongoTransfer] = open(endpoint, limits, config, bounds, seam)

  def open(endpoint: MongoEndpoint, limits: MongoLimits, config: Deployment, bounds: Bounds, families: Vector[MongoTransferKindSeam]): Resource[IO, MongoTransfer] =
    open(endpoint, limits, config, bounds, Seam.none, families)

  def open(endpoint: MongoEndpoint, limits: MongoLimits, config: Deployment, bounds: Bounds, seam: Seam, families: Vector[MongoTransferKindSeam]): Resource[IO, MongoTransfer] =
    MongoStore.resource(endpoint, limits, "chronicle-transfer").evalMap { store => IO.blocking {
      // A genesis is the only initialization prior to admission; no account, adoption, layout or product row.
      val inventory = new MongoTransferInventory(store, endpoint)
      val observed = inventory.inspect()
      if (observed.objects.isEmpty) store.direct.prepare()
      new MongoTransfer(store, endpoint, config, bounds, seam, families)
    } }
}

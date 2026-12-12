package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.DeclaredUser
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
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
private[mongodb] final class MongoTransfer(store: MongoStore, endpoint: MongoEndpoint, config: MongoTransfer.Deployment, seam: MongoTransfer.Seam)
    extends StoreImport {
  import MongoTransfer.*
  import MongoTransferJournal.*
  import MongoTransferAuthority.{requireThat, stage, supported, unsupported}

  private val inventory = new MongoTransferInventory(store, endpoint)
  private val authority = new MongoTransferAuthority(config.users.map(u => u.id -> u).toMap, config.accountKeyId)
  // Admission itself is not a durable write. A crash before reserve can redo preflight; after it, the certificate
  // and binding are durable and do not depend on the process that took preflight.
  private val pending = new AtomicReference[Option[(Admission, Map[Kind, Certificate])]](None)
  private val prepared = new AtomicReference[Option[Reservation]](None)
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
    val state = current(unit).getOrElse(throw TransferFailure(Refusal.WrongReservation))
    check(state.reservation == r, Refusal.WrongReservation)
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
  def standing(freeze: Option[FreezeId]): IO[TargetStanding] = backend() {
    store.read { unit =>
      freeze.flatMap(negative(unit, _)).map(n => TargetStanding.Disabled(n._2)).orElse(current(unit).map { state =>
        check(state.reservation.target == identity, Refusal.TargetChanged)
        viewOf(unit, state)
      })
    }.getOrElse {
      try {
        val empty = inventory.empty(inventory.inspect())
        empty.requireEmpty()
        TargetStanding.Empty(empty)
      } catch { case TransferFailure(Refusal.TargetOccupied, _, _) => TargetStanding.Occupied }
    }
  }

  private def checkDeployment(header: Header): Unit = {
    check(config.sourceLayouts(header.sourceLayout), Refusal.SourceLayout)
    check(header.placement == Placement.Store, Refusal.Placement)
    check(header.accountKeyIdentity == config.accounts, Refusal.AccountKey)
    check(header.deployment == config.declaration && header.adoption == config.adoption && header.policy == config.policy, Refusal.Deployment)
  }
  def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = for {
    admission <- backend() {
      r.matches(manifest)
      checkDeployment(manifest.header)
      check(source.witness == ExportWitness.Source(r.frozen) && r.target == identity, Refusal.WrongReservation)
      manifest.kinds.foreach(s => if (s.count != 0 && !supported(s.kind)) unsupported(s.kind))
      requireThat(manifest.kinds.find(_.kind == Kind.Epochs).exists(_.count == 1), Refusal.MissingLink, Kind.Epochs)
      check(store.read(unit => negative(unit, r.id).isEmpty), Refusal.Disabled)
      val visible = inventory.empty(inventory.inspect())
      visible.requireEmpty()
      Admission(r, visible)
    }
    recorded <- IO {
      val certificates = scala.collection.mutable.Map.empty[Kind, Certificate]
      val checking = new ExportView {
        def witness: ExportWitness = source.witness
        def requireUnchanged: IO[Unit] = source.requireUnchanged
        def validateClosure: IO[Unit] = source.validateClosure
        def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = source.fileWindow(file, offset, length)
        def page(kind: Kind, after: Option[Cursor]): IO[Page] = source.page(kind, after).flatTap { page => IO {
          page.records.foreach { row =>
            // Apply the very same codec and native singleton checks that copy will apply again.
            authority.preflight(row, store.limits)
            certificates.update(kind, certificates.getOrElse(kind, EmptyCertificate).add(row))
          }
        } }
      }
      checking -> certificates
    }
    observed <- ExportView.scan(recorded._1, Bounds.Production)
    _ <- IO { manifest.requireSame(observed); pending.set(Some(admission -> recorded._2.toMap)) }
  } yield admission

  def reserve(admission: Admission): IO[TargetStanding] = backend() {
    val r = admission.reservation
    check(r.target == identity, Refusal.WrongReservation)
    val found = store.read { unit =>
      check(negative(unit, r.id).isEmpty, Refusal.Disabled)
      current(unit).map { state => check(state.reservation == r, Refusal.WrongReservation); state }
    }
    val state = found.getOrElse {
      val observed = inventory.empty(inventory.inspect())
      observed.requireEmpty()
      admission.inventory.requireEmpty()
      check(observed.head == admission.inventory.head, Refusal.TargetChanged)
      store.write { unit =>
        check(negative(unit, r.id).isEmpty, Refusal.Disabled)
        current(unit) match {
          case Some(state) => check(state.reservation == r, Refusal.WrongReservation); state
          case None =>
            check(unit.head == observed.head.generation, Refusal.TargetChanged)
            val certificate = pending.get().collect { case (`admission`, c) => c }.getOrElse(throw TransferFailure(Refusal.NotReady))
            val state = State(r, Progress.Initial, newHead(unit), Mode.Reserved, certificate)
            unit.admit(2, 2)
            put(unit, state)
            seam.before(Step.Reserve)
            state
        }
      }
    }
    if (found.isEmpty) seam.after(Step.Reserve)
    if (state.mode == Mode.Reserved) {
      inventory.requireReserved(inventory.inspect(), r.target, state.head.generation)
      ensurePrepared(r)
    }
    store.read(unit => viewOf(unit, matching(unit, r)))
  }

  private def ensurePrepared(r: Reservation): Unit = if (!prepared.get().contains(r)) {
    val seen = store.read(unit => writable(unit, r))
    inventory.requireReserved(inventory.inspect(), r.target, seen.head.generation)
    inventory.prepareReserved()
    prepared.set(Some(r))
  }

  def journal(r: Reservation): IO[Progress] = backend()(store.read(unit => matching(unit, r).progress))
  def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = backend() {
    store.read { unit => matching(unit, r); entry(unit, r, sequence) }
  }

  private def advance(unit: WriteUnit, held: State, expected: Progress, next: Progress, digest: Digest, step: Step): MeasuredWrite.Record[(Progress, Digest, NativeHead)] = {
    val head = newHead(unit)
    put(unit, held.copy(progress = next, head = head))
    seam.before(step)
    MeasuredWrite.Record(MongoTransferJournal.journal.name, marker(held.reservation, expected, next, digest, head), (next, digest, head))
  }

  private def runUnit(r: Reservation, expected: Progress, step: Step, kind: Option[Kind])(
    replay: JournalEntry => Unit)(run: (WriteUnit, State) => MeasuredWrite.Record[(Progress, Digest, NativeHead)]): IO[JournalEntry] = backend(kind) {
    ensurePrepared(r)
    val result = store.writeMeasured[Either[JournalEntry, (Progress, Digest, NativeHead)]] { unit =>
      val held = writable(unit, r)
      entry(unit, r, expected.sequence) match {
        case Some(found) =>
          check(found.expected == expected, Refusal.JournalDivergence)
          replay(found)
          MeasuredWrite.Observed(Left(found))
        case None =>
          check(held.progress.sequence == expected.sequence, Refusal.JournalGap)
          check(held.progress == expected, Refusal.JournalDivergence)
          val record = run(unit, held)
          MeasuredWrite.Record(record.collection, record.marker, Right(record.answer))
      }
    }
    result match {
      case MeasuredResult.Observed(Left(found)) => found
      case MeasuredResult.Recorded(Right((next, sum, head)), charge) =>
        seam.after(step)
        JournalEntry(r, expected, next, sum, evidence(head, charge))
      case _ => throw new IllegalStateException("invalid measured import result")
    }
  }

  def commit(copy: ImportUnit): IO[JournalEntry] = IO.defer {
    copy.check(Bounds.Production)
    val kind = copy.expected.phase match {
      case Phase.Copy(k, _) => k
      case _ => throw TransferFailure(Refusal.NotImporting)
    }
    if (copy.page.records.nonEmpty && !supported(kind)) unsupported(kind)
    runUnit(copy.reservation, copy.expected, Step.Copy, Some(kind)) { old =>
      check(old.digest == copy.digest && old.next == copy.next, Refusal.JournalDivergence)
    } { (unit, held) =>
      var bytes = 0L
      copy.page.records.foreach { row =>
        val staged = authority.stageRow(row)
        bytes = Math.addExact(bytes, MongoTransferAuthority.size(staged))
        requireThat(bytes <= Bounds.Production.bytes, Refusal.Limit, kind)
        stage.in(unit).insert(staged)
      }
      advance(unit, held, copy.expected, copy.next, copy.digest, Step.Copy)
    }
  }

  private def select(unit: ReadUnit, after: String, bounds: Bounds): Option[BsonDocument] = {
    val rows = stage.in(unit)
    val next = rows.aggregate(Vector(Doc("$match" -> Doc("_id" -> Doc("$gt" -> Doc.text(after)))),
      Doc("$sort" -> Doc("_id" -> Doc.int(1))), Doc("$limit" -> Doc.int(1)),
      Doc("$project" -> Doc("kind" -> Doc.int(1), "bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None).headOption
    next.map { id =>
      val got = Stored(stage.name, id)
      val kind = Kind.values.find(_.id == got.int("kind")).getOrElse(throw TransferFailure(Refusal.InvalidRecord))
      requireThat(got.int("bytes") <= bounds.bytes, Refusal.Limit, kind)
      rows.get(got.id).getOrElse(throw TransferFailure(Refusal.TargetChanged))
    }
  }
  private def position(prefix: String, key: String): Option[Bytes] = Some(utf8(prefix + key))
  private def maint(unit: WriteUnit, held: State, expected: Progress, nextPosition: Option[Bytes], rowProof: Bytes, step: Step): MeasuredWrite.Record[(Progress, Digest, NativeHead)] = {
    val next = Progress.maintained(expected, nextPosition)
    val sum = TheJournal.maintenanceDigest(held.reservation, expected, nextPosition, Digest.hash(rowProof))
    advance(unit, held, expected, next, sum, step)
  }

  def fill(r: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = IO.defer {
    val step = progress.phase match {
      case Phase.Link(p) if p.exists(b => new String(b.toArray, UTF_8).startsWith(Promoting)) => Step.Link
      case Phase.Link(_) => Step.Validate
      case Phase.Fill(_) => Step.Fill
      case _ => throw TransferFailure(Refusal.NotImporting)
    }
    runUnit(r, progress, step, None)(_ => ()) { (unit, held) =>
      val continuation = progress.phase match {
        case Phase.Link(pos) => pos.map(b => new String(b.toArray, UTF_8))
        case _ => None
      }
      step match {
        case Step.Validate =>
          val after = continuation.map { text => check(text.startsWith(Validating), Refusal.InvalidCursor); text.stripPrefix(Validating) }.getOrElse("")
          val previous = validation(unit)
          select(unit, after, bounds) match {
            case Some(document) =>
              val record = authority.staged(document)
              authority.validate(unit, record)
              val counted = previous.getOrElse(record.kind, EmptyCertificate).add(record)
              requireThat(held.certificate.get(record.kind).exists(_.count >= counted.count), Refusal.ManifestMismatch, record.kind)
              validation(unit, previous.updated(record.kind, counted))
              maint(unit, held, progress, position(Validating, Stored(stage.name, document).id), encode(record), step)
            case None =>
              held.certificate.keysIterator.find(k => !previous.get(k).contains(held.certificate(k))).foreach { k =>
                throw TransferFailure(Refusal.ManifestMismatch, Some(k))
              }
              check(previous == held.certificate, Refusal.ManifestMismatch)
              maint(unit, held, progress, position(Promoting, ""), Vector.empty, step)
          }
        case Step.Link => select(unit, continuation.get.stripPrefix(Promoting), bounds) match {
          case None => maint(unit, held, progress, None, Vector.empty, step)
          case Some(document) =>
            val record = authority.staged(document)
            authority.link(unit, record)
            val key = Stored(stage.name, document).id
            check(stage.in(unit).delete(key), Refusal.TargetChanged)
            maint(unit, held, progress, position(Promoting, key), encode(record), step)
        }
        case Step.Fill =>
          check(stage.in(unit).first(Query.all).isEmpty, Refusal.NotReady)
          // This authority slice can have no admission edges; the later search unit owns creation and read-back.
          MongoAccounts.initializeLayout(unit)
          maint(unit, held, progress, None, Vector.empty, step)
        case _ => throw TransferFailure(Refusal.NotImporting)
      }
    }
  }

  def disable(cancelling: Cancelling): IO[Disabled] = backend() {
    val f = cancelling.frozen
    check(f.request.successor == identity, Refusal.WrongReservation)
    val result = store.write { unit =>
      negative(unit, f.request.id) match {
        case Some((before, disabled)) => check(before == cancelling, Refusal.WrongReservation); disabled -> false
        case None =>
          val state = current(unit)
          check(state.forall(s => s.reservation.frozen == f && s.mode != Mode.Complete), Refusal.WrongReservation)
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

  def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = backend[ExportWitness.Target]() {
    store.read { unit =>
      val state = current(unit).getOrElse(throw TransferFailure(Refusal.NotImporting))
      check(state.reservation.target == identity, Refusal.TargetChanged)
      check(state.mode != Mode.Disabled && state.progress.phase == Phase.Ready, Refusal.NotReady)
      ExportWitness.Target(state.reservation, observedHead(unit, state))
    }
  }.flatMap { at =>
    def held[A](f: ReadUnit => A): IO[A] = backend() {
      store.read { unit =>
        val state = matching(unit, at.reservation)
        check(state.mode != Mode.Disabled && observedHead(unit, state) == at.head && state.progress.phase == Phase.Ready, Refusal.TargetChanged)
        f(unit)
      }
    }
    work(new ExportView {
      def witness: ExportWitness = at
      def requireUnchanged: IO[Unit] = held(_ => ())
      def validateClosure: IO[Unit] = {
        def receipts(after: Option[String]): IO[Unit] = held(authority.validateMutationIds(_, after))
          .flatMap(_.fold(IO.unit)(id => IO.defer(receipts(Some(id)))))
        Kind.values.toVector.filter(k => supported(k) && k != Kind.Mutation).traverse_ { kind =>
          def loop(after: Option[Cursor]): IO[Unit] = held { unit =>
            val result = authority.productPage(unit, identity, at.snapshot, kind, after, bounds)
            result.records.foreach(authority.validateProduct(unit, _))
            result.next
          }.flatMap(_.fold(IO.unit)(c => IO.defer(loop(Some(c)))))
          loop(None)
        } *> receipts(None)
      }
      def page(kind: Kind, after: Option[Cursor]): IO[Page] = held(authority.productPage(_, identity, at.snapshot, kind, after, bounds))
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes, Some(Kind.File)))
    })
  }

  def verifyAt(r: Reservation, witness: ReadbackWitness): IO[Verified] = backend() {
    check(witness.reservation == r, Refusal.WrongReservation)
    val found = store.read { unit => matching(unit, r) }
    if (found.mode == Mode.Reserved) inventory.requireReserved(inventory.inspect(), r.target, witness.readHead.generation)
    val (answer, wrote) = store.write { unit =>
      val held = matching(unit, r)
      check(held.mode != Mode.Disabled, Refusal.Disabled)
      if (held.mode == Mode.Verified) {
        check(held.verified.readHead == witness.readHead, Refusal.TargetChanged)
        held.verified -> false
      } else {
        check(held.mode == Mode.Reserved && held.progress.phase == Phase.Ready, Refusal.NotReady)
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
    check(root.isEmpty, Refusal.RootAuthority)
    check(retirement.verified == v && retirement.reservation == v.reservation, Refusal.WrongRetirement)
    val found = store.read(unit => matching(unit, v.reservation))
    if (found.mode == Mode.Verified && found.verified == v)
      inventory.requireReserved(inventory.inspect(), v.reservation.target, v.verifiedHead.generation)
    val (answer, wrote) = store.write { unit =>
      val held = matching(unit, v.reservation)
      check(held.mode != Mode.Disabled, Refusal.Disabled)
      if (held.mode == Mode.Complete) {
        check(held.completed.retirement == retirement, Refusal.WrongRetirement)
        held.completed -> false
      } else {
        check(held.mode == Mode.Verified && held.verified == v && held.head == v.verifiedHead, Refusal.WrongRetirement)
        boundHead(unit, held)
        val next = held.copy(mode = Mode.Complete, head = newHead(unit), transition = Some(retirement.transition))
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
    users: List[DeclaredUser], accountKeyId: Option[String])
  enum Step { case Reserve, Copy, Validate, Link, Fill, Disable, Verify, Complete }
  trait Seam {
    def before(step: Step): Unit = ()
    def after(step: Step): Unit = ()
  }
  object Seam { val none: Seam = new Seam {} }
  private val DuplicateKey = 11000
  private val Validating = "validate/"
  private val Promoting = "promote/"

  def open(endpoint: MongoEndpoint, limits: MongoLimits, config: Deployment, seam: Seam = Seam.none): Resource[IO, MongoTransfer] =
    MongoStore.resource(endpoint, limits, "chronicle-transfer").evalMap { store => IO.blocking {
      // A genesis is the only initialization prior to admission; no account, adoption, layout or product row.
      val inventory = new MongoTransferInventory(store, endpoint)
      val observed = inventory.inspect()
      if (observed.objects.isEmpty) store.direct.prepare()
      new MongoTransfer(store, endpoint, config, seam)
    } }
}

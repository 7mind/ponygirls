package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.PostgresLifecycle
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.AccountRecord
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, Columns, EngineConfig, HttpWire, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable,
  RuntimeInventory as Physical, Stage as NativeStage, StageTooOld, StagedRow, StagedValue, WriteView}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** Dark import-only handle. Callers must give the engine and the physical reader the same endpoint. This handle
  * never goes through ordinary start, account reconciliation, indexing or file placement. */
private[clickhouse] final class ClickHouseTransfer(engine: ClickHouseEngine, native: Physical, config: EngineConfig,
  declaration: chronicle.ArchiveDeclaration, placement: Placement, accountKey: Digest, adoption: Digest, policy: Digest) extends StoreImport {
  import ClickHouseTransfer.{CertifiedAdmission, CompleteRows, Continue, PhysicalCatalog, Transition, stageDigest}
  import ClickHouseTransferRows.{given, *}
  import ClickHouseTransferAuthority.{Item, claim, item, requireSupported, supported, given}

  private val deployment = ClickHouseTransferAuthority.deployment(declaration)
  private val ordinaryTables = ChronicleTables.all(deployment.dimensions)
  private val tables = ordinaryTables :+ AuthorityTable
  private val byName = tables.map(table => table.name -> table).toMap
  private val issued = new AtomicReference[Option[CertifiedAdmission]](None)
  require(config.endpoint.database == native.database, "import engine and physical inventory name different databases")

  private def read[A](work: ReadView => A): IO[A] = boundary(engine.read(work), None)
  private def write[A](work: WriteView => A, kind: Option[LogicalKind]): IO[A] = boundary(engine.write(work), kind)
  private def boundary[A](operation: IO[A], kind: Option[LogicalKind]): IO[A] = operation.adaptError {
    case e: StorageFailure if e.failureClass == StorageFailureClass.UnitTooLarge || e.failureClass == StorageFailureClass.UnitTooLong =>
      TransferFailure(Refusal.Limit, kind)
    case e: StorageFailure if e.failureClass == StorageFailureClass.ConflictWithWriter => TransferFailure(Refusal.TargetChanged, kind)
    case _: StorageFailure | _: StageTooOld => TransferFailure(Refusal.Interrupted, kind)
    case _: AnswerTooLarge => TransferFailure(Refusal.Limit, kind)
    case _: CollectionNotPermitted => TransferFailure(Refusal.TargetOccupied, kind)
    case e: ClickHouseFailure if e.kind == ClickHouseFailure.Kind.Layout => TransferFailure(Refusal.TargetOccupied, kind)
    case _: ClickHouseFailure => TransferFailure(Refusal.Interrupted, kind)
  }
  private def physical[A](work: => A): IO[A] = boundary(IO.blocking(work), None)
  private def target(id: UUID): TargetId = TargetId(id, native.database, Backend.ClickHouse)
  private def physicalTarget: IO[TargetId] = physical(target(native.identity()))
  private def genesis(id: TargetId): NativeHead = NativeHead(id, 0L, utf8(id.instance.toString))
  private def exact(id: TargetId, event: Physical.Commit): NativeHead = NativeHead(id, event.sequence, utf8(event.id))
  private def at(id: TargetId, view: ReadView): NativeHead = {
    val observed = native.current().fold(genesis(id))(exact(id, _))
    check(view.head == observed.generation, Refusal.TargetChanged)
    observed
  }
  private def witness(r: Reservation, row: Row, head: Long): NativeHead = exact(r.target, native.event(row.kind, row.key, head))
  private def catalog: IO[PhysicalCatalog] = physical(native.catalog(tables)).map(c => PhysicalCatalog(target(c.identity), c.names, c.unexpected))
  private def pins(r: Reservation, id: TargetId): Unit = check(r.target == id, Refusal.WrongReservation)
  private def readyTables(c: PhysicalCatalog): Boolean = c.names.contains("control") && c.names.contains("incarnation")

  private def pristine(c: PhysicalCatalog): IO[RuntimeInventory] = physical {
    native.requireUnfilteredControl()
    check(!c.unexpected && !c.names.contains(AuthorityTable.name) && target(native.identity()) == c.target, Refusal.TargetOccupied)
    if (c.names.contains("control")) check(!native.occupied("control"), Refusal.TargetOccupied)
    if (c.names.contains("incarnation")) check(!native.invalidRegistrations(), Refusal.TargetOccupied)
    val stages = c.names.filter(byName.contains)
    check(stages.forall(name => !native.occupied(name)), Refusal.TargetOccupied)
    val empty = genesis(c.target)
    // Missing runtime tables have an implicit zero head. Prepare creates them only after the final empty inspection.
    val allowed = c.names.filterNot(_ == "control").map(RuntimeObject.AllowedSchema(_, 0L))
    RuntimeInventory(empty, empty, RuntimeObject.RequiredHead("control", 0L) +: allowed)
  }

  private def readStanding(view: ReadView, id: TargetId, freeze: Option[FreezeId]): Option[TargetStanding] = {
    val stateRow = view.get(State, Archive)
    val saved = stateRow.map(reservation)
    saved.foreach(pins(_, id))
    freeze.flatMap(negative(view, _)).orElse(saved.flatMap(r => negative(view, r.id))) match {
      case Some(d) =>
        check(d.receipt.target == id, Refusal.WrongReservation)
        Some(TargetStanding.Disabled(d.receipt))
      case None => saved.map { r =>
        val verified = verifiedAt(view, r)
        view.get(CompleteEvent, Archive) match {
          case Some(event) =>
            val done = unpack[CompleteAt](event.body)
            val proof = verified.getOrElse(refuse(Refusal.JournalDivergence))
            check(stateRow.exists(_.columns.s1 == Serving), Refusal.JournalDivergence)
            val retirement = Retirement(r, proof, done.retirement)
            val handoff = r.placement match {
              case Placement.Store => check(done.handoff.isEmpty, Refusal.JournalDivergence); None
              case Placement.Files(binding) => Some(RootHandoff(binding, retirement, done.handoff.getOrElse(refuse(Refusal.JournalDivergence))))
            }
            TargetStanding.Complete(Complete(proof, retirement, witness(r, event, view.head), handoff))
          case None => verified.fold[TargetStanding](TargetStanding.Reserved(r, progress(view)))(TargetStanding.Verified.apply)
        }
      }
    }
  }
  private def verifiedAt(view: ReadView, r: Reservation): Option[Verified] = view.get(VerifiedEvent, Archive).map { row =>
    Verified(r, readbackHead(row), witness(r, row, view.head))
  }

  def standing(freeze: Option[FreezeId]): IO[TargetStanding] = (for {
    id <- physicalTarget
    laid <- boundary(engine.laidOut, None)
    saved <- if (laid.control && laid.incarnation) read(readStanding(_, id, freeze)) else IO.pure(None)
    result <- saved.fold(catalog.flatMap(pristine).map[TargetStanding](TargetStanding.Empty.apply))(IO.pure)
  } yield result).recover { case e: TransferFailure if e.code == Refusal.TargetOccupied => TargetStanding.Occupied }

  private def bindings(r: Reservation): Unit = {
    val h = r.frozen.header
    // The layout a frozen source carries is the last migration a completed start leaves, which the fence reads
    // from the same place; the fence's own marker was that migration only until a later one was added.
    check(h.sourceLayout == PostgresLifecycle.searchFillSchema._2, Refusal.SourceLayout)
    check(r.placement == placement, Refusal.Placement)
    check(h.accountKeyIdentity == accountKey, Refusal.AccountKey)
    check(h.deployment == deployment.identity && h.adoption == adoption && h.policy == policy, Refusal.Deployment)
  }
  def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = for {
    _ <- IO {
      r.matches(manifest); bindings(r)
      check(source.witness == ExportWitness.Source(r.frozen), Refusal.WrongReservation)
      manifest.kinds.filter(_.count != 0L).foreach(s => requireSupported(s.kind))
      check(manifest.kinds(LogicalKind.Epochs.ordinal).count == 1L, Refusal.MissingLink, Some(LogicalKind.Epochs))
      check(manifest.kinds(LogicalKind.Enrollment.ordinal).count <= ClickHouseTransfer.EnrollmentRows, Refusal.Limit, Some(LogicalKind.Enrollment))
    }
    c <- catalog
    _ <- IO(pins(r, c.target))
    empty <- pristine(c)
    // The verified frozen stream certifies a digest-only seal, without checkpointing a raw SHA-256 tail.
    certified <- IO.defer {
      var evidence = StagedSeal.empty
      ExportView.scan(new ExportView {
        def witness: ExportWitness = source.witness
        def validateClosure: IO[Unit] = source.validateClosure
        def requireUnchanged: IO[Unit] = source.requireUnchanged
        def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = source.fileWindow(file, offset, length)
        private var enrollmentBytes = 0L
        def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = source.page(kind, after).map { p =>
          p.records.foreach { record =>
            val projected = item(record, deployment.directory, config.units, config.maxAnswerBytes)
            check(stageFits(pack(projected)), Refusal.Limit, Some(kind))
            if (kind == LogicalKind.Enrollment) {
              enrollmentBytes += projected.rows.iterator.map(row => Measure.of(enrollmentClaim(row))).sum
              check(enrollmentBytes <= ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes, Refusal.Limit, Some(kind))
            }
            evidence = evidence.add(record)
          }
          p
        }
      }, Bounds.Production).map { verified =>
        manifest.requireSame(verified)
        CertifiedAdmission(Admission(r, empty), evidence)
      }
    }
    _ <- IO(issued.set(Some(certified)))
  } yield certified.admission

  def reserve(admission: Admission): IO[TargetStanding] = {
    val r = admission.reservation
    def approved: IO[TargetStanding] = approve(r) *> read { view =>
      readStanding(view, r.target, Some(r.id)).getOrElse(refuse(Refusal.JournalDivergence))
    }
    standing(Some(r.id)).flatMap {
      case TargetStanding.Disabled(_) => IO.raiseError(TransferFailure(Refusal.Disabled))
      case found @ TargetStanding.Verified(saved) => IO { check(saved.reservation == r, Refusal.WrongReservation); bindings(r); found }
      case found @ TargetStanding.Complete(saved) => IO { check(saved.verified.reservation == r, Refusal.WrongReservation); bindings(r); found }
      case TargetStanding.Reserved(saved, _) => IO(check(saved == r, Refusal.WrongReservation)) *> approved
      case TargetStanding.Empty(_) => for {
        certified <- IO {
          bindings(r); admission.inventory.requireEmpty()
          issued.get().filter(_.admission == admission).getOrElse(refuse(Refusal.WrongReservation))
        }
        c <- catalog
        _ <- IO(pins(r, c.target))
        before <- pristine(c)
        _ <- IO(check(before.head == admission.inventory.head, Refusal.TargetChanged))
        _ <- boundary(engine.createTables(ordinaryTables), None)
        _ <- physical(native.requireUnfilteredControl())
        _ <- write({ view =>
          check(negative(view, r.id).isEmpty, Refusal.Disabled)
          check(view.head == before.head.generation && view.get(State, Archive).isEmpty, Refusal.TargetOccupied)
          view.put(state(r, serving = false)); setProgress(view, Progress.Initial)
          view.put(data(State, SourceSeal, certified.evidence, Columns.empty.copy(s1 = r.binding.hex)))
        }, None)
        _ <- IO { issued.updateAndGet(_.filterNot(_ == certified)); () }
        result <- approved
      } yield result
      case _ => IO.raiseError(TransferFailure(Refusal.TargetOccupied))
    }
  }

  private def matching(view: ReadView, r: Reservation): Unit = {
    check(negative(view, r.id).isEmpty, Refusal.Disabled)
    check(view.get(State, Archive).exists(row => reservation(row) == r), Refusal.WrongReservation)
    bindings(r)
  }
  private def importing(view: ReadView, r: Reservation): Unit = {
    matching(view, r)
    check(view.get(VerifiedEvent, Archive).isEmpty, Refusal.NotImporting)
  }
  private def accepted(view: ReadView, r: Reservation): Boolean = view.get(State, Approved).exists(_.body == r.binding.hex)

  private def approve(r: Reservation): IO[Unit] = read { view =>
    importing(view, r)
    if (accepted(view, r)) None else Some(at(r.target, view))
  }.flatMap {
    case None => IO.unit
    case Some(before) => boundary(engine.createTables(List(AuthorityTable)), None) *> inspectReserved(r, before) *> write({ view =>
      importing(view, r)
      if (!accepted(view, r)) {
        check(at(r.target, view) == before && progress(view) == Progress.Initial, Refusal.TargetChanged)
        view.put(Row(State, Approved, r.binding.hex, Columns.empty))
      }
    }, None)
  }

  private def inspectReserved(r: Reservation, head: NativeHead): IO[Unit] = for {
    _ <- read { view => importing(view, r); check(at(r.target, view) == head, Refusal.TargetChanged) }
    c <- catalog
    _ <- IO {
      check(c.target == r.target, Refusal.TargetChanged)
      check(!c.unexpected && readyTables(c) && tables.forall(table => c.names.contains(table.name)), Refusal.TargetOccupied)
    }
    _ <- physical {
      native.requireUnfilteredControl()
      check(!native.invalidRegistrations() && !native.foreignControl(Set(State, Intent, Journal, Negative), head.generation), Refusal.TargetOccupied)
    }
    _ <- c.names.filter(byName.contains).traverse_ { name =>
      val table = byName(name)
      def page(after: Option[Physical.Coordinates]): IO[Unit] = physical(native.stages(table, after, Physical.MaxStagePage)).flatMap { rows =>
        read { view =>
          importing(view, r); check(view.head == head.generation, Refusal.TargetChanged)
          val coordinates = rows.map(x => At(name, x.namespace, x.source, x.stage))
          val intents = view.getAll(coordinates.map(a => Intent -> a.key), Vector.empty).rows
          check(coordinates.zip(intents).forall((a, event) => event.exists(row => row.columns.s1 == r.binding.hex && unpack[At](row.body) == a)), Refusal.TargetOccupied)
        } *> (if (rows.size == Physical.MaxStagePage) IO.defer(page(rows.lastOption)) else IO.unit)
      }
      page(None)
    }
    _ <- read { view => importing(view, r); check(at(r.target, view) == head, Refusal.TargetChanged) }
  } yield ()

  def journal(r: Reservation): IO[Progress] = physicalTarget.flatMap(id => read { view => pins(r, id); matching(view, r); progress(view) })
  def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = physicalTarget.flatMap(id => read { view =>
    pins(r, id); matching(view, r); receipt(view, r, sequence)
  })
  private def receipt(view: ReadView, r: Reservation, sequence: Sequence): Option[JournalEntry] = view.get(Journal, slot(sequence)).map { row =>
    val saved = unpack[Receipt](row.body)
    check(saved.expected.sequence == sequence && saved.next.sequence == sequence.next, Refusal.JournalDivergence)
    val cost: NativeCost.ClickHouse = NativeCost.ClickHouse(row.columns.n1, row.columns.n2, saved.staged, saved.characters)
    JournalEntry(r, saved.expected, saved.next, saved.digest, CommitEvidence.ClickHouse(witness(r, row, view.head), cost, saved.stages))
  }
  private def fresh(view: ReadView, r: Reservation, expected: Progress): Unit = {
    val current = progress(view)
    check(expected.sequence == current.sequence, Refusal.JournalGap)
    check(expected == current, Refusal.JournalDivergence)
  }
  private def record(view: TransferChanges, saved: Receipt, maxBytes: Long, kind: Option[LogicalKind]): Unit = {
    setProgress(view, saved.next)
    val row = data(Journal, slot(saved.expected.sequence), saved)
    view.put(row)
    val (versions, bytes) = (view.versions, view.bytes)
    check(versions <= view.unitLimits.rows && bytes <= view.unitLimits.bytes.min(maxBytes), Refusal.Limit, kind)
    view.put(row.copy(columns = row.columns.copy(n1 = versions, n2 = bytes)))
    check(view.bytes == bytes && view.versions == versions, Refusal.JournalDivergence)
  }

  private def stageFits(value: String): Boolean = value.length <= Content.BatchCharacters && Measure.json(value) <= config.maxAnswerBytes / 2L
  private def groups(rows: Vector[String], kind: LogicalKind): Vector[Vector[String]] = {
    val groups = Vector.newBuilder[Vector[String]]
    var batch = Vector.empty[String]
    var chars = 0L
    var bytes = 0L
    rows.foreach { row =>
      check(stageFits(row), Refusal.Limit, Some(kind))
      val size = Measure.json(row)
      if (batch.nonEmpty && (chars + row.length > Content.BatchCharacters || bytes + size > config.maxAnswerBytes / 2L || batch.size >= Content.BatchRows)) {
        groups += batch; batch = Vector.empty; chars = 0L; bytes = 0L
      }
      batch :+= row; chars += row.length; bytes += size
    }
    if (batch.nonEmpty) groups += batch
    groups.result()
  }
  private def stage(r: Reservation, expected: Progress, kind: LogicalKind, rows: Vector[String]): IO[(NativeStage, StageProof, Long)] = for {
    opened <- boundary(engine.staging(_.open(AuthorityTable, r.id.value.toString, slot(expected.sequence))), Some(kind))
    coordinate = At(opened.table.name, opened.namespace, opened.source, opened.id)
    _ <- write({ view =>
      importing(view, r); fresh(view, r, expected)
      check(accepted(view, r), Refusal.NotReady)
      view.put(data(Intent, coordinate.key, coordinate, Columns.empty.copy(s1 = r.binding.hex)))
    }, Some(kind))
    _ <- boundary(IO.blocking(opened.insert(rows.zipWithIndex.map((value, i) => StagedRow(i.toLong, List(StagedValue.Text(value)))))), Some(kind))
    content = stageDigest(rows)
  } yield (opened, StageProof(coordinate, kind, rows.map(text => stageDigest(Vector(text))), content), rows.iterator.map(_.length.toLong).sum)

  def commit(unit: ImportUnit): IO[JournalEntry] = IO.defer {
    val r = unit.reservation
    val expected = unit.expected
    val kind = expected.phase match { case Phase.Copy(k, _) => k; case _ => refuse(Refusal.NotImporting) }
    unit.page.records.foreach(record => requireSupported(record.kind))
    if (unit.page.records.nonEmpty) requireSupported(kind)
    unit.check(Bounds.Production)
    val replay = (entry: JournalEntry) => {
      check(entry.expected == expected && entry.next == unit.next && entry.digest == unit.digest, Refusal.JournalDivergence, Some(kind)); entry
    }
    for {
      id <- physicalTarget
      _ <- IO(pins(r, id))
      _ <- approve(r)
      prior <- read { view =>
        importing(view, r)
        val old = receipt(view, r, expected.sequence)
        if (old.isEmpty) fresh(view, r, expected)
        old
      }
      result <- prior.fold {
        val projected = unit.page.records.map(item(_, deployment.directory, config.units, config.maxAnswerBytes))
        val payload = groups(projected.map(pack(_)), kind)
        for {
          stages <- payload.traverse(stage(r, expected, kind, _))
          _ <- write({ raw =>
            importing(raw, r); check(accepted(raw, r), Refusal.NotReady)
            receipt(raw, r, expected.sequence) match {
              case Some(old) => replay(old); ()
              case None =>
                fresh(raw, r, expected)
                val view = new TransferChanges(raw, () => ())
                claimKeys(view, kind, projected)
                val names = stages.zipWithIndex.map { case ((opened, s, _), i) =>
                  val key = s"${slot(expected.sequence)}/${slot(Sequence(i.toLong))}"
                  val address = view.record(opened)
                  check(address == s.at.id, Refusal.JournalDivergence)
                  view.put(data(Named, key, s, Columns.empty.copy(s1 = address)))
                  NamedStage(s.content, utf8(address), utf8(key))
                }
                record(view, Receipt(expected, unit.next, unit.digest, names, stages.map(_._1.rows).sum, stages.map(_._3).sum), Long.MaxValue, Some(kind))
            }
          }, Some(kind))
          written <- committed(r, expected.sequence).map(_.fold(refuse(Refusal.JournalGap))(replay))
        } yield written
      }(old => IO(replay(old)))
    } yield result
  }

  private def enrollmentClaim(row: Row): Row = data(Enrollment, claim(row.kind, row.key), row)

  private def claimKeys(view: WriteView, kind: LogicalKind, projected: Vector[Item]): Unit = {
    val keys = projected.flatMap(_.rows.map(row => claim(row.kind, row.key)))
    check(keys.distinct.size == keys.size, Refusal.Duplicate, Some(kind))
    keys.grouped(ponygirls.clickhouse.ReadLimits.MaxKeys).foreach(chunk =>
      check(view.getAll(chunk.map(Claim -> _), Vector.empty).rows.forall(_.isEmpty), Refusal.Duplicate, Some(kind)))
    keys.foreach(key => view.put(empty(Claim, key)))
    if (kind == LogicalKind.Enrollment && projected.nonEmpty) {
      val size = ClickHouseTransfer.EnrollmentRows
      val prior = view.range(KeyRange(Enrollment, "", None, size + 1, reverse = false)).map(row => unpack[Row](row.body))
      check(prior.size + projected.size <= size, Refusal.Limit, Some(kind))
      val account = projected.map(p => ClickHouseTransferAuthority.accountOf(p.rows, kind, view.unitLimits, view.maxAnswerBytes))
      val scratch = new ClickHouseTransferAuthority.Scratch(view.unitLimits, view.maxAnswerBytes, prior)
      ClickHouseTransferAuthority.accountImport(scratch, account, kind)
      val inserted = projected.flatMap(_.rows).map(enrollmentClaim)
      val old = prior.iterator.map(row => Measure.of(enrollmentClaim(row))).sum
      check(old + inserted.iterator.map(Measure.of).sum <= ponygirls.clickhouse.ReadLimits.of(view.maxAnswerBytes).answerBytes, Refusal.Limit, Some(kind))
      inserted.foreach(view.put)
    }
  }

  private def content(view: ReadView, key: String, proved: StageProof, start: Int, bounds: Bounds): Vector[Item] = {
    val s = proved.at
    val size = proved.frames.size
    check(s.table == AuthorityTable.name && size <= Bounds.Production.records && start >= 0 && start < size, Refusal.InvalidBytes, Some(proved.kind))
    var room = bounds.bytes
    val frames = proved.frames.slice(start, start + bounds.records).takeWhile { frame =>
      val fits = frame.length > 0L && frame.length <= room
      if (fits) room -= frame.length
      fits
    }
    check(frames.nonEmpty, Refusal.Limit, Some(proved.kind))
    val end = start + frames.size
    val upper = if (end == size) "" else s" AND ordinal < $end"
    val query = SnapshotQuery(s"SELECT count() AS records FROM ${AuthorityTable.name} WHERE source = {source:String} AND namespace = {namespace:String} " +
      s"AND stage IN (SELECT s1 FROM named WHERE key = {record:String}) AND ordinal >= $start$upper",
      List(SnapshotTable("named", Named, key)), List("record" -> Parameter.Text(key), "source" -> Parameter.Text(s.source), "namespace" -> Parameter.Text(s.namespace)))
    check(view.select(query)(_.whole("records")) == Vector(frames.size.toLong), Refusal.InvalidBytes, Some(proved.kind))
    val fetched = view.staged(AuthorityTable, s.namespace, s.source, s.id, start.toLong, frames.size)
    check(fetched.size == frames.size, Refusal.InvalidBytes, Some(proved.kind))
    fetched.zip(frames).zipWithIndex.map {
      case ((StagedRow(o, List(StagedValue.Text(value))), frame), i) if o == start + i && stageDigest(Vector(value)) == frame => unpack[Item](value)
      case _ => throw TransferFailure(Refusal.InvalidBytes, Some(proved.kind))
    }
  }

  private def namedStage(view: ReadView, at: Continue): Option[Row] =
    if (at.skip == 0) view.range(single(Named, "", at.last)).headOption
    else Some(at.last.flatMap(view.get(Named, _)).getOrElse(refuse(Refusal.JournalDivergence)))

  private def slice(view: ReadView, row: Row, at: Continue, bounds: Bounds): (StageProof, Vector[Item], Continue) = {
    val proof = unpack[StageProof](row.body)
    check(row.columns.s1 == proof.at.id && supported(proof.kind), Refusal.InvalidBytes, Some(proof.kind))
    val items = content(view, row.key, proof, at.skip, bounds)
    val consumed = at.skip + items.size
    (proof, items, at.copy(last = Some(row.key), skip = if (consumed == proof.frames.size) 0 else consumed))
  }

  private def validationSeal(view: ReadView, r: Reservation, expected: Progress, position: Option[Bytes]): StagedSeal = position match {
    case None => StagedSeal.empty
    case Some(_) =>
      val saved = unpack[SealProgress](lookup(view, State, RunningSeal).body)
      check(saved.sequence == expected.sequence, Refusal.JournalDivergence)
      val prior = receipt(view, r, Sequence(expected.sequence.value - 1L)).getOrElse(refuse(Refusal.JournalDivergence))
      val wasValidation = prior.expected.phase match {
        case Phase.Link(after) => after.forall(Continue.unpack(_).validating)
        case _ => false
      }
      check(prior.next == expected && wasValidation, Refusal.JournalDivergence)
      val priorHead = prior.evidence match {
        case CommitEvidence.ClickHouse(committed, _, _) => committed
        case _ => refuse(Refusal.JournalDivergence)
      }
      check(at(r.target, view) == priorHead, Refusal.TargetChanged)
      saved.evidence
  }

  def fill(r: Reservation, expected: Progress, bounds: Bounds): IO[JournalEntry] = for {
    id <- physicalTarget
    _ <- IO(pins(r, id))
    _ <- approve(r)
    _ <- write({ raw =>
      importing(raw, r); check(accepted(raw, r), Refusal.NotReady)
      receipt(raw, r, expected.sequence) match {
        case Some(old) => check(old.expected == expected && (expected.phase.isInstanceOf[Phase.Link] || expected.phase.isInstanceOf[Phase.Fill]), Refusal.JournalDivergence)
        case None =>
          fresh(raw, r, expected)
          val view = new TransferChanges(raw, () => ())
          val change = maintenance(view, r, expected, bounds)
          val next = Progress.maintained(expected, change.after)
          val digest = TheJournal.maintenanceDigest(r, expected, change.after, change.digest)
          record(view, Receipt(expected, next, digest, Vector.empty, 0L, 0L), bounds.bytes, change.kind)
      }
    }, None)
    done <- committed(r, expected.sequence).map(_.getOrElse(refuse(Refusal.JournalGap)))
  } yield done

  private def maintenance(view: WriteView, r: Reservation, expected: Progress, bounds: Bounds): Transition = expected.phase match {
    case Phase.Link(position) =>
      val at = position.fold(Continue(validating = true, None, 0))(Continue.unpack)
      // Reject a moved validation head before looking up or reading the next stage.
      val running = Option.when(at.validating)(validationSeal(view, r, expected, position))
      namedStage(view, at) match {
        case Some(row) =>
          val (proof, items, next) = slice(view, row, at, bounds)
          val consumed = at.skip + items.size
          running match {
            case Some(seal) =>
              checkLinkBudget(view, bounds, row.key, proof, items)
              val dependencies = items.flatMap(_.dependencies).distinct
              dependencies.grouped(ponygirls.clickhouse.ReadLimits.MaxKeys).foreach(chunk =>
                check(view.getAll(chunk.map(Claim -> _), Vector.empty).rows.forall(_.nonEmpty), Refusal.MissingLink, Some(proof.kind)))
              val evidence = items.foldLeft(seal) { (running, staged) =>
                running.add(ClickHouseTransferAuthority.logical(staged, proof.kind, deployment.directory, config.units, view.maxAnswerBytes))
              }
              // The evidence, cursor and receipt are final changes of this same control block.
              view.put(data(State, RunningSeal, SealProgress(expected.sequence.next, evidence)))
            case None if proof.kind.accountKind.nonEmpty =>
              val records = items.map(i => ClickHouseTransferAuthority.accountOf(i.rows, proof.kind, view.unitLimits, view.maxAnswerBytes))
              ClickHouseTransferAuthority.accountImport(view, records, proof.kind)
            case None => items.foreach(_.rows.foreach(view.put))
          }
          val work = io.circe.Json.arr(io.circe.Json.fromString(row.key), io.circe.Json.fromInt(at.skip), io.circe.Json.fromInt(consumed),
            io.circe.Json.fromString(proof.content.digest.hex))
          Transition(Some(next.bytes), Digest.hash(Manifest.canonicalJson(work)), Some(proof.kind))
        case None if running.nonEmpty =>
          val committed = lookup(view, State, SourceSeal)
          check(committed.columns.s1 == r.binding.hex, Refusal.WrongReservation)
          check(running.contains(unpack[StagedSeal](committed.body)), Refusal.ManifestMismatch)
          Transition(Some(Continue(validating = false, None, 0).bytes), r.root, None)
        case None => Transition(None, Digest.hash(utf8("authority-link-boundary")), None)
      }
    case Phase.Fill(None) =>
      check(ClickHouseTransferAuthority.epochs(view).nonEmpty, Refusal.MissingLink, Some(LogicalKind.Epochs))
      ClickHouseAccounts.initialize(view)
      Transition(None, Digest.hash(utf8("authority-fill")), None)
    case _ => refuse(Refusal.NotImporting)
  }

  private def checkLinkBudget(view: WriteView, bounds: Bounds, key: String, proof: StageProof, items: Vector[Item]): Unit = {
    // All nonempty link cursors have this fixed-width stage key. Use both cursors (the very first productive link
    // only has one) and the widest logical sequence numbers. No native head is predicted. The actual charged
    // receipt is measured from the real unit, not this pre-promotion upper bound.
    val position = Some(Continue(validating = false, Some(key), Bounds.Production.records).bytes)
    val prior = Progress(Sequence(Long.MaxValue - 1L), Phase.Link(position))
    val next = Progress(prior.sequence.next, Phase.Link(position))
    val proposed = Vector(data(State, ProgressKey, next), data(Journal, slot(prior.sequence),
      Receipt(prior, next, proof.content.digest, Vector.empty, 0L, 0L))) ++ items.flatMap(_.rows)
    val bytes = proposed.iterator.map(Measure.of).sum + Measure.HeaderBytes
    check(proposed.size + 1 <= view.unitLimits.rows && bytes <= bounds.bytes.min(view.unitLimits.bytes) &&
      proposed.forall(RawFiles.maxControlLine(_) <= view.unitLimits.rowJson), Refusal.Limit, Some(proof.kind))
  }

  def disable(cancelling: Cancelling): IO[Disabled] = for {
    id <- physicalTarget
    _ <- IO(check(cancelling.frozen.request.successor == id, Refusal.WrongReservation))
    freeze = cancelling.frozen.request.id
    prior <- standing(Some(freeze))
    _ <- prior match {
      case TargetStanding.Empty(_) => boundary(engine.createTables(ordinaryTables), None)
      case TargetStanding.Occupied => IO.raiseError(TransferFailure(Refusal.TargetOccupied))
      case _ => IO.unit
    }
    disabled <- write({ view => negative(view, freeze) match {
      case Some(saved) => check(saved.cancelling == cancelling, Refusal.WrongReservation); saved.receipt
      case None =>
        check(view.get(CompleteEvent, Archive).isEmpty, Refusal.WrongRetirement)
        view.get(State, Archive) match {
          case Some(row) => check(reservation(row).frozen == cancelling.frozen, Refusal.WrongReservation)
          case None => check(view.head == 0L, Refusal.TargetOccupied)
        }
        val receipt = Disabled(freeze, id, UUID.randomUUID())
        view.put(data(Negative, freeze.value.toString, DisabledAt(cancelling, receipt)))
        receipt
    }}, None)
  } yield disabled

  def verifyAt(r: Reservation, observed: ReadbackWitness): IO[Verified] = for {
    id <- physicalTarget
    _ <- IO { pins(r, id); check(observed.reservation == r && observed.readHead.target == id, Refusal.WrongReservation) }
    before <- read { view => matching(view, r); verifiedAt(view, r) }
    _ <- before.fold(inspectReserved(r, observed.readHead) *> write({ view =>
      importing(view, r); check(accepted(view, r) && progress(view).phase == Phase.Ready, Refusal.NotReady)
      check(at(id, view) == observed.readHead, Refusal.TargetChanged)
      check(CompleteRows.fits(r, view), Refusal.Limit)
      view.put(verifiedRow(observed.readHead))
    }, None))(_ => IO.unit)
    verified <- read { view =>
      matching(view, r)
      val saved = verifiedAt(view, r).getOrElse(refuse(Refusal.NotReady))
      check(saved.readHead == observed.readHead, Refusal.TargetChanged)
      saved
    }
  } yield verified

  def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = {
    val r = verified.reservation
    for {
      id <- physicalTarget
      _ <- IO {
        pins(r, id)
        check(retirement.reservation == r && retirement.verified == verified, Refusal.WrongRetirement)
        check(r.placement match {
          case Placement.Store => root.isEmpty
          case Placement.Files(binding) => root.exists(p => p.root == binding && p.retirement == retirement)
        }, Refusal.RootAuthority)
      }
      prior <- read { view => matching(view, r); readStanding(view, id, Some(r.id)) }
      result <- prior match {
        case Some(TargetStanding.Complete(saved)) => IO {
          check(saved.verified == verified && saved.retirement == retirement && saved.handoff == root, Refusal.WrongRetirement); saved
        }
        case Some(TargetStanding.Verified(saved)) if saved == verified => for {
          _ <- write({ view =>
            matching(view, r)
            check(view.get(CompleteEvent, Archive).isEmpty && verifiedAt(view, r).contains(verified), Refusal.WrongRetirement)
            check(at(id, view) == verified.verifiedHead, Refusal.TargetChanged)
            CompleteRows(r, CompleteAt(retirement.transition, root.map(_.transition))).foreach(view.put)
          }, None)
          done <- read { view => readStanding(view, id, Some(r.id)) match {
            case Some(TargetStanding.Complete(saved)) => saved
            case _ => refuse(Refusal.NotReady)
          }}
        } yield done
        case _ => IO.raiseError(TransferFailure(Refusal.WrongRetirement))
      }
    } yield result
  }

  def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = for {
    id <- physicalTarget
    fixed <- read[ExportWitness.Target] { view =>
      val r = reservation(view.get(State, Archive).getOrElse(refuse(Refusal.NotReady)))
      pins(r, id); matching(view, r)
      check(view.get(CompleteEvent, Archive).isEmpty && progress(view).phase == Phase.Ready, Refusal.NotReady)
      ExportWitness.Target(r, at(id, view))
    }
    result <- work(new ExportView {
      val witness: ExportWitness = fixed
      private def checked[B](run: ReadView => B): IO[B] = physicalTarget.flatMap(id => read { view =>
        check(id == fixed.head.target, Refusal.TargetChanged)
        matching(view, fixed.reservation); check(at(id, view) == fixed.head, Refusal.TargetChanged)
        run(view)
      })
      def requireUnchanged: IO[Unit] = checked(_ => ())
      def validateClosure: IO[Unit] = ClickHouseTransferAuthority.reverseKinds.traverse_ { kind =>
        def page(after: Option[String]): IO[Unit] = checked { view =>
          val rows = view.range(kind.page()(after, bounds.records))
          ClickHouseTransferAuthority.validateReverse(view, kind, rows)
          Option.when(rows.size == bounds.records)(rows.last.key)
        }.flatMap(_.fold(IO.unit)(key => IO.defer(page(Some(key)))))
        page(None)
      }
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidRecord, Some(LogicalKind.File)))
      def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = checked(view => productPage(view, fixed, kind, after, bounds))
    })
  } yield result

  private def productPage(view: ReadView, fixed: ExportWitness.Target, kind: LogicalKind, after: Option[Cursor], bounds: Bounds): Page = {
    after.foreach(_.check(kind, fixed.snapshot))
    val page = if (!supported(kind)) Page(Vector.empty, None)
    else if (kind == LogicalKind.Epochs) {
      check(after.isEmpty, Refusal.InvalidCursor, Some(kind))
      Page(ClickHouseTransferAuthority.epochs(view), None)
    } else if (kind.accountKind.nonEmpty) {
      val position = after.map(_.position match {
        case CursorPosition.Account(issuer, bytes) if issuer == fixed.head.target.instance => new String(bytes.toArray, UTF_8)
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      })
      val piece = ClickHouseTransferAuthority.exported(view, position, bounds.records)
      val wanted = kind.accountKind.get
      val found = piece.records.filter(_.kind == wanted).map(Record.Account.apply)
      found.foreach { account =>
        check(item(account, deployment.directory, config.units, config.maxAnswerBytes).rows.forall(row =>
          view.get(row.kind, row.key).contains(row)), Refusal.MissingLink, Some(kind))
      }
      val beyond = piece.records.exists(r => AccountRecord.Kinds.indexOf(r.kind) > AccountRecord.Kinds.indexOf(wanted))
      val next = if (beyond) None else piece.next.map(p => Cursor(kind, fixed.snapshot, CursorPosition.Account(fixed.head.target.instance, utf8(p))))
      Page(found, next)
    } else {
      val found = ClickHouseTransferAuthority.ordered(view, kind, after, bounds.records + 1)
      var left = bounds.bytes
      val records = found.take(bounds.records).takeWhile { row =>
        val size = encode(row).size.toLong
        val fits = size <= left
        if (fits) left -= size
        fits
      }
      check(records.nonEmpty || found.isEmpty, Refusal.Limit, Some(kind))
      val next = Option.when(records.size < found.size)(Cursor(kind, fixed.snapshot, CursorPosition.Keyset(key(records.last))))
      Page(records, next)
    }
    page.check(kind, after, fixed.snapshot, bounds)
    page
  }
}

private[chronicle] object ClickHouseTransfer {
  /** The source's deployment binding must name the same declaration used for the target's role projection. */
  def deploymentWitness(declaration: chronicle.ArchiveDeclaration): Digest = ClickHouseTransferAuthority.deployment(declaration).identity

  /** Open the engine and its offline reader at one configured endpoint. */
  def resource(config: EngineConfig, declaration: chronicle.ArchiveDeclaration, placement: Placement, accountKey: Digest,
    adoption: Digest, policy: Digest): Resource[IO, StoreImport] = for {
    engine <- ClickHouseEngine.resource(config)
    wire <- Resource.fromAutoCloseable(IO(HttpWire(config.endpoint, config.connectTimeout, config.maxAnswerBytes)))
    client = new ponygirls.clickhouse.ClickHouseClient(wire, config.endpoint.database, config.statements, () => UUID.randomUUID().toString)
  } yield new ClickHouseTransfer(engine, new Physical(client, config.endpoint.database, config.units), config, declaration, placement, accountKey, adoption, policy)

  private object CompleteRows {
    import ClickHouseTransferRows.{given, *}
    private val SizedId = new UUID(0L, 0L) // textual width of either real transition UUID
    def apply(r: Reservation, done: CompleteAt): Vector[Row] = Vector(data(CompleteEvent, Archive, done),
      state(r, serving = true), LayoutRow.row(ChronicleKinds.LayoutVersion))
    def fits(r: Reservation, view: WriteView): Boolean = {
      val root = r.placement match { case Placement.Store => None; case _: Placement.Files => Some(SizedId) }
      val rows = apply(r, CompleteAt(SizedId, root))
      rows.size + 1 <= view.unitLimits.rows && rows.iterator.map(Measure.of).sum + Measure.HeaderBytes <= view.unitLimits.bytes &&
        rows.forall(RawFiles.maxControlLine(_) <= view.unitLimits.rowJson)
    }
  }
  private final case class CertifiedAdmission(admission: Admission, evidence: ClickHouseTransferRows.StagedSeal)
  final case class PhysicalCatalog(target: TargetId, names: Vector[String], unexpected: Boolean)
  final case class Transition(after: Option[Bytes], digest: Digest, kind: Option[LogicalKind])
  val EnrollmentRows = Bounds.Production.records
  final case class Continue(validating: Boolean, last: Option[String], skip: Int) {
    def bytes: Bytes = utf8(s"${if (validating) "validate" else "install"}:$skip:${last.getOrElse("")}")
  }
  object Continue {
    def unpack(bytes: Bytes): Continue = new String(bytes.toArray, UTF_8).split(":", 3).toList match {
      case phase :: skip :: last :: Nil if phase == "validate" || phase == "install" =>
        val ordinal = skip.toIntOption.filter(n => n >= 0 && n < Bounds.Production.records).getOrElse(throw TransferFailure(Refusal.InvalidCursor))
        if (ordinal > 0 && last.isEmpty) throw TransferFailure(Refusal.InvalidCursor)
        Continue(phase == "validate", Option(last).filter(_.nonEmpty), ordinal)
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
  }
  def stageDigest(rows: Vector[String]): StageContent = {
    val hash = java.security.MessageDigest.getInstance("SHA-256")
    var length = 0L
    rows.foreach { text =>
      val bytes = utf8(text).toArray
      hash.update(java.nio.ByteBuffer.allocate(java.lang.Integer.BYTES).putInt(bytes.length).array())
      hash.update(bytes)
      length += bytes.length
    }
    StageContent(length, Digest(hash.digest().toVector))
  }
}

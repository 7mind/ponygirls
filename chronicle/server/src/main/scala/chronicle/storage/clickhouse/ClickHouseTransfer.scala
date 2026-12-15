package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{PostgresLifecycle, SearchPolicy, SessionProjection}
import chronicle.TransferCommandBindings.RootLoan
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, Columns, EngineConfig, HttpWire, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable,
  RuntimeInventory as Physical, Stage as NativeStage, StageTooOld, StagedColumn, StagedRow, StagedTable, StagedValue, WriteView}
import ponygirls.retrieval.{RetrievalLayout, RetrievalProfile}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** Dark import-only handle. Callers must give the engine and the physical reader the same endpoint. This handle
  * never goes through ordinary start, account reconciliation, indexing or file placement. Its default composition
  * ([[ClickHouseTransfer.installed]]) is complete: every family, Search included. */
private[clickhouse] final class ClickHouseTransfer(engine: ClickHouseEngine, native: Physical, config: EngineConfig,
  declaration: chronicle.ArchiveDeclaration, placement: Placement, accountKey: Digest, adoption: Digest, policy: Digest, runBounds: Bounds, extensions: Vector[ClickHouseTransferKindSeam] = Vector.empty) extends StoreImport {
  import ClickHouseTransfer.{CertifiedAdmission, CompleteRows, Continue, PhysicalCatalog, Transition, stageDigest}
  import ClickHouseTransferRows.{given, *}
  import ClickHouseTransferAuthority.{claim, given}
  import ClickHouseTransferStage.Prepared
  import ClickHouseTransferKindSeam.{StageView, Acknowledged, Promotion}


  private val deployment = ClickHouseTransferAuthority.deployment(declaration)
  private val declaredWidths = deployment.dimensions.toVector.distinct.sorted
  private def ordinaryTables(retained: Vector[Int]) = ChronicleTables.all(declaredWidths ++ retained)
  private val authority = new ClickHouseTransferAuthority(deployment,config,runBounds)
  private val families = ClickHouseTransferParts.compose(authority +: extensions)
  private val registered = families.flatMap(f => f.kinds.map(_ -> f)).toMap
  /** Present exactly for the composition of a file-placed archive: its Archive part, which is the control join. */
  private val control: Option[ClickHouseTransferFilesControl] = families.flatMap(ClickHouseTransferParts.partsOf).collectFirst { case c: ClickHouseTransferFilesControl => c }
  require(families.map(_.family).distinct == families.map(_.family) && families.forall(f => f.kinds.forall(k => ImportClosure.family(k).contains(f.family))), "ambiguous import family")
  private def owner(k: LogicalKind): ClickHouseTransferKindSeam = registered.getOrElse(k,throw TransferFailure(Refusal.InvalidRecord,Some(k)))
  private def supported(k: LogicalKind) = registered.contains(k) || k == LogicalKind.ValueBlock
  private def requireSupported(k: LogicalKind): Unit = check(supported(k),Refusal.InvalidRecord,Some(k))
  require(families.forall(f => f.groups.forall { (k,g) => f.kinds(k) && g.prefixParts > 0 && g.bytes > 0 && g.rows > 0 }),"invalid family group declaration")
  require(registered.contains(LogicalKind.FileExtent) == control.nonEmpty,"filesystem handoff is an import family of a file-placed composition only")
  require(control.forall(c => placement == Placement.Files(c.root)),"a file-placed composition names the placement it was selected with")
  private val importTables = List(AuthorityTable,FamilyTable)
  private val registryInstalled = families.flatMap(ClickHouseTransferParts.partsOf).exists(_.isInstanceOf[ClickHouseTransferRegistryImport])
  private val searchInstalled = families.exists(_.family == ImportClosure.FamilyOrder.Search)
  /** The pieces index's Manifest tables of each retained width, as the adapter declares them for a space of that dimension: a
    * native history that changed its embedding model keeps them, and the collection inventory demands them for every
    * registered width. Only a composition that registers the Search family has them; the width is a verified run width, and
    * the space is the trusted serving one with that dimension (a retained profile need not be executable). */
  private def retainedSearch(retained: Vector[Int]): List[StagedTable] = if (!searchInstalled) Nil else retained.toList.flatMap { width =>
    val serving = declaration.profiles.preferred.embedding
    new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(RetrievalProfile(serving.copy(dimensions = width), SessionProjection.retrievalPolicy)),
      SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest).tables
  }
  private def tables(retained: Vector[Int]) = (ordinaryTables(retained) ++ families.flatMap(_.tables) ++ retainedSearch(retained) ++ importTables).distinct
  require(tables(Vector.empty).map(_.name).distinct == tables(Vector.empty).map(_.name), "ambiguous import table")
  // Splitting a family changes its cursor format and hence its identity; never reopen an in-flight singleton as parts.
  private[clickhouse] val runIdentity = {
    val legacy = Digest.hash(utf8(s"${runBounds.records}:${runBounds.bytes}:" + families.map { f =>
      val format = if (ClickHouseTransferParts.tagBytes(f) == 0) "" else ":parts"
      s"${f.family}:${f.kinds.toList.sortBy(_.id)}:${f.groups.toList.sortBy(_._1.id)}:${f.tables}$format"
    }.mkString("/")))
    val parts = families.flatMap(ClickHouseTransferParts.partsOf)
    val defaults = parts.collect { case p: ClickHouseTransferSearchPieces => p.indexingDefault }
    val piecesBinding = if (defaults.isEmpty) legacy
      else Digest.hash(utf8("chronicle-transfer-pieces-indexing-default-v1:") ++ legacy.bytes ++ utf8(defaults.mkString(",")))
    val dispatch = parts.collect { case p: ClickHouseTransferSearchDispatch => p.indexingDefault }
    if (dispatch.isEmpty) piecesBinding.hex
    else Digest.hash(utf8(s"${ClickHouseTransferSearchDispatch.Format}:") ++ piecesBinding.bytes ++ utf8(dispatch.mkString(","))).hex
  }
  private def runRow(r: Reservation, retained: Vector[Int]): Row = {
    val widths = retained.map(_.toString)
    val binding = Digest.hash(utf8(r.binding.hex + ":" + widths.mkString(","))).hex
    Row(State, RunKey, runIdentity, if (registryInstalled || widths.nonEmpty) Columns.empty.copy(s1 = binding, a1 = widths) else Columns.empty)
  }
  private def runBinding(view: ReadView, r: Reservation): Vector[Int] = {
    val row = view.get(State, RunKey).getOrElse(refuse(Refusal.Deployment))
    // A run of another placement's composition is a run of another placement, not of another deployment.
    if (row.body != runIdentity) check(r.placement == placement, Refusal.Placement)
    check(row.body == runIdentity, Refusal.Deployment)
    val widths = row.columns.a1.map(_.toIntOption.getOrElse(refuse(Refusal.Deployment)))
    check(widths.size <= ClickHouseTransferRegistry.CensusRows && widths == widths.distinct.sorted &&
      widths.forall(d => d > 0 && d <= ponygirls.retrieval.Vectors.maxDimensions && !declaredWidths.contains(d)) &&
      row == runRow(r, widths), Refusal.Deployment)
    widths
  }
  private def scratchTable(k: LogicalKind) = if (authority.kinds(k)) AuthorityTable else FamilyTable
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
  private def catalog(retained: Vector[Int]): IO[PhysicalCatalog] =
    physical(native.catalog(tables(retained))).map(c => PhysicalCatalog(target(c.identity), c.names, c.unexpected))
  private def pins(r: Reservation, id: TargetId): Unit = check(r.target == id, Refusal.WrongReservation)
  private def readyTables(c: PhysicalCatalog): Boolean = c.names.contains("control") && c.names.contains("incarnation")

  private def pristine(c: PhysicalCatalog, retained: Vector[Int]): IO[RuntimeInventory] = physical {
    native.requireUnfilteredControl()
    val ordinary = ordinaryTables(retained)
    check(!c.unexpected && !tables(retained).filterNot(ordinary.contains).exists(t => c.names.contains(t.name)) && target(native.identity()) == c.target, Refusal.TargetOccupied)
    if (c.names.contains("control")) check(!native.occupied("control"), Refusal.TargetOccupied)
    if (c.names.contains("incarnation")) check(!native.invalidRegistrations(), Refusal.TargetOccupied)
    val stages = c.names.filter(ordinary.iterator.map(_.name).toSet)
    check(stages.forall(name => !native.occupied(name)), Refusal.TargetOccupied)
    val empty = genesis(c.target)
    // Missing runtime tables have an implicit zero head. Prepare creates them only after the final empty inspection.
    val allowed = c.names.filterNot(_ == "control").map(RuntimeObject.AllowedSchema(_, 0L))
    RuntimeInventory(empty, empty, RuntimeObject.RequiredHead("control", 0L) +: allowed)
  }

  private def readStanding(view: ReadView, id: TargetId, freeze: Option[FreezeId]): Option[TargetStanding] = {
    val stateRow = view.get(State, Archive)
    val saved = stateRow.map(reservation)
    saved.foreach(pins(_,id))
    freeze.flatMap(negative(view, _)).orElse(saved.flatMap(r => negative(view, r.id))) match {
      case Some(d) =>
        check(d.receipt.target == id, Refusal.WrongReservation)
        Some(TargetStanding.Disabled(d.receipt))
      case None => saved.map { r =>
        runBinding(view, r)
        val verified = verifiedAt(view, r)
        view.get(CompleteEvent, Archive) match {
          case Some(event) =>
            val done = unpack[CompleteAt](event.body)
            val proof = verified.getOrElse(refuse(Refusal.JournalDivergence))
            check(stateRow.exists(_.columns.s1 == Serving), Refusal.JournalDivergence)
            val retirement = Retirement(r, proof, done.retirement)
            val handoff = r.placement match {
              case Placement.Store => check(done.handoff.isEmpty, Refusal.JournalDivergence); None
              case Placement.Files(binding) =>
                check(done.handoff.nonEmpty, Refusal.JournalDivergence)
                // The stored value is compared with the hand-off derived from this binding and this retirement, in
                // full; a value that is not that is no receipt of the retirement and is not rebuilt into one.
                val derived = RootAuthority.handoff(binding, retirement)
                check(done.handoff.contains(derived.transition), Refusal.RootAuthority)
                Some(derived)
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

  def standing(freeze: Option[FreezeId]): IO[TargetStanding] = standingFor(freeze, Vector.empty)
  private def standingFor(freeze: Option[FreezeId], retained: Vector[Int]): IO[TargetStanding] = (for {
    id <- physicalTarget
    laid <- boundary(engine.laidOut, None)
    saved <- if (laid.control && laid.incarnation) read(readStanding(_, id, freeze)) else IO.pure(None)
    result <- saved.fold(catalog(retained).flatMap(pristine(_, retained)).map[TargetStanding](TargetStanding.Empty.apply))(IO.pure)
  } yield result).recover { case e: TransferFailure if e.code == Refusal.TargetOccupied => TargetStanding.Occupied }

  /** A Files placement is admitted to the steps of an import only by a composition that holds the loan of its directory;
    * `files` admits it to the exact completion of [[complete]] alone, which needs no directory. The placement is always
    * the one this handle was selected with. */
  private def bindings(r: Reservation, files: Boolean = false): Unit = {
    val h = r.frozen.header
    // The layout a frozen source carries is the last migration a completed start leaves, which the fence reads
    // from the same place; the fence's own marker was that migration only until a later one was added.
    check(h.sourceLayout == PostgresLifecycle.searchFillSchema._2, Refusal.SourceLayout)
    check(r.placement == placement && (files || r.placement == Placement.Store || control.exists(_.loaned)), Refusal.Placement)
    check(h.accountKeyIdentity == accountKey, Refusal.AccountKey)
    check(h.deployment == deployment.identity && h.adoption == adoption && h.policy == policy, Refusal.Deployment)
  }
  def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = (for {
    _ <- IO {
      r.matches(manifest); bindings(r)
      check(source.witness == ExportWitness.Source(r.frozen), Refusal.WrongReservation)
      // A sealed staged generation is a frontier this import cannot represent. Name it, with its first range, before
      // the generic test below would call the same rows an unregistered kind.
      manifest.kinds(LogicalKind.StagedGeneration.ordinal) match {
        case s if s.count != 0 => throw TransferFailure(Refusal.UnrepresentableStaging, Some(LogicalKind.StagedGeneration), s.ranges.headOption.map(_.range))
        case _ => ()
      }
      manifest.kinds.filter(s => s.count != 0 && !supported(s.kind)).foreach(s => throw TransferFailure(Refusal.InvalidRecord,Some(s.kind),s.ranges.headOption.map(_.range)))
      check(manifest.kinds(LogicalKind.Epochs.ordinal).count == 1L, Refusal.MissingLink, Some(LogicalKind.Epochs))
      check(manifest.kinds(LogicalKind.Enrollment.ordinal).count <= ClickHouseTransfer.EnrollmentRows, Refusal.Limit, Some(LogicalKind.Enrollment))
    }
    // A file-placed archive is planned first, from this very view of the frozen source and through the loan of its
    // directory: its Archive part prices from that plan, and the first copy installs what was priced.
    _ <- control.fold(IO.unit)(_.plan(r, manifest, source, runBounds))
    plans <- families.collect { case f: ClickHouseTransfer.FrozenAdmission => f }
      .traverse(f => f.admitFrozen(source, manifest).map(f.family -> _)).map(_.toMap)
    emptyBefore <- if (registryInstalled) physicalTarget.flatMap(id => IO(pins(r, id))).as(None)
      else catalog(Vector.empty).flatMap(c => IO(pins(r, c.target)) *> pristine(c, Vector.empty)).map(Some(_))
    // The verified frozen stream certifies a digest-only seal, without checkpointing a raw SHA-256 tail.
    proof <- IO.defer {
      val scoped = registered.map { (k, f) => k -> plans.get(f.family).fold(f)(new ClickHouseTransfer.ScopedCost(f, _)) }
      val census = new ClickHouseTransferPreflight(r,source,runBounds,config,k => scoped.getOrElse(k,owner(k)),priceCopy)
      ExportView.scan(census.view,runBounds).flatMap { verified =>
        IO { manifest.requireSame(verified); census.finish() } *>
          families.traverse_(f => plans.get(f.family).fold(IO.unit)(_.finish)) *> IO {
          val retained = plans.get(ImportClosure.FamilyOrder.Registry).toVector.flatMap(ClickHouseTransferParts.plansOf).collect {
            case p: ClickHouseTransferRegistryImport.Plan => p.ordinaryTables.flatMap(_.columns.collect {
              case StagedColumn.Vector(_, dimensions) if !declaredWidths.contains(dimensions) => dimensions
            })
          }.flatten.distinct.sorted
          val allowed = tables(retained)
          check(allowed.map(_.name).distinct.size == allowed.size, Refusal.Deployment, Some(LogicalKind.Space))
          // The database's catalogue admits only so many tables, with the control and the registration: refused whole, before a reservation.
          check(allowed.size + ClickHouseTransfer.ControlTables <= ClickHouseTransfer.PhysicalTables, Refusal.Limit, Some(LogicalKind.Space))
          priceCutover(r,census.evidence,census.capacity,retained)
          (census.evidence,census.capacity,retained)
        }
      }
    }
    empty <- emptyBefore.fold(catalog(proof._3).flatMap(c => IO(pins(r, c.target)) *> pristine(c, proof._3)))(IO.pure)
    certified = CertifiedAdmission(Admission(r,empty), proof._1, proof._2, proof._3)
    _ <- IO(issued.set(Some(certified)))
  } yield certified.admission).adaptError {
    // Empty advancing opaque pages have no focus key; identify the manifest range at which that
    // kind would begin, without decoding or reporting the issuer's private cursor.
    case TransferFailure(code,Some(kind),None) => TransferFailure(code,Some(kind),manifest.kinds.find(_.kind == kind).flatMap(_.ranges.headOption).map(_.range))
  }

  def reserve(admission: Admission): IO[TargetStanding] = {
    val r = admission.reservation
    def approved: IO[TargetStanding] = approve(r) *> read { view =>
      readStanding(view, r.target, Some(r.id)).getOrElse(refuse(Refusal.JournalDivergence))
    }
    IO(issued.get().filter(_.admission == admission).fold(Vector.empty[Int])(_.retained)).flatMap(standingFor(Some(r.id), _)).flatMap {
      case TargetStanding.Disabled(_) => IO.raiseError(TransferFailure(Refusal.Disabled))
      case found @ TargetStanding.Verified(saved) => IO { check(saved.reservation == r, Refusal.WrongReservation); bindings(r); found }
      case found @ TargetStanding.Complete(saved) => IO { check(saved.verified.reservation == r, Refusal.WrongReservation); bindings(r); found }
      case TargetStanding.Reserved(saved, _) => IO(check(saved == r, Refusal.WrongReservation)) *> approved
      case TargetStanding.Empty(_) => for {
        certified <- IO {
          bindings(r); admission.inventory.requireEmpty()
          issued.get().filter(_.admission == admission).getOrElse(refuse(Refusal.WrongReservation))
        }
        c <- catalog(certified.retained)
        _ <- IO(pins(r, c.target))
        before <- pristine(c, certified.retained)
        _ <- IO(check(before.head == admission.inventory.head, Refusal.TargetChanged))
        // Create the source's retained dimensions only after their allowlist is durable.
        _ <- boundary(engine.createTables(ordinaryTables(Vector.empty)), None)
        _ <- physical(native.requireUnfilteredControl())
        _ <- write({ view =>
          check(negative(view, r.id).isEmpty, Refusal.Disabled)
          check(view.head == before.head.generation && view.get(State, Archive).isEmpty, Refusal.TargetOccupied)
          view.put(data(State,Capacity,certified.capacity)); view.put(state(r, serving = false)); view.put(runRow(r,certified.retained)); setProgress(view, Progress.Initial)
          view.put(data(State, SourceSeal, certified.evidence, Columns.empty.copy(s1 = r.binding.hex)))
        }, None)
        _ <- IO { issued.updateAndGet(_.filterNot(_ == certified)); () }
        result <- approved
      } yield result
      case _ => IO.raiseError(TransferFailure(Refusal.TargetOccupied))
    }
  }

  private def matching(view: ReadView, r: Reservation, files: Boolean = false): Unit = {
    check(negative(view, r.id).isEmpty, Refusal.Disabled)
    check(view.get(State, Archive).exists(row => reservation(row) == r), Refusal.WrongReservation)
    bindings(r, files); runBinding(view, r); ()
  }
  private def importing(view: ReadView, r: Reservation): Unit = {
    matching(view, r)
    check(view.get(VerifiedEvent, Archive).isEmpty, Refusal.NotImporting)
  }
  private def accepted(view: ReadView, r: Reservation): Boolean = view.get(State, Approved).exists(_.body == r.binding.hex)

  private def approve(r: Reservation): IO[Unit] = read { view =>
    importing(view, r)
    if (accepted(view, r)) None else Some(at(r.target, view) -> runBinding(view, r))
  }.flatMap {
    case None => IO.unit
    case Some((before, retained)) => boundary(engine.createTables(tables(retained).filterNot(ordinaryTables(Vector.empty).contains)), None) *>
      inspectReserved(r, before) *> write({ view =>
      importing(view, r)
      if (!accepted(view, r)) {
        check(at(r.target, view) == before && progress(view) == Progress.Initial, Refusal.TargetChanged)
        view.put(Row(State, Approved, r.binding.hex, Columns.empty))
      }
    }, None)
  }

  /** A pending approval may still need DDL after a process was lost. An approved reservation must already have
    * every table. Complete is an ordinary store; a later deployment is free to register more widths there. */
  private def inspectReopen: IO[Unit] = if (!registryInstalled) IO.unit else boundary(engine.laidOut, None).flatMap { laid =>
    if (!laid.control) IO.unit
    else if (!laid.incarnation) physical(check(!native.occupied("control"), Refusal.TargetOccupied))
    else read { view =>
      view.get(State, Archive).map(reservation).filter(r => negative(view, r.id).isEmpty && view.get(CompleteEvent, Archive).isEmpty)
        .map(r => (at(r.target, view), runBinding(view, r), accepted(view, r)))
    }.flatMap(_.fold(IO.unit) { (head, retained, approved) =>
      catalog(retained).flatMap(c => physical {
        check(c.target == head.target && native.current().exists(exact(c.target, _) == head), Refusal.TargetChanged)
        check(!c.unexpected && readyTables(c) && (!approved || tables(retained).forall(t => c.names.contains(t.name))), Refusal.TargetOccupied)
      })
    })
  }

  private def inspectReserved(r: Reservation, head: NativeHead): IO[Unit] = for {
    retained <- read { view => importing(view, r); check(at(r.target, view) == head, Refusal.TargetChanged); runBinding(view, r) }
    allowed = tables(retained)
    byName = allowed.iterator.map(table => table.name -> table).toMap
    c <- catalog(retained)
    _ <- IO {
      check(c.target == r.target, Refusal.TargetChanged)
      check(!c.unexpected && readyTables(c) && allowed.forall(table => c.names.contains(table.name)), Refusal.TargetOccupied)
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
  /** The journal's progress and the receipt of its last block (the one before the Ready progress), read of a transfer that is
    * ALREADY Complete: the historical record that a checked reopen compares with the read-back head. It is the one reader of
    * the journal that a Files importer without a loan has: the checks are those of [[complete]] (`matching` with the files
    * admission: the reservation, the bindings, the run), no directory is read, nothing is written, and a transfer that is not
    * Complete is refused `NotReady`. It unlocks no operation of the importer. */
  def historical(r: Reservation): IO[(Progress, Option[JournalEntry])] = physicalTarget.flatMap(id => read { view =>
    pins(r, id); matching(view, r, files = true)
    check(view.get(CompleteEvent, Archive).nonEmpty, Refusal.NotReady)
    val done = progress(view)
    done -> Option.when(done.sequence.value > 0L)(Sequence(done.sequence.value - 1L)).flatMap(receipt(view, r, _))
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
  private def record(view: TransferChanges, saved: Receipt, maxBytes: Long, kind: Option[LogicalKind],maxVersions: Long = Long.MaxValue): Unit = {
    setProgress(view, saved.next)
    val row = data(Journal, slot(saved.expected.sequence), saved)
    view.put(row)
    val (versions, bytes) = (view.versions, view.bytes)
    check(versions <= maxVersions.min(view.unitLimits.rows) && bytes <= view.unitLimits.bytes.min(maxBytes) && view.changedRows.forall(RawFiles.maxControlLine(_) <= view.unitLimits.rowJson), Refusal.Limit, kind)
    view.put(row.copy(columns = row.columns.copy(n1 = versions, n2 = bytes)))
    check(view.bytes == bytes && view.versions == versions, Refusal.JournalDivergence)
  }

  private def stageName(seq: Sequence,i: Int) = s"${slot(seq)}/${slot(Sequence(i.toLong))}"
  private def sizedId = SizedStage
  private def fitsBlock(rows: Vector[Row],max: Long,kind: Option[LogicalKind]): (Long,Long) = {
    val bytes = rows.iterator.map(Measure.of).sum + Measure.HeaderBytes
    check(rows.size+1L <= config.units.rows && bytes <= config.units.bytes.min(max) && rows.forall(RawFiles.maxControlLine(_) <= config.units.rowJson),Refusal.Limit,kind)
    rows.size+1L -> bytes
  }
  private def priceCutover(r: Reservation,seal: StagedSeal,capacity: Map[String,Peak],retained: Vector[Int]): Unit = {
    fitsBlock(Vector(data(State,Capacity,capacity),state(r,false),runRow(r,retained),data(State,ProgressKey,Progress.Initial),
      data(State,SourceSeal,seal,Columns.empty.copy(s1 = r.binding.hex))),config.units.bytes,None)
    fitsBlock(Vector(Row(State,Approved,r.binding.hex,Columns.empty)),config.units.bytes,None)
    fitsBlock(Vector(verifiedRow(NativeHead(r.target,Long.MaxValue,utf8(new UUID(0,0).toString)))),config.units.bytes,None)
    fitsBlock(CompleteRows.sized(r),config.units.bytes,None)
    val transition = new UUID(0L,0L)
    fitsBlock(Vector(data(Negative,r.id.value.toString,DisabledAt(Cancelling(r.frozen,transition),Disabled(r.id,r.target,transition)))),config.units.bytes,None)
    val scratch = new ClickHouseTransferAuthority.Scratch(config.units,config.maxAnswerBytes,Vector.empty)
    ClickHouseAccounts.initialize(scratch)
    val fill = Progress(Sequence(Long.MaxValue-1),Phase.Fill(None)); val ready = Progress(fill.sequence.next,Phase.Ready)
    fitsBlock(scratch.values ++ Vector(data(State,ProgressKey,ready),data(Journal,slot(fill.sequence),Receipt(fill,ready,r.root,Vector.empty,0,0))),runBounds.bytes,None)
    val padding = families.iterator.map(ClickHouseTransferParts.tagBytes).max
    if (padding != 0) {
      // An empty part's actual cursor is not known before staging. Certify the full shared envelope and recheck each actual cursor.
      val max = capacity.valuesIterator.map(_.position).max + padding
      check(max <= runBounds.bytes / 3,Refusal.Limit)
      val at = fill.sequence
      val cursor = Continue(true,Some(slot(at) + "/" + slot(at)),runBounds.records-1,Some(Vector.fill(max)(0.toByte)),families.size,true).bytes
      val before = Progress(at,Phase.Link(Some(cursor))); val after = Progress(at.next,Phase.Link(Some(cursor)))
      fitsBlock(Vector(data(State,ProgressKey,after),data(State,RunningSeal,SealProgress(after.sequence,seal)),
        data(Journal,slot(at),Receipt(before,after,r.root,Vector.empty,0,0))),runBounds.bytes,None)
    }
  }
  /** Same grouping, proof, name, cursor and receipt encoders as the committing path, before its first intent.
    * Only attempt-specific fields are substituted: fixed-width stage IDs and a digest of the same width. */
  private def priceCopy(r: Reservation,expected: Progress,page: Page,items: Vector[Prepared]): (Long,Long) = try {
    val kind = expected.phase.asInstanceOf[Phase.Copy].kind
    check(items.iterator.map(_.frameBytes).sum <= runBounds.bytes,Refusal.Limit,Some(kind))
    val names = Vector.newBuilder[NamedStage]; val rows = Vector.newBuilder[Row]; var start = 0
    val table = scratchTable(kind)
    groups(items.map(_.value),kind).zipWithIndex.foreach { (batch,i) =>
      val coord = At(table.name,r.id.value.toString,slot(expected.sequence),sizedId)
      fitsBlock(Vector(data(Intent,coord.key,coord,Columns.empty.copy(s1 = r.binding.hex))),runBounds.bytes,Some(kind))
      val name = stageName(expected.sequence,i); val frames = batch.map(v => StageContent(utf8(v).size,r.root))
      val content = StageContent(frames.map(_.length).sum,r.root)
      rows += empty(Remaining,name).copy(columns = Columns.empty.copy(n1 = frames.size))
      rows += data(Named,name,StageProof(coord,kind,frames,content,items.slice(start,start+frames.size).map(_.keyId)),Columns.empty.copy(s1 = sizedId,n1 = frames.size))
      names += NamedStage(content,utf8(sizedId),utf8(name))
      frames.zipWithIndex.foreach { (f,j) =>
        val p = items(start); start += 1
        rows ++= ClickHouseTransferStage.locators(p,name,j,f.digest,f.length)
        ClickHouseTransferStage.obligationsAt(r.binding,p.row).foreach(o => rows += ClickHouseTransferBlocks.start(o))
        if (kind == LogicalKind.Enrollment) rows ++= ClickHouseTransferAuthority.item(p.row,deployment.directory,config.units,config.maxAnswerBytes).rows.map(enrollmentClaim)
      }
    }
    items.collect { case Prepared(b: Record.ValueBlock,_,_,_) => b }.groupBy(b => b.parent -> b.field).values.foreach { bs =>
      val b = bs.last; val o = ImportClosure.BlockObligation(r.binding,b.parent,b.field,valueForm(b.parent.kind,b.field),ValueRef(Long.MaxValue,r.root))
      rows += ClickHouseTransferBlocks.state(o,b.offset+b.bytes.size,Some(ImportClosure.begin(o).sha))
    }
    if (items.nonEmpty) rows += empty(KindSpan,kind.toString)
    // A file-placed archive installs its ready root with the first receipt, whether that page is empty or not.
    if (expected == Progress.Initial) control.foreach(c => rows += c.rootProduct(r))
    val next = Progress.copied(expected,page.next)
    rows += data(State,ProgressKey,next); rows += data(Journal,slot(expected.sequence),Receipt(expected,next,r.root,names.result(),items.size,items.iterator.map(_.value.length.toLong).sum))
    fitsBlock(rows.result(),runBounds.bytes,Some(kind))
  } catch { case TransferFailure(code,kind,None) if items.nonEmpty => throw TransferFailure(code,kind,Some(rangeOf(key(items.last.row)))) }
  private def stageFits(value: String): Boolean = {
    // Fixed scratch coordinates (UUID, sequence, fresh clock/UUID, UInt32 ordinal) and JSON field names.
    val bytes = Measure.json(value)
    value.length <= Content.BatchCharacters && bytes <= config.maxAnswerBytes / 2L && bytes + Measure.HeaderBytes <= config.units.rowJson
  }
  private def groups(rows: Vector[String], kind: LogicalKind): Vector[Vector[String]] = {
    val groups = Vector.newBuilder[Vector[String]]
    var batch = Vector.empty[String]
    var chars = 0L
    var bytes = 0L
    rows.foreach { row =>
      check(stageFits(row), Refusal.Limit, Some(kind))
      val size = Measure.json(row) + Measure.HeaderBytes
      if (batch.nonEmpty && (chars + row.length > Content.BatchCharacters || bytes + size > config.maxAnswerBytes / 2L || batch.size >= Content.BatchRows)) {
        groups += batch; batch = Vector.empty; chars = 0L; bytes = 0L
      }
      batch :+= row; chars += row.length; bytes += size
    }
    if (batch.nonEmpty) groups += batch
    groups.result()
  }
  private def stage(r: Reservation, expected: Progress, kind: LogicalKind, rows: Vector[String]): IO[(NativeStage, StageProof, Long)] = for {
    opened <- boundary(engine.staging(_.open(scratchTable(kind), r.id.value.toString, slot(expected.sequence))), Some(kind))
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
    unit.page.records.filterNot(record => supported(record.kind)).headOption.foreach(record => throw TransferFailure(Refusal.InvalidRecord,Some(record.kind),Some(rangeOf(key(record)))))
    if (unit.page.records.nonEmpty) requireSupported(kind)
    unit.check(runBounds)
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
      result <- prior.fold(control.fold(IO.unit)(_.provide(r)) *> IO.defer {
        val projected = unit.page.records.map(ClickHouseTransferStage.prepare(_,r.binding,owner))
        priceCopy(r,expected,unit.page,projected)
        val payload = groups(projected.map(_.value), kind)
        for {
          stages <- payload.traverse(stage(r, expected, kind, _))
          _ <- write({ raw =>
            importing(raw, r); check(accepted(raw, r), Refusal.NotReady)
            receipt(raw, r, expected.sequence) match {
              case Some(old) => replay(old); ()
              case None =>
                fresh(raw, r, expected)
                val view = new TransferChanges(raw, () => ())
                var at = 0
                val locs = stages.zipWithIndex.flatMap { case ((_,proof,_),i) =>
                  val name = stageName(expected.sequence,i)
                  proof.frames.zipWithIndex.flatMap { (frame,j) =>
                    val p = projected(at); at += 1
                    ClickHouseTransferStage.locators(p,name,j,frame.digest,frame.length)
                  }
                }
                val keys = locs.map(r => r.kind -> r.key)
                check(keys.distinct.size == keys.size,Refusal.Duplicate,Some(kind))
                ClickHouseTransferStage.keyPages(keys)(identity).foreach(chunk => check(view.getAll(chunk,Vector.empty).rows.forall(_.isEmpty),Refusal.Duplicate,Some(kind)))
                locs.foreach(view.put)
                projected.foreach { p => p.row match {
                  case b: Record.ValueBlock => ClickHouseTransferBlocks.advance(view,r.binding,b)
                  case other => ClickHouseTransferStage.obligationsAt(r.binding,other).foreach(o => view.put(ClickHouseTransferBlocks.start(o)))
                }}
                enrollmentKeys(view,kind,projected)
                at = 0
                val names = stages.zipWithIndex.map { case ((opened, s, _), i) =>
                  val key = s"${slot(expected.sequence)}/${slot(Sequence(i.toLong))}"
                  val proved = s.copy(keys = projected.slice(at,at+s.frames.size).map(_.keyId)); at += s.frames.size
                  val address = view.record(opened)
                  check(address == s.at.id, Refusal.JournalDivergence)
                  view.put(empty(Remaining,key).copy(columns = Columns.empty.copy(n1 = s.frames.size)))
                  view.put(data(Named, key, proved, Columns.empty.copy(s1 = address,n1 = s.frames.size)))
                  NamedStage(s.content, utf8(address), utf8(key))
                }
                if (projected.nonEmpty) {
                  val first = view.get(KindSpan,kind.toString).fold(expected.sequence.value)(_.columns.n1)
                  view.put(empty(KindSpan,kind.toString).copy(columns = Columns.empty.copy(n1 = first,n2 = expected.sequence.value)))
                }
                if (expected == Progress.Initial) control.foreach(_.install(view, r))
                record(view, Receipt(expected, unit.next, unit.digest, names, stages.map(_._1.rows).sum, stages.map(_._3).sum), runBounds.bytes, Some(kind))
            }
          }, Some(kind))
          written <- committed(r, expected.sequence).map(_.fold(refuse(Refusal.JournalGap))(replay))
        } yield written
      })(old => IO(replay(old)))
    } yield result
  }

  private def enrollmentClaim(row: Row): Row = data(Enrollment, claim(row.kind, row.key), row)

  private def enrollmentKeys(view: WriteView, kind: LogicalKind, prepared: Vector[Prepared]): Unit = {
    if (kind == LogicalKind.Enrollment && prepared.nonEmpty) {
      val projected = prepared.map(p => ClickHouseTransferAuthority.item(p.row,deployment.directory,config.units,config.maxAnswerBytes))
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

  private def content(view: ReadView, binding: Digest, key: String, proved: StageProof, start: Int, bounds: Bounds): Vector[Prepared] = {
    val s = proved.at
    val size = proved.frames.size
    val table = scratchTable(proved.kind)
    check(s.table == table.name && size <= Bounds.Production.records && start >= 0 && start < size, Refusal.InvalidBytes, Some(proved.kind))
    var room = bounds.bytes
    val frames = proved.frames.slice(start, start + bounds.records).takeWhile { frame =>
      val fits = frame.length > 0L && frame.length <= room
      if (fits) room -= frame.length
      fits
    }
    check(frames.nonEmpty, Refusal.Limit, Some(proved.kind))
    val end = start + frames.size
    val upper = if (end == size) "" else s" AND ordinal < $end"
    val query = SnapshotQuery(s"SELECT count() AS records FROM ${table.name} WHERE source = {source:String} AND namespace = {namespace:String} " +
      s"AND stage IN (SELECT s1 FROM named WHERE key = {record:String}) AND ordinal >= $start$upper",
      List(SnapshotTable("named", Named, key)), List("record" -> Parameter.Text(key), "source" -> Parameter.Text(s.source), "namespace" -> Parameter.Text(s.namespace)))
    check(view.select(query)(_.whole("records")) == Vector(frames.size.toLong), Refusal.InvalidBytes, Some(proved.kind))
    val fetched = view.staged(table, s.namespace, s.source, s.id, start.toLong, frames.size)
    check(fetched.size == frames.size, Refusal.InvalidBytes, Some(proved.kind))
    fetched.zip(frames).zipWithIndex.map {
      case ((StagedRow(o, List(StagedValue.Text(value))), frame), i) if o == start + i && stageDigest(Vector(value)) == frame => ClickHouseTransferStage.restore(value,proved.kind,binding,owner)
      case _ => throw TransferFailure(Refusal.InvalidBytes, Some(proved.kind))
    }
  }

  private def namedStage(view: ReadView, at: Continue): ClickHouseTransferControlWalk.Step =
    if (at.skip == 0 && at.more.isEmpty && !at.familyOnly) ClickHouseTransferControlWalk.next(view,ClickHouseTransferControlWalk.all(view),at.last)
    else ClickHouseTransferControlWalk.Found(at.last.flatMap(view.get(Named,_)).getOrElse(refuse(Refusal.JournalDivergence)))

  private def slice(view: ReadView, binding: Digest, row: Row, at: Continue, bounds: Bounds): (StageProof, Vector[Prepared], Continue) = {
    val proof = unpack[StageProof](row.body)
    check(row.columns.s1 == proof.at.id && supported(proof.kind), Refusal.InvalidBytes, Some(proof.kind))
    val items = content(view,binding,row.key,proof,at.skip,bounds)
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

  private def priorHead(view: ReadView,r: Reservation,expected: Progress): NativeHead = {
    val prior = receipt(view,r,Sequence(expected.sequence.value-1)).getOrElse(refuse(Refusal.JournalDivergence))
    check(prior.next == expected,Refusal.JournalDivergence); prior.evidence.asInstanceOf[CommitEvidence.ClickHouse].head
  }
  /** The chain of intent commits starts at the preceding receipt. No arbitrary intervening head can extend it. */
  private def requireHead(view: ReadView,r: Reservation,expected: Progress,allowIntents: Boolean): Unit = {
    val prev = priorHead(view,r,expected); val current = at(r.target,view)
    if (prev != current) {
      val authorized = allowIntents && view.get(State,LastIntent).exists { last =>
        last.columns.n1 == expected.sequence.value && last.columns.s1 == prev.identity.hex &&
          exact(r.target,native.event(Intent,last.body,view.head)) == current
      }
      check(authorized,Refusal.TargetChanged)
    }
  }
  private def stageProduct(r: Reservation,expected: Progress,kind: LogicalKind,plan: ClickHouseTransferKindSeam.ProductInsert,bounds: Bounds): IO[ClickHouseTransferPromotion.Sent] = IO.defer {
    val table = plan.table; val room = ClickHouseTransferPromotion.wireRoom(table,plan.namespace,plan.source)
    val (content,frames,chars) = ClickHouseTransferPromotion.evidence(plan)
    check(owner(kind).tables.contains(table) && plan.rows.nonEmpty,Refusal.InvalidRecord,Some(kind))
    for {
      certified <- read(v => { importing(v,r); fresh(v,r,expected); requireHead(v,r,expected,true)
        peak(v,kind).tables.getOrElse(table.name,throw TransferFailure(Refusal.Limit,Some(kind))) })
      _ <- IO { check(plan.rows.size <= certified.rows && chars <= certified.characters && content.length <= bounds.bytes.min(certified.bytes) &&
        frames.forall(f => f.length <= certified.largest && f.length + room <= config.units.rowJson) &&
        BigInt(content.length)+BigInt(room)*frames.size <= bounds.bytes &&
        ClickHouseTransferPromotion.verifiable(table,frames.size,content.length,config.maxAnswerBytes),Refusal.Limit,Some(kind)) }
      opened <- boundary(engine.staging(_.open(table,plan.namespace,plan.source)),Some(kind))
      coord = At(table.name,plan.namespace,plan.source,opened.id)
      _ <- write({ v => importing(v,r); fresh(v,r,expected); requireHead(v,r,expected,true)
        val changes = promotionIntent(r,coord,expected.sequence,priorHead(v,r,expected).identity)
        fitsBlock(changes,bounds.bytes.min(certified.intent),Some(kind)); check(changes.forall(RawFiles.maxControlLine(_) <= certified.line),Refusal.Limit,Some(kind)); changes.foreach(v.put)
      },Some(kind))
      _ <- boundary(IO.blocking(opened.insert(plan.rows)),Some(kind))
    } yield ClickHouseTransferPromotion.Sent(plan,opened,StageProof(coord,kind,frames,content),chars,certified.reference)
  }
  private def peak(v: ReadView,kind: LogicalKind): Peak = unpack[Map[String,Peak]](lookup(v,State,Capacity).body)
    .getOrElse(kind.toString,throw TransferFailure(Refusal.ManifestMismatch))

  def fill(r: Reservation, expected: Progress, requested: Bounds): IO[JournalEntry] = {
    val bounds = Bounds(requested.records.min(runBounds.records),requested.bytes.min(runBounds.bytes))
    def step(sent: Vector[ClickHouseTransferPromotion.Sent]): IO[Unit] = write({ raw =>
      importing(raw,r); check(accepted(raw,r),Refusal.NotReady)
      receipt(raw,r,expected.sequence) match {
        case Some(old) => check(old.expected == expected && (expected.phase.isInstanceOf[Phase.Link] || expected.phase.isInstanceOf[Phase.Fill]), Refusal.JournalDivergence)
        case None => fresh(raw,r,expected)
          val view = new TransferChanges(raw,() => refuse(Refusal.NotImporting))
          val change = maintenance(view,r,expected,bounds,sent)
          val next = Progress.maintained(expected,change.after)
          val digest = TheJournal.maintenanceDigest(r,expected,change.after,change.digest)
          val names = sent.map(ClickHouseTransferPromotion.reference(view,_))
          val ceiling = change.kind.map(peak(view,_))
          val bytes = ceiling.fold(bounds.bytes)(cap => bounds.bytes.min(cap.bytes * change.focus))
          val versions = ceiling.fold(config.units.rows.toLong)(cap => cap.versions * change.focus)
          record(view,Receipt(expected,next,digest,names,sent.map(_.stage.rows).sum,sent.map(_.characters).sum,sent.map(_.proof)),bytes,change.kind,versions)
      }
    },None)
    // What a file-placed archive validates, links and promotes it reads from its directory, inside ONE borrow of it.
    def work: IO[JournalEntry] = for {
      id <- physicalTarget; _ <- IO(pins(r,id)); _ <- approve(r)
      _ <- step(Vector.empty).handleErrorWith {
        case need: ClickHouseTransferPromotion.Required => need.inserts.traverse(stageProduct(r,expected,need.kind,_,bounds)).flatMap(step)
        case e => IO.raiseError(e)
      }
      done <- committed(r,expected.sequence).map(_.getOrElse(refuse(Refusal.JournalGap)))
    } yield done
    control.fold(work)(_.scoped(r)(work))
  }

  private def maintenance(view: TransferChanges,r: Reservation,expected: Progress,bounds: Bounds,sent: Vector[ClickHouseTransferPromotion.Sent]): Transition = expected.phase match {
    case Phase.Link(position) =>
      val pos = position.fold(Continue(true,None,0))(Continue.unpack)
      requireHead(view,r,expected,!pos.validating)
      val running = Option.when(pos.validating)(validationSeal(view,r,expected,position))
      val access = new ClickHouseTransferClosure(view,r.binding,bounds,owner,(key,proof,start,budget) => content(view,r.binding,key,proof,start,budget))
      def saved(next: Continue,evidence: StagedSeal,kind: Option[LogicalKind]): Transition = {
        view.put(data(State,RunningSeal,SealProgress(expected.sequence.next,evidence)))
        Transition(Some(next.bytes),Digest.hash(next.bytes ++ evidence.ordered.bytes ++ evidence.opaque.bytes ++ access.work().bytes),kind)
      }
      def coverage(i: Int,p: Option[Bytes],seal: StagedSeal): Transition = {
        if (i == families.size) {
          check(view.get(State,OpenBlocks).forall(_.columns.n1 == 0L),Refusal.InvalidBytes,Some(LogicalKind.ValueBlock))
          val committed = lookup(view,State,SourceSeal); check(committed.columns.s1 == r.binding.hex,Refusal.WrongReservation)
          check(seal == unpack[StagedSeal](committed.body),Refusal.ManifestMismatch)
          Transition(Some(Continue(false,None,0).bytes),Digest.hash(r.root.bytes ++ access.work().bytes),None)
        } else {
          val more = ClickHouseTransferParts.coverage(families(i),access,new ClickHouseTransfer.CheckedCoverage(p))
          check(more.isEmpty || p != more,Refusal.InvalidCursor)
          if (more.nonEmpty) {
            val limit = unpack[Map[String,Peak]](lookup(view,State,Capacity).body).valuesIterator.map(_.position).max +
              ClickHouseTransferParts.tagBytes(families(i))
            check(more.get.size <= limit && more.get.size <= bounds.bytes,Refusal.Limit)
          }
          if (more.isEmpty && i+1 == families.size) coverage(i+1,None,seal)
          else saved(Continue(true,None,0,more,if (more.nonEmpty) i else i+1),seal,None)
        }
      }
      if (pos.coverage >= 0) coverage(pos.coverage,pos.more,running.get)
      else namedStage(view,pos) match {
        case ClickHouseTransferControlWalk.Skipped(last) =>
          val next = pos.copy(last = Some(last)); if (pos.validating) saved(next,running.get,None) else Transition(Some(next.bytes),r.root,None)
        case ClickHouseTransferControlWalk.Found(row) =>
          val proof = unpack[StageProof](row.body); val kind = proof.kind
          val cap = peak(view,kind)
          val packing = Vector(bounds.records.toLong,config.units.rows / cap.versions,bounds.bytes.min(config.units.bytes) / cap.bytes,
            bounds.bytes / cap.readBytes).min.max(1L).toInt
          val readBounds = Bounds(if (cap.batch) packing else 1,bounds.bytes)
          val (_,items,next) = slice(view,r.binding,row,pos,readBounds); var cursor = next.copy(more = None,familyOnly = false)
          var seal = running.getOrElse(StagedSeal.empty); var planSeen = false
          if (pos.validating && !pos.familyOnly) access.prime(items)
          items.zipWithIndex.foreach { (p,i) =>
            val ordinal = pos.skip+i
            check(proof.keys.lift(ordinal).contains(p.keyId),Refusal.InvalidBytes,Some(kind))
            def partial(more: Option[Bytes],familyOnly: Boolean): Unit = {
              check(items.size == 1 && more.forall(m => m.size <= cap.position && m.size <= bounds.bytes),Refusal.Limit,Some(kind)); cursor = pos.copy(last = Some(row.key),skip = ordinal,more = more,familyOnly = familyOnly)
            }
            if (pos.validating) {
              access.focus(p); if (!pos.familyOnly) access.validate(view,p,row.key,ordinal)
              val groupStep = kind != LogicalKind.ValueBlock && owner(kind).groups.contains(kind)
              if (groupStep && !pos.familyOnly) partial(None,true)
              else {
                val more = if (kind == LogicalKind.ValueBlock) None else owner(kind).validate(access,p.row,pos.more)
                if (more.nonEmpty) partial(more,true) else seal = seal.add(p.row)
              }
            } else if (view.get(Index,p.keyId).nonEmpty) {
              requireSupported(kind); check(kind != LogicalKind.ValueBlock,Refusal.InvalidBytes,Some(kind)); access.focus(p)
              val plan = owner(kind).promote(view,access,p.row,pos.more)
              check(plan.inserts.size <= cap.count,Refusal.Limit,Some(kind))
              val siblings = ClickHouseTransferPromotion.checkConsumption(view,access,p,plan,cap.erasures(key(p.row)),owner)
              if (plan.inserts.nonEmpty && sent.isEmpty) throw ClickHouseTransferPromotion.Required(plan.inserts,kind)
              // Replan before naming: the inputs are rechecked in this installing unit, not reused from the planning read.
              check(plan.inserts == sent.map(_.plan),Refusal.TargetChanged,Some(kind)); planSeen = true
              val stages = sent.map { s =>
                val actual = view.staged(s.plan.table,s.stage.namespace,s.stage.source,s.stage.id,0L,s.plan.rows.size+1)
                check(actual.size == s.plan.rows.size,Refusal.InvalidBytes,Some(kind))
                val (content,frames,_) = ClickHouseTransferPromotion.evidence(s.plan.copy(rows = actual))
                check(content == s.proof.content && frames == s.proof.frames,Refusal.InvalidBytes,Some(kind))
                Acknowledged(s.stage.table,s.stage.namespace,s.stage.source,view.record(s.stage))
              }
              plan.install(ClickHouseTransferPromotion.products(view),stages)
              ClickHouseTransferPromotion.consume(view,access,p,siblings,plan.more.isEmpty,owner)
              if (plan.more.nonEmpty) partial(plan.more,false)
            }
          }
          check(sent.isEmpty || planSeen,Refusal.TargetChanged)
          // Siblings consumed by the family can release the rest of the physical name.
          if (!pos.validating && view.get(Named,row.key).isEmpty) cursor = cursor.copy(skip = 0)
          if (pos.validating) saved(cursor,seal,Some(kind)).copy(focus = items.size) else Transition(Some(cursor.bytes),Digest.hash(access.work().bytes ++ cursor.bytes),Some(kind),items.size)
        case ClickHouseTransferControlWalk.End if pos.validating => coverage(0,None,running.get)
        case ClickHouseTransferControlWalk.End => Transition(None,r.root,None)
      }
    case Phase.Fill(None) =>
      requireHead(view,r,expected,false)
      check(ClickHouseTransferAuthority.epochs(view).nonEmpty,Refusal.MissingLink,Some(LogicalKind.Epochs)); ClickHouseAccounts.initialize(view)
      Transition(None,Digest.hash(utf8("authority-fill")),None)
    case _ => refuse(Refusal.NotImporting)
  }
  def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = for {
    endpoint <- physicalTarget
    laid <- boundary(engine.laidOut, None)
    // One point read: kind Negative, exact key id.value.toString, not a scan of all negatives.
    saved <- if (laid.control && laid.incarnation) read { view => negative(view, id).map { n =>
      check(n.cancelling.frozen.request.id == id && n.receipt.id == id &&
        n.cancelling.frozen.request.successor == endpoint && n.receipt.target == endpoint, Refusal.Disabled)
      NegativeDecision(n.cancelling,n.receipt)
    }} else IO.pure(None)
  } yield saved
  def disable(cancelling: Cancelling): IO[Disabled] = for {
    id <- physicalTarget
    _ <- IO(check(cancelling.frozen.request.successor == id, Refusal.WrongReservation))
    freeze = cancelling.frozen.request.id
    prior <- standing(Some(freeze))
    _ <- prior match {
      case TargetStanding.Empty(_) => boundary(engine.createTables(ordinaryTables(Vector.empty)), None)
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
    // A file-placed archive is proved against the real directory inventory at the head that was read back, fresh at every
    // call and before Verified is written: no witness of another export path stands in for it.
    _ <- before.fold(inspectReserved(r, observed.readHead) *> control.fold(IO.unit)(_.verify(r, observed.readHead, engine)) *> write({ view =>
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
    // The one decision this call may deliver: the stored one, with its own historical head, and no other.
    def same(saved: Complete): Complete = {
      check(saved.verified == verified && saved.retirement == retirement && saved.handoff == root, Refusal.WrongRetirement); saved
    }
    for {
      id <- physicalTarget
      _ <- IO {
        pins(r, id)
        check(retirement.reservation == r && retirement.verified == verified, Refusal.WrongRetirement)
        // A Store placement brings no hand-off; a Files placement brings exactly the one derived from its binding and
        // this retirement. Deriving it proves no commit: the decision below does.
        check(r.placement match {
          case Placement.Store => root.isEmpty
          case Placement.Files(binding) => root.contains(RootAuthority.handoff(binding, retirement))
        }, Refusal.RootAuthority)
      }
      prior <- read { view => matching(view, r, files = true); readStanding(view, id, Some(r.id)) }
      result <- prior match {
        case Some(TargetStanding.Complete(saved)) => IO(same(saved))
        case Some(TargetStanding.Verified(saved)) if saved == verified => for {
          _ <- write({ view =>
            matching(view, r, files = true)
            check(view.get(CompleteEvent, Archive).isEmpty && verifiedAt(view, r).contains(verified), Refusal.WrongRetirement)
            check(at(id, view) == verified.verifiedHead, Refusal.TargetChanged)
            CompleteRows(r, CompleteAt(retirement.transition, root.map(_.transition))).foreach(view.put)
          }, None)
          done <- read { view => readStanding(view, id, Some(r.id)) match {
            case Some(TargetStanding.Complete(saved)) => same(saved)
            case _ => refuse(Refusal.NotReady)
          }}
        } yield done
        case _ => IO.raiseError(TransferFailure(Refusal.WrongRetirement))
      }
    } yield result
  }

  def exporting[A](requested: Bounds)(work: ExportView => IO[A]): IO[A] = {
    val bounds = Bounds(requested.records.min(runBounds.records),requested.bytes.min(runBounds.bytes))
    for {
    id <- physicalTarget
    seen <- read[(ExportWitness.Target, Boolean)] { view =>
      val r = reservation(view.get(State, Archive).getOrElse(refuse(Refusal.NotReady)))
      pins(r, id); matching(view, r)
      check(view.get(CompleteEvent, Archive).isEmpty && progress(view).phase == Phase.Ready, Refusal.NotReady)
      ExportWitness.Target(r, at(id, view)) -> verifiedAt(view, r).nonEmpty
    }
    fixed = seen._1
    view = new ExportView {
      val witness: ExportWitness = fixed
      private def checked[B](run: ReadView => B): IO[B] = physicalTarget.flatMap(id => read { view =>
        check(id == fixed.head.target, Refusal.TargetChanged)
        matching(view, fixed.reservation); check(at(id, view) == fixed.head, Refusal.TargetChanged)
        run(view)
      })
      def requireUnchanged: IO[Unit] = checked(_ => ())
      def validateClosure: IO[Unit] = families.traverse_ { family =>
        def loop(pos: Option[Bytes]): IO[Unit] = checked { view =>
          val more = family.checkProducts(view,fixed,pos,bounds)
          check(more.isEmpty || more != pos,Refusal.InvalidCursor); more
        }.flatMap(_.fold(IO.unit)(next => IO.defer(loop(Some(next)))))
        loop(None)
      }
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = families.collectFirst { case f: ClickHouseTransferKindSeam.FileWindows => f } match {
        case Some(f) => checked { view =>
          check(offset >= 0 && length >= 0 && length <= BlockBytes && length <= bounds.bytes,Refusal.Limit,Some(LogicalKind.File))
          val bytes = f.fileWindow(view,fixed,file,offset,length); check(bytes.size == length,Refusal.InvalidBytes,Some(LogicalKind.File)); bytes
        }
        case None => IO.raiseError(TransferFailure(Refusal.InvalidRecord,Some(LogicalKind.File)))
      }
      private val built = new AtomicReference[Option[ClickHouseTransferBlocks.Directory]](None)
      private def directory: IO[ClickHouseTransferBlocks.Directory] = IO.defer { built.get().fold {
        val d = new ClickHouseTransferBlocks.Directory(runBounds)
        registered.keysIterator.filter(k => Manifest.ValueField.values.exists(f => scala.util.Try(valueForm(k,f)).isSuccess)).toVector.sortBy(_.id).traverse_ { k =>
          def loop(pos: Option[Cursor]): IO[Unit] = page(k,pos).flatMap { p =>
            p.records.foreach(v => ClickHouseTransferStage.obligationsAt(fixed.reservation.binding,v).sortBy(_.field.ordinal).foreach(d.add))
            p.next.fold(IO.unit)(n => IO.defer(loop(Some(n))))
          }
          loop(None)
        }.as(d).flatTap(d => IO(built.set(Some(d))))
      }(IO.pure) }
      def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = {
        after.foreach(_.check(kind,fixed.snapshot))
        if (kind == LogicalKind.ValueBlock) directory.flatMap(d => checked(view => d.page(after,fixed,bounds,(o,n) => owner(o.parent.kind).productBlock(view,fixed,o,n))))
        else checked { view =>
          val p = registered.get(kind).fold(Page(Vector.empty,None))(_.page(view,fixed,kind,after,bounds)); p.check(kind,after,fixed.snapshot,bounds); p
        }
      }

    }
    // The readback of a file-placed archive reads its directory, inside ONE borrow of it. The post-Verified observation
    // of the head (before the retirement, the hand-off and the completion) reads nothing of it and opens none.
    result <- control.filter(_ => !seen._2).fold(work(view))(_.scoped(fixed.reservation)(work(view)))
    } yield result
  }

}

private[chronicle] object ClickHouseTransfer {
  /** The source's deployment binding must name the same declaration used for the target's role projection. */
  def deploymentWitness(declaration: chronicle.ArchiveDeclaration): Digest = ClickHouseTransferAuthority.deployment(declaration).identity

  private[clickhouse] final class CheckedCoverage private[ClickHouseTransfer](val position: Option[Bytes])

  private[clickhouse] trait FrozenAdmission extends ClickHouseTransferKindSeam {
    def admitFrozen(source: ExportView, manifest: SealedManifest): IO[FrozenPlan]
  }
  private[clickhouse] trait FrozenPlan {
    def cost(row: Record, source: ClickHouseTransferKindSeam.FrozenRecord): IO[ClickHouseTransferKindSeam.Cost]
    def finish: IO[Unit] = IO.unit
  }
  private final class ScopedCost(delegate: ClickHouseTransferKindSeam, plan: FrozenPlan) extends ClickHouseTransferKindSeam {
    export delegate.{family, kinds, tables, groups, stage, restore, validate, coverage, promote, page, productBlock, checkProducts}
    export plan.cost
  }

  /** The one default composition. The Search family is registered here once, with the command's trusted indexing
    * default; heads, pieces and admission are never registered again beside it. */
  private[clickhouse] def installed(declaration: chronicle.ArchiveDeclaration, config: EngineConfig, native: Physical,
    bounds: Bounds, indexingDefault: Boolean): Vector[ClickHouseTransferKindSeam] = ClickHouseTransferParts.compose(Vector(
    new ClickHouseTransferWorkQueueImport(declaration, config, bounds),
    new ClickHouseTransferWorkAccepted(config, bounds),
    new ClickHouseTransferWorkCohorts(declaration, config, bounds),
    new ClickHouseTransferRegistryImport(declaration, config, bounds),
    new ClickHouseTransferSpaceChanges(config, bounds),
    new ClickHouseTransferArchiveImport(native, config, bounds),
    new ClickHouseTransferUploadsImport(config, bounds),
    new ClickHouseTransferPublicationCoreImport(config, bounds),
    new ClickHouseTransferPublicationTags(config, bounds),
    new ClickHouseTransferPublicationPayload(config, bounds),
    new ClickHouseTransferPublicationPieces(declaration, config, bounds),
    ClickHouseTransferSearchDispatch(declaration, indexingDefault, config, bounds),
  ))

  /** The default composition of a file-placed archive: the Store's, with the Files Archive part (`control`, which carries
    * the loan of the directory or none) in place of the Store's Archive family, and the dependent families reading
    * revisions through that part's parents. It differs from the Store's composition in exactly that part, and so does its
    * run identity: a Store run is not a Files run and neither is recognized as the other. */
  private[clickhouse] def installedFiles(declaration: chronicle.ArchiveDeclaration, config: EngineConfig, bounds: Bounds,
    indexingDefault: Boolean, control: ClickHouseTransferFilesControl): Vector[ClickHouseTransferKindSeam] = {
    val parents = control.parents
    ClickHouseTransferParts.compose(Vector(
      ClickHouseTransferWorkQueueImport.files(declaration, config, bounds, parents),
      new ClickHouseTransferWorkAccepted(config, bounds),
      new ClickHouseTransferWorkCohorts(declaration, config, bounds),
      new ClickHouseTransferRegistryImport(declaration, config, bounds),
      new ClickHouseTransferSpaceChanges(config, bounds),
      control,
      ClickHouseTransferUploadsImport.files(config, bounds, parents),
      ClickHouseTransferPublicationCoreImport.files(config, bounds, parents),
      new ClickHouseTransferPublicationTags(config, bounds),
      ClickHouseTransferPublicationPayload.files(config, bounds, parents),
      ClickHouseTransferPublicationPieces.files(declaration, config, bounds, parents),
      ClickHouseTransferSearchDispatch.files(declaration, indexingDefault, config, bounds, parents),
    ))
  }
  private def filesComposition(declaration: chronicle.ArchiveDeclaration, config: EngineConfig, bounds: Bounds, indexingDefault: Boolean,
    binding: RootBinding, loan: Option[RootLoan])(native: Physical): Vector[ClickHouseTransferKindSeam] =
    installedFiles(declaration, config, bounds, indexingDefault, new ClickHouseTransferFilesControl(binding, loan, native, config, bounds))
  private def composition(declaration: chronicle.ArchiveDeclaration, config: EngineConfig, bounds: Bounds, indexingDefault: Boolean,
    placement: Placement)(native: Physical): Vector[ClickHouseTransferKindSeam] = placement match {
    case Placement.Store => installed(declaration, config, native, bounds, indexingDefault)
    case Placement.Files(binding) => filesComposition(declaration, config, bounds, indexingDefault, binding, None)(native)
  }

  /** Open the engine and its offline reader at one configured endpoint, with the complete default composition of the
    * selected placement. `indexingDefault` is the trusted default of the command's authority: it is never read from rows.
    * A Files placement opens here WITHOUT the loan of its directory: this entrance observes (standings, the negative
    * decision, Disable and the exact Complete) and refuses every step that reads the directory, `Placement`. */
  def resource(config: EngineConfig, declaration: chronicle.ArchiveDeclaration, placement: Placement, accountKey: Digest,
    adoption: Digest, policy: Digest, bounds: Bounds, indexingDefault: Boolean): Resource[IO, StoreImport] =
    assembled(config, declaration, placement, accountKey, adoption, policy, bounds)(composition(declaration, config, bounds, indexingDefault, placement))

  /** The entrance of a file-placed transfer: the same importer, with the loan of the held directory, which every step that
    * reads it takes per operation, through the command's frozen interface. Every argument is the caller's. */
  def filesResource(config: EngineConfig, declaration: chronicle.ArchiveDeclaration, binding: RootBinding, accountKey: Digest,
    adoption: Digest, policy: Digest, bounds: Bounds, indexingDefault: Boolean, loan: RootLoan): Resource[IO, StoreImport] =
    assembled(config, declaration, Placement.Files(binding), accountKey, adoption, policy, bounds)(
      filesComposition(declaration, config, bounds, indexingDefault, binding, Some(loan)))

  /** [[filesResource]] over an engine and reader the caller made (a wire that injects faults). */
  private[clickhouse] def filesOver(engine: ClickHouseEngine, native: Physical, config: EngineConfig, declaration: chronicle.ArchiveDeclaration,
    binding: RootBinding, accountKey: Digest, adoption: Digest, policy: Digest, bounds: Bounds, indexingDefault: Boolean,
    loan: RootLoan): IO[ClickHouseTransfer] =
    opened(engine, native, config, declaration, Placement.Files(binding), accountKey, adoption, policy, bounds,
      filesComposition(declaration, config, bounds, indexingDefault, binding, Some(loan))(native))

  /** The run identity of the composition of a file-placed archive, as its importer stores and compares it. */
  private[clickhouse] def filesIdentity(engine: ClickHouseEngine, native: Physical, config: EngineConfig, declaration: chronicle.ArchiveDeclaration,
    binding: RootBinding, accountKey: Digest, adoption: Digest, policy: Digest, bounds: Bounds, indexingDefault: Boolean): String =
    new ClickHouseTransfer(engine, native, config, declaration, Placement.Files(binding), accountKey, adoption, policy, bounds,
      filesComposition(declaration, config, bounds, indexingDefault, binding, None)(native)).runIdentity

  /** The same opening with a composition the caller names: for isolated slices of tests, which are not a default. */
  private[clickhouse] def assembled(config: EngineConfig, declaration: chronicle.ArchiveDeclaration, placement: Placement, accountKey: Digest,
    adoption: Digest, policy: Digest, bounds: Bounds)(compose: Physical => Vector[ClickHouseTransferKindSeam]): Resource[IO, StoreImport] = for {
    engine <- ClickHouseEngine.resource(config)
    wire <- Resource.fromAutoCloseable(IO(HttpWire(config.endpoint, config.connectTimeout, config.maxAnswerBytes)))
    client = new ponygirls.clickhouse.ClickHouseClient(wire, config.endpoint.database, config.statements, () => UUID.randomUUID().toString)
    native = new Physical(client, config.endpoint.database, config.units)
    transfer <- Resource.eval(opened(engine, native, config, declaration, placement, accountKey, adoption, policy, bounds, compose(native)))
  } yield transfer

  /** The default composition over an engine and reader the caller made (a wire that injects faults): the same
    * construction and the same reopening check as `resource`. */
  private[clickhouse] def over(engine: ClickHouseEngine, native: Physical, config: EngineConfig, declaration: chronicle.ArchiveDeclaration,
    placement: Placement, accountKey: Digest, adoption: Digest, policy: Digest, bounds: Bounds, indexingDefault: Boolean): IO[ClickHouseTransfer] =
    opened(engine, native, config, declaration, placement, accountKey, adoption, policy, bounds, composition(declaration, config, bounds, indexingDefault, placement)(native))

  private def opened(engine: ClickHouseEngine, native: Physical, config: EngineConfig, declaration: chronicle.ArchiveDeclaration,
    placement: Placement, accountKey: Digest, adoption: Digest, policy: Digest, bounds: Bounds,
    extensions: Vector[ClickHouseTransferKindSeam]): IO[ClickHouseTransfer] =
    IO(new ClickHouseTransfer(engine, native, config, declaration, placement, accountKey, adoption, policy, bounds, extensions)).flatTap(_.inspectReopen)

  private[clickhouse] object CompleteRows {
    import ClickHouseTransferRows.{given, *}
    private val SizedId = new UUID(0L, 0L) // textual width of either real transition UUID
    def apply(r: Reservation, done: CompleteAt): Vector[Row] = Vector(data(CompleteEvent, Archive, done),
      state(r, serving = true), LayoutRow.row(ChronicleKinds.LayoutVersion))
    /** The block of r's completion at the width of the real one: a Files placement brings a hand-off, a Store none. */
    def sized(r: Reservation): Vector[Row] =
      apply(r, CompleteAt(SizedId, r.placement match { case Placement.Store => None; case _: Placement.Files => Some(SizedId) }))
    def fits(r: Reservation, view: WriteView): Boolean = {
      val rows = sized(r)
      rows.size + 1 <= view.unitLimits.rows && rows.iterator.map(Measure.of).sum + Measure.HeaderBytes <= view.unitLimits.bytes &&
        rows.forall(RawFiles.maxControlLine(_) <= view.unitLimits.rowJson)
    }
  }
  private final case class CertifiedAdmission(admission: Admission, evidence: ClickHouseTransferRows.StagedSeal,
    capacity: Map[String,ClickHouseTransferRows.Peak], retained: Vector[Int])
  final case class PhysicalCatalog(target: TargetId, names: Vector[String], unexpected: Boolean)
  final case class Transition(after: Option[Bytes], digest: Digest, kind: Option[LogicalKind],focus: Int = 1)
  val EnrollmentRows = Bounds.Production.records
  /** The tables that the physical catalogue admits in one database (`RuntimeInventory`'s own limit, which it does not export: the
    * largest plan that is admitted is carried to its end by the importer's suites, and one more is refused). */
  val PhysicalTables = 1024
  /** What a database holds besides the importer's tables: the control and the incarnation registration. */
  val ControlTables = 2
  final case class Continue(validating: Boolean,last: Option[String],skip: Int,more: Option[Bytes] = None,coverage: Int = -1,familyOnly: Boolean = false) {
    def bytes: Bytes = utf8(s"${if (validating) "v" else "p"};${last.getOrElse("")};$skip;$coverage;${if (familyOnly) 1 else 0};" +
      more.fold("-")(b => java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(b.toArray)))
  }
  object Continue {
    def unpack(bytes: Bytes): Continue = try new String(bytes.toArray,UTF_8).split(";",-1).toList match {
      case mode :: name :: ordinal :: family :: step :: tail :: Nil if Set("v","p")(mode) =>
        val p = Continue(mode == "v",Option.when(name.nonEmpty)(name),ordinal.toInt,Option.unless(tail == "-")(java.util.Base64.getUrlDecoder.decode(tail).toVector),family.toInt,step == "1")
        if (p.skip < 0 || p.skip >= Bounds.Production.records || p.bytes != bytes) throw TransferFailure(Refusal.InvalidCursor); p
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    } catch { case scala.util.control.NonFatal(_) => throw TransferFailure(Refusal.InvalidCursor) }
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

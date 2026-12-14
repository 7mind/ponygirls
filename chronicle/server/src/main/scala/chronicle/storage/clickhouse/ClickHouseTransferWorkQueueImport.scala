package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.ArchiveDeclaration
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{Codec, Json}
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, Parameter, ReadView, StagedTable}

/** Two entrances. `new ClickHouseTransferWorkQueueImport(declaration, config, bounds)` serves a database archive and
  * refuses a directory reservation; [[ClickHouseTransferWorkQueueImport.files]] takes the parents of the ONE selected
  * directory placement and reservation, and serves exactly that archive. */
private[clickhouse] final class ClickHouseTransferWorkQueueImport private (declaration: ArchiveDeclaration, config: EngineConfig,
  bounds: Bounds, parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  def this(declaration: ArchiveDeclaration, config: EngineConfig, bounds: Bounds) = this(declaration, config, bounds, None)
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseTransferWorkQueue as Queue
  import ClickHouseTransferWorkQueueScan as Scan
  import ClickHouseTransferWorkQueueImport.*
  import ChronicleKinds.{Job, JobSrc, JobKey, JobQ, Src, Rev, Profile, User}

  val family = FamilyOrder.Work
  val kinds = Set(Logical.Job, Logical.Collector)
  val tables = Vector.empty[StagedTable]
  val groups = Map.empty[Logical, GroupLimit]
  private val authority = new ClickHouseTransferAuthority(ClickHouseTransferAuthority.deployment(declaration), config, bounds)

  def stage(row: Record): NativeRow = row match {
    case r: Record.Job =>
      jobFacts(r)
      // The owner-qualified mirror is derived only after resolving the source. It cannot collide
      // independently of the primary Job UUID. The coordinate index *can*, so claim it in scratch.
      val ids = Vector(NativeIdentity(Job.name, Job.key(r.job)), NativeIdentity(JobSrc.name, JobSrc.key(r.revision.session, r.job)),
        NativeIdentity(JobKey.name, JobKey.key(r.revision.session, r.revision.revision, r.profile))) ++
        Option.when(r.state == JobState.Queued)(NativeIdentity(JobQ.name, JobQ.key(r.job)))
      NativeRow(jobs(r), ids)
    case r: Record.Collector =>
      val plan = Queue.prepareCollector(r)
      NativeRow(collectors(r), plan.identities)
    case _ => refuse(key(row), Refusal.InvalidRecord)
  }

  def restore(kind: Logical, native: Json): Record = {
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidBytes, Some(kind))
    kind match {
      case Logical.Job => jobs.decodeJson(native).getOrElse(bad())
      case Logical.Collector => collectors.decodeJson(native).getOrElse(bad())
      case _ => bad()
    }
  }

  private def admitted(plan: Queue.Plan): Queue.Plan = {
    plan.admit(config.units)
    plan.admitRead(config.maxAnswerBytes)
    plan
  }

  def cost(r: Record, input: FrozenRecord): IO[Cost] = IO.defer(refuse(key(r), Refusal.NotReady))

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val snapshot = source.witness.snapshot
    val jobsPresent = manifest.kinds(Logical.Job.ordinal).count != 0L
    val reportsPresent = manifest.kinds(Logical.Collector.ordinal).count != 0L
    // Both directory kinds have the Registry's independently proved census limit. Keep only
    // keys and staged frame lengths, never descriptors, credentials or other parent bodies.
    def directory(kind: Logical, enabled: Boolean, frame: Record => Long): IO[Map[Key, Long]] = {
      val seal = new KindAccumulator(kind)
      def more(after: Option[Cursor], seen: Map[Key, Long]): IO[Map[Key, Long]] = source.page(kind, after).flatMap { page =>
        IO {
          page.check(kind, after, snapshot, bounds)
          page.records.foldLeft(seen) { (found, r) =>
            val k = key(r)
            check(k, found.size < ClickHouseTransferRegistry.CensusRows, Refusal.Limit)
            check(k, !found.contains(k), Refusal.Duplicate)
            seal.add(r)
            found.updated(k, frame(r))
          }
        }.flatMap { found => page.next match {
          case Some(c) => IO.defer(more(Some(c), found))
          case None => IO {
            if (seal.finish() != manifest.kinds(kind.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(kind))
            found
          }
        }}
      }
      if (enabled) more(None, Map.empty) else IO.pure(Map.empty)
    }
    def frameSize(native: NativeRow): Long = {
      import ClickHouseTransferStage.{Frame, given}
      // Actual staging JSON, with two fixed-width digests instead of forcing a second wire hash.
      utf8(ClickHouseTransferRows.pack(Frame(snapshot.hex, snapshot.hex, native.document))).size.toLong
    }
    def archiveFrame(row: Record): Long = frameSize(ClickHouseTransferArchiveImportFrames.stage(row))
    def exact(wanted: Key, previous: Option[Key], focus: Key): IO[Record] = {
      val cursor = previous.map(k => Cursor(k.kind, snapshot, CursorPosition.Keyset(k)))
      source.page(wanted.kind, cursor).map { page =>
        page.check(wanted.kind, cursor, snapshot, bounds)
        page.records.headOption.filter(r => key(r) == wanted).getOrElse(refuse(focus, Refusal.MissingLink))
      }
    }
    def price(row: Record, plan: Queue.Plan, parents: Long*): Cost = {
      val k = key(row)
      check(k, frameSize(stage(row)) <= bounds.bytes - parents.sum, Refusal.Limit)
      plan.cost
    }
    def reports(owners: Map[Key, Long]): IO[Map[Key, (Digest, Cost)]] = {
      // Refuse a blocked report here, before the control tries to walk any value windows.
      val seal = new KindAccumulator(Logical.Collector)
      var order = Queue.CollectorOrderCost()
      def more(after: Option[Cursor], seen: Map[Key, (Digest, Cost)]): IO[Map[Key, (Digest, Cost)]] = source.page(Logical.Collector, after).flatMap { page =>
        IO {
          page.check(Logical.Collector, after, snapshot, bounds)
          page.records.foldLeft(seen) {
            case (found, r: Record.Collector) =>
              val k = key(r)
              order = order.add(r)
              Queue.admitOrder(order, config.maxAnswerBytes, k)
              val parent = owners.getOrElse(textKey(Logical.User, r.owner), refuse(k, Refusal.MissingLink))
              val cost = price(r, admitted(Queue.prepareCollector(r)), parent)
              seal.add(r)
              found.updated(k, (Digest.hash(encode(r)), cost))
            case (_, r) => refuse(key(r), Refusal.InvalidRecord)
          }
        }.flatMap { found => page.next match {
          case Some(c) => IO.defer(more(Some(c), found))
          case None => IO {
            if (seal.finish() != manifest.kinds(Logical.Collector.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(Logical.Collector))
            found
          }
        }}
      }
      if (reportsPresent) more(None, Map.empty) else IO.pure(Map.empty)
    }
    for {
      owners <- directory(Logical.User, jobsPresent || reportsPresent, r => frameSize(authority.stage(r)))
      profiles <- directory(Logical.Profile, jobsPresent, r => frameSize(ClickHouseTransferRegistryImportRows.stage(r)))
      pricedReports <- reports(owners)
    } yield new ClickHouseTransfer.FrozenPlan {
      private var population = Queue.JobPopulation.empty
      def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.defer {
        val k = key(row)
        check(k, input.source.witness.snapshot == snapshot, Refusal.SourceChanged)
        row match {
          case r: Record.Job =>
            jobFacts(r)
            val src = r.revision.session
            val profile = profiles.getOrElse(textKey(Logical.Profile, r.profile), refuse(k, Refusal.MissingLink))
            for {
              s <- exact(sourceKey(src), previousId(src).map(sourceKey), k).map {
                case s: Record.Source => s
                case _ => refuse(k, Refusal.MissingLink)
              }
              rev <- exact(revisionKey(r.revision), Some(revisionKey(r.revision.copy(revision = r.revision.revision - 1))), k)
            } yield {
              check(k, owners.contains(textKey(Logical.User, s.owner)), Refusal.MissingLink)
              val plan = admitted(Queue.prepareJob(r, s))
              population = population.add(r, plan)
              // Explicit exact probes during restored validation add these three parents. The
              // strictly earlier kinds are also closed by the control's backward certificates.
              price(r, plan, archiveFrame(s), archiveFrame(rev), profile)
            }
          case r: Record.Collector => IO {
            val (digest, cost) = pricedReports.getOrElse(k, refuse(k, Refusal.ManifestMismatch))
            check(k, digest == Digest.hash(encode(r)), Refusal.ManifestMismatch)
            cost
          }
          case _ => refuse(k, Refusal.InvalidRecord)
        }
      }
    }
  }

  private def restored(in: StageView, focus: Key, parent: Key): Record =
    in.get(Link.Exact(parent)).filter(r => key(r) == parent).getOrElse(refuse(focus, Refusal.MissingLink))

  def validate(in: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    row match {
      case r: Record.Job =>
        val s = restored(in, k, sourceKey(r.revision.session)).asInstanceOf[Record.Source]
        restored(in, k, revisionKey(r.revision))
        restored(in, k, textKey(Logical.Profile, r.profile))
        admitted(Queue.prepareJob(r, s))
      case r: Record.Collector =>
        restored(in, k, textKey(Logical.User, r.owner))
        admitted(Queue.prepareCollector(r))
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    None
  }

  // Per-record closure, the control's seal and uniqueness proofs account for the complete scratch
  // census. There are no additional dependent-only projections in scratch to sweep here.
  def coverage(in: StageView, position: Option[Bytes]): Option[Bytes] = {
    if (position.nonEmpty) throw TransferFailure(Refusal.InvalidCursor, Some(Logical.Job))
    None
  }

  def promote(unit: ReadView, in: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    def present(table: Kind, id: String): Unit =
      check(k, Scan.select(unit, k, table, List(id), "SELECT 1 AS present FROM items WHERE key={wanted:String}",
        List("wanted" -> Parameter.Text(id)))(_.whole("present")).nonEmpty, Refusal.MissingLink)
    val plan = admitted(row match {
      case r: Record.Job =>
        val src = Scan.row(unit, k, Src, Src.key(r.revision.session)).getOrElse(refuse(k, Refusal.MissingLink))
        val s = checked(k, Refusal.InvalidRecord)(SrcRow.value(src))
        check(k, s.id == r.revision.session && src == SrcRow.row(s), Refusal.MissingLink)
        present(Rev, Rev.key(s.id, r.revision.revision))
        present(Profile, Profile.key(r.profile))
        present(User, User.key(s.owner))
        Queue.prepareJob(r, Record.Source(s.id, s.owner, s.key, s.head, s.published.map(_.generation), s.tombstone))
      case r: Record.Collector => Queue.prepareCollector(r)
      case _ => refuse(k, Refusal.InvalidRecord)
    })
    // No lease or last-take target epoch is transferred. Only later accepted-work promotion can
    // set kept, alongside the associated native window. Only the focus is consumed.
    Promotion(Vector.empty, (write, acks) => {
      check(k, acks.isEmpty)
      plan.checkFresh(write)
      plan.rows.foreach(write.put)
    }, None, Vector.empty)
  }

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], b: Bounds): Page =
    parents.fold(Queue.page(unit, at, kind, after, b))(Queue.page(unit, at, kind, after, b, _))
  def productBlock(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes =
    refuse(o.parent, Refusal.InvalidBytes)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], b: Bounds): Option[Bytes] =
    parents.fold(Queue.checkProducts(unit, at, after, b))(Queue.checkProducts(unit, at, after, b, _))
}

private[clickhouse] object ClickHouseTransferWorkQueueImport {
  import ClickHouseTransferArchiveValues.check
  /** The Files entrance: `parents` is built for the selected directory placement and reservation. */
  def files(declaration: ArchiveDeclaration, config: EngineConfig, bounds: Bounds,
      parents: ClickHouseTransferArchiveParents): ClickHouseTransferWorkQueueImport =
    new ClickHouseTransferWorkQueueImport(declaration, config, bounds, Some(parents))
  private def textKey(kind: Logical, name: String): Key = Key(kind, Vector(Part.Text(name)))
  private def sourceKey(id: UUID): Key = Key(Logical.Source, Vector(Part.Id(id)))
  private def revisionKey(id: RevisionId): Key = Key(Logical.Revision, Vector(Part.Id(id.session), Part.Num(id.revision)))
  private def previousId(id: UUID): Option[UUID] =
    if (id.getLeastSignificantBits != 0L) Some(new UUID(id.getMostSignificantBits, id.getLeastSignificantBits - 1L))
    else Option.when(id.getMostSignificantBits != 0L)(new UUID(id.getMostSignificantBits - 1L, -1L))

  private def jobFacts(r: Record.Job): Unit = {
    val k = key(r)
    check(k, r.transientRange.isEmpty, Refusal.UnrepresentableStaging)
    check(k, r.holdUntil.isEmpty || r.state == JobState.Queued)
    check(k, r.revision.revision > 0, Refusal.MissingLink)
    check(k, Keys.fits(r.profile) && r.error.forall(_.length <= JobRows.ErrorChars), Refusal.Limit)
    check(k, r.failureStage.forall(s => chronicle.IndexingStage.values.exists(_.toString == s)), Refusal.UnrepresentableStaging)
  }

  private given Codec[RevisionId] = Codec.forProduct2("session", "revision")(RevisionId.apply)(r => (r.session, r.revision))
  private given Codec[JobState] = Codec.from(io.circe.Decoder.decodeString.emap(s => JobState.values.find(_.toString == s).toRight("job state")),
    io.circe.Encoder.encodeString.contramap(_.toString))
  private val jobs = Codec.forProduct18("job", "revision", "profile", "run", "state", "attempts", "fence", "hold", "error",
    "failureStage", "completed", "total", "retryEpoch", "failures", "transientRange", "indexingEpoch", "wait", "bulk")(
    new Record.Job(_, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _))(r =>
    (r.job, r.revision, r.profile, r.run, r.state, r.attempts, r.fence, r.holdUntil, r.error, r.failureStage, r.completedWindows,
      r.totalWindows, r.retryEpoch, r.transientFailures, r.transientRange, r.indexingEpoch, r.waitingSince, r.bulk))

  private given Codec[Value] = Codec.from(io.circe.Decoder.decodeJson.map(Value.SemanticJson.apply), io.circe.Encoder.instance {
    case Value.SemanticJson(json) => json
    // The enclosing plan checked the form (and measured its canonical bytes) before framing.
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(Logical.Collector))
  })
  private val collectors = Codec.forProduct5("owner", "collector", "sequence", "report", "receivedAt")(new Record.Collector(_, _, _, _, _))(r =>
    (r.owner, r.collector, r.sequence, r.report, r.receivedAt))
}

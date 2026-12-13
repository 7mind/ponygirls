package chronicle.storage.transfer

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, Config, Database, EmbeddingLedger, ImperativeAccess, IndexProfileCatalog, PostgresFrozenTransferRegistry, PostgresTransferFence}
import chronicle.storage.clickhouse.ClickHouseTransfer
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.util.UUID
import scala.util.Using

private[chronicle] object TransferPairSupport {
  val Authority: Vector[Kind] = Kind.values.iterator.filter(_.family == Family.Authority).toVector
  val Single: Bounds = Bounds(1, Bounds.Production.bytes)
  val Wide: Bounds = Bounds(32, Bounds.Production.bytes)
  private val SlicePages = 128
  private val TransferUnits = 512

  def postgres[A](work: Config => A): A = PostgresTransferFenceFixture.owned(f => work(f.config))
  def started[A](config: Config)(work: Database => A): A =
    Using.resource(new Database(config, IndexProfileCatalog.current(config))) { db =>
      db.initialize()
      work(db)
    }

  final case class Inputs(declaration: ArchiveDeclaration, keyId: Option[String], binding: PostgresTransferFence.Bindings)
  def inputs(config: Config, db: Database): Inputs = {
    val declaration = ArchiveDeclaration.of(config, db.profiles)
    val keyId = ImperativeAccess.load(config).map(_.settings.vault.keyId)
    val accounts = Digest.hash(canonicalJson(keyId.fold(Json.Null)(Json.fromString)))
    val adopted = db.transaction(EmbeddingLedger.saved).getOrElse(throw TransferFailure(Refusal.Deployment))
    Inputs(declaration, keyId, PostgresTransferFence.Bindings(Placement.Store, ClickHouseTransfer.deploymentWitness(declaration), accounts,
      Digest.hash(utf8(adopted.manifest.json.noSpaces)), Digest.hash(canonicalJson(db.profiles.preferred.descriptor))))
  }

  final case class Slice(source: StoreExport, manifest: SealedManifest, reservation: Reservation, rows: Map[Kind, Vector[Record]])

  def pristine(target: StoreImport): IO[RuntimeInventory] = target.standing().map {
    case TargetStanding.Empty(inventory) => inventory.requireEmpty(); inventory
    case _ => throw TransferFailure(Refusal.TargetOccupied)
  }

  def capture(db: Database, bindings: PostgresTransferFence.Bindings, target: TargetId, kinds: Vector[Kind]): IO[Slice] = {
    val fence = new PostgresTransferFence(db, bindings)
    for {
      _ <- IO(demand(kinds.nonEmpty && kinds.distinct == kinds, Refusal.InvalidRecord))
      frozen <- fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), target, bindings.placement))
      reader = new PostgresFrozenTransferRegistry(fence, frozen)
      witness = ExportWitness.Source(frozen)
      unchanged = fence.readFrozen(frozen)(_ => ())
      read = (kind: Kind, after: Option[Cursor], bounds: Bounds) => reader.page(kind, after, bounds).map(_.page)
      small <- kinds.traverse(k => drain(k, witness, Single)(read(k, _, Single)).map(k -> _)).map(_.toMap)
      wide <- kinds.traverse(k => drain(k, witness, Wide)(read(k, _, Wide)).map(k -> _)).map(_.toMap)
      expected <- IO {
        kinds.foreach(k => sameFrames(k, small(k), wide(k)))
        val first = sealRows(frozen.header, small)
        first.requireSame(sealRows(frozen.header, wide))
        first
      }
      source = Fixtures.frozenSlice(frozen, small, read, unchanged)
      certified <- source.exporting(Wide)(ExportView.scan(_, Wide))
      _ <- IO(expected.requireSame(certified))
    } yield Slice(source, expected, Reservation(frozen, expected.root), small)
  }

  private def sealRows(header: Header, rows: Map[Kind, Vector[Record]]): SealedManifest = seal(header, Kind.values.toVector.map { k =>
    val acc = new KindAccumulator(k)
    rows.getOrElse(k, Vector.empty).foreach(acc.add)
    acc.finish()
  })

  private def drain(kind: Kind, witness: ExportWitness, bounds: Bounds)(page: Option[Cursor] => IO[Page]): IO[Vector[Record]] = {
    def loop(after: Option[Cursor], seen: Set[Cursor], rows: Vector[Record]): IO[Vector[Record]] = for {
      _ <- IO(demand(seen.size < SlicePages, Refusal.Limit, Some(kind)))
      part <- page(after)
      _ <- IO(part.check(kind, after, witness.snapshot, bounds))
      all = rows ++ part.records
      result <- part.next match {
        case None => IO.pure(all)
        case Some(next) if !seen(next) => loop(Some(next), seen + next, all)
        case _ => IO.raiseError(TransferFailure(Refusal.InvalidCursor, Some(kind)))
      }
    } yield result
    loop(None, Set.empty, Vector.empty)
  }

  private def sameFrames(kind: Kind, expected: Vector[Record], actual: Vector[Record]): Unit = {
    def frames(rows: Vector[Record]): Vector[Bytes] =
      (if (kind.accountKind.nonEmpty) rows.sortBy(key)(using keyOrder) else rows).map(encode)
    demand(frames(expected) == frames(actual), Refusal.ManifestMismatch, Some(kind))
  }

  def copy(target: StoreImport, slice: Slice, bounds: Bounds): IO[Progress] = {
    val r = slice.reservation
    slice.source.exporting(bounds) { view =>
      def loop(progress: Progress): IO[Progress] = IO.defer {
        demand(progress.sequence.value < TransferUnits, Refusal.Limit)
        progress.phase match {
          case Phase.Copy(kind, after) =>
            view.page(kind, after).map(ImportUnit.prepare(r, progress, _, bounds)).flatMap(target.commit).flatMap(e => loop(e.next))
          case _ => IO.pure(progress)
        }
      }
      for {
        admission <- target.preflight(r, slice.manifest, view)
        standing <- target.reserve(admission)
        _ <- IO(demand(standing == TargetStanding.Reserved(r, Progress.Initial), Refusal.NotImporting))
        progress <- loop(Progress.Initial)
      } yield progress
    }
  }

  def fill(target: StoreImport, r: Reservation, bounds: Bounds, progress: Progress): IO[Unit] = IO.defer {
    demand(progress.sequence.value < TransferUnits, Refusal.Limit)
    progress.phase match {
      case Phase.Ready => IO.unit
      case _ => target.fill(r, progress, bounds).flatMap(e => fill(target, r, bounds, e.next))
    }
  }

  def verify(target: StoreImport, slice: Slice, bounds: Bounds): IO[Verified] = for {
    read <- target.exporting(bounds) { view =>
      val at = view.witness
      view.requireUnchanged *> slice.rows.keys.toVector.sortBy(_.id).traverse_ { k =>
        drain(k, at, bounds)(view.page(k, _)).map(rows => sameFrames(k, slice.rows(k), rows))
      } *> ReadbackWitness.scan(slice.manifest, view, bounds)
    }
    verified <- target.verifyAt(slice.reservation, read)
    standing <- target.standing(Some(slice.reservation.id))
    _ <- IO(demand(standing == TargetStanding.Verified(verified) && verified.readHead == read.readHead &&
      verified.verifiedHead != read.readHead, Refusal.TargetChanged))
  } yield verified
}

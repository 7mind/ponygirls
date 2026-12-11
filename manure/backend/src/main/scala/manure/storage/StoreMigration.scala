package manure.storage

import cats.effect.IO
import cats.syntax.all.*
import java.nio.file.NoSuchFileException
import java.security.SecureRandom
import java.util.HexFormat
import manure.*
import ponygirls.retrieval.RetrievalUnit
import scala.util.Using

private[manure] enum TransferStep:
  case Validated, Began, Retired, Piece, Verified, TransferredRoot, Completed, PayloadPage, PayloadsCopied

private[manure] final class StoreMigration(from: StoreRetirement,to: StoreImport,files: RootDirectories,target: String,
  checkRoot: TransferRow.Root => IO[Unit],checkpoint: TransferStep => IO[Unit]):
  import TransferStep.*
  def run: IO[Unit] = for
    state <- to.state
    _ <- IO.raiseWhen(state == ImportState.Occupied)(TransferFailure.Occupied)
    owner <- IO.blocking(TransferRoot.read(files.payload))
    source <- from.freeze { (origin,retired,view,count) =>
      def root: IO[Unit] = view.page(TransferKind.Root,None).flatMap {
        case TransferPage(Vector(value: TransferRow.Root),None) => checkRoot(value)
        case _ => IO.raiseError(TransferFailure.Invalid)
      }
      state match
        case ImportState.Present(marker) if marker.complete =>
          IO.fromOption(retired.filter(s => s == marker.source && s.origin == origin && s.target == target && owner.contains(s.owner)))(TransferFailure.Occupied)
        case _ => root *> TransferDigest.read(view, {
          case TransferRow.ArtifactRow(artifact) =>
            val budget = count(artifact)
            to.validateArtifact(artifact,budget.required)
            if !budget.compatible then throw TransferFailure.IncompatibleChunks(artifact.id)
            val chunks = artifact.manifest.size.toLong + artifact.tags.size + 1 + artifact.hostname.size + artifact.projectPath.size
            if chunks > RetrievalUnit.MaxSourceChunks then throw TransferFailure.Oversized(artifact.id)
          case _ => ()
        }).flatMap { digest =>
          val id = TransferDigest.id(digest)
          val candidate = retired.orElse(state match
            case ImportState.Present(marker) => Some(marker.source)
            case _ => None).getOrElse(ImportSource(origin,id,TransferRoot.token(),target))
          val valid = candidate.origin == origin && candidate.target == target && candidate.digest == id && owner.forall(_ == candidate.owner) &&
            (state match
              case ImportState.Present(marker) => candidate == marker.source
              // A committed retirement always follows a durable reservation. A missing target cannot be an
              // interrupted step; never assign this transfer token to a replacement database.
              case ImportState.Empty => owner.isEmpty && retired.isEmpty
              case ImportState.Occupied => false)
          IO.raiseUnless(valid)(TransferFailure.Occupied) *> checkpoint(Validated) *>
            IO.whenA(state == ImportState.Empty)(to.begin(candidate) *> checkpoint(Began)) *>
            IO.whenA(retired.isEmpty)(to.confirmReservation(candidate) *> to.validateProjections(view,count)) *>
            IO.blocking(files.lease.validate()).as(candidate)
        }
    }
    _ <- state match
      case ImportState.Present(marker) if marker.complete => IO.unit
      case _ => checkpoint(Retired) *> to.state.flatMap {
        case ImportState.Present(marker) if marker.source == source && !marker.complete => continue(source,marker)
        case _ => IO.raiseError(TransferFailure.Changed)
      }
  yield ()

  private def continue(source: ImportSource,start: ImportMarker): IO[Unit] = for
    end <- from.exporting { view =>
      def loop(mark: ImportMarker): IO[ImportMarker] =
        if mark.progress.finished then IO.pure(mark)
        else view.page(TransferKind.fromOrdinal(mark.progress.kind),mark.progress.after).flatMap { page =>
          to.take(mark,page) *> checkpoint(Piece) *> loop(mark.copy(progress = mark.progress.next(page)))
        }
      loop(start)
    }
    _ <- to.verifying(end) { view => for
      fence <- IO.fromOption(view.fence)(TransferFailure.Invalid)
      content <- TransferDigest.read(view,_ => ())
      _ <- IO.raiseUnless(TransferDigest.id(content) == source.digest)(TransferFailure.Differs)
      _ <- checkpoint(Verified)
      _ <- IO.blocking(files.lease.run(TransferRoot.handover(files.payload,source.owner)))
      _ <- checkpoint(TransferredRoot)
      _ <- to.complete(end,fence)
      _ <- checkpoint(Completed)
    yield () }
  yield ()

/** A single, durable owner selector under the exclusive payload lease. Until the rename the source holds the
  * root (even if retired); afterwards only the selected target holds it (even if not yet complete). Binding rows
  * on both stores describe the same physical identity, but the staged binding is not itself ownership. */
private[manure] object TransferRoot:
  private val Name = RelativeName.parse(".manure-store-owner")
  private val Pending = RelativeName.parse(".manure-store-owner.pending")
  private val TokenBytes = 32
  def token(): String =
    val bytes = new Array[Byte](TokenBytes)
    new SecureRandom().nextBytes(bytes)
    HexFormat.of().formatHex(bytes)
  def read(root: ConfinedDirectory): Option[String] =
    try Using.resource(root.openExistingFile(Name,ExistingFileAccess.ReadOnly)) { file =>
      Require(file.size() == TokenBytes * 2,"root-transfer-owner")
      val held = Exact.string(file.read(0,TokenBytes * 2))
      if !held.matches("[0-9a-f]{64}") then throw TransferFailure.WrongRoot
      Some(held)
    }
    catch case _: NoSuchFileException => None
  def requireOwner(root: ConfinedDirectory,expected: Option[String]): Unit =
    if read(root) != expected then throw TransferFailure.WrongRoot
  def handover(root: ConfinedDirectory,owner: String): Unit =
    read(root) match
      case Some(held) if held == owner => root.forceRootDirectory()
      case Some(_) => throw TransferFailure.WrongRoot
      case None =>
        try root.deleteFile(Pending) catch case _: NoSuchFileException => ()
        Using.resource(root.createFile(Pending)) { file => file.write(0,Exact.utf8(owner)); file.forceFile() }
        root.moveNew(Pending,Name)
        root.forceRootDirectory()

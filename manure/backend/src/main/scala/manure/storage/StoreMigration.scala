package manure.storage

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
import java.nio.file.NoSuchFileException
import java.security.SecureRandom
import java.util.HexFormat
import manure.*
import ponygirls.retrieval.RetrievalUnit
import scala.util.Using

private[manure] enum TransferStep:
  case Validated, Began, Retired, Piece, Verified, TransferredRoot, Completed, PayloadPage, PayloadsCopied

private[manure] final class StoreMigration(private[storage] val from: StoreRetirement,private[storage] val to: StoreImport,
  private[storage] val files: RootDirectories,private[storage] val target: String,
  private[storage] val checkRoot: TransferRow.Root => IO[Unit],private[storage] val checkpoint: TransferStep => IO[Unit]):
  def run: IO[Unit] = MigrationIO.filesystem(this)

private[storage] final class FileMigration[F[+_, +_]: Error2](session: FileSession[F]) extends MigrationFlow[F](session):
  import TransferStep.*
  import session.{checkpoint,target}

  private def validate(artifact: Artifact,budget: UploadBudget): Either[TransferFailure,Unit] =
    if !budget.compatible then Left(TransferFailure.IncompatibleChunks(artifact.id))
    else
      val chunks = artifact.manifest.size.toLong + artifact.tags.size + 1 + artifact.hostname.size + artifact.projectPath.size
      Either.cond(chunks <= RetrievalUnit.MaxSourceChunks,(),TransferFailure.Oversized(artifact.id))

  protected def reserve(state: ImportState): F[MigrationError,ImportSource] = session.owner.flatMap { owner =>
    session.freeze { (origin,retired,view) =>
      def root: F[MigrationError,Unit] = view.page(TransferKind.Root,None).flatMap {
        case TransferPage(Vector(value: TransferRow.Root),None) => session.checkRoot(value)
        case _ => F.fail(TransferFailure.Invalid)
      }
      state match
        case ImportState.Present(marker) if marker.complete =>
          F.fromOption(TransferFailure.Occupied)(retired.filter(s => s == marker.source && s.origin == origin && s.target == target && owner.contains(s.owner)))
        case _ => for {
          _ <- root
          content <- view.digest(validate)
          id = TransferDigest.id(content)
          existing = retired.orElse(state match
            case ImportState.Present(marker) => Some(marker.source)
            case _ => None)
          candidate <- existing match
            case Some(held) => F.pure(held)
            case None => session.token.map(ImportSource(origin,id,_,target))
          valid = candidate.origin == origin && candidate.target == target && candidate.digest == id && owner.forall(_ == candidate.owner) &&
            (state match
              case ImportState.Present(marker) => candidate == marker.source
              // A committed retirement always follows a durable reservation. A missing target cannot be an
              // interrupted step; never assign this transfer token to a replacement database.
              case ImportState.Empty => owner.isEmpty && retired.isEmpty
              case ImportState.Occupied => false)
          _ <- F.ifThenFail(!valid)(TransferFailure.Occupied)
          _ <- checkpoint(Validated)
          _ <- F.when(state == ImportState.Empty)(session.begin(candidate) *> checkpoint(Began))
          _ <- F.when(retired.isEmpty)(session.confirmReservation(candidate) *> view.validateProjections)
          _ <- session.validateLease
        } yield candidate
    }
  }

  protected def copy(start: ImportMarker) = session.exporting(copyPages(_,start))
  protected def digest(view: Readback[F],content: TransferDigest.Content) = F.pure(TransferDigest.id(content))
  protected def handover(source: ImportSource) = session.handover(source.owner) *> checkpoint(TransferredRoot)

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

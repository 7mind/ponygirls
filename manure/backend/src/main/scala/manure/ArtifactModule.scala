package manure

import cats.effect.{IO,Resource}
import distage.{ModuleDef,TagKK}
import manure.storage.RootLease
import ponygirls.auth.AccountFailure
import ponygirls.runtime.{CheckedIO,RuntimeFailure}
import java.io.IOException

/** The active store/files axes supply Metadata, Payloads, Gate and RootLease for this same graph,
  * including the in-memory implementations. No second choice of store or admission here. */
private[manure] object ArtifactModule extends ModuleDef:
  include(logic[CheckedIO])
  make[CheckedArtifactFailures]
  make[ArtifactFailures[CheckedIO]].using[CheckedArtifactFailures]
  make[ArtifactUnits[CheckedIO]].from[MetadataUnits]
  make[ArtifactGate[CheckedIO]].from[CheckedGate]
  make[ArtifactLease[CheckedIO]].from[LeasedWork]
  make[ArtifactSecurity].from[ConfiguredSecurity]
  make[Artifacts]

  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[ArtifactService[F]].from[ArtifactService.Impl[F]]
  }

/** Lift only declared refusals, after the store has committed or rolled back. In particular, a failure
  * specific to a driver is a store failure only when the selected wiring says so. */
private final class CheckedArtifactFailures(later: LaterParts) extends ArtifactFailures[CheckedIO]:
  def checked[A](work: IO[A]): CheckedIO[ArtifactFailure,A] = work.map[Either[ArtifactFailure,A]](Right(_)).recover {
    case refused: DomainError => Left(refused)
    case refused: AccountFailure => Left(refused)
    case refused: RuntimeFailure if ArtifactService.AdmissionRefusals(refused.code) => Left(ArtifactFailure.Admission(refused))
    case failed: IOException => Left(ArtifactFailure.File(failed))
    case failed if later.ofStore(failed) => Left(new ArtifactFailure.Store(failed))
  }
  def report(operation: String,failure: ArtifactFailure.Store): CheckedIO[Nothing,Unit] =
    later.failed(operation,failure.original).map(Right(_))

  // Only for a finish which found *another* publication in progress. Even a defect in that
  // recovery has a specified answer; neither startup nor a fresh publication uses this observer.
  // IO.recover observes failures on this fiber, not cancellation.
  def observeRecovery(work: CheckedIO[ArtifactFailure,Artifact]): CheckedIO[ArtifactFailure | ArtifactFailure.RecoveryDefect.type,Artifact] =
    work.recover { case _ => Left(ArtifactFailure.RecoveryDefect) }

private final class MetadataUnits(metadata: Metadata,failures: CheckedArtifactFailures) extends ArtifactUnits[CheckedIO]:
  def uploadReceiptCapacity: Option[Long] = metadata.uploadReceiptCapacity
  def transaction[A](work: MetadataTxn => A): CheckedIO[ArtifactFailure,A] = failures.checked(metadata.transaction(work))
  def read[A](work: MetadataReads => A): CheckedIO[ArtifactFailure,A] = failures.checked(metadata.read(work))
  def authorizedRead[A](work: MetadataReads => A): CheckedIO[DirectoryChanged | ArtifactFailure,A] =
    read(work).recover { case changed: DirectoryChanged => Left(changed) }
  lazy val background: ArtifactUnits[CheckedIO] = new MetadataUnits(metadata.background,failures)

private final class LeasedWork(root: RootLease,failures: CheckedArtifactFailures) extends ArtifactLease[CheckedIO]:
  def blocking[A](work: => A): CheckedIO[ArtifactFailure,A] = failures.checked(IO.blocking(root.run(work)))
  def interruptible[A](work: (() => Unit) => A): CheckedIO[ArtifactFailure,A] =
    failures.checked(IO.interruptible(root.run(work(checkpoint))))
  private def checkpoint(): Unit = if Thread.currentThread().isInterrupted then throw new InterruptedException

private final class ConfiguredSecurity(auth: Auth) extends ArtifactSecurity:
  def live(tx: MetadataReads,identity: Identity): Boolean = auth.live(tx,identity)
  def credentialLive(tx: AuthReads,user: String,token: String,digest: String): Boolean = auth.credentialLive(tx,user,token,digest)
  def token(): String = SecretCodec.token()
  def artifactId(): String = SecretCodec.artifactId()

/** Cats-facing API for the server, startup and the catalogue. Typed refusals cross back as the
  * original exception; a defect or cancellation stays on the caller's fiber throughout. */
final class Artifacts(private[manure] val checked: ArtifactService[CheckedIO]):
  private def run[A](work: CheckedIO[ArtifactFailure,A]): IO[A] = work.flatMap {
    case Right(value) => IO.pure(value)
    case Left(error: ArtifactFailure.Store) => IO.raiseError(error.original)
    case Left(ArtifactFailure.File(error)) => IO.raiseError(error)
    case Left(ArtifactFailure.Admission(error)) => IO.raiseError(error)
    case Left(error: (DomainError | AccountFailure)) => IO.raiseError(error)
  }
  def initialize(): IO[Int] = run(checked.initialize())
  def init(identity: Identity,request: InitUpload): IO[Initialized] = run(checked.init(identity,request))
  def info(identity: Identity,id: String,includeExpired: Boolean = false): IO[Artifact] = run(checked.info(identity,id,includeExpired))
  def downloadable(identity: Identity,id: String): IO[Artifact] = run(checked.downloadable(identity,id))
  def snapshot(identity: Identity,after: Option[String],limit: Int): IO[Vector[Artifact]] = run(checked.snapshot(identity,after,limit))
  def catalogue(identity: Identity,selection: CataloguePolicy.Selection): IO[Vector[Artifact]] = run(checked.catalogue(identity,selection))
  def patch(identity: Identity,id: String,patch: ArtifactPatch): IO[Initialized] = run(checked.patch(identity,id,patch))
  def rotate(identity: Identity,id: String): IO[String] = run(checked.rotate(identity,id))
  def externalPassword(identity: Identity,id: String): IO[Option[String]] = run(checked.externalPassword(identity,id))
  def delete(identity: Identity,id: String): IO[Unit] = run(checked.delete(identity,id))
  def status(identity: Identity,id: String): IO[UploadProgress] = run(checked.status(identity,id))
  def putChunk(identity: Identity,id: String,path: String,offset: Long,bytes: Array[Byte],sha: String): IO[Long] =
    run(checked.putChunk(identity,id,path,offset,bytes,sha))
  def finish(identity: Identity,id: String): IO[Artifact] = run(checked.finish(identity,id))
  def reconcile(): IO[Int] = run(checked.reconcile())
  def sweep(): IO[Int] = run(checked.sweep())
  def createGrant(identity: Identity,id: String): IO[String] = run(checked.createGrant(identity,id))
  def redeem(id: String,value: String): IO[(String,Double)] = run(checked.redeem(id,value))
  def unlock(id: String,password: String): IO[(String,Double)] = run(checked.unlock(id,password))
  def logout(identity: Identity): IO[Unit] = run(checked.logout(identity))
  def logoutContent(value: String): IO[Unit] = run(checked.logoutContent(value))
  def externalInfo(id: String): IO[Artifact] = run(checked.externalInfo(id))
  def contentInfo(id: String,grant: Option[String],password: Option[String],identity: Option[Identity]): IO[Artifact] =
    run(checked.contentInfo(id,grant,password,identity))
  def openContent(id: String,path: String,grant: Option[String],password: Option[String],identity: Option[Identity]): Resource[IO,(Artifact,OpenedPayload)] =
    HeldContent.pin(own => run(checked.openContent(id,path,grant,password,identity)(own)))
  def values(identity: Identity,id: String): IO[ArtifactValues] = run(checked.values(identity,id))
  def contentValues(id: String,grant: Option[String],password: Option[String]): IO[ArtifactValues] = run(checked.contentValues(id,grant,password))
  def setEditable(identity: Identity,id: String,editable: Boolean): IO[ArtifactValues] = run(checked.setEditable(identity,id,editable))
  def putValues(identity: Identity,id: String,change: ValueChange): IO[ArtifactValues] = run(checked.putValues(identity,id,change))
  def putContentValues(id: String,grant: Option[String],password: Option[String],change: ValueChange): IO[ArtifactValues] =
    run(checked.putContentValues(id,grant,password,change))
  def edits(identity: Identity,id: String,before: Option[Long],limit: Int): IO[(Vector[Edit],Option[Long])] = run(checked.edits(identity,id,before,limit))

object Artifacts:
  private[manure] val RestartUploadRequired = ArtifactService.RestartUploadRequired

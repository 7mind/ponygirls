package manure

import java.io.IOException
import ponygirls.auth.AccountFailure
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure,StorageFailureClass}

/** A refusal keeps its vocabulary across the synchronous store callback and the typed service.
  * Only a store failure recognized by the selected wiring enters Store. Unclassified driver
  * failures have no class, and the original exception is for the response/logging edge only. */
private[manure] type ArtifactFailure = DomainError | AccountFailure | ArtifactFailure.Admission | ArtifactFailure.File | ArtifactFailure.Store
private[manure] object ArtifactFailure:
  final case class Admission(original: RuntimeFailure)
  final case class File(original: IOException)
  final class Store(private[manure] val original: Throwable):
    val classification: Option[StorageFailureClass] = StorageFailure.classOf(original)

  /** An unexpected failure has a defined conflict outcome only during a finish's recovery of
    * another publication. Not an ordinary service error. */
  case object RecoveryDefect

private[manure] trait ArtifactFailures[F[+_,+_]]:
  def report(operation: String,failure: ArtifactFailure.Store): F[Nothing,Unit]
  def observeRecovery(work: F[ArtifactFailure,Artifact]): F[ArtifactFailure | ArtifactFailure.RecoveryDefect.type,Artifact]

/** The active Metadata port, with its synchronous views unchanged. A thrown refusal aborts a
  * transaction; a value (including the result of a committed repair) returns only after commit. */
private[manure] trait ArtifactUnits[F[+_,+_]]:
  def uploadReceiptCapacity: Option[Long]
  def transaction[A](work: MetadataTxn => A): F[ArtifactFailure,A]
  def read[A](work: MetadataReads => A): F[ArtifactFailure,A]
  def authorizedRead[A](work: MetadataReads => A): F[DirectoryChanged | ArtifactFailure,A]
  def background: ArtifactUnits[F]

/** Scheduling for byte operations *between* units. Inside a unit the store already holds the
  * validated root lease. Interruptible verification can check cancellation between receipts. */
private[manure] trait ArtifactLease[F[+_,+_]]:
  def blocking[A](work: => A): F[ArtifactFailure,A]
  def interruptible[A](work: (() => Unit) => A): F[ArtifactFailure,A]

/** Synchronous checks and fresh secrets used in the caller's own unit, never in a nested effect. */
private[manure] trait ArtifactSecurity:
  def live(tx: MetadataReads,identity: Identity): Boolean
  def credentialLive(tx: AuthReads,user: String,token: String,digest: String): Boolean
  def token(): String
  def artifactId(): String

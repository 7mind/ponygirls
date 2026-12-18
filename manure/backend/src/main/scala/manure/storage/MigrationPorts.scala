package manure.storage

import manure.{Artifact, DomainError}
import ponygirls.storage.StorageFailure

private[storage] type MigrationError = TransferFailure | DomainError | StorageFailure

private[storage] trait Migration[F[+_, +_]]:
  def run: F[MigrationError,Unit]

private[storage] trait MigrationPages[F[+_, +_]]:
  def page(kind: TransferKind,after: Option[String]): F[MigrationError,TransferPage]

private[storage] trait Readback[F[+_, +_]]:
  def fence: Option[TransferFence]
  def metadata: F[MigrationError,TransferDigest.Content]
  def payloads: Option[TransferTrees[F]]

private[storage] trait MigrationSession[F[+_, +_]]:
  def target: String
  def token: F[Nothing,String]
  def checkpoint(step: TransferStep): F[MigrationError,Unit]
  def state: F[MigrationError,ImportState]
  def begin(source: ImportSource): F[MigrationError,Unit]
  def confirmReservation(source: ImportSource): F[MigrationError,Unit]
  def take(mark: ImportMarker,page: TransferPage): F[MigrationError,Unit]
  def verifying(mark: ImportMarker)(work: Readback[F] => F[MigrationError,Unit]): F[MigrationError,Unit]
  def complete(mark: ImportMarker,fence: TransferFence): F[MigrationError,Unit]

/** A live freeze: the count and target-specific validation of one artifact run inside the source callback. */
private[storage] trait FileAdmission[F[+_, +_]] extends MigrationPages[F]:
  def digest(validate: (Artifact,UploadBudget) => Either[TransferFailure,Unit]): F[MigrationError,TransferDigest.Content]
  def validateProjections: F[MigrationError,Unit]

private[storage] trait FileSession[F[+_, +_]] extends MigrationSession[F]:
  def owner: F[MigrationError,Option[String]]
  def checkRoot(row: TransferRow.Root): F[MigrationError,Unit]
  def validateLease: F[MigrationError,Unit]
  def handover(owner: String): F[MigrationError,Unit]
  def freeze(prepare: (String,Option[ImportSource],FileAdmission[F]) => F[MigrationError,ImportSource]): F[MigrationError,ImportSource]
  def exporting(copy: MigrationPages[F] => F[MigrationError,ImportMarker]): F[MigrationError,ImportMarker]

private[storage] trait TransferTree[F[+_, +_]]:
  def entries(after: Option[PayloadNode]): F[MigrationError,Vector[PayloadNode]]
  def entry(path: String): F[MigrationError,PayloadNode]
  def read(node: PayloadNode,offset: Long,length: Int): F[MigrationError,Array[Byte]]

private[storage] trait TransferTrees[F[+_, +_]] extends MigrationPages[F]:
  def tree(artifact: Artifact): F[MigrationError,TransferTree[F]]

private[storage] trait PayloadReader[F[+_, +_]] extends TransferTrees[F]:
  def artifact(id: String): F[MigrationError,Artifact]
  def admission(artifact: Artifact): F[MigrationError,PayloadAdmission]
  def extraLimits(artifact: Artifact,valueCount: Long): F[MigrationError,Set[PayloadLimit]]
  def storeAdmission: F[MigrationError,Vector[(PayloadLimit,Long)]]
  def admissionDigest: F[MigrationError,TransferDigest.Content]
  def validateReceipts: F[MigrationError,Unit]

private[storage] trait StreamingHash[F[+_, +_]]:
  def append(bytes: Array[Byte]): F[Nothing,Unit]
  def finish: F[Nothing,String]

private[storage] trait StoredSession[F[+_, +_]] extends MigrationSession[F]:
  def freeze(prepare: (String,Option[ImportSource],Option[PayloadReader[F]]) => F[MigrationError,ImportSource]): F[MigrationError,ImportSource]
  def exporting(copy: Option[PayloadReader[F]] => F[MigrationError,ImportMarker]): F[MigrationError,ImportMarker]
  def preparePayloads(mark: ImportMarker): F[MigrationError,Unit]
  def payloadProgress(mark: ImportMarker): F[MigrationError,PayloadProgress]
  def takePayload(mark: ImportMarker,held: PayloadProgress,next: PayloadProgress,change: PayloadChange): F[MigrationError,Unit]
  def sha256: F[Nothing,StreamingHash[F]]

private[storage] trait PayloadTraversal[F[+_, +_]]:
  def admit(read: PayloadReader[F]): F[MigrationError,String]
  def copy(view: PayloadReader[F],mark: ImportMarker): F[MigrationError,Unit]
  def digest(view: TransferTrees[F],metadata: TransferDigest.Content,refusal: => TransferFailure): F[MigrationError,String]

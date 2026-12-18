package manure

import izumi.functional.bio.{Error2,F}
import java.nio.file.Path
import manure.storage.{ConfinedDirectory,RelativeName}

/** What a store says about its payload root, as [[RootBindingStore.observe]] found it: the record of the offline
  * import that produced the store, the binding, whether the store holds no artifact, and the receipt of a
  * root-identity migration. A transfer owner is present only for a completed metadata transfer; a start checks
  * it against the root's durable selector before taking the binding as authority to write. */
final case class RootOwnershipState(destination: Option[ImportedDestination],binding: Option[RootBinding],
  emptyArtifacts: Boolean,migration: Option[StoredRootMigration],transferOwner: Option[String] = None)
final case class AcceptedRootOwnership(binding: Option[RootBinding],observed: RootBinding,imported: Option[ImportedRootWitness]):
  def revalidate(root: ConfinedDirectory): Unit =
    val actual=observed match
      case _: PhysicalRootBinding => RootBinding.physical(root)
      case portable: PortableRootBinding =>
        val marker=RootMarker.read(root).getOrElse(throw DomainError("migration-pending"))
        PortableRootBinding(portable.volumeDigest,RootBinding.physical(root).inode,SecretCodec.sha256(marker))
    Require(actual == observed,"migration-required")

/** `inspect` runs synchronously before releasing the authority for this path. */
private[manure] trait RootVolumes[F[+_,+_]]:
  def observe[A](path: Path,root: ConfinedDirectory)(inspect: RootVolumeWitness => A): F[DomainError,A]

private[manure] trait RootInspection[F[+_,+_]]:
  def physical(root: ConfinedDirectory): F[DomainError,PhysicalRootBinding]
  def unmarked(root: ConfinedDirectory): F[DomainError,Boolean]
  def binding(root: ConfinedDirectory,witness: RootVolumeWitness): F[DomainError,PortableRootBinding]
  def preparing(root: ConfinedDirectory): F[Nothing,Boolean]

trait RootOwnership[F[+_,+_]]:
  def verify(files: RootDirectories,state: RootOwnershipState): F[DomainError,AcceptedRootOwnership]

object RootOwnership:
  export RootIdentityModule.verify
  val TemporaryPrefix: RelativeName = RelativeName.parse(".manure-root-prepare-")

  private[manure] def unmarked(root: ConfinedDirectory,maxEntries: Int): Boolean =
    RootMarker.read(root).isEmpty && !root.hasRootEntryPrefix(TemporaryPrefix,maxEntries)

  private[manure] def control[F[+_,+_]: Error2](config: Config,files: RootDirectories): F[DomainError,(ConfinedDirectory,Path)] =
    F.fromOption(DomainError("migration-required"))(files.control.zip(config.migrationReceiptDir))

  private[manure] final class Impl[F[+_,+_]: Error2](config: Config,roots: RootInspection[F],provider: Option[RootVolumes[F]])
    extends RootOwnership[F]:
    def verify(files: RootDirectories,state: RootOwnershipState): F[DomainError,AcceptedRootOwnership] = for
      _ <- F.ifThenFail(config.rootBinding != RootBindingMode.Strict &&
        (provider.nonEmpty || state.destination.nonEmpty || state.migration.nonEmpty || state.binding.exists(_.isInstanceOf[PortableRootBinding])))(DomainError("root-binding-policy"))
      ownership <- state.binding match
        case Some(portable: PortableRootBinding) => verifyPortable(files,state,portable)
        case _ => verifyLegacy(files,state)
    yield ownership

    private def verifyLegacy(files: RootDirectories,state: RootOwnershipState): F[DomainError,AcceptedRootOwnership] = for
      _ <- F.ifThenFail(state.migration.nonEmpty)(DomainError("migration-pending"))
      clear <- roots.unmarked(files.payload)
      _ <- F.ifThenFail(!clear)(DomainError("migration-pending"))
      _ <- F.ifThenFail(provider.nonEmpty)(DomainError("migration-required"))
      observed <- roots.physical(files.payload)
      binding <- config.rootBinding match
        case RootBindingMode.Strict =>
          F.ifThenFail(state.binding.exists(_ != observed))(DomainError("migration-required")).as(Some(observed))
        case RootBindingMode.InodeAnchored =>
          F.ifThenFail(state.binding.exists(_.inode != observed.inode))(DomainError("migration-required")).as(Some(state.binding.getOrElse(observed)))
        case RootBindingMode.UnsafeOff => F.pure(None)
    yield AcceptedRootOwnership(binding,observed,None)

    private def verifyPortable(files: RootDirectories,state: RootOwnershipState,portable: PortableRootBinding): F[DomainError,AcceptedRootOwnership] = for
      authority <- F.fromOption(DomainError("authority-required"))(provider)
      receipt <- F.fromOption(DomainError("migration-receipt-invalid"))(state.migration)
      _ <- F.ifThenFail(receipt.status != StoredRootMigration.Applied || receipt.plan.portable != portable ||
        receipt.plan.destination != state.destination)(DomainError("migration-receipt-invalid"))
      path <- F.fromOption(DomainError("payload-directory-required"))(config.payloadDirectory)
      witness <- authority.observe(path,files.payload)(identity)
      actual <- roots.binding(files.payload,witness)
      _ <- F.ifThenFail(actual != portable)(DomainError("authority-mismatch"))
      preparing <- roots.preparing(files.payload)
      _ <- F.ifThenFail(preparing)(DomainError("migration-pending"))
      _ <- receipt.plan.imported match
        case Some(imported) => control[F](config,files).flatMap { (root,path) =>
          authority.observe(path,root) { observed =>
            Require(observed.volume == imported.controlVolume && RootBinding.physical(root).inode == imported.control.inode,"authority-mismatch")
          }
        }
        case None => F.unit
    yield AcceptedRootOwnership(Some(portable),portable,receipt.plan.imported)

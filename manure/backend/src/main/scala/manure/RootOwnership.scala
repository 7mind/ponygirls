package manure

import cats.effect.IO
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

object RootOwnership:
  val TemporaryPrefix: RelativeName = RelativeName.parse(".manure-root-prepare-")
  def verify(config: Config,files: RootDirectories,state: RootOwnershipState,
    provider: Option[RootAuthorityProvider]): IO[AcceptedRootOwnership] = IO.defer {
    Require(config.rootBinding == RootBindingMode.Strict ||
      provider.isEmpty && state.destination.isEmpty && state.migration.isEmpty && !state.binding.exists(_.isInstanceOf[PortableRootBinding]),"root-binding-policy")
    state.binding match
      case Some(portable: PortableRootBinding) =>
        val authority=provider.getOrElse(throw DomainError("authority-required"))
        val receipt=state.migration.getOrElse(throw DomainError("migration-receipt-invalid"))
        Require(receipt.status == "applied" && receipt.plan.portable == portable && receipt.plan.destination == state.destination,"migration-receipt-invalid")
        for
          witness <- authority.resource(config.dataDir).use(value => IO.blocking(value.observe(files.payload)))
          _ <- IO.blocking {
            Require(RootMarker.binding(files.payload,witness) == portable,"authority-mismatch")
            Require(!files.payload.hasRootEntryPrefix(TemporaryPrefix,config.migrationManifestMaxEntries),"migration-pending")
          }
          _ <- receipt.plan.imported match
            case Some(imported) =>
              val control=files.control.getOrElse(throw DomainError("migration-required"))
              val path=config.migrationReceiptDir.getOrElse(throw DomainError("migration-required"))
              authority.resource(path).use { value => IO.blocking {
                Require(value.observe(control).volume == imported.controlVolume && RootBinding.physical(control).inode == imported.control.inode,"authority-mismatch")
              }}
            case None => IO.unit
        yield AcceptedRootOwnership(Some(portable),portable,receipt.plan.imported)
      case legacy => IO.blocking {
        Require(state.migration.isEmpty && RootMarker.read(files.payload).isEmpty &&
          !files.payload.hasRootEntryPrefix(TemporaryPrefix,config.migrationManifestMaxEntries),"migration-pending")
        Require(provider.isEmpty,"migration-required")
        val observed=RootBinding.physical(files.payload)
        val binding=config.rootBinding match
          case RootBindingMode.Strict =>
            Require(legacy.forall(_ == observed),"migration-required")
            Some(observed)
          case RootBindingMode.InodeAnchored =>
            Require(legacy.forall(_.inode == observed.inode),"migration-required")
            Some(legacy.getOrElse(observed))
          case RootBindingMode.UnsafeOff => None
        AcceptedRootOwnership(binding,observed,None)
      }
  }

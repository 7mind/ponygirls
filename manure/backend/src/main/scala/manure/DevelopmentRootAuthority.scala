package manure

import distage.ModuleDef
import distage.StandardAxis.World
import java.nio.file.Path
import manure.storage.ConfinedDirectory

/** A simulated mount, supplied by a development scene only. Neither the command nor the serving graph includes
  * this module or derives a mount from configuration. The directory's own physical claim is still checked. */
private[manure] object DevelopmentRootAuthority extends ModuleDef:
  final case class Mount(dataRoot: Path,witness: RootVolumeWitness)
  private final class Dummy(mount: Mount) extends RootVolumeAuthority:
    def observe(root: ConfinedDirectory): RootVolumeWitness =
      Require(mount.dataRoot.startsWith(mount.witness.mountPath),"authority-mismatch")
      try root.physicalIdentity
      catch case scala.util.control.NonFatal(_) => throw DomainError("authority-unavailable")
      mount.witness

  make[RootVolumeAuthority].tagged(World.Mock).from[Dummy]

package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.ArchiveDeclaration
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.FamilyOrder
import chronicle.storage.transfer.Manifest.{Bounds, Digest, Placement, Record, Value}
import ponygirls.clickhouse.EngineConfig

/** The isolated slices of these suites are sources that lack the mandatory directory and Search facts of a real
  * archive. They open the default composition without its Search family: an explicit test assembly, so that no
  * callable production default is without Search. A case about the default itself uses `ClickHouseTransfer.resource`. */
private[clickhouse] object ClickHouseTransferSliceOpen {
  def resource(config: EngineConfig, declaration: ArchiveDeclaration, placement: Placement, accountKey: Digest, adoption: Digest,
    policy: Digest, bounds: Bounds): Resource[IO, StoreImport] =
    ClickHouseTransfer.assembled(config, declaration, placement, accountKey, adoption, policy, bounds)(native =>
      ClickHouseTransfer.installed(declaration, config, native, bounds, indexingDefault = false).filterNot(_.family == FamilyOrder.Search))

  /** The directory facts the default needs beside a fixture's authority rows: the declared profile and its space, and
    * one owner target for each declared user. A slice omits them; a case about the default does not. */
  def directory(declaration: ArchiveDeclaration, epoch: Long = 7L): Vector[Record] = {
    val base = declaration.profiles.preferred
    Vector[Record](Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json)),
      Record.Profile(base.profile, base.embedding.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
      declaration.users.toVector.map(u => Record.OwnerTarget(u.id, base.profile, epoch))
  }
}

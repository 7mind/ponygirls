package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationJournal.Attempt

/** The neutral ordinary-verification contract over the fill leg's fixture, which already decorates the actual joined
  * Archive and held producer of [[ClickHouseHeldProofLegFixture]] with the real fill, the real preparation and the real
  * verifier of the deployment a case names. The decoration adds only what the verification contract writes through:
  * the owner directory of the joined storage, and the request that the actual journal requires of a description. */
private[clickhouse] object ClickHouseVerifyLegFixture extends PiecesPreparationContract.Backend {
  val forms = ClickHouseFillLegFixture.forms
  val pieceCountSealCursor: Boolean = ClickHouseFillLegFixture.pieceCountSealCursor

  def use(config: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFillLegFixture.use(config, form)(inner => work(new VerifyCase(inner)))
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFillLegFixture.withAlternate(config, catalog)(inner => work(new VerifyCase(inner)))

  private final class VerifyCase(inner: PiecesPreparationContract.Fixture) extends PiecesPreparationContract.Fixture {
    export inner.{verifyOwners as _, verifyDescriptionRequest as _, *}

    // The joined storage whose mutations the directory writes through is the one the contract's other writes use.
    def verifyOwners: OwnerMutations = ClickHouseHeldProofLegFixture.archive(inner.competing).native.mutations
    // The actual journal refuses a description whose request is not its attempt's.
    override def verifyDescriptionRequest(attempt: Attempt): String = attempt.request
  }
}

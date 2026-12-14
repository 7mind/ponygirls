package chronicle.storage.clickhouse

import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import ponygirls.retrieval.ManifestVectorForm

/** The vector form that the importer's generation row records ([[StoredGeneration.pieceForm]]).
  *
  * The mark is a fact of the target generation, written WITH the generation when the importer promotes it, and decided
  * from the sealed record alone: it is `Float16` exactly when the source's expectation for the session names THIS
  * generation's installation and that installation is of the half form (the form of a `text` space, which the source
  * holds as exact half values). Everything else is native: a generation with no installation in the sealed record (an
  * archive-only slice, an omission, a historical generation) is never marked. No width or value is inspected, no bits are
  * converted and no query is rounded: only the form that the generation's serving proofs expect follows the mark.
  *
  * The decision reads two staged rows by key, the session's expectation and (when it names one) that installation. The
  * search family stages and validates before any family promotes, and the publication family promotes before the search
  * family (`FamilyOrder`), so both rows are still staged when the generation is promoted. */
private[clickhouse] object ClickHouseTransferGenerationVectorForm {
  import ClickHouseTransferSearchPiecesRows.{candidate, expectation, form, installation, need, refuse}

  /** The form every generation is PRICED in, whatever its own: the row with the mark is the larger of the two, so one rule
    * prices the census and the writer, and a generation that is promoted marked fits where it was priced. */
  val Priced: ManifestVectorForm = ManifestVectorForm.Float16

  /** The form of the pieces projection of `g`, from the rows of the sealed record that `get` finds by key. */
  def decide(g: Record.Generation, get: Key => Option[Record]): ManifestVectorForm =
    get(expectation(g.id.session)) match {
      case None => ManifestVectorForm.Float32
      case Some(e: Record.IndexExpectation) if e.publication.contains(g.id.id) => e.installation match {
        case None => ManifestVectorForm.Float32
        case Some(id) =>
          val at = key(e)
          need(candidate(id, at) == g.id.id, at, Refusal.InvalidRecord)
          get(installation(id)) match {
            case Some(i: Record.IndexInstallation) => form(i.vectorForm.getOrElse(refuse(key(i), Refusal.InvalidRecord)))
            case Some(other) => refuse(key(other), Refusal.InvalidRecord)
            case None => refuse(at, Refusal.MissingLink)
          }
      }
      case Some(_: Record.IndexExpectation) => ManifestVectorForm.Float32
      case Some(other) => refuse(key(other), Refusal.InvalidRecord)
    }

  /** The decision over the rows that the control staged for this restore. */
  def staged(view: ClickHouseTransferKindSeam.StageView, g: Record.Generation): ManifestVectorForm =
    decide(g, k => view.get(Link.Exact(k)))
}

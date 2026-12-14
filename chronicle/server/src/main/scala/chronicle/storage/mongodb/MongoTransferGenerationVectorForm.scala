package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import ponygirls.retrieval.ManifestVectorForm
import scala.collection.mutable

/** The vector form that the importer's generation document records ([[GenerationDocs.withPieceForm]]).
  *
  * The mark is a fact of the target generation, written WITH the generation when the importer promotes it, and
  * decided from the sealed record alone: it is `Float16` exactly when the source's expectation for the session
  * names THIS generation's installation and that installation is of the half form (the form of a `text` space,
  * which the source holds as exact half values). Everything else is native: a generation with no installation of
  * the sealed record (an archive-only slice, an omission, a historical generation) is never marked, and no width
  * or value is inspected. No bits are converted and no query is rounded: only the form that the generation's
  * serving proofs expect follows the mark.
  *
  * The decision reads two staged rows, the session's expectation and (when it names one) that installation. The
  * search family stages and validates before any family promotes, and the publication family promotes before the
  * search family, so both rows are still staged when the generation is promoted. */
private[mongodb] object MongoTransferGenerationVectorForm {
  import MongoTransferPublicationImportFrozen.walk
  import MongoTransferPublicationImportValues.{fail, need, Shape}
  import MongoTransferSearchPiecesRows.{candidate, expectation, form, installation, namespace}

  /** The form every generation is PRICED in, whatever its own: the document with the mark is the larger of the two,
    * so one rule prices the census and the writer. */
  val Priced: ManifestVectorForm = ManifestVectorForm.Float16

  /** The form of the pieces projection that `g` is promoted in. */
  def staged(view: MongoTransferKindSeam.StageView, g: Record.Generation): ManifestVectorForm =
    view.get(Link.Exact(expectation(g.id.session))) match {
      case None => ManifestVectorForm.Float32
      case Some(e: Record.IndexExpectation) if e.publication.contains(g.id.id) => e.installation match {
        case None => ManifestVectorForm.Float32
        case Some(id) =>
          need(candidate(id, key(e)) == g.id.id, e, Refusal.InvalidRecord)
          view.get(Link.Exact(installation(id))) match {
            case Some(i: Record.IndexInstallation) => form(i.vectorForm.getOrElse(fail(i, Refusal.InvalidRecord)))
            case Some(other) => fail(other, Refusal.InvalidRecord)
            case None => fail(e, Refusal.MissingLink)
          }
      }
      case Some(_: Record.IndexExpectation) => ManifestVectorForm.Float32
      case Some(other) => fail(other, Refusal.InvalidRecord)
    }

  /** The staged bytes that [[staged]] reads for each generation: its session's expectation, and the installation that
    * the expectation names when that is this generation's. Held as two sparse maps of one number each. */
  final class Reads private[MongoTransferGenerationVectorForm] (expectations: Map[UUID, Long], installations: Map[UUID, Long]) {
    def of(g: Record.Generation): Long = expectations.getOrElse(g.id.session, 0L) + installations.getOrElse(g.id.id, 0L)
  }

  private def stageBytes(row: Record): Long = ContentRows.size(MongoTransferStage.envelope(Shape, row,
    MongoTransferKindSeam.NativeRow(MongoTransferSearchPiecesRows.stage(row), Vector.empty)))

  def census(source: ExportView, bounds: Bounds): IO[Reads] = IO.defer {
    val expectations = mutable.HashMap.empty[UUID, Long]
    val installations = mutable.HashMap.empty[UUID, Long]
    var held = 0L
    def charge(row: Record): Unit = { held += 64L; need(held <= bounds.bytes, row, Refusal.Limit) }
    // Expectations first, as the search family's own preflight reads them: pricing a staged row admits it, so the
    // first row that the family would refuse is refused here under the same kind and range.
    (walk(source, Kind.IndexExpectation, bounds) {
      case e: Record.IndexExpectation if e.namespace == namespace => charge(e); expectations(e.session) = stageBytes(e)
      case _: Record.IndexExpectation => ()
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(source, Kind.IndexInstallation, bounds) {
      case i: Record.IndexInstallation if i.id.namespace == namespace => charge(i); installations(candidate(i.id, key(i))) = stageBytes(i)
      case _: Record.IndexInstallation => ()
      case other => fail(other, Refusal.InvalidRecord)
    }).map(_ => new Reads(expectations.toMap, installations.toMap))
  }
}

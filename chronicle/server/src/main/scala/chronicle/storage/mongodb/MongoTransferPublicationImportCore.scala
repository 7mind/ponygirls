package chronicle.storage.mongodb

import chronicle.ProblemPassages
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.retrieval.ManifestVectorForm

private[mongodb] object MongoTransferPublicationImportCore {
  import MongoTransferPublicationImportValues.*
  import scala.math.Ordered.orderingToOrdered

  private val Empty = Held(Vector.empty, Vector.empty, Vector.empty)

  /** The generation's publishing job is a fact of the transfer's own Job record for the generation's revision and profile, which the
    * caller reads; a generation without a run has none. A native writer stores it for every publication of a run. */
  private val PricedJob = new UUID(0L, 0L)
  def pricedJob(row: Record.Generation): Option[UUID] = row.run.map(_ => PricedJob)

  def generation(row: Record.Generation, cut: Option[String], membership: Option[PublicationMembership.Slice], flatPieces: Option[Int],
    form: ManifestVectorForm, job: Option[UUID]): BsonDocument = checked(row) {
    need(job.isEmpty || row.run.nonEmpty, row, Refusal.MissingLink)
    need(row.revision > 0 && row.passageCount >= 0L && row.passageCount <= Int.MaxValue, row, Refusal.InvalidRecord)
    val l = row.lineage
    need(flatPieces.isDefined == (l.isEmpty && !row.retired) && flatPieces.forall(_ >= 0), row, Refusal.InvalidDensity)
    l.foreach { v =>
      need(v.version >= 0 && v.pieces >= 0L && v.pieces <= Int.MaxValue && v.lastWindow.forall(_ >= 0), row, Refusal.InvalidRecord)
      need(if (v.version == 0) v.id == row.id.id && v.parent.isEmpty else v.id != row.id.id && v.parent.nonEmpty, row, Refusal.InvalidInterval)
    }
    val holds = Some(if (l.isEmpty) Runs.root(row.id.id) else membership.fold(Empty)(_.held))
    val stored = StoredGeneration(row.id.id, row.id.session, row.profile, row.format.orNull, l.map(_.id), row.run, job,
      row.revision, row.passageCount.toInt, l.fold(flatPieces.getOrElse(0))(_.pieces.toInt), l.map(_.version), l.flatMap(_.parent), row.retired, holds, form)
    val limits = PublicationLimits.production
    need(cut.forall(utf8(_).size <= limits.cutBytes), row, Refusal.Limit)
    val document = GenerationDocs.withLastWindow(GenerationDocs.document(stored, cut), row.id.session, row.id.id, l.flatMap(_.lastWindow))
    val combined = membership.fold(document)(GenerationDocs.withMembership(document, _, limits))
    // The wire record names no form: the mark is proved apart from the record, as the document holds it.
    need(encode(MongoTransferPublicationCore.generation(combined)) == encode(row) && GenerationDocs.pieceForm(combined) == form &&
      GenerationDocs.generation(combined).publishingJob == job, row, Refusal.InvalidRecord)
    combined
  }

  /** The generation's document as the CENSUS prices it, in the form that every generation is priced in
    * ([[MongoTransferGenerationVectorForm.Priced]]) and with a job where it has a run: one rule for the census and for the cost of the writer. */
  def generation(row: Record.Generation, cut: Option[String], membership: Option[PublicationMembership.Slice], flatPieces: Option[Int]): BsonDocument =
    generation(row, cut, membership, flatPieces, MongoTransferGenerationVectorForm.Priced, pricedJob(row))

  def interval(r: Record.Interval): Unit = {
    val valid = r.since.exists(_ >= 0) && r.until.forall(u => r.since.exists(_ < u)) && r.lo < r.hi &&
      r.lo >= Position(0, 0) && r.hi <= Position(Points.Open._1, Points.Open._2)
    need(valid, r, Refusal.InvalidInterval)
  }

  /** Reconstruct only the snapshot alive at this cut and the descriptors this cut closed. The wire
    * provenance is retained independently of the payload origin, even across a carried interval. */
  def membership(r: Record.Generation, intervals: Vector[Record.Interval]): Option[PublicationMembership.Slice] = {
    if (r.retired || r.lineage.isEmpty) None
    else r.lineage.map { l =>
      val current = intervals.filter(i => i.since.exists(_ <= l.version) && i.until.forall(_ > l.version))
      val closed = intervals.filter(_.until.contains(l.version))
      PublicationMembership.at(l.id, l.version, current, closed)
    }
  }

  def passage(r: Record.Passage, data: Resolved): BsonDocument = checked(r) {
    need(r.position >= 0 && r.spanCount > 0, r, Refusal.InvalidDensity)
    val doc = PassageDocs.document(r.origin, r.position, r.id, data(ValueField.Summary), data(ValueField.Payload), r.spanCount)
    need(encode(MongoTransferPublicationCore.passage(doc)) == encode(r), r, Refusal.InvalidRecord)
    doc
  }
  private def coordinates(row: Record, p: SpanBytes): ProblemPassages.SourceSpan = {
    need(p.position >= 0 && p.start >= 0 && p.end > p.start, row, Refusal.InvalidBytes)
    ProblemPassages.SourceSpan(p.messageId, p.position, p.start, p.end)
  }
  def span(r: Record.Span, ordinal: Int): BsonDocument = {
    need(r.position >= 0 && r.position < Long.MaxValue && ordinal >= 0, r, Refusal.InvalidDensity)
    SpanDocs.document(r.origin, ordinal, ProblemPassages.SpanUpdate(r.passage, r.position, coordinates(r, r.bytes)))
  }
  def context(r: Record.Context): BsonDocument = {
    need(r.position >= 0 && r.position < Long.MaxValue, r, Refusal.InvalidDensity)
    SpanDocs.contextDocument(r.origin, r.position, coordinates(r, r.bytes))
  }
}

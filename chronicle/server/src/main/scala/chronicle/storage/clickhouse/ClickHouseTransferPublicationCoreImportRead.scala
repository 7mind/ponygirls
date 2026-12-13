package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Parameter, ReadLimits, ReadView, SnapshotQuery, SnapshotTable}

private[clickhouse] object ClickHouseTransferPublicationCoreImportRead {
  /** Derive the projection from the native pointer and its published revision, not the live head
    * metadata nor a staged generation. Pieces and Tags verify their respective added columns. */
  def projection(view: ReadView, s: StoredSource, g: StoredGeneration, k: Key, limits: ClickHouseTransferPublicationCore.Limits): (String, String) = {
    import ClickHouseTransferPublicationCoreValues.{local, need}
    def row(t: chronicle.storage.clickhouse.Kind, raw: String, max: Long): ponygirls.clickhouse.Row =
      ClickHouseTransferPublicationCoreInventory.point(view, t, raw, k, limits.scan, max)
        .getOrElse(throw TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))
    val bytes = ponygirls.clickhouse.ReadLimits.of(view.maxAnswerBytes).answerBytes
    val revision = local(k)(RevRow.value(row(RevRow.kind, RevRow.key(s.id, g.revision), bytes)))
    val request = ClickHouseTransferSources.request(s.id, s.key, revision, ClickHouseTransferArchiveImportPlan.limits)
    val pointer = s.published.getOrElse(throw TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))
    val expected = ClickHouseTransferPublicationCoreImportRows.publish(s.owner, g, pointer, request, Vector.empty)
    val scope = row(PubRow.kind, expected.head.key, bytes)
    local(k) {
      val held = PubRow.value(scope)
      val scalars = PubRow.value(expected.head)
      need(scope == PubRow.row(scalars.copy(runs = held.runs)) && (g.pieces != 0 || held.runs.isEmpty), k, Refusal.ManifestMismatch)
      val tags = row(PubTagRow.kind, expected.last.key, bytes)
      val generated = PubTagRow.value(tags).generated
      need(tags == PubTagRow.row(PubTagRow.of(s.owner, s.id, generated, request.metadata.tags)), k, Refusal.ManifestMismatch)
      scope.key -> tags.key
    }
  }

  /** A point join proves the expected rows exist, not that facets cannot see extra rows. Enumerate
    * both complete keysets at this checked head, including the case with no published pointer. */
  def projectionCoverage(view: ReadView, keys: Vector[(String, String)], limits: ClickHouseTransferPublicationCore.Limits): Unit = {
    def compare(kind: chronicle.storage.clickhouse.Kind, logical: Kind, expected: Set[String]): Unit = {
      val bytes = expected.iterator.map(k => utf8(k).size.toLong).sum
      val take = expected.size.toLong + 1L
      if (bytes + take * Measure.HeaderBytes > ReadLimits.of(view.maxAnswerBytes).answerBytes)
        throw TransferFailure(Refusal.Limit, Some(logical))
      // LIMIT bounds the result, not the underlying native prefix/granules. Before exposing
      // key text, suppress a malformed answer larger than the entire expected keyset.
      val sql = s"SELECT if(sum(length(key)) OVER () <= {bytes:UInt64}, key, '') AS observed " +
        s"FROM (SELECT key FROM projections LIMIT {take:UInt64})${limits.scan.settings}"
      val actual = try view.select(SnapshotQuery(sql, List(SnapshotTable("projections", kind.name, "")),
        List("bytes" -> Parameter.Whole(bytes), "take" -> Parameter.Whole(take))))(_.text("observed"))
      catch {
        case e: ClickHouseFailure if e.exception.exists(Set(158, 159, 241, 307)) => throw TransferFailure(Refusal.Limit, Some(logical))
        case _: AnswerTooLarge => throw TransferFailure(Refusal.Limit, Some(logical))
      }
      if (actual.size != expected.size || actual.toSet != expected) throw TransferFailure(Refusal.ManifestMismatch, Some(logical))
    }
    compare(PubRow.kind, Kind.Generation, keys.map(_._1).toSet)
    compare(PubTagRow.kind, Kind.PublicationTag, keys.map(_._2).toSet)
  }
}

private[clickhouse] final class ClickHouseTransferPublicationCoreImportRead(limits: ClickHouseTransferPublicationCore.Limits) {
  // Retain locator facts and charges only, never source rows, product bodies, or a runtime unit.
  private val prepared = new AtomicReference[Option[(ExportWitness.Target, ClickHouseTransferPublicationCore)]](None)
  private def prepare(unit: ReadView, at: ExportWitness.Target): ClickHouseTransferPublicationCore = {
    val next = ClickHouseTransferPublicationCore.censusInView(at, limits, unit)
    prepared.set(Some(at -> next))
    next
  }
  private def read(unit: ReadView, at: ExportWitness.Target): ClickHouseTransferPublicationCore =
    prepared.get().collect { case (`at`, census) => census }.getOrElse(prepare(unit, at))
  def page(unit: ReadView, at: ExportWitness.Target, k: Kind, after: Option[Cursor], bounds: Bounds): Page =
    read(unit, at).page(unit, at, k, after, bounds)
  def block(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes =
    read(unit, at).productBlock(unit, at, o, offset)
  def check(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] =
    prepare(unit, at).checkProducts(unit, at, after, bounds)
}

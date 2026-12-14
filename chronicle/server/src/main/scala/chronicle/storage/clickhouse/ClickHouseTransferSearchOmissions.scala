package chronicle.storage.clickhouse

import chronicle.PiecesPreparationJournal as J
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, Run as WireRun, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row}
import ponygirls.retrieval.*

private[clickhouse] object ClickHouseTransferSearchOmissions {
  import ClickHouseTransferSearchPiecesRows.*
  def candidatePrefix(session: UUID, candidate: UUID): Vector[Part] = prefix ++ Vector(Part.Id(session), Part.Id(candidate))
  def logical(l: Incarnation): IndexLife = IndexLife(l.epoch, l.live)
  def native(l: IndexLife): Incarnation = Incarnation(l.epoch, l.live)
  def origin(o: J.Origin): PreparationOrigin = o match {
    case J.Origin.PublishedFill => PreparationOrigin.PublishedFill
    case J.Origin.Claimed(job, run, fence, _) => PreparationOrigin.Claimed(WireRun(job, run), fence)
  }
  def origin(o: PreparationOrigin, g: UUID): J.Origin = o match {
    case PreparationOrigin.PublishedFill => J.Origin.PublishedFill
    case PreparationOrigin.Claimed(run, fence) => J.Origin.Claimed(run.job, run.run, fence, g.toString)
  }
  def historicalPins(r: Record.IndexOmission): Vector[LogicalPin] = r.binding.indexed.toVector.flatMap(i => i.expected.toVector ++ i.carryParent) ++
    r.receipt.detached.toVector.flatMap(_.pin)

  // Retired versions in a terminal receipt are evidence, not references to any living physical pin.
  def attempt(r: Record.IndexOmission, scratch: Boolean = false): J.Attempt = {
    val at = key(r); val b = r.binding; val remaining = native(r.receipt.remaining)
    need(remaining.epoch >= Incarnation.Initial.epoch, at, Refusal.InvalidRecord)
    need(remaining.epoch <= ClickHouseTransferSearchLives.Cap.toLong, at, Refusal.Limit)
    def pin(p: LogicalPin): ManifestPin = {
      need(publication(p.version).nonEmpty && p.descriptionDigest.isEmpty && p.publication.forall(x => publication(p.version).contains(x)),
        at, Refusal.UnrepresentableStaging)
      ManifestPin(p.version, if (scratch) p.publication.fold("")(_.toString) else "")
    }
    need(r.attempt > 0 && b.revision.session == r.session && b.revision.revision > 0 && b.pieceCount >= 0 && b.targetEpoch >= 0L && b.indexingEpoch >= 0L,
      at, Refusal.InvalidRecord)
    // A detach takes one live life to the next, dead; an omission that detached nothing retains whatever life it found.
    need(r.receipt.detached match {
      case Some(d) => native(d.life).live && native(d.life).epoch >= Incarnation.Initial.epoch && remaining == Incarnation(native(d.life).epoch + 1L, false)
      case None => true
    }, at, Refusal.UnrepresentableStaging)
    val indexed = b.indexed.map { i =>
      // The life the attempt prepared in is one that was open, and the detached one when it was detached.
      need(native(i.life).live && native(i.life).epoch >= Incarnation.Initial.epoch && native(i.life).epoch <= remaining.epoch &&
        r.receipt.detached.forall(d => native(d.life) == native(i.life)) && i.version == s"${r.candidate}.${i.digest.hex}" && i.pairCount >= 0 &&
        i.carryParent.forall(i.expected.contains), at, Refusal.UnrepresentableStaging)
      J.Indexed(native(i.life), i.expected.map(p => ManifestHead(pin(p), "")), form(i.form), i.digest.hex, i.pairCount, i.pairDigest.hex, i.carryParent.map(pin))
    }
    need(indexed.nonEmpty == (r.reason == Omission.Piece), at, Refusal.ManifestMismatch)
    J.pending(J.Key(r.session, r.candidate), r.attempt, J.Binding(origin(b.origin, r.candidate), b.owner, b.targetEpoch,
      b.indexingEpoch, b.profile, b.revision.revision, b.revisionBinding, b.previousPublication, b.pieceCount, indexed))
      .notIndexable(J.Reason.valueOf(r.reason.toString)).copy(receipt = Some(J.Receipt.NotIndexed(r.receipt.detached.map(d =>
        J.Detached(native(d.life), d.pin.map(pin))), remaining)))
  }
  def record(a: J.Attempt, pin: ManifestPin => LogicalPin): Record.IndexOmission = {
    val at = Key(Logical.IndexOmission, candidatePrefix(a.key.session, a.key.candidate) :+ Part.Num(a.number))
    val b = a.binding
    val indexed = b.indexed.map(i => OmissionIndex(logical(i.incarnation), i.expected.map(h => pin(h.pin)), form(i.form), a.version.get,
      Digest.parse(i.digest), i.pairCount, Digest.parse(i.pairDigest), i.carryParent.map(pin)))
    a.receipt match {
      case Some(J.Receipt.NotIndexed(detached, remaining)) if a.state == J.State.NotIndexable =>
        Record.IndexOmission(namespace, a.key.session, a.key.candidate, a.number,
          OmissionBinding(origin(b.origin), b.owner, RevisionId(a.key.session, b.revision), b.revisionBinding, b.profile, b.targetEpoch,
            b.indexingEpoch, b.pointer, b.count, indexed), Omission.valueOf(a.reason.getOrElse(refuse(at, Refusal.InvalidRecord)).toString),
          OmissionReceipt(detached.map(d => Detached(logical(d.incarnation), d.pin.map(pin))), logical(remaining)))
      case _ => refuse(at, Refusal.InvalidRecord)
    }
  }
  def stage(row: Record.IndexOmission): Json = {
    val native = ClickHousePiecesJournalRows.row(attempt(row, scratch = true))
    Json.obj("key" -> Json.fromString(native.key), "body" -> Json.fromString(native.body))
  }
  def restore(json: Json): Record.IndexOmission = {
    val at = Key(Logical.IndexOmission, prefix)
    def text(f: String): String = json.hcursor.get[String](f).getOrElse(refuse(at, Refusal.InvalidBytes))
    val a = ClickHousePiecesJournalRows.value(Row(ClickHousePiecesJournalRows.kind.name, text("key"), text("body"), Columns.empty))
    record(a, p => LogicalPin(p.version, Option(p.id).filter(_.nonEmpty).map(UUID.fromString), None))
  }
}

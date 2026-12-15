package chronicle.storage.mongodb

import chronicle.PiecesPreparationJournal as J
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Run as WireRun, *}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import ponygirls.retrieval.*

private[mongodb] object MongoTransferSearchOmissions {
  import MongoTransferSearchHeadsRows.{fail, located, need}
  import MongoTransferSearchPiecesRows.*

  def keyspace(session: UUID, candidate: UUID): Vector[Part] = Vector(Part.Text(namespace), Part.Id(session), Part.Id(candidate))
  def life(l: IndexLife): Incarnation = Incarnation(l.epoch, l.live)
  def life(l: Incarnation): IndexLife = IndexLife(l.epoch, l.live)
  def publication(v: String): Option[UUID] = v.split("\\.", -1) match {
    case Array(a, b) if b.matches("[0-9a-f]{64}") => scala.util.Try(UUID.fromString(a)).toOption.filter(_.toString == a)
    case _ => None
  }
  private def claimed(origin: PreparationOrigin, at: Key, g: UUID): J.Origin = origin match {
    case PreparationOrigin.PublishedFill => J.Origin.PublishedFill
    case PreparationOrigin.Claimed(r, fence) =>
      need(fence >= 0L, at, Refusal.InvalidRecord)
      J.Origin.Claimed(r.job, r.run, fence, g.toString)
  }
  def origin(o: J.Origin): PreparationOrigin = o match {
    case J.Origin.PublishedFill => PreparationOrigin.PublishedFill
    case J.Origin.Claimed(job, run, fence, _) => PreparationOrigin.Claimed(WireRun(job, run), fence)
  }
  def historical(p: LogicalPin, at: Key, scratch: Boolean): ManifestPin = {
    need(p.version.nonEmpty && RetrievalChecks.idWithinBound(p.version) && publication(p.version).nonEmpty && p.descriptionDigest.isEmpty &&
      p.publication.forall(x => publication(p.version).contains(x)), at, Refusal.UnrepresentableStaging)
    // This is a retired receipt, not a dereferenceable adapter pin. The scratch identity preserves the
    // wire option for frame checking; the product receipt keeps only the formerly held version.
    ManifestPin(p.version, if (scratch) p.publication.fold("")(_.toString) else "")
  }
  def assemble(r: Record.IndexOmission, scratch: Boolean): J.Attempt = located(key(r)) {
    val at = key(r); val b = r.binding; val remaining = life(r.receipt.remaining)
    need(r.namespace == namespace && r.attempt > 0 && b.revision.session == r.session && b.revision.revision > 0 &&
      b.pieceCount >= 0 && b.targetEpoch >= 0L && b.indexingEpoch >= 0L, at, Refusal.InvalidRecord)
    need(remaining.epoch >= Initial, at, Refusal.InvalidRecord)
    // An epoch never decreases: a life above the cap cannot be established by any action of an operator.
    need(remaining.epoch <= MongoTransferSearchLives.MaxEpoch, at, Refusal.Limit)
    // A detach takes the one live life that the attempt found to the next epoch, dead. An omission that detached nothing leaves the
    // life it found, which the session's sealed expectation attests: the frozen census and the staged validation compare the two.
    need(r.receipt.detached match {
      case Some(d) => d.life.live && d.life.epoch >= Initial && remaining == Incarnation(d.life.epoch + 1L, false)
      case None => true
    }, at, Refusal.UnrepresentableStaging)
    val indexed = b.indexed.map { i =>
      // The life the attempt prepared in was open: it is the one that was detached (with the head the attempt expected, or none) and
      // no later than the one that remains.
      need(i.life.live && i.life.epoch >= Initial && i.life.epoch <= remaining.epoch && r.receipt.detached.forall(d => d.life == i.life &&
        i.expected.map(_.version) == d.pin.map(_.version)) && i.version == s"${r.candidate}.${i.digest.hex}" && i.pairCount >= 0 &&
        i.carryParent.forall(i.expected.contains), at, Refusal.UnrepresentableStaging)
      J.Indexed(life(i.life), i.expected.map(p => ManifestHead(historical(p, at, scratch), "")), form(i.form), i.digest.hex,
        i.pairCount, i.pairDigest.hex, i.carryParent.map(historical(_, at, scratch)))
    }
    need(indexed.nonEmpty == (r.reason == Omission.Piece), at, Refusal.ManifestMismatch)
    J.pending(J.Key(r.session, r.candidate), r.attempt, J.Binding(claimed(b.origin, at, r.candidate), b.owner, b.targetEpoch,
      b.indexingEpoch, b.profile, b.revision.revision, b.revisionBinding, b.previousPublication, b.pieceCount, indexed))
      .notIndexable(omit(r.reason)).copy(receipt = Some(J.Receipt.NotIndexed(r.receipt.detached.map(d =>
        J.Detached(life(d.life), d.pin.map(historical(_, at, scratch)))), remaining)))
  }
  private def encode(a: J.Attempt, logical: ManifestPin => LogicalPin, at: Key): Record.IndexOmission = {
    val b = a.binding
    val indexed = b.indexed.map(i => OmissionIndex(life(i.incarnation), i.expected.map(h => logical(h.pin)), form(i.form), a.version.get,
      Digest.parse(i.digest), i.pairCount, Digest.parse(i.pairDigest), i.carryParent.map(logical)))
    val binding = OmissionBinding(origin(b.origin), b.owner, RevisionId(a.key.session, b.revision), b.revisionBinding, b.profile,
      b.targetEpoch, b.indexingEpoch, b.pointer, b.count, indexed)
    a.receipt match {
      case Some(J.Receipt.NotIndexed(detached, remaining)) if a.state == J.State.NotIndexable =>
        Record.IndexOmission(namespace, a.key.session, a.key.candidate, a.number, binding,
          Omission.valueOf(a.reason.getOrElse(fail(at, Refusal.InvalidRecord)).toString),
          OmissionReceipt(detached.map(d => Detached(life(d.incarnation), d.pin.map(logical))), life(remaining)))
      case _ => fail(at, Refusal.InvalidRecord)
    }
  }
  def stage(row: Record.IndexOmission): BsonDocument = MongoPiecesJournalDocs.document(assemble(row, scratch = true))
  def restore(doc: BsonDocument): Record.IndexOmission = {
    val at = Key(Kind.IndexOmission, Vector(Part.Text(namespace)))
    located(at) {
      val r = encode(MongoPiecesJournalDocs.attempt(doc), p => LogicalPin(p.version, Option(p.id).filter(_.nonEmpty).map(UUID.fromString), None), at)
      assemble(r, scratch = true)
      r
    }
  }
  def product(unit: ReadUnit, a: J.Attempt): Record.IndexOmission = {
    val at = Key(Kind.IndexOmission, keyspace(a.key.session, a.key.candidate) :+ Part.Num(a.number))
    located(at)(encode(a, p => LogicalPin(p.version, publication(p.version).filter(g => Generations.get(unit, g).exists(_.source == a.key.session)), None), at))
  }
  def promote(unit: WriteUnit, reads: RetrievalUnit, row: Record.IndexOmission): Unit = {
    val at = key(row); val source = row.session.toString
    // The life the receipt leaves was established by the promotion of the sealed expectation: neither opened nor detached here.
    need(reads.manifestHead(source).isEmpty && reads.incarnation(source) == life(row.receipt.remaining), at, Refusal.TargetChanged)
    MongoPiecesJournal.adopt(unit, assemble(row, scratch = false), reads)
  }
}

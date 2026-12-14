package chronicle.storage.mongodb

import chronicle.{SearchPolicy, SessionProjection, PiecesPreparationJournal as J}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Run as WireRun, *}
import chronicle.storage.transfer.{Fixtures as F}
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.{Incarnation, ManifestDescription, ManifestPin, RetrievalLayout}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval, RetrievalLimits}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit}

/** The pieces lives of KEPT sessions, which are advanced by a detach: an installation published again after one (epoch
  * one or more, live), and an omission whose receipt follows one. The shapes are the ones PostgreSQL's own publications
  * leave (`PostgresToMongoPurgedLifeCommandTest`, real histories on an owned PostgreSQL); these cases state the relations
  * of the importer's records, which the importer relaxes only for them, and the promotion of a life beside another
  * session's. Refusals are told by type, kind and range. */
final class MongoTransferKeptLifeTest extends ServerSuite {
  private val Pieces = SessionProjection.piecesNamespace
  private val Cap = MongoTransferSearchLives.MaxEpoch
  private val Request = PageRequest(RowLimit(16), ByteBudget(2L * 1024 * 1024))
  private def life(epoch: Long, live: Boolean): IndexLife = IndexLife(epoch, live)
  private def dead(epoch: Long): Incarnation = Incarnation(epoch, false)
  private def digest(text: String): Digest = Digest.hash(utf8(text))
  private val Content = digest("content")
  private def pin(of: UUID, text: String, named: Boolean = true): LogicalPin = LogicalPin(s"$of.${digest(text).hex}", Option.when(named)(of), None)

  /** The omission of a pointed publication of a kept session: the attempt that prepared in `indexed` (its life and the head it
    * expected), the detach it made, if any, and the life it left. A reason of `Piece` has an index, any other has none. */
  private def omission(session: UUID, candidate: UUID, detached: Option[Detached], remaining: IndexLife,
      indexed: Option[(IndexLife, Option[LogicalPin])], version: Option[String] = None): Record.IndexOmission = {
    val index = indexed.map { (prepared, expected) =>
      OmissionIndex(prepared, expected, HeldVectorForm.Float32, version.getOrElse(s"$candidate.${Content.hex}"), Content, 1, digest("pairs"), None)
    }
    Record.IndexOmission(Pieces, session, candidate, 3, OmissionBinding(PreparationOrigin.Claimed(WireRun(F.id(930), F.id(931)), 7L), "owner",
      RevisionId(session, 4), F.id(932), "profile", 2L, 1L, Some(F.id(933)), 1, index),
      if (index.isEmpty) Omission.Count else Omission.Piece, OmissionReceipt(detached, remaining))
  }
  private def received(record: Record.IndexOmission): Option[J.Receipt] = Some(J.Receipt.NotIndexed(
    record.receipt.detached.map(d => J.Detached(Incarnation(d.life.epoch, d.life.live), d.pin.map(p => ManifestPin(p.version, "")))),
    Incarnation(record.receipt.remaining.epoch, record.receipt.remaining.live)))

  test("an omission after a detach of an advanced life, or one that detached nothing, is assembled as the receipt the native writer leaves, and survives its scratch form") {
    val (s, c, p) = (F.id(901), F.id(902), F.id(903))
    val prior = pin(p, "prior")
    val admitted = Vector(
      "a detach of the live life of epoch one" -> omission(s, c, Some(Detached(life(1L, true), Some(prior))), life(2L, false), Some(life(1L, true) -> Some(prior))),
      "a detach of a headless draft of epoch two" -> omission(s, c, Some(Detached(life(2L, true), None)), life(3L, false), Some(life(2L, true) -> None)),
      "a detach of the last life that the cap carries, with no draft" -> omission(s, c, Some(Detached(life(Cap - 1L, true), Some(prior))), life(Cap, false), None),
      "no detach from a dead life of epoch one" -> omission(s, c, None, life(1L, false), None),
      "no detach, a live draft of epoch two that an earlier life prepared" -> omission(s, c, None, life(2L, true), Some(life(1L, true) -> None)))
    admitted.foreach { (label, record) =>
      assertEquals(MongoTransferSearchOmissions.assemble(record, scratch = false).receipt, received(record), label)
      assertEquals(MongoTransferSearchOmissions.restore(MongoTransferSearchOmissions.stage(record)), record, label)
    }
  }

  private def refusedAs(code: Refusal)(label: String, record: Record.IndexOmission): Unit = {
    val failure = intercept[TransferFailure](MongoTransferSearchOmissions.assemble(record, scratch = false))
    assertEquals((failure.code, failure.kind, failure.range), (code, Some(Kind.IndexOmission), Some(rangeOf(key(record)))), label)
  }

  test("an omission that contradicts the life it detached or the attempt that made it is refused by type, with its kind and range") {
    val (s, c, p) = (F.id(901), F.id(902), F.id(903))
    val prior = pin(p, "prior")
    val detached = Some(Detached(life(1L, true), Some(prior)))
    val prepared = Some(life(1L, true) -> Some(prior))
    Vector(
      "a detach of epoch one that leaves epoch one" -> omission(s, c, detached, life(1L, false), prepared),
      "a detach of epoch one that leaves epoch three" -> omission(s, c, detached, life(3L, false), prepared),
      "a detach of epoch one that leaves a live successor" -> omission(s, c, detached, life(2L, true), prepared),
      "a detach of a dead life" -> omission(s, c, Some(Detached(life(1L, false), Some(prior))), life(2L, false), Some(life(1L, false) -> Some(prior))),
      "an attempt that prepared in another life than the one it detached" -> omission(s, c, Some(Detached(life(1L, true), None)), life(2L, false), Some(life(0L, true) -> None)),
      "an attempt that prepared in a life above the one it left" -> omission(s, c, None, life(1L, false), Some(life(2L, true) -> None)),
      "a detach whose pin is not the head the attempt expected" -> omission(s, c, detached, life(2L, false), Some(life(1L, true) -> Some(pin(p, "another")))),
      "an attempt that names the version of another candidate" -> omission(s, c, detached, life(2L, false), prepared,
        Some(s"${F.id(999)}.${Content.hex}")),
      "a detached pin that names no publication" -> omission(s, c, Some(Detached(life(1L, true), Some(LogicalPin("not-a-publication", None, None)))),
        life(2L, false), None)
    ).foreach((label, record) => refusedAs(Refusal.UnrepresentableStaging)(label, record))
    // The cap is the importer's own: a detach of the last life it carries leaves a life it cannot establish.
    refusedAs(Refusal.Limit)("a detach beyond the cap", omission(s, c, Some(Detached(life(Cap, true), None)), life(Cap + 1L, false), None))
    refusedAs(Refusal.InvalidRecord)("a life below the initial one", omission(s, c, None, life(-1L, false), None))
  }

  test("the lives of a kept session up to the cap are admissible for an installation and its expectation, and the life above it is refused Limit under that record's own key") {
    val (s, g) = (F.id(910), F.id(911))
    val projection = digest("projection")
    val named = MongoTransferSearchPiecesRows.index(s, g, s"$g.${projection.hex}")
    val empty = MongoTransferSearchHeadsRows.description(ManifestDescription(Vector.empty, Set.empty, true, false, None))
    def expectation(epoch: Long): Record.IndexExpectation =
      Record.IndexExpectation(Pieces, s, epoch, true, Some("owner"), Some(g), Some("profile"), IndexPolicy.Install, Some(named), Some(empty))
    def installation(epoch: Long): Record.IndexInstallation = Record.IndexInstallation(named, epoch, Some("profile"), Some("space"), Vector("owner"),
      Some("owner"), InstallationState.Installed, 0, projection, empty,
      Some(IndexBinding(RevisionId(s, 1), F.id(912), 1L, 1L, None, None, None, 0, Some(projection), 0)), LexicalRule.id, Some(HeldVectorForm.Float32))
    (0L to Cap).foreach { epoch =>
      MongoTransferSearchPiecesRows.admissible(expectation(epoch))
      MongoTransferSearchPiecesRows.admissible(installation(epoch))
    }
    Vector[Record](expectation(Cap + 1L), installation(Cap + 1L)).foreach { row =>
      val failure = intercept[TransferFailure](MongoTransferSearchPiecesRows.admissible(row))
      assertEquals((failure.code, failure.kind, failure.range), (Refusal.Limit, Some(row.kind), Some(rangeOf(key(row)))))
    }
  }

  private val index = new MongoRetrieval(Pieces, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)

  database.test("a kept life is established in the expectation's unit and its omission found by the next; an interrupted unit stores nothing, a reopened store goes on, and another session's life is untouched") { db =>
      val store = db.store()
      MongoRetrieval.prepare(store)
      val journal = MongoPiecesJournalDocs.collection
      store.direct.ensure(journal.name, journal.indexes)
      val (unrelated, detaching, retained) = (F.id(920), F.id(921), F.id(922))
      def lives(): Map[UUID, Incarnation] =
        db.store().read(Evidence.reader.lives(_, index, None, Request)).map(l => UUID.fromString(l.source) -> l.incarnation).toMap
      def queue(): (Long, Long) = db.store().read(unit => (index.reads(unit).collectionBacklog.items, index.reads(unit).collectionCheckpoint))
      def establish(session: UUID, life: Incarnation): Unit =
        store.write(unit => MongoTransferSearchLives.establish(unit, index, session, life, MongoTransferSearchPiecesRows.expectation(session)))
      def promote(record: Record.IndexOmission): Unit = store.write { unit =>
        MongoRetrieval.joint(unit, Vector(index)) { views => MongoTransferSearchOmissions.promote(unit, views.head, record) }
      }
      establish(unrelated, dead(1L))
      val before = (lives(), queue())
      assertEquals(before, (Map(unrelated -> dead(1L)), (0L, 1L)))
      // A detach of epoch two of a kept session, and an omission that detached nothing from a dead life of epoch one.
      val earlier = pin(F.id(940), "earlier", named = false)
      val first = omission(detaching, F.id(941), Some(Detached(life(2L, true), Some(earlier))), life(3L, false), Some(life(2L, true) -> Some(earlier)))
      val second = omission(retained, F.id(942), None, life(1L, false), None)
      // The unit that establishes the life is interrupted after its writes: none of it is stored.
      intercept[Exception](store.write { unit =>
        MongoTransferSearchLives.establish(unit, index, detaching, dead(3L), MongoTransferSearchPiecesRows.expectation(detaching))
        throw new IllegalStateException("the unit was interrupted")
      })
      assertEquals((lives(), queue()), before)
      // A reopened store goes on from what the interrupted unit left: the life, then the receipt that finds it.
      val reopened = db.store()
      assertEquals(reopened.read(unit => index.reads(unit).incarnation(detaching.toString)), Incarnation.Initial)
      establish(detaching, dead(3L))
      promote(first)
      establish(retained, dead(1L))
      promote(second)
      assertEquals(lives(), Map(unrelated -> dead(1L), detaching -> dead(3L), retained -> dead(1L)))
      // Every cycle was settled in its own step: the checkpoint rose by one for each detach, and nothing is queued.
      assertEquals(queue(), (0L, 1L + 3L + 1L))
      db.store().read { unit =>
        val reads = index.reads(unit)
        Vector(detaching -> first, retained -> second).foreach { (session, record) =>
          val history = SearchNative.reading(unit)(MongoPiecesJournal.read(_).history(J.Key(session, record.candidate)))
          assertEquals(history.map(_.number), Vector(record.attempt))
          assertEquals(MongoTransferSearchOmissions.product(unit, history.head), record)
          assertEquals(reads.manifestHead(session.toString), None)
        }
        assertEquals(SearchNative.reading(unit)(MongoPiecesJournal.read(_).history(J.Key(unrelated, F.id(999)))), Vector.empty)
        assertEquals(reads.incarnation(unrelated.toString), dead(1L))
      }
      // A life that is established is no replay: the same unit again is refused and stores nothing.
      assertEquals(intercept[TransferFailure](establish(detaching, dead(3L))).code, Refusal.TargetChanged)
      assertEquals((lives(), queue()), (Map(unrelated -> dead(1L), detaching -> dead(3L), retained -> dead(1L)), (0L, 5L)))
  }
}

package chronicle.storage.mongodb

import chronicle.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, HexFormat, UUID}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, Stored}
import ponygirls.retrieval.{ManifestPiece, RetrievalError, RetrievalReads, UnavailableReason}
import ponygirls.retrieval.mongodb.MongoRetrieval

/** Typed plants of the held verifier's contract in MongoDB's own stored form: one document is rewritten or removed by
  * the storage that owns the deployment, and the plant is read back through a store handle of its own (never the
  * verifier's lane): the changed document as the server now holds it, every other document of the collections the
  * plants touch exactly as before, and, where the retrieval port reads the plant, what that port answers. */
private[mongodb] final class MongoHeldVerifyPlants(backend: MongoHeldMixedBackend) extends munit.Assertions {
  import MongoHeldVerifyPlants.*

  private type Image = Map[(String, String), BsonDocument]
  // The held fixture's world is bound to the test's thread; a plant that the verifier's second look runs arrives on
  // another one, so the world is kept at the last call that came from the test's own thread.
  @volatile private var kept = Option.empty[backend.World]
  private def world: backend.World =
    try { val found = backend.world; kept = Some(found); found } catch { case _: IllegalStateException => kept.get }
  /** The fixture's first handle: it started no joined occurrence of its own and is never handed to the verifier here. */
  private def independent: MongoStorage = world.earlier.archive
  private def owner(a: SessionArchive): MongoStorage = world.deployment(a).storage

  private def key(row: BsonDocument): String = row.getString("_id").getValue
  private def image(): Image = independent.reading { unit =>
    Watched.flatMap(name => unit.in(name).all(Query.all.sorted(ContentRows.ascending)).map(row => (name, key(row)) -> row)).toMap
  }

  /** Rewrites (Some) or removes (None) documents in ONE unit of the owning storage, then reads the whole image back:
    * the changed documents are exactly as asked and every other document is unchanged. */
  private def alter(a: SessionArchive)(edits: (String, String, BsonDocument => Option[BsonDocument])*): Image = {
    val before = image()
    val planned = edits.map { (collection, id, change) =>
      val row = before.getOrElse((collection, id), fail(s"no stored $collection document $id"))
      val after = change(row.clone())
      assertNotEquals(after, Some(row), s"$collection $id was not changed")
      (collection, id) -> after
    }
    owner(a).writing { unit =>
      planned.foreach { case ((collection, id), after) =>
        after match {
          case Some(row) => unit.in(collection).put(row)
          case None => assert(unit.in(collection).delete(id))
        }
      }
    }
    val now = image()
    planned.foreach { case (at, after) => assertEquals(now.get(at), after) }
    val touched = planned.map(_._1).toSet
    assertEquals(now.removedAll(touched), before.removedAll(touched))
    before
  }

  private def stored(collection: String, row: BsonDocument): Stored = Stored(collection, row)
  private def index[A](a: SessionArchive)(read: RetrievalReads => A): A =
    owner(a).searchUnits.get.readForVerify((_, _, pieces, _) => read(pieces))

  private def ns: String = Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(UTF_8))
  private def number(n: Long): String = String.format(java.util.Locale.ROOT, "%019d", java.lang.Long.valueOf(n))
  private def headKey(source: String): String = s"h/$ns/${HexFormat.of().formatHex(source.getBytes(UTF_8))}"

  /** The stored physical piece document of a logical slot of an installed head: through the stored range that holds it. */
  private def physical(receipt: HeldRestoreJournal.Receipt, slot: Int): String = {
    val prefix = s"r/$ns/${receipt.head.pin.id}/"
    val held = image().collect { case ((collection, id), row) if collection == MongoRetrieval.Staged && id.startsWith(prefix) => stored(MongoRetrieval.Staged, row) }
    val covering = held.filter(r => r.int("first") <= slot && slot < r.int("first") + r.int("count"))
    assertEquals(covering.size, 1, s"stored ranges of slot $slot")
    val range = covering.head
    s"b/$ns/${range.text("origin")}/${number(range.int("offset").toLong + slot - range.int("first"))}"
  }

  // ---- damage to the installed index (the contract's `changeIndex`) -------------------------------------------------

  def changeIndex(a: SessionArchive, receipt: HeldRestoreJournal.Receipt, damage: String): Unit = {
    val source = receipt.token.stage.source
    val count = receipt.binding.count
    assertEquals(index(a)(_.manifestHead(source)), Some(receipt.head))
    val record = index(a)(_.manifestRecords(None, 8)).find(_.source == source).get
    val content = if (count == 0) Vector.empty[ManifestPiece] else index(a)(_.manifestPieces(source, receipt.head.pin, 0, count))
    val staged = MongoRetrieval.Staged
    damage match {
      case "attributes" =>
        alter(a)((staged, s"a/$ns/${receipt.head.metadataRevision}/${number(0)}", row => {
          row.getArray("pairs").get(0).asDocument().put("v", Doc.text("different")); Some(row)
        }))
        val changed = index(a)(_.manifestRecords(None, 8)).find(_.source == source).get
        assertEquals(changed.copy(description = record.description), record)
        assertEquals(changed.description.attributes.tail, record.description.attributes.tail)
        assertNotEquals(changed.description.attributes.head, record.description.attributes.head)
      case "header" =>
        alter(a)((staged, headKey(source), row => { row.getDocument("identity").put("admissionOwner", Doc.text("wrong-owner")); Some(row) }))
        val changed = index(a)(_.manifestRecords(None, 8)).find(_.source == source).get
        assertEquals(changed.admissionOwner, Some("wrong-owner"))
        assertEquals(changed.copy(admissionOwner = record.admissionOwner), record)
      case "component" | "tie" | "missing-slot" =>
        val slot = if (damage == "tie") 1 else 0
        val at = physical(receipt, slot)
        alter(a)((staged, at, row => damage match {
          case "missing-slot" => None
          case "tie" =>
            val tie = Option(row.get("legacyOrdinal")).filter(_.isInt32).map(_.asInt32().getValue + 1).getOrElse(1)
            row.put("legacyOrdinal", Doc.int(tie)); Some(row)
          case _ =>
            val bits = stored(staged, row).vector("vector").clone()
            bits(0) = if (bits(0) == 1f) 2f else 1f
            row.put("vector", Doc.vector(bits)); Some(row)
        }))
        if (count - slot - 1 > 0)
          assertEquals(index(a)(_.manifestPieces(source, receipt.head.pin, slot + 1, count - slot - 1)), content.drop(slot + 1))
        if (damage == "missing-slot") {
          val refused = intercept[RetrievalError](index(a)(_.manifestPieces(source, receipt.head.pin, slot, 1)))
          assertEquals(refused.reason, Some(UnavailableReason.Incomplete))
        } else {
          val changed = index(a)(_.manifestPieces(source, receipt.head.pin, slot, 1)).head
          assertEquals(changed.copy(digest = content(slot).digest), content(slot))
          assertNotEquals(changed.digest, content(slot).digest)
        }
        if (slot > 0) assertEquals(index(a)(_.manifestPieces(source, receipt.head.pin, 0, slot)), content.take(slot))
    }
    assertEquals(index(a)(_.manifestHead(source)), Some(receipt.head))
  }

  // ---- the legacy postings ---------------------------------------------------------------------------------------

  /** Removes the dense word posting of one chunk (the exact legacy posting), leaving its vector document, its piece
    * document and every other posting. */
  def dropPosting(a: SessionArchive, chunk: UUID): Unit = {
    val words = independent.reading(_.in(SearchDocs.words.name).all(Query(Doc(SearchEntry.Id -> Doc.text(chunk.toString)))))
    assertEquals(words.size, 1, s"word postings of chunk $chunk")
    val at = key(words.head)
    val before = image()
    assert(before.contains((SearchDocs.vectors.name, at)) && before.contains((PieceDocs.collection.name, at)), s"the other documents of $at")
    alter(a)((SearchDocs.words.name, at, _ => None))
  }

  /** The legacy ties as the postings store them: no `rank` field is the slot itself, `rank: null` an absent tie and
    * a number a non-slot tie. The words document and the vector document of a piece must say the same. */
  def ties(generation: UUID, count: Int): Vector[Option[Int]] = {
    val now = image()
    Vector.tabulate(count) { ordinal =>
      val at = PieceDocs.key(generation, ordinal)
      def rank(collection: String): Option[Int] = {
        val row = stored(collection, now((collection, at)))
        if (row.document.containsKey(SearchDocs.Rank)) row.intOption(SearchDocs.Rank) else Some(row.int(SearchEntry.Ordinal))
      }
      val tie = rank(SearchDocs.words.name)
      assertEquals(rank(SearchDocs.vectors.name), tie)
      tie
    }
  }

  /** Before the proof: slot 1 gets an absent tie and slot 2 a non-slot tie (the other slots keep the slot). */
  def beforeProof(a: SessionArchive, generation: UUID, count: Int): Unit = if (count > 2) {
    val planted = List(1 -> Option.empty[Int], 2 -> Some(31))
    val edits = planted.flatMap { (ordinal, tie) =>
      val at = PieceDocs.key(generation, ordinal)
      val id = independent.reading(unit => stored(SearchDocs.words.name, SearchDocs.words.in(unit).get(at).get).text(SearchEntry.Id))
      Vector[(String, String, BsonDocument => Option[BsonDocument])](
        (SearchDocs.words.name, at, row => { row.put(SearchDocs.Rank, Doc.optional(tie)(Doc.int)); row.put(SearchDocs.HasVector, Doc.flag(true)); Some(row) }),
        (SearchDocs.vectors.name, at, row => { row.put(SearchDocs.Rank, Doc.optional(tie)(Doc.int)); row.put(SearchEntry.Id, Doc.text(id)); Some(row) }))
    }
    alter(a)(edits*)
    assertEquals(ties(generation, count), Vector(Some(0), None, Some(31)) ++ Vector.tabulate(count - 3)(i => Some(i + 3)))
  }

  /** What the postings, vectors and pieces of the generation's own pieces, its generation document and its published
    * scope hold now. */
  def legacyState(generation: UUID): Any = independent.reading { unit =>
    def under(collection: String) = unit.in(collection).all(Query(Keys.under(Keys.id(generation))).sorted(ContentRows.ascending))
    (under(SearchDocs.words.name), under(SearchDocs.vectors.name), under(PieceDocs.collection.name),
      unit.in(GenerationDocs.collection.name).get(generation.toString),
      unit.in(Published.collection.name).all(Query(Doc(SearchPublication.Generation -> Doc.text(generation.toString))).sorted(ContentRows.ascending)))
  }

  // ---- the heads a verifier arrangement installs directly --------------------------------------------------------

  /** The head documents of the pieces namespace as stored now, by source. */
  def heads(): Map[String, BsonDocument] = {
    val prefix = s"h/$ns/"
    image().collect { case ((collection, id), row) if collection == MongoRetrieval.Staged && id.startsWith(prefix) => stored(collection, row).text("source") -> row }
  }

  /** Installs of `sources` in one unit must each have written a live head of the PIECES namespace (a head of the heads
    * namespace does not count), and nothing else of that namespace. */
  def sawHeads(before: Map[String, BsonDocument], sources: Seq[UUID]): Unit = {
    val now = heads()
    assertEquals(now.keySet.diff(before.keySet), sources.map(_.toString).toSet.diff(before.keySet))
    sources.foreach { id =>
      val row = stored(MongoRetrieval.Staged, now(id.toString))
      assertEquals(row.id, headKey(id.toString))
      assert(row.nested("incarnation").flag("live"), s"head of $id is not live")
      assertEquals(row.text("root"), row.nested("head").nested("pin").text("id"))
    }
    before.foreach((source, row) => if (!sources.exists(_.toString == source)) assertEquals(now.get(source), Some(row)))
  }
}

private[mongodb] object MongoHeldVerifyPlants {
  /** The collections the plants touch or must leave as they are: the index, the legacy publication and its postings,
    * and the three journals. */
  val Watched: Vector[String] = Vector(MongoRetrieval.Staged, SearchDocs.words.name, SearchDocs.vectors.name, PieceDocs.collection.name,
    GenerationDocs.collection.name, Published.collection.name, Sources.collection.name, MongoHeldRestoreJournal.collection.name,
    MongoHeldPiecesJournal.collection.name, MongoPiecesJournalDocs.collection.name)
}

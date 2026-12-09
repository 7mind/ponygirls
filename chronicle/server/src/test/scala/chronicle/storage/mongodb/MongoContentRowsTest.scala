package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{IngestReceipt, IngestRequest, Metadata, SourceIdentity}
import io.circe.Json
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, MongoFailure, Query, Stored}

/** The documents of content on the MongoDB storage and their reads over planted documents: each document as its
  * Scaladoc states it, field by field and type by type; a document that is not what this storage writes; who may
  * read a source; a revision's extent, its whole document and its description; what a description costs a read; the
  * ranges of keys that the content of a revision is read by; and what a document measures. */
final class MongoContentRowsTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private def started(fixture: MongoFixture): MongoStorage = {
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  private def text(value: String): BsonValue = Doc.text(value)
  /** `body` fails for a stored document that cannot be read: the store's `stored-row`, which a unit's boundary makes a
    * storage failure of the class `Fault`. */
  private def storedRow(body: => Any)(using munit.Location): Unit = {
    val failure = try { body; fail("a document that this storage does not write was read") } catch { case error: MongoFailure => Failures.ofStore(error); case error: StorageFailure => error }
    assertEquals((StorageFailure.classOf(failure), StorageFailure.state(failure)), (Some(StorageFailureClass.Fault), Some("stored-row")))
  }
  private def plant(storage: MongoStorage, collection: Collection, document: BsonDocument): Unit = storage.writing(_.in(collection.name).put(document))
  private def request(): IngestRequest = Fixtures.snapshot()
  private def revision(source: UUID, number: Int, base: Int, messages: Int, snapshot: IngestRequest, last: Option[String]): StoredRevision =
    StoredRevision(source, number, UUID.randomUUID(), base, messages, snapshot.files.map(file => StoredFile(file.path, file.sha256, file.content.length.toLong)),
      MessageChain.extend(MessageChain.initial, snapshot.messages).toVector, extendable = true, last, Revisions.described(snapshot), Revisions.envelope(snapshot))
  private def source(owner: String, head: Int): StoredSource = StoredSource(UUID.randomUUID(), owner, Wire.hash(UUID.randomUUID().toString), head, tombstone = false, "producer", None, None)

  test("the catalogue holds the seven collections of content, each under its name and with its indexes: the sources by an owner's source key, unique, and by a producer's session id, the heads by a message's id in its epoch") {
    assertEquals(ContentPorts.collections.map(_.name), Vector("ch_sources", "ch_revisions", "ch_receipts", "ch_messages", "ch_message_pieces", "ch_raw", "ch_ingests"))
    assert(ContentPorts.collections.forall(Catalogue.all.contains))
    assertEquals(ContentPorts.collections.map(_.indexes.map(index => (index.name, index.keys.toBsonDocument, index.unique))), Vector(
      Vector(("keyed", Doc("owner" -> Doc.int(1), "key" -> Doc.int(1)), true), ("produced", Doc("owner" -> Doc.int(1), "producer" -> Doc.int(1)), false)),
      Vector.empty, Vector.empty, Vector(("named", Doc("epoch" -> Doc.int(1), "id" -> Doc.int(1)), false), ("sizes", Doc("_id" -> Doc.int(1), "bytes" -> Doc.int(1)), false)), Vector.empty, Vector.empty, Vector.empty))
    assertEquals(ContentPorts.collections.map(_.entries), Vector(3, 1, 1, 3, 1, 1, 1))
    assertEquals(FindPorts.collections, Vector.empty)
  }

  test("each document of content holds the fields its Scaladoc states, of the types it states, under the key it states, and is read back as it was written") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (id, generation, lineage) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val bare = StoredSource(id, "a", "k" * 64, 7, tombstone = false, "session/1", None, None)
    assertEquals(Sources.document(bare), Doc("_id" -> text(id.toString), "owner" -> text("a"), "key" -> text("k" * 64), "head" -> Doc.int(7), "tombstone" -> Doc.flag(false),
      "producer" -> text("session/1"), "subagent" -> BsonNull.VALUE, "published" -> BsonNull.VALUE))
    val published = bare.copy(id = UUID.randomUUID(), key = "j" * 64, tombstone = true, subagent = Some("sub"), published = Some(PublishedGeneration(generation, 5, lineage, 2)))
    assertEquals(Sources.document(published).get("published"), Doc("generation" -> text(generation.toString), "lineage" -> text(lineage.toString), "revision" -> Doc.int(5), "version" -> Doc.int(2)))
    assertEquals(Sources.document(published).get("subagent"), text("sub"))
    storage.writing { unit => Sources.insert(unit, bare); Sources.insert(unit, published) }
    assertEquals(storage.reading(unit => (Sources.get(unit, id), Sources.get(unit, published.id))), (Some(bare), Some(published)))

    val snapshot = request()
    val stored = revision(id, 7, 3, 12, snapshot, Some("2026-01-01T00:00:00.123456789Z")).copy(files = List(StoredFile("a/b.jsonl", "d" * 64, 1L << 40), StoredFile("c", "e" * 64, 0L)), extendable = false)
    assertEquals(Revisions.document(stored), Doc("_id" -> text(s"$id/0000000007"), "binding" -> text(stored.binding.toString), "base" -> Doc.int(3), "messages" -> Doc.int(12),
      "files" -> Doc.array(List(Doc("path" -> text("a/b.jsonl"), "sha256" -> text("d" * 64), "bytes" -> Doc.long(1L << 40)), Doc("path" -> text("c"), "sha256" -> text("e" * 64), "bytes" -> Doc.long(0L)))),
      "chain" -> Doc.bytes(stored.chain.toArray), "extendable" -> Doc.flag(false), "last" -> text("2026-01-01T00:00:00.123456789Z"), "described" -> Doc.long(stored.described),
      "envelope" -> text(EpochWriter.envelope(snapshot))))
    assertEquals(stored.chain.size, MessageChain.bytes)
    val timeless = revision(id, 8, 8, 0, snapshot, None)
    assertEquals(Revisions.document(timeless).get("last"), BsonNull.VALUE)
    storage.writing { unit => Revisions.insert(unit, stored); Revisions.insert(unit, timeless) }
    assertEquals(storage.reading(unit => (Content.revision(unit, id, 7), Content.revision(unit, id, 8))), (Some(stored), Some(timeless)))
    assertEquals(stored.request, snapshot.copy(messages = Nil, files = Nil))

    val receipt = StoredReceipt("f" * 64, IngestReceipt(UUID.randomUUID(), id, 7, UUID.randomUUID()))
    assertEquals(Receipts.document(receipt), Doc("_id" -> text(s"$id/${receipt.receipt.requestId}"), "digest" -> text("f" * 64), "revision" -> Doc.int(7), "job" -> text(receipt.receipt.jobId.toString)))
    storage.writing(Receipts.insert(_, receipt))
    assertEquals(storage.reading(unit => (Receipts.get(unit, id, receipt.receipt.requestId), Receipts.get(unit, id, UUID.randomUUID()), Receipts.get(unit, UUID.randomUUID(), receipt.receipt.requestId))),
      (Some(receipt), None, None))

    val epoch = ContentEpoch(id, 3)
    val head = StoredHead(11, "m/11", "user", """{"id":"m/11"}""", 1L << 33, 1L << 32, 65536, 6, 6)
    val row = Heads.document(epoch, head)
    assertEquals(row.getInt64("bytes").getValue, new org.bson.RawBsonDocument(row, new org.bson.codecs.BsonDocumentCodec).getByteBuffer.remaining.toLong, "a head holds its size in BSON")
    row.remove("bytes")
    assertEquals(row, Doc("_id" -> text(s"$id/0000000003/0000000011"), "epoch" -> text(s"$id/0000000003"), "id" -> text("m/11"), "role" -> text("user"), "rest" -> text("""{"id":"m/11"}"""),
      "cost" -> Doc.long(1L << 33), "size" -> Doc.long(1L << 32), "step" -> Doc.int(65536), "idCost" -> Doc.int(6), "roleCost" -> Doc.int(6)))
    assertEquals(Heads.head(Heads.document(epoch, head)), head)
    val piece = StoredPiece(11, 4, "\u0000\u007f\u0080\u00ff", "fold \ud83d\ude42", 6)
    assertEquals(Pieces.document(epoch, piece), Doc("_id" -> text(s"$id/0000000003/0000000011/0000000004"), "octets" -> text("\u0000\u007f\u0080\u00ff"), "fold" -> text("fold \ud83d\ude42"), "idCost" -> Doc.int(6)))
    val stride = StoredStride(2, 1L << 40, Array[Byte](0, 1, -1, 127, -128))
    assertEquals(RawStrides.document(epoch, stride), Doc("_id" -> text(s"$id/0000000003/0000000002/0000001099511627776"), "bytes" -> Doc.bytes(Array[Byte](0, 1, -1, 127, -128))))
    storage.writing { unit =>
      Pieces.collection.in(unit).insert(Pieces.document(epoch, piece))
      RawStrides.collection.in(unit).insert(RawStrides.document(epoch, stride))
    }
    // The server keeps a text of the code points U+0000 to U+00FF and bytes as they were written.
    assertEquals(storage.reading(unit => Pieces.collection.in(unit).all(Query.all).map(Pieces.piece)), Vector(piece))
    val read = storage.reading(unit => RawStrides.collection.in(unit).all(Query.all).map(RawStrides.stride))
    assertEquals(read.map(found => (found.file, found.at, found.bytes.toList)), Vector((2, 1L << 40, List[Byte](0, 1, -1, 127, -128))))

    val owner = IngestOwner(UUID.randomUUID(), id)
    storage.writing(Ingests.put(_, "a/b%c", "k" * 64, owner))
    assertEquals(fixture.db.rows("ch_ingests"), Vector(Doc("_id" -> text(s"a%2Fb%25c/${"k" * 64}"), "attempt" -> text(owner.attempt.toString), "source" -> text(id.toString))))
    assertEquals(storage.reading(unit => (Ingests.get(unit, "a/b%c", "k" * 64), Ingests.get(unit, "a", "k" * 64))), (Some(owner), None))
    val taken = owner.copy(attempt = UUID.randomUUID())
    storage.writing(Ingests.put(_, "a/b%c", "k" * 64, taken))
    assertEquals(storage.reading(Ingests.get(_, "a/b%c", "k" * 64)), Some(taken))
    storage.writing(Ingests.delete(_, "a/b%c", "k" * 64))
    assertEquals(fixture.db.rows("ch_ingests"), Vector.empty)
  }}

  test("a head switch sets a source's head and a publication's switch its published generation, each by itself: neither replaces the document, and neither writes a source that the store does not have") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = source("a", 1)
    storage.writing(Sources.insert(_, first))
    val published = PublishedGeneration(UUID.randomUUID(), 1, UUID.randomUUID(), 0)
    storage.writing(Sources.publish(_, first.id, Some(published)))
    storage.writing(Sources.advance(_, first.id, 2))
    assertEquals(storage.reading(Sources.get(_, first.id)), Some(first.copy(head = 2, published = Some(published))))
    storage.writing(Sources.publish(_, first.id, None))
    assertEquals(storage.reading(Sources.get(_, first.id)), Some(first.copy(head = 2)))
    assertEquals(intercept[DomainError](storage.writing(Sources.advance(_, UUID.randomUUID(), 2))).code, "internal")
    assertEquals(intercept[DomainError](storage.writing(Sources.publish(_, UUID.randomUUID(), Some(published)))).code, "internal")
    assertEquals(fixture.db.rows("ch_sources").size, 1)
  }}

  test("a stored document that is not what this storage writes is the store's stored-row, a failure of the class Fault, and never read as a default: a missing field, a field of another type, an id that is no canonical UUID, a key of other components, an envelope that is no request") { MongoFixture { fixture =>
    val storage = started(fixture)
    val good = source("a", 1)
    def broken(change: BsonDocument => Unit): UUID = {
      val changed = Sources.document(good.copy(id = UUID.randomUUID(), key = Wire.hash(UUID.randomUUID().toString)))
      change(changed)
      plant(storage, Sources.collection, changed)
      UUID.fromString(changed.getString("_id").getValue)
    }
    List[BsonDocument => Unit](_.remove("owner"), _.remove("tombstone"), _.remove("subagent"), _.remove("published"), _.put("head", Doc.long(1L)), _.put("tombstone", Doc.int(0)),
      _.put("published", Doc.text("none")), _.put("published", Doc("generation" -> Doc.text(UUID.randomUUID().toString))),
      _.put("published", Doc("generation" -> Doc.text("no id"), "lineage" -> Doc.text(UUID.randomUUID().toString), "revision" -> Doc.int(1), "version" -> Doc.int(0))))
      .foreach { change => val id = broken(change); storedRow(storage.reading(Sources.get(_, id))) }
    plant(storage, Sources.collection, { val document = Sources.document(good); document.put("_id", Doc.text(good.id.toString.toUpperCase)); document })
    storedRow(storage.reading(_.in(Sources.collection.name).all(Query.id(good.id.toString.toUpperCase)).map(Sources.source)))

    val id = UUID.randomUUID()
    val stored = revision(id, 1, 1, 1, request(), None)
    def revised(number: Int)(change: BsonDocument => Unit): Unit = {
      val changed = Revisions.document(stored.copy(revision = number))
      change(changed)
      plant(storage, Revisions.collection, changed)
    }
    revised(1)(_.remove("last")); revised(2)(_.put("chain", Doc.text("00"))); revised(3)(_.put("files", Doc.array(List(Doc.text("a")))))
    revised(4)(_.put("files", Doc.array(List(Doc("path" -> Doc.text("a"), "sha256" -> Doc.text("b"), "bytes" -> Doc.int(1))))))
    revised(5)(_.put("envelope", Doc.text("{"))); revised(6)(_.put("envelope", Doc.text("""{"requestId":"no request"}"""))); revised(7)(_.put("messages", Doc.long(1L)))
    (1 to 4).foreach(number => storedRow(storage.reading(Content.revision(_, id, number))))
    // The envelope is read where it is asked for: the document with one that is no request is read, its request is not.
    List(5, 6).foreach { number =>
      assertEquals(storage.reading(Content.revision(_, id, number)).map(_.revision), Some(number))
      storedRow(storage.reading(Content.revision(_, id, number).map(_.request)))
      storedRow(storage.reading(Content.descriptions(_, List(id -> number))))
      assertEquals(storage.reading(Content.extent(_, id, number)), Some(RevisionExtent(id, number, 1, 1)))
    }
    storedRow(storage.reading(Content.extent(_, id, 7)))
    storedRow(storage.reading(Content.extents(_, id, List(1, 7))))
    // The latest time of a revision's messages is the text of an instant as this storage writes it, kept with every
    // digit: a text that is no instant, and an instant written another way, are no documents of this storage.
    List("yesterday", "2026-01-01", "2026-01-01T00:00:00.5Z", "2026-01-01T00:00:00+00:00", "").zipWithIndex.foreach { (text, index) =>
      revised(10 + index)(_.put("last", Doc.text(text)))
      storedRow(storage.reading(Content.revision(_, id, 10 + index)))
      storedRow(storage.reading(Content.descriptions(_, List(id -> (10 + index)), None)))
      storedRow(storage.reading(Content.layout(_, id, 10 + index)))
      assertEquals(storage.reading(Content.extent(_, id, 10 + index)), Some(RevisionExtent(id, 10 + index, 1, 1)), "an extent reads no time")
    }
    List("2026-01-01T00:00:00Z", "2026-01-01T00:00:00.500Z", "2026-01-01T00:00:00.123456789Z", "+12026-01-01T00:00:00Z", "-0001-12-31T23:59:59.000001Z").zipWithIndex.foreach { (text, index) =>
      revised(20 + index)(_.put("last", Doc.text(text)))
      assertEquals(storage.reading(unit => (Content.revision(unit, id, 20 + index).flatMap(_.last), Content.descriptions(unit, List(id -> (20 + index)), None).values.flatMap(_.last).toList,
        Content.layout(unit, id, 20 + index).flatMap(_.last))), (Some(text), List(text), Some(text)))
    }
    // Keys that this storage does not write.
    List(s"$id/1", s"$id/000000000a", s"$id/0000000001/0", s"${id.toString.toUpperCase}/0000000001", s"$id/9999999999").foreach { key =>
      val document = Revisions.document(stored); document.put("_id", Doc.text(key))
      storedRow(Revisions.revision(document)); storedRow(Revisions.extent(document)); storedRow(Revisions.described(document))
    }
    val epoch = ContentEpoch(id, 1)
    val head = Heads.document(epoch, StoredHead(0, "m", "user", "{}", 1L, 0L, 1, 3, 6))
    List[BsonDocument => Unit](_.remove("step"), _.remove("role"), _.put("cost", Doc.int(1)), _.put("_id", Doc.text(s"$id/0000000001")), _.put("_id", Doc.text(s"$id/0000000001/1"))).foreach { change =>
      val changed = head.clone(); change(changed)
      storedRow(Heads.head(changed))
    }
    val piece = Pieces.document(epoch, StoredPiece(0, 0, "o", "f", 3))
    List[BsonDocument => Unit](_.remove("fold"), _.put("octets", Doc.bytes(Array[Byte](1))), _.put("_id", Doc.text(s"$id/0000000001/0000000000"))).foreach { change =>
      val changed = piece.clone(); change(changed)
      storedRow(Pieces.piece(changed))
    }
    val stride = RawStrides.document(epoch, StoredStride(0, 0L, Array[Byte](1)))
    List[BsonDocument => Unit](_.put("bytes", Doc.text("a")), _.put("_id", Doc.text(s"$id/0000000001/0000000000/0000000000"))).foreach { change =>
      val changed = stride.clone(); change(changed)
      storedRow(RawStrides.stride(changed))
    }
    plant(storage, Ingests.collection, Doc("_id" -> Doc.text(Ingests.key("a", "k")), "attempt" -> Doc.text("none"), "source" -> Doc.text(id.toString)))
    storedRow(storage.reading(Ingests.get(_, "a", "k")))
    plant(storage, Receipts.collection, Doc("_id" -> Doc.text(Receipts.key(id, id)), "digest" -> Doc.text("d"), "revision" -> Doc.int(1)))
    storedRow(storage.reading(Receipts.get(_, id, id)))
  }}

  test("who may read a source is one function: the source's owner while it is an enabled user and the source was not removed; any other reader and any other id is none, and the two are not told apart") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (mine, other, removed) = (source("a", 1), source("b", 1), source("a", 1).copy(tombstone = true))
    storage.writing(unit => List(mine, other, removed).foreach(Sources.insert(unit, _)))
    def readable(reader: String, id: UUID): Option[StoredSource] = storage.reading(Sources.readable(_, reader, id))
    assertEquals(readable("a", mine.id), Some(mine))
    assertEquals(readable("b", other.id), Some(other))
    assertEquals(List(readable("b", mine.id), readable("c", mine.id), readable("unknown-user", mine.id), readable("", mine.id), readable("a", other.id), readable("a", removed.id),
      readable("a", UUID.randomUUID())), List.fill(7)(None))
    storage.writing(Users.enable(_, "a", false))
    assertEquals((readable("a", mine.id), readable("b", other.id)), (None, Some(other)))
    storage.writing(Users.enable(_, "a", true))
    assertEquals(readable("a", mine.id), Some(mine))
    // The source of an owner's source key, and several sources by their ids: what the store has of them.
    assertEquals(storage.reading(unit => (Sources.keyed(unit, "a", mine.key), Sources.keyed(unit, "b", mine.key), Sources.keyed(unit, "a", other.key))), (Some(mine), None, None))
    assertEquals(storage.reading(Sources.all(_, List(mine.id, removed.id, UUID.randomUUID(), mine.id))), Map(mine.id -> mine, removed.id -> removed))
    assertEquals(storage.reading(Sources.all(_, Nil)), Map.empty[UUID, StoredSource])
    assertEquals(storage.reading(Sources.all(_, List(mine.id, other.id, UUID.randomUUID()), Some(scala.concurrent.duration.Duration(5, "s")))), Map(mine.id -> mine, other.id -> other))
    // An owner's sources that were not removed, by the owner's keys of the index.
    val second = source("a", 3)
    storage.writing(Sources.insert(_, second))
    assertEquals(storage.reading(unit => List("a", "b", "c", "").map(Sources.owned(unit, _, None).toSet)), List(Set(mine, second), Set(other), Set.empty, Set.empty))
  }}

  test("a revision is read by its source and its number: its extent without its envelope, several extents, its whole document, several whole, and the descriptions, each of the revisions the store has; a revision continues another by appends alone when both are of one epoch and it holds at least the other's messages") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (id, other) = (UUID.randomUUID(), UUID.randomUUID())
    val snapshots = List.fill(4)(request())
    val revisions = List(revision(id, 1, 1, 2, snapshots(0), None), revision(id, 2, 1, 5, snapshots(1), Some("2026-02-03T04:05:06Z")), revision(id, 3, 3, 1, snapshots(2), None),
      revision(other, 1, 1, 9, snapshots(3), None))
    storage.writing(unit => revisions.foreach(Revisions.insert(unit, _)))
    val extents = revisions.map(_.extent)
    assertEquals(extents, List(RevisionExtent(id, 1, 1, 2), RevisionExtent(id, 2, 1, 5), RevisionExtent(id, 3, 3, 1), RevisionExtent(other, 1, 1, 9)))
    assertEquals(storage.reading(unit => (1 to 4).toList.map(Content.extent(unit, id, _))), List(Some(extents(0)), Some(extents(1)), Some(extents(2)), None))
    assertEquals(storage.reading(Content.extent(_, UUID.randomUUID(), 1)), None)
    assertEquals(storage.reading(Content.extents(_, id, List(3, 1, 4, 1))), Map(1 -> extents(0), 3 -> extents(2)))
    assertEquals(storage.reading(Content.extents(_, id, Nil)), Map.empty[Int, RevisionExtent])
    assertEquals(storage.reading(Content.revision(_, id, 4)), None)
    assertEquals(storage.reading(Content.revisions(_, List(id -> 2, other -> 1, other -> 2, id -> 2))), Map((id, 2) -> revisions(1), (other, 1) -> revisions(3)))
    assertEquals(storage.reading(Content.descriptions(_, List(id -> 1, id -> 2, id -> 9))), Map(
      (id, 1) -> DescribedRevision(id, 1, snapshots(0).copy(messages = Nil, files = Nil), None),
      (id, 2) -> DescribedRevision(id, 2, snapshots(1).copy(messages = Nil, files = Nil), Some("2026-02-03T04:05:06Z"))))
    assertEquals(storage.reading(unit => (Content.described(unit, id, 2, None), Content.described(unit, id, 4, None))), (Some(revisions(1).described), None))
    // One epoch, more messages: the second continues the first, and the first does not continue the second.
    assert(extents(1).continues(extents(0)) && extents(0).continues(extents(0)))
    assert(!extents(0).continues(extents(1)) && !extents(2).continues(extents(1)) && !extents(3).continues(extents(0)))
    assertEquals(extents(1).epoch, ContentEpoch(id, 1))
  }}

  test("what the four members of a description cost is the read budget's measure of an object of them, and the cost of the description's row is theirs with the source's three: the number the port states for the row") {
    val original = request()
    val requests = List(original, original.copy(redacted = true, metadata = original.metadata.copy(title = "\u0001 \"quoted\" \u00e9\ud83d\ude42", tags = List("a", "b"), project = None)))
    requests.foreach { snapshot =>
      val four = List("metadata" -> Wire.encode(Metadata.codecJson, snapshot.metadata), "source" -> Wire.encode(SourceIdentity.codecJson, snapshot.source),
        "completion" -> Json.fromString(snapshot.completion.toString), "redacted" -> Json.fromBoolean(snapshot.redacted))
      assertEquals(Revisions.described(snapshot), ReadBudget.bytes(Json.obj(four*)))
      List[(String, Int, Option[Int])](("a", 1, None), ("owner \u00e9", 2147483647, Some(12)), ("", 10, Some(0))).foreach { (owner, head, indexed) =>
        val row = Json.obj((List("owner" -> Json.fromString(owner), "revision" -> Json.fromInt(head), "indexed" -> indexed.fold(Json.Null)(Json.fromInt)) ++ four)*)
        assertEquals(Revisions.description(Revisions.described(snapshot), owner, head, indexed), ReadBudget.bytes(row), s"$owner $head $indexed")
      }
    }
  }

  test("the content of a revision is read by ranges of keys: the heads of a range of positions, the pieces of the messages of a range of positions, and the strides of a file below a size, each in its order and none of another epoch, source or file; a range from a point on reaches the end of its epoch or file and no further") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = UUID.randomUUID()
    val (epoch, next, far) = (ContentEpoch(id, 1), ContentEpoch(id, 2), ContentEpoch(id, 10))
    val another = ContentEpoch(UUID.randomUUID(), 1)
    val positions = List(0, 1, 2, 9, 10, 11, 99, 100, 1000000000, Int.MaxValue)
    def head(position: Int): StoredHead = StoredHead(position, s"m$position", "user", "{}", 1L, 0L, 1, 3, 6)
    val offsets = List(0L, 1L, 9L, 10L, 1048576L, Int.MaxValue + 1L, Long.MaxValue)
    storage.writing { unit =>
      List(epoch, next, far, another).foreach { of =>
        Heads.collection.in(unit).insertAll(scala.util.Random.shuffle(positions).map(position => Heads.document(of, head(position))))
        Pieces.collection.in(unit).insertAll(scala.util.Random.shuffle(for (position <- positions; number <- List(0, 1, 10, Int.MaxValue)) yield Pieces.document(of, StoredPiece(position, number, "", "", 3))))
        RawStrides.collection.in(unit).insertAll(scala.util.Random.shuffle(for (file <- List(0, 1, 10); at <- offsets) yield RawStrides.document(of, StoredStride(file, at, Array.emptyByteArray))))
      }
    }
    def heads(filter: org.bson.conversions.Bson): Vector[Int] = storage.reading(_.in(Heads.collection.name).all(Query(filter).sorted(ContentRows.ascending)).map(document => Heads.position(Stored("heads", document).id)))
    def pieces(filter: org.bson.conversions.Bson): Vector[(Int, Int)] = storage.reading(_.in(Pieces.collection.name).all(Query(filter).sorted(ContentRows.ascending)).map(document => Pieces.named(Stored("pieces", document).id)))
    def strides(filter: org.bson.conversions.Bson): Vector[(Int, Long)] = storage.reading(_.in(RawStrides.collection.name).all(Query(filter).sorted(ContentRows.ascending)).map(RawStrides.stride).map(found => found.file -> found.at))
    def mine(filter: org.bson.conversions.Bson, collection: Collection, of: ContentEpoch): Boolean = storage.reading(_.in(collection.name).all(Query(filter)).forall(document => Stored("content", document).id.startsWith(of.key() + "/")))
    assertEquals(heads(Heads.between(epoch, 0, 12)), Vector(0, 1, 2, 9, 10, 11))
    assertEquals(heads(Heads.between(epoch, 2, 100)), Vector(2, 9, 10, 11, 99))
    assertEquals(heads(Heads.between(epoch, 100, Int.MaxValue)), Vector(100, 1000000000))
    assertEquals(heads(Heads.between(epoch, 3, 9)), Vector.empty)
    assertEquals(heads(Heads.from(epoch, 11)), Vector(11, 99, 100, 1000000000, Int.MaxValue))
    assertEquals(heads(Heads.from(epoch, 0)), positions.toVector)
    assertEquals(heads(epoch.all), positions.toVector)
    assert(mine(Heads.from(epoch, 0), Heads.collection, epoch) && mine(Heads.between(next, 0, Int.MaxValue), Heads.collection, next) && mine(far.all, Heads.collection, far))
    val numbers = Vector(0, 1, 10, Int.MaxValue)
    assertEquals(pieces(Pieces.between(epoch, 1, 10)), Vector(1, 2, 9).flatMap(position => numbers.map(position -> _)))
    assertEquals(pieces(Pieces.between(epoch, 10, 11)), numbers.map(10 -> _))
    assertEquals(pieces(Pieces.from(epoch, 1000000000)), Vector(1000000000, Int.MaxValue).flatMap(position => numbers.map(position -> _)))
    assertEquals(pieces(Pieces.from(epoch, 0)).size, positions.size * numbers.size)
    assert(mine(Pieces.from(epoch, 0), Pieces.collection, epoch) && mine(next.all, Pieces.collection, next))
    assertEquals(strides(RawStrides.between(epoch, 0, 0L, 10L)), Vector(0 -> 0L, 0 -> 1L, 0 -> 9L))
    assertEquals(strides(RawStrides.between(epoch, 1, 10L, Long.MaxValue)), Vector(1 -> 10L, 1 -> 1048576L, 1 -> (Int.MaxValue + 1L)))
    assertEquals(strides(RawStrides.from(epoch, 1, 10L)), Vector(10L, 1048576L, Int.MaxValue + 1L, Long.MaxValue).map(1 -> _))
    assertEquals(strides(RawStrides.from(epoch, 10, 0L)), offsets.toVector.map(10 -> _))
    assert(mine(RawStrides.from(epoch, 0, 0L), RawStrides.collection, epoch))
    assertEquals(strides(epoch.all).size, 3 * offsets.size)
  }}

  test("the content that a revision is cut into is read back as the revision's: its messages by their positions, whole and in runs, a message by its id below the revision's count, its raw files by their strides, and a claim's reader of its messages; a message of an empty text has no piece, and one whose text is steps and slices of a few bytes has several") { MongoFixture { fixture =>
    val storage = started(fixture)
    val small = ContentLimits.production.copy(pieceBytes = 16, foldBytes = 8, rawBytes = 32)
    val texts = List("plain ascii text that is longer than a step", "", "\u00c9COLE \u0130 \u03a3\u03a3 \ud83d\ude42 \u754c\u754c\u754c\u754c\u754c\u754c mixed", "x", "\u00e9" * 40)
    val original = request()
    val raw = ("{\"type\":\"session\",\"id\":\"s\"}" :: texts.indices.toList.map(index => Json.obj("id" -> Json.fromString(s"m$index"), "text" -> Json.fromString(texts(index))).noSpaces)).mkString("", "\n", "\n")
    val snapshot = original.copy(messages = texts.zipWithIndex.map((text, index) => chronicle.api.Message(s"m$index", None, if (index % 2 == 0) "user" else "assistant", text, None, index + 1)),
      files = List(chronicle.api.RawFile("session.jsonl", Wire.hash(raw), raw)), digest = Wire.hash(raw))
    val id = UUID.randomUUID()
    val cut = Cut.revision(id, 1, None, snapshot, small)
    assertEquals((cut.epoch, cut.position, cut.raw, cut.revision.base, cut.revision.messages, cut.revision.extendable), (ContentEpoch(id, 1), 0, List(0L), 1, 5, true))
    val written = cut.content().toVector
    assertEquals(written.map(_.bytes), written.map(document => ContentRows.size(document.document)))
    storage.writing { unit =>
      written.groupBy(_.collection).foreach((collection, documents) => collection.in(unit).insertAll(documents.map(_.document)))
      Revisions.insert(unit, cut.revision)
      MongoPlanting.source(unit, id, "a", cut.revision.revision, snapshot, tombstone = false, None)
    }
    val extent = cut.revision.extent
    val pieces = fixture.db.rows("ch_message_pieces").map(Pieces.piece)
    // The octets of a message are its text's bytes in steps of 16; its fold is cut into slices of at most 8 bytes.
    texts.zipWithIndex.foreach { (text, position) =>
      val of = pieces.filter(_.position == position)
      assertEquals(of.map(_.number), of.indices.toVector)
      val bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8)
      assertEquals(of.flatMap(_.octets.map(_.toByte)).toList, bytes.toList, s"message $position")
      assert(of.forall(_.octets.length <= 16) && of.filter(_.octets.nonEmpty).dropRight(1).forall(_.octets.length == 16))
      val fold = TextFold.fold(text)
      // Each piece's fold begins where the slice before it ended, and holds what follows its slice, to the fold's end here.
      val slices = of.map(_.fold).filter(_.nonEmpty)
      assert(slices.forall(fold.endsWith), s"message $position: $slices")
      assertEquals(slices.headOption.getOrElse(""), fold)
      val starts = slices.map(slice => fold.length - slice.length)
      assert(starts.zip(starts.drop(1)).forall((one, next) => next > one && fold.substring(one, next).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 8), s"message $position: $starts")
      assertEquals(of.size, math.max((bytes.length + 15) / 16, slices.size))
    }
    assertEquals(pieces.count(_.position == 1), 0)
    assert(pieces.count(_.position == 2) > 3 && pieces.exists(piece => piece.octets.isEmpty))
    val stored = SnapshotProjection(snapshot).messages
    val sizes = storage.reading(Content.sizes(_, extent, 0, 5, None))
    assertEquals(sizes.map(sized => (sized.position, sized.cost, sized.size, sized.step)), stored.zipWithIndex.map((message, position) =>
      (position, ReadBudget.bytes(Json.obj("value" -> Wire.encode(chronicle.api.Message.codecJson, message))), message.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong, 16)).toVector)
    assertEquals(sizes.map(sized => (sized.idCost, sized.roleCost)), stored.map(message => (4, if (message.role == "user") 6 else 11)).toVector)
    assertEquals(storage.reading(Content.values(_, extent, sizes, None)).toList, stored)
    assertEquals(storage.reading(unit => Content.values(unit, extent, sizes.slice(1, 3), None) ++ Content.values(unit, extent, sizes.drop(4), None)).toList, List(stored(1), stored(2), stored(4)))
    assertEquals(storage.reading(unit => (Content.sizes(unit, extent, 5, 5, None), Content.values(unit, extent, Vector.empty, None))), (Vector.empty, Vector.empty))
    assertEquals(storage.reading(unit => List("m0", "m4", "M4", "absent").map(Content.locate(unit, extent, _, None).map(_.position))), List(Some(0), Some(4), None, None))
    // A revision of fewer messages has no message at a position from its count on, whatever the epoch holds there.
    assertEquals(storage.reading(unit => List("m2", "m3").map(Content.locate(unit, extent.copy(messages = 3), _, None).map(_.position))), List(Some(2), None))
    assertEquals(new String(storage.reading(Content.raw(_, extent, 0, cut.revision.files.head.bytes)), java.nio.charset.StandardCharsets.UTF_8), raw)
    assert(fixture.db.rows("ch_raw").size > 3 && fixture.db.rows("ch_raw").map(RawStrides.stride).forall(_.bytes.length <= 32))
    assertEquals(Content.claimed(storage, extent).decoded, stored)
    // What the store does not hold as the revision states it is no answer of another shape.
    assertEquals(intercept[DomainError](storage.reading(Content.sizes(_, extent.copy(messages = 6), 0, 6, None))).code, "projection")
    assertEquals(intercept[DomainError](storage.reading(Content.raw(_, extent, 0, cut.revision.files.head.bytes + 1))).code, "projection")
    assertEquals(intercept[DomainError](Content.claimed(storage, extent.copy(messages = 6)).decoded).code, "stale-claim")
    storage.writing(_.in("ch_message_pieces").delete(Pieces.key(cut.epoch, 2, 1)))
    assertEquals(intercept[DomainError](storage.reading(Content.values(_, extent, sizes, None))).code, "projection")
  }}

  test("what a document measures is the bytes of its BSON form, as the server's bound of a document counts them") {
    val texts = List("", "ascii", "\u00e9\u00ff", "\u0800\uffff", "\ud83d\ude42", "\u0000\u007f\u0080", "a" * 70000)
    val values = texts.map(Doc.text) ++ List(Doc.int(Int.MinValue), Doc.long(Long.MaxValue), Doc.double(1.5), Doc.flag(true), BsonNull.VALUE, Doc.bytes(Array.fill[Byte](300)(7)), Doc.bytes(Array.emptyByteArray),
      Doc.array(texts.map(Doc.text)), Doc.array(Nil), Doc.array((0 to 11).map(Doc.int)), Doc("n" -> Doc("deep\u00e9" -> Doc.array(List(Doc("x" -> Doc.long(1L)))))))
    val documents = Doc() :: values.map(value => Doc("_id" -> Doc.text("k"), "v" -> value)) ++ List(Doc(values.zipWithIndex.map((value, index) => s"field\u00e9$index" -> value)*))
    documents.foreach { document =>
      assertEquals(ContentRows.size(document), new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.remaining().toLong, document.keySet.toString)
    }
    val snapshot = request()
    val stored = revision(UUID.randomUUID(), 1, 1, 1, snapshot.copy(metadata = snapshot.metadata.copy(title = "\u00e9" * 1000)), Some("2026-01-01T00:00:00Z"))
    assertEquals(ContentRows.size(Revisions.document(stored)), new RawBsonDocument(Revisions.document(stored), new BsonDocumentCodec()).getByteBuffer.remaining().toLong)
    intercept[IllegalArgumentException](ContentRows.size(Doc("at" -> new org.bson.BsonDateTime(0L))))
  }
}

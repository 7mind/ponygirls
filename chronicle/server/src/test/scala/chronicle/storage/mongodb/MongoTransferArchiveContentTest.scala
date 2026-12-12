package chronicle.storage.mongodb

import chronicle.DomainError
import java.util.UUID
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.Doc

final class MongoTransferArchiveContentTest extends munit.FunSuite with MongoPublicationFixtures {
  private def bson(document: BsonDocument): Vector[Byte] = {
    val buffer = new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.asNIO()
    val bytes = new Array[Byte](buffer.remaining())
    buffer.get(bytes)
    bytes.toVector
  }

  test("an ordinary root publication round-trips with the original pointer bytes") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(made.session, 3, 3, 3, "root"))))
    val view = storage.session("a", made.session).view
    val generation = view.generationId.get
    val revision = made.revision
    val expected = Doc("generation" -> Doc.text(generation.toString), "lineage" -> Doc.text(generation.toString),
      "revision" -> Doc.int(revision), "version" -> Doc.int(0))
    val found = fixture.db.rows(Sources.collection.name).find(_.getString("_id").getValue == made.session.toString).get
    assertEquals(bson(found.getDocument("published")), bson(expected))
    val reopened = fixture.storage(config)
    val pointer = publishedOf(reopened, made.session).get
    assertEquals((pointer.generation, pointer.revision, pointer.lineage, pointer.version), (generation, revision, generation, 0))
  }}

  test("a flat pointer retains its own generation and revision but refuses lineage coordinates") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val next = appended(storage, made, 4)
    val generation = UUID.randomUUID()
    val flat = PublishedGeneration.Flat(generation, made.revision)
    storage.writing { unit =>
      val source = Sources.get(unit, made.session).get
      Sources.collection.in(unit).put(Sources.document(source.copy(published = Some(flat))))
    }
    val reopened = fixture.storage(config)
    val found = reopened.reading(Sources.get(_, made.session)).get
    assertEquals((found.head, found.published), (next.revision, Some(flat): Option[PublishedGeneration]))
    val pointer = found.published.get
    assertEquals((pointer.generation, pointer.revision), (generation, made.revision))
    assertEquals(intercept[DomainError](pointer.lineage).code, "internal")
    assertEquals(intercept[DomainError](pointer.version).code, "internal")
  }}
}

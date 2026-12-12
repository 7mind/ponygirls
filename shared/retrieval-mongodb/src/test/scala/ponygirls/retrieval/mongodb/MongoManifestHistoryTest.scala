package ponygirls.retrieval.mongodb

import com.mongodb.ExplainVerbosity
import com.mongodb.client.MongoClients
import java.nio.file.{Files, Path}
import java.time.Instant
import org.bson.{BsonDocument, BsonValue, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, MongoFailure, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class MongoManifestHistoryTest extends ServerSuite {
  private val ledger = new MongoManifestLedger("transfer")
  private val at = Instant.parse("2026-12-05T10:00:00.000321Z")
  private val details = ManifestDetails("Controlled ledger", "b" * 64, "controlled-runtime 1.0", "float32", "mean", 512, 8, List(8, 4, 2))
  private def manifest(n: Int, reported: Boolean = false): EmbeddingManifest = {
    val space = EmbeddingSpace("history-fixture", s"version-$n", 4, false, "query: ", "document: ", "cosine")
    EmbeddingManifest(space, Option.when(reported)(details))
  }
  private def timed[A](name: String)(run: => A): A = {
    val began = System.nanoTime()
    val load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(f"history $name%s ${(System.nanoTime() - began) / 1000000.0}%.1f ms at load $load%s")
  }

  database.test("forward seeks retain opaque adoption documents, not neighboring ledgers or timestamp order") { db => timed("forward") {
    val store = db.store()
    MongoRetrieval.prepare(store)
    val a = manifest(1)
    val b = manifest(2, reported = true)
    val writes = Vector((a, ManifestSource.Declared, at), (b, ManifestSource.Reported, at.minusSeconds(1)),
      (a, ManifestSource.Declared, at.minusSeconds(12)))
    val expected = writes.zipWithIndex.map { case ((m, source, t), i) =>
      MongoManifestHistory.Row(i.toLong + 1L, AdoptedManifest(m, source, t), m.json.noSpaces)
    }
    store.write { unit =>
      writes.foreach((m, source, t) => ledger.on(unit).adopt(m, source, t))
      ledger.on(unit).adopt(a, ManifestSource.Reported, at.plusSeconds(5))
      Vector("transfe", "transfer-equinox", "somewhere").foreach { ns => new MongoManifestLedger(ns).on(unit).adopt(b, ManifestSource.Reported, at) }
    }
    val all = store.read(MongoManifestHistory.seek(_, ledger, None, 12, 100000L))
    assertEquals(all.rows, expected)
    assert(!all.more)
    val narrow = store.read(MongoManifestHistory.seek(_, ledger, None, 1, 100000L))
    val reopened = db.store()
    assert(narrow.more)
    val remaining = reopened.read(MongoManifestHistory.seek(_, ledger, Some(narrow.rows.last.ordinal), 12, 100000L))
    assertEquals(narrow.rows ++ remaining.rows, expected)
    assert(!remaining.more)
    assertEquals(reopened.read(MongoManifestHistory.seek(_, ledger, Some(expected.last.ordinal), 12, 1L)).rows, Vector.empty[MongoManifestHistory.Row])
  } }

  database.test("the BSON fit is inclusive and an over-budget row is left unread for a later seek") { db => timed("byte admission") {
    val store = db.store()
    MongoRetrieval.prepare(store)
    val records = Vector(manifest(3), manifest(4, reported = true))
    store.write(unit => records.foreach(ledger.on(unit).adopt(_, ManifestSource.Declared, at)))
    val docs = db.rows(MongoRetrieval.Manifests)
    def size(row: BsonDocument): Long = new RawBsonDocument(row, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
    val first = size(docs.head)
    val second = size(docs(1))
    val batch = store.read(MongoManifestHistory.seek(_, ledger, None, 10, first + second - 1L))
    assertEquals(batch.rows.map(_.adoption.manifest), records.take(1))
    assert(batch.more)
    val exact = store.read(MongoManifestHistory.seek(_, ledger, Some(batch.rows.last.ordinal), 10, second))
    assertEquals(exact.rows.map(_.adoption.manifest), records.drop(1))
    assert(!exact.more)
    val denied = store.read(MongoManifestHistory.seek(_, ledger, Some(batch.rows.last.ordinal), 10, second - 1L))
    assertEquals(denied.rows, Vector.empty[MongoManifestHistory.Row])
    assert(denied.more)
  } }

  database.test("a bad adoption at the unreturned position is neither repaired nor skipped by a reopen") { db => timed("bad adoption") {
    val store = db.store()
    MongoRetrieval.prepare(store)
    store.write(unit => Vector(manifest(7), manifest(8), manifest(9)).foreach(ledger.on(unit).adopt(_, ManifestSource.Declared, at)))
    val before = store.read(MongoManifestHistory.seek(_, ledger, None, 1, 100000L))
    val malformed = db.rows(MongoRetrieval.Manifests)(1)
    malformed.put("document", Doc.text(" " + malformed.getString("document").getValue))
    store.write(_.in(MongoRetrieval.Manifests).put(malformed))
    val reopened = db.store()
    val failure = intercept[MongoFailure](reopened.read(MongoManifestHistory.seek(_, ledger, before.rows.lastOption.map(_.ordinal), 10, 100000L)))
    assertEquals(failure.kind, MongoFailure.Kind.StoredRow)
  } }

  database.test("the resumed sizing and payload seeks examine the suffix, not its preceding adoptions") { db => timed("late seek") {
    val store = db.store()
    MongoRetrieval.prepare(store)
    val count = 84
    store.write { unit =>
      (1 to count).foreach(n => ledger.on(unit).adopt(manifest(n), ManifestSource.Declared, at))
    }
    def plan(after: Long): Vector[(Long, Long)] = Using.resource(MongoClients.create(db.server.uri)) { client =>
      val rows = client.getDatabase(db.name).getCollection(MongoRetrieval.Manifests, classOf[BsonDocument])
      val seek = MongoManifestHistory.ordered(ledger, Some(after), 3)
      def scans(v: BsonValue): Iterator[BsonDocument] = if (v.isDocument) {
        val d = v.asDocument()
        Option(d.getDocument("executionStats", null)).iterator ++ d.values().iterator().asScala.flatMap(scans)
      } else if (v.isArray) v.asArray().iterator().asScala.flatMap(scans) else Iterator.empty
      Vector(seek :+ MongoManifestHistory.sizes, seek).map { request =>
        val stat = scans(rows.aggregate(request.asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS)).next()
        stat.getNumber("totalKeysExamined").longValue() -> stat.getNumber("totalDocsExamined").longValue()
      }
    }
    val early = plan(3L)
    val late = plan(count - 3L)
    assert(late.zip(early).forall { case ((keys, docs), (oldKeys, oldDocs)) => keys <= oldKeys && docs <= oldDocs })
    assert(late.forall((keys, docs) => keys < count && docs < count))
    val suffix = store.read(MongoManifestHistory.seek(_, ledger, Some(count - 3L), 3, 100000L))
    assertEquals(suffix.rows.map(_.adoption.manifest), (count - 2 to count).map(manifest(_)).toVector)
    val end = plan(count.toLong)
    assert(end.zip(late).forall { case ((keys, docs), (priorKeys, priorDocs)) => keys <= priorKeys && docs <= priorDocs })
    println(s"history seeks sizing/payload=$late end=$end candidates=${suffix.candidates} fetchedBson=${suffix.nativeBytes}")
  } }
}

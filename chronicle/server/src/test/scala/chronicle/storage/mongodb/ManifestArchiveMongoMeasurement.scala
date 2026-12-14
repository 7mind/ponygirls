package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID

/** An owned-server measurement, not a lane. The background contains no publications and supplies no rank facts.
  * The sole published value, its manifest installation and receipt all come from ordinary writes. */
object ManifestArchiveMongoMeasurement {
  private[mongodb] val east = List(1d, 0d, 0d)
  private[mongodb] def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private[mongodb] def published(f: ManifestArchiveMongoFixture, title: String, project: String): (UUID, Chunk) = {
    val owner = "a"
    val message = PublicationFixtures.message("copper", 0, "copper latch in the measured Archive")
    val base = PublicationFixtures.request(List(message))
    val request = base.copy(metadata = base.metadata.copy(title = title, project = Some(project)))
    val archive = f.store.archive
    val id = archive.ingest(owner, request).sessionId
    val claim = archive.claim(Set(f.store.config.profile), ClaimScope.Owner(owner), 300).get
    val chunk = Chunk(UUID.randomUUID(), id, message.text, "archive copper summary", List("generated"),
      List(Span(message.id, 0, message.text.getBytes(UTF_8).length)), 0d)
    require(claim.sessionId == id && archive.publish(claim, List(IndexedChunk(chunk, east))))
    id -> chunk
  }
  private[mongodb] def query(expression: String, relevance: Boolean = false): ArchiveQuery =
    ArchiveQuery(expression, ArchiveSort.Title, SortDirection.Asc, None, 1, relevance)
  private[mongodb] def door(f: ManifestArchiveMongoFixture): ManifestArchiveDoor = new ManifestArchiveDoor(f.joined, (_, _, _) => Nil)

  def main(args: Array[String]): Unit = ManifestArchiveMongoFixture(Fixtures.config()) { fixture =>
    val (id, chunk) = published(fixture, "winner", "envelope")
    fixture.backgroundHeads(ManifestArchiveMongoStatements.HeadLimit - 1)
    val q = query("mode:semantic project:envelope AND copper", relevance = true)
    val consumer = door(fixture).planSearch("a", q, ReadBudget.unrestricted)
    val beforeLoad = load
    val before = System.nanoTime()
    val answer = consumer.execute("a", List(ArchiveVector("copper", east)))
    val millis = (System.nanoTime() - before) / 1000000.0
    val (statements, bytes) = fixture.projection
    require(answer.page.rows.map(_.head.id) == List(id) && fixture.fetchedPieces == Vector(chunk.id))
    println(f"MongoDB Archive: ${ManifestArchiveMongoStatements.HeadLimit} readable heads, one real publication, $millis%.2f ms, " +
      s"$statements field projection statements, $bytes projected BSON bytes; load $beforeLoad to $load")
  }
}

package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Wire as NativeWire, WireAnswer, WireRequest}

/** Optional owned-server measurement, not a lane. Measures product reads, not fixture publication. */
object ManifestArchiveClickHouseMeasurement {
  private[clickhouse] def query(expression: String, limit: Int): ArchiveQuery =
    ArchiveQuery(expression, ArchiveSort.Title, SortDirection.Asc, None, limit, false)

  private[clickhouse] def request(title: String, text: String*): IngestRequest = {
    val r = PublicationFixtures.request(text.toList.zipWithIndex.map((body, i) => PublicationFixtures.message(s"m$i", i, body)))
    r.copy(metadata = r.metadata.copy(title = title, tags = Nil))
  }

  private[clickhouse] def publish(f: ManifestArchiveClickHouseFixture, owner: String, r: IngestRequest): (UUID, List[Chunk]) = {
    val archive = f.store.archive
    val receipt = archive.ingest(owner, r)
    val claim = archive.claim(Set(f.store.config.profile), ClaimScope.Owner(owner), 300).get
    val chunks = r.messages.map(m => Chunk(UUID.randomUUID(), receipt.sessionId, m.text, "finding", Nil,
      List(Span(m.id, 0, m.text.getBytes(UTF_8).length)), 0d))
    val east = List(1d, 0d, 0d)
    require(claim.jobId == receipt.jobId && archive.publish(claim, chunks.map(IndexedChunk(_, east))))
    (receipt.sessionId, chunks)
  }

  def main(args: Array[String]): Unit = ClickHouseFixture { owned =>
    val traffic = new ActivityReadWire(owned.db.wire())
    val wire = new NativeWire {
      def send(request: WireRequest): WireAnswer =
        traffic.send(request.copy(query = request.query :+ ("send_progress_in_http_headers" -> "1")))
    }
    val f = new ManifestArchiveClickHouseFixture(owned, Fixtures.config(), wire)
    val cards = ArchiveSearchPolicy.maximumPageSize
    val seeded = List.tabulate(cards)(i => publish(f, "a", request(f"case $i%02d", (if (i == 0) List("copper", "zinc") else List("copper"))*)))
    val os = ManagementFactory.getOperatingSystemMXBean
    def read[A](label: String, expression: String)(observe: (=> ArchiveSearchResult) => A): A = {
      val planned = f.door.planSearch("a", query(expression, cards), ReadBudget.unrestricted)
      val start = System.nanoTime()
      val oldLoad = os.getSystemLoadAverage
      val since = traffic.sent.size
      try observe(planned.execute("a", Nil)) finally {
        val sent = traffic.sent.drop(since)
        val elapsed = (System.nanoTime() - start) / 1000000.0
        val rows = sent.map(_.examined).sum
        val bytes = sent.map(_.readBytes).sum
        val replies = sent.map(_.answered).sum
        println(f"ClickHouse joined Archive $label: $elapsed%.2f ms, ${sent.size} wire statements, $rows read rows, $bytes read bytes, $replies reply bytes; load $oldLoad%.2f -> ${os.getSystemLoadAverage}%.2f")
      }
    }
    val complete = read(s"$cards one-piece cards", "mode:lexical copper")(identity)
    require(complete.page.rows.map(_.head.id) == seeded.map(_._1) && complete.evidence.forall(_.matches.size == 1))
    val fetched = seeded.map(_._2.head.id).toVector
    require(f.fetchedPieces == fetched)
    val refusal = read(s"${cards + 1} witnesses", "mode:lexical (copper OR zinc)") { answer =>
      try { answer; throw new IllegalStateException("expected a whole read refusal") }
      catch { case e: DomainError => e.code }
    }
    require(refusal == "read-budget" && f.fetchedPieces == fetched)
    println(s"ClickHouse joined Archive refused $refusal before fetching any additional witness body")
  }
}

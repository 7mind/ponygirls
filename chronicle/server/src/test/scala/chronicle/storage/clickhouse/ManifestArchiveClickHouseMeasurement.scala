package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import chronicle.ManifestArchiveInterfaces.*
import ponygirls.retrieval.ValueCorpus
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
    val seeded = List.tabulate(cards)(i => publish(f, "a", request(f"case $i%02d",
      (if (i == 0) List("copper", "zinc", "birch") else List("copper", "zinc"))*)))
    val os = ManagementFactory.getOperatingSystemMXBean
    def read[A](label: String)(observe: => A): A = {
      val oldLoad = os.getSystemLoadAverage
      val since = traffic.sent.size
      val start = System.nanoTime()
      try observe finally {
        val sent = traffic.sent.drop(since)
        val elapsed = (System.nanoTime() - start) / 1000000.0
        val rows = sent.map(_.examined).sum
        val bytes = sent.map(_.readBytes).sum
        val replies = sent.map(_.answered).sum
        println(f"ClickHouse joined Archive $label: $elapsed%.2f ms, ${sent.size} wire statements, $rows read rows, $bytes read bytes, $replies reply bytes; load $oldLoad%.2f -> ${os.getSystemLoadAverage}%.2f")
      }
    }
    val owner = "a"
    val q = query("mode:lexical (copper OR zinc)", cards)
    val complete = read(s"${cards * ArchiveSearchPolicy.maximumMatches} witnesses") {
      f.door.planSearch(owner, q, ReadBudget.unrestricted).execute(owner, Nil)
    }
    require(complete.page.rows.map(_.head.id) == seeded.map(_._1) && complete.evidence.forall(_.matches.size == ArchiveSearchPolicy.maximumMatches))
    val fetched = seeded.flatMap(_._2.take(ArchiveSearchPolicy.maximumMatches).map(_.id)).toVector
    require(f.fetchedPieces == fetched)

    // The public page caps each card at two witnesses. For a one-over native check, bind one
    // additional real slot after the identical page's proofs and reservations, before delivering any body.
    val (id, chunks) = seeded.head
    val (life, pin) = f.installed(ValueCorpus.Publications, id)
    val additional = Address(ValueCorpus.Publications, id, pin.version, Some(pin.id), life,
      ArchiveSearchPolicy.maximumMatches, chunks.last.id.toString)
    val page = ManifestArchiveRules.page(Surface.Cards, owner, q)
    val selection = ManifestArchiveList.selection(page, Nil)
    val refusal = read(s"${fetched.size + 1} witness proofs and delivery reservations") {
      try {
        f.joined.joined(owner, page, ReadBudget.unrestricted) { snapshot =>
          selection(snapshot)
          snapshot.hydration.bind(additional)
        }
        throw new IllegalStateException("expected a whole read refusal")
      } catch { case e: DomainError => e.code }
    }
    require(refusal == "read-budget" && f.fetchedPieces == fetched)
    println(s"ClickHouse joined Archive refused $refusal before fetching any additional witness body")
  }
}

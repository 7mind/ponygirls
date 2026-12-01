package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, TestDatabase}
import ponygirls.retrieval.*
import scala.util.Random

/** The latencies the module's README states, taken on the owned server (`shared/retrieval-clickhouse/scripts/measure.sh`):
  * the units of one small source's way into the index, and the three query modes over a corpus. Not a suite: it asserts
  * nothing, and what it prints is a measurement of one host at one time.
  *
  * Arguments: the embedding dimension, the corpus's sources, the chunks of a source, the words of a chunk, the rounds
  * of each measurement; and optionally `keep`, which leaves the measured database on the server for a look at its
  * statements (it goes with the owned server).
  */
object MeasureLatency {
  private val Vocabulary = 2000
  private val provenance = ChunkProvenance("metadata", Some("/description"), None, None)
  private val reader = Principals.one("reader")
  private val now = EpochSeconds(BigDecimal("4102444800"))

  private def timed[A](work: => A): (A, Double) = {
    val began = System.nanoTime()
    val result = work
    (result, (System.nanoTime() - began) / 1e6)
  }
  private def summary(name: String, millis: Seq[Double]): String = {
    val sorted = millis.sorted
    def at(share: Double): Double = sorted(math.min(sorted.size - 1, (sorted.size * share).toInt))
    f"$name%-34s n=${sorted.size}%4d  median ${at(0.5)}%8.1f ms  p90 ${at(0.9)}%8.1f ms  max ${sorted.last}%8.1f ms"
  }

  def main(args: Array[String]): Unit = {
    val List(dimensions, sources, chunks, words, rounds) = args.toList.take(5).map(_.toInt)
    val keep = args.lift(5).contains("keep")
    val random = new Random(20261201L)
    val profile = RetrievalProfile(EmbeddingSpace("measured", "immutable-v1", dimensions, false, "", "", "cosine"), "measured-v1")
    def text(): String = List.fill(words)(f"w${random.nextInt(Vocabulary)}%04d").mkString(" ")
    def embedding(): List[Double] = List.fill(dimensions)(random.nextGaussian())
    def projection(id: String): SourceProjection = SourceProjection(id, "version-1", List.tabulate(chunks)(ordinal => InputChunk(s"c$ordinal", text(), provenance)), Vector.empty, Set("reader"),
      eligible = true, archived = false, None)
    val db = new TestDatabase(OwnedServer.required)
    val index = new ClickHouseRetrieval("measured", Some(profile), ClickHouseRetrieval.CandidatesPerLeg, None)
    val (engine, release) = ClickHouseEngine.resource(Engines.config(db, Engines.Units)).allocated.unsafeRunSync()
    try {
      engine.createTables(index.tables).unsafeRunSync()
      val store = index.units(engine)
      def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
      println(s"dimension $dimensions, corpus $sources sources x $chunks chunks of $words words, $rounds rounds; server ${OwnedServer.required.uri}")

      // One small source's way into the index: each step a unit of work of its own, as a service and the worker make them.
      val steps = (0 until rounds).map { round =>
        val source = projection(f"single-$round%04d")
        val (_, put) = timed(unit(_.put(source)))
        val (claim, claimed) = timed(unit(_.claim(60, Instant.now())).get)
        val (_, accepted) = timed(unit(_.accept(claim, 0, List.fill(chunks)(embedding()))))
        val (_, published) = timed(unit(_.publish(claim)))
        (put, claimed, accepted, published)
      }
      println(summary("put (one source)", steps.map(_._1)))
      println(summary("claim", steps.map(_._2)))
      println(summary("accept (the source's vectors)", steps.map(_._3)))
      println(summary("publish", steps.map(_._4)))
      println(summary("put + claim + accept + publish", steps.map(step => step._1 + step._2 + step._3 + step._4)))

      // The corpus, loaded in units of many sources: the load is not what is measured.
      val (_, loaded) = timed((0 until sources).grouped(100).foreach { group =>
        unit(view => group.foreach(i => view.put(projection(f"corpus-$i%06d"))))
        unit { view =>
          Iterator.continually(view.claim(60, Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim =>
            view.accept(claim, 0, List.fill(claim.chunks.size)(embedding()))
            view.publish(claim)
          }
        }
      })
      println(f"corpus loaded in ${loaded / 1000}%.1f s: ${(sources + rounds) * chunks} published chunks")

      def query(mode: RetrievalMode, text: String): RetrievalQuery = RetrievalQuery(reader, text, mode, Vector.empty, includeArchived = false, 0, 10, now)
      def asked(mode: RetrievalMode): Seq[Double] = (0 until rounds).map { _ =>
        val word = f"w${random.nextInt(Vocabulary)}%04d"
        val vector = Option.when(mode != RetrievalMode.Lexical)(embedding())
        val (page, millis) = timed(store.read(_.search(query(mode, word), vector)).unsafeRunSync())
        require(page.hits.nonEmpty || mode == RetrievalMode.Lexical, "a ranked query over a published corpus has hits")
        millis
      }
      // Each mode once before it is measured: the first statement of a shape pays for what the server caches.
      RetrievalMode.values.foreach(mode => asked(mode).headOption)
      println(summary("lexical query (one word, 10 hits)", asked(RetrievalMode.Lexical)))
      println(summary("semantic query (10 hits)", asked(RetrievalMode.Semantic)))
      println(summary("hybrid query (one word, 10 hits)", asked(RetrievalMode.Hybrid)))
      val (count, counted) = timed(store.read(_.search(query(RetrievalMode.Lexical, ""), None)).unsafeRunSync().total)
      println(f"every head (empty text): $count sources in $counted%.1f ms")
    } finally {
      try release.unsafeRunSync() finally if (keep) println(s"kept: database ${db.name}") else db.close()
    }
  }
}

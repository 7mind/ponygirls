package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import java.util.concurrent.CopyOnWriteArrayList
import ponygirls.clickhouse.{Engines, OwnedServer, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import scala.jdk.CollectionConverters.*
import scala.util.Random

/** What the module's README states of an index that holds a source for each message of a chat: a query by words over
  * rooms of unequal sizes, with the id prefixes of the asker's rooms and without them, and the purge of a part of a
  * room in one call and source by source (`shared/retrieval-clickhouse/scripts/measure-scope.sh`). Taken on the owned
  * server. Not a suite: it asserts only that a query answers the same with a hint that is true, and what it prints is
  * a measurement of one host at one time.
  *
  * The corpus: 1 024 rooms in 512 groups of two, `sources` sources of one chunk of `words` words in all: four rooms of a
  * tenth of them each, twenty of a hundredth, a hundred of a five-hundredth and nine hundred that share the last fifth.
  * A source's id is its room (`grp`, the group in three octal digits, `a` or `b`, `:`: eight bytes) and its number in
  * the room, so a room's sources are neighbours in the index's order and a group's six bytes begin the ids of both
  * its rooms. Its audience is its room. The index has no profile, as a service without an embedding endpoint.
  *
  * Arguments: the sources, the words of a chunk, the rounds of each measurement; and optionally `keep`.
  */
object MeasureScope {
  private val Vocabulary = 2000
  private val Rooms = 1024
  private val provenance = ChunkProvenance("message", None, None, None)
  private val now = EpochSeconds(BigDecimal("4102444800"))

  /** The engine's wire with what the server said of each statement it answered (`X-ClickHouse-Summary`). */
  private final class Observed(inner: Wire) extends Wire {
    private val seen = new CopyOnWriteArrayList[(WireRequest, Option[String])]
    def send(request: WireRequest): WireAnswer = { val answer = inner.send(request); seen.add(request -> answer.summary); answer }
    def size: Int = seen.size
    /** Of the statements since `from`: how many, and the rows the server read for them. */
    def since(from: Int): (Int, Long) = {
      val sent = seen.asScala.toList.drop(from)
      (sent.size, sent.flatMap(_._2).flatMap(summary => io.circe.parser.parse(summary).toOption.flatMap(_.hcursor.get[String]("read_rows").toOption).flatMap(_.toLongOption)).sum)
    }
  }
  private def load(): String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').take(3).mkString(" "))
  /** Waits while the host's 1-minute load is 64 or more, for half an hour at the most: what is measured afterwards is
    * measured beside less of other work. */
  private def calm(): Unit = {
    val waited = Iterator.continually(load().takeWhile(_ != ' ').toDouble).take(180).takeWhile { minute => if (minute >= 64) Thread.sleep(10000); minute >= 64 }.size
    if (waited > 0) println(s"waited ${waited * 10} s for the load to fall below 64: load ${load()}")
  }
  private def at(sorted: Seq[Double], share: Double): Double = sorted(math.min(sorted.size - 1, (sorted.size * share).toInt))
  private def room(rank: Int): String = f"grp${rank / 2}%03o${if (rank % 2 == 0) "a" else "b"}:"
  private def size(rank: Int, sources: Int): Int =
    if (rank < 4) sources / 10 else if (rank < 24) sources / 100 else if (rank < 124) sources / 500 else {
      val (each, more) = ((sources / 5) / 900, (sources / 5) % 900)
      each + (if (rank - 124 < more) 1 else 0)
    }

  def main(args: Array[String]): Unit = {
    val List(sources, words, rounds) = args.toList.take(3).map(_.toInt)
    val keep = args.lift(3).contains("keep")
    val random = new Random(20261202L)
    def text(): String = List.fill(words)(f"w${random.nextInt(Vocabulary)}%04d").mkString(" ")
    def projection(rank: Int, n: Int): SourceProjection =
      SourceProjection(room(rank) + f"$n%06d", "version-1", List(InputChunk("body", text(), provenance)), Vector.empty, Set(s"r:${room(rank)}"), eligible = true, archived = false, None)
    val db = new TestDatabase(OwnedServer.required)
    val index = new ClickHouseRetrieval("measured", None, ClickHouseRetrieval.CandidatesPerLeg, None)
    val wire = new Observed(db.wire())
    val (engine, release) = Engines.over(db, Engines.Units, wire).allocated.unsafeRunSync()
    try {
      engine.createTables(index.tables).unsafeRunSync()
      val store = index.units(engine)
      val all = (0 until Rooms).flatMap(rank => (0 until size(rank, sources)).map(n => rank -> n))
      println(s"corpus: ${all.size} sources of one chunk of $words words in $Rooms rooms (${List(0, 4, 24, 124, Rooms - 1).map(size(_, sources)).mkString(", ")} sources in the rooms of each size), $rounds rounds; server ${OwnedServer.required.uri}; load ${load()}")
      val began = System.nanoTime()
      all.grouped(500).foreach(group => store.unit(_.putAll(group.map(projection))).unsafeRunSync())
      println(f"loaded in ${(System.nanoTime() - began) / 1e9}%.0f s; load ${load()}")

      /** A member of rooms, with the three labels a room gives a member, and the beginnings of the ids of its rooms' sources. */
      def member(ranks: Seq[Int]): (Principals, IdPrefixes) =
        (Principals.of(ranks.flatMap(rank => List(s"r:${room(rank)}", s"d:${room(rank)}:account", s"x:${room(rank)}")).toSet), IdPrefixes.of(ranks.map(room).toSet))
      def query(principals: Principals, word: String, under: Option[IdPrefixes]): RetrievalQuery =
        RetrievalQuery(principals, word, RetrievalMode.Lexical, Vector.empty, includeArchived = false, 0, 10, now, under)
      /** The same queries with each of `hints` in turn, round by round, so that the host's load falls on all alike. */
      def asked(name: String, ranks: Seq[Int], hints: List[(String, Option[IdPrefixes])]): Unit = {
        val (principals, _) = member(ranks)
        val held = ranks.map(size(_, sources)).sum
        calm()
        // Once before what is measured: the first statement of a shape pays for what the server caches.
        hints.foreach((_, hint) => store.read(_.search(query(principals, "w0000", hint), None)).unsafeRunSync())
        val taken = (0 until rounds).map { _ =>
          val word = f"w${random.nextInt(Vocabulary)}%04d"
          val measured = hints.map { (_, hint) =>
            val (from, started) = (wire.size, System.nanoTime())
            val page = store.read(_.search(query(principals, word, hint), None)).unsafeRunSync()
            val millis = (System.nanoTime() - started) / 1e6
            val (statements, read) = wire.since(from)
            (page, millis, statements, read)
          }
          require(measured.map(_._1).distinct.size == 1, s"$name: a query answers the same with a hint that holds its scope")
          measured
        }
        println(s"$name: ${ranks.size} rooms that hold $held sources, ${principals.values.size} principals; a word found in ${at(taken.map(_.head._1.total.toDouble).sorted, 0.5).toLong} sources at the median; load ${load()}")
        hints.zipWithIndex.foreach { case ((hint, _), position) =>
          val (millis, read) = (taken.map(_(position)._2).sorted, taken.map(_(position)._4.toDouble).sorted)
          println(f"  $hint%-58s n=${millis.size}%3d  median ${at(millis, 0.5)}%8.1f ms  p90 ${at(millis, 0.9)}%8.1f ms  statements ${taken.head(position)._3}  rows read ${at(read, 0.5).toLong}%8d")
        }
      }
      val (small, large, half) = (List(4, 24, 124), List(0, 5, 25), (0 until Rooms by 2).toList)
      val everything = IdPrefixes.of((0 until Rooms / 2).map(group => f"grp$group%03o").toSet)
      List("a member of three rooms" -> small, "a member of three rooms, one of the largest" -> large).foreach { (name, ranks) =>
        asked(name, ranks, List("without id prefixes" -> None, "with the prefixes of its rooms" -> Some(member(ranks)._2)))
      }
      // Members of more rooms, none of the largest: every 512/n-th of the rooms that the member of 512 has.
      List(16, 64, 128, 256).foreach { rooms =>
        val ranks = (0 until rooms).map(room => half(room * (half.size / rooms) + half.size / rooms / 2))
        asked(s"a member of $rooms rooms", ranks, List("without id prefixes" -> None, "with the prefixes of its rooms" -> Some(member(ranks)._2)))
      }
      asked("a member of 512 rooms", half, List("without id prefixes" -> None, "with the prefixes of its 512 rooms" -> Some(member(half)._2),
        "with 512 prefixes that hold every source of the namespace" -> Some(everything), "with one prefix that holds every source of the namespace" -> Some(IdPrefixes.one("grp"))))

      /** Parts of rooms of a hundredth of the sources each: the first 256 sources of a room in the index's order. */
      def part(rank: Int): List[String] = (0 until size(rank, sources)).map(n => room(rank) + f"$n%06d").sortBy(Names.base64).take(256).toList
      def purged(name: String, ranks: Seq[Int])(purge: (RetrievalUnit, List[String]) => Unit): Unit = {
        val taken = ranks.map { rank =>
          val ids = part(rank)
          calm()
          val (from, started) = (wire.size, System.nanoTime())
          store.unit(purge(_, ids)).unsafeRunSync()
          ((System.nanoTime() - started) / 1e6, wire.since(from))
        }
        val millis = taken.map(_._1).sorted
        println(f"$name%-58s n=${millis.size}%3d  median ${at(millis, 0.5)}%8.1f ms  max ${millis.last}%8.1f ms  statements ${taken.head._2._1}  rows read ${at(taken.map(_._2._2.toDouble).sorted, 0.5).toLong}%8d; load ${load()}")
      }
      // The two ways in turn, on rooms of one size, so that the host's load falls on both alike.
      val turns = math.max(1, math.min(rounds, 8))
      (0 until turns).foreach { turn =>
        purged(s"purgeAll of 256 neighbours (turn ${turn + 1})", List(6 + 2 * turn))((unit, ids) => unit.purgeAll(ids))
        purged(s"purge of each of 256 neighbours (turn ${turn + 1})", List(7 + 2 * turn))((unit, ids) => ids.foreach(unit.purge))
      }
    } finally {
      try release.unsafeRunSync() finally if (keep) println(s"kept: database ${db.name}") else db.close()
    }
  }
}

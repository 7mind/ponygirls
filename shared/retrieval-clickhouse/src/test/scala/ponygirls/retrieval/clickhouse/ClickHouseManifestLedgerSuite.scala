package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.time.temporal.ChronoUnit
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, RecordingWire, Row, ServerSuite, TestDatabase, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, LedgerFixtures}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** What only this store has of the ledger of adopted manifests, against the owned server: its rows in `control` and
  * what each call sends; a start with this release on a namespace that an earlier binary wrote; a second writer on the
  * same database; an adoption in a unit of the caller beside the index's rows and the caller's own; units that only
  * read; and rows that the ledger did not write. Each case has a database of its own. The contract's cases are beside
  * this suite (`ClickHouseManifestLedgerContractTest`). */
final class ClickHouseManifestLedgerSuite extends ServerSuite with SentStatements {
  import ClickHouseManifestLedger.Kind
  import ControlledFixtures.{profile, query, refusal, source, vector}
  import LedgerFixtures.*
  import ManifestSource.{Declared, Reported}
  // A case here makes up to 150 units: a bound of this suite's own, above munit's 30 s.
  override val munitTimeout: Duration = 3.minutes
  private val Bound = 150.seconds
  private def long[A](io: IO[A]): A = io.timeout(Bound).unsafeRunSync()
  private val Window = CandidatePolicy.candidatesPerLeg
  private val conflict = StorageFailure(StorageFailureClass.ConflictWithWriter, None)
  private def micros(at: Instant): Long = ChronoUnit.MICROS.between(Instant.EPOCH, at)
  private def columns(id: String, source: String, at: Instant): Columns = Columns(id, source, 0L, 0L, micros(at), Vector.empty, Vector.empty)
  /** The ledger's rows of every namespace, as the table holds them, in the order of their keys. */
  private def rows(engine: ClickHouseEngine): Vector[Row] = engine.read(view => ClickHouseBackend.all(view, Kind, "")).unsafeRunSync()
  /** Every row of the index's kinds, as the table holds them. */
  private def indexRows(engine: ClickHouseEngine): Vector[Row] = engine.read(view => ClickHouseRetrieval.Kinds.flatMap(ClickHouseBackend.all(view, _, ""))).unsafeRunSync()
  /** An engine with the engine's own tables, whose statements are recorded, and a second one over the same database:
    * two writers that share nothing but the tables, as two processes of a service do. */
  private def writers(db: TestDatabase): Resource[IO, (ClickHouseEngine, ClickHouseEngine, RecordingWire)] = {
    val wire = new RecordingWire(db.wire())
    for {
      first <- Engines.over(db, Engines.Units, wire)
      second <- Engines.engine(db, Engines.Units)
    } yield (first, second, wire)
  }

  store.test("a row for each adoption: the ledger's kind, the namespace's key and the place in nineteen digits, the document as its body, the id, the source and the time in typed columns; a namespace whose name begins with another's shares no row; and what each call sends") { db =>
    long(writers(db).use { (engine, _, wire) => IO.blocking {
      val (ledger, longer) = (new ClickHouseManifestLedger("alpha"), new ClickHouseManifestLedger("alphabet"))
      val store = ledger.units(engine)
      val declared = second.copy(details = None)
      // The first unit of an engine that may write registers its writer: the statements below are of the units after it.
      assertEquals(store.unit(_.history(ManifestLedger.MaxHistory)).unsafeRunSync(), Nil)
      assertEquals(sent(wire)(store.unit(_.current)).unsafeRunSync(), List("opening read", range(Kind, 1)))
      assertEquals(sent(wire)(store.unit(_.adopt(first, Reported, start))).unsafeRunSync(), List("opening read", range(Kind, 1), "block", "read-back"))
      // A manifest of the current adoption's id writes nothing: its unit sends the read and no block, the log's head
      // stays, and `control`, which keeps every version of a row, holds one version of the one row.
      def versions(): Long = db.rows(s"SELECT count() AS versions FROM control WHERE kind = '$Kind'").head.whole("versions")
      val head = engine.read(_.head).unsafeRunSync()
      assertEquals(versions(), 1L)
      assertEquals(sent(wire)(store.unit(_.adopt(first.copy(details = None), Declared, start.plusSeconds(9)))).unsafeRunSync(), List("opening read", range(Kind, 1)))
      assertEquals((engine.read(_.head).unsafeRunSync(), versions()), (head, 1L))
      val two = store.unit(_.adopt(declared, Declared, start.plusNanos(1999))).unsafeRunSync()
      val other = longer.units(engine).unit(_.adopt(second, Reported, start)).unsafeRunSync()
      assertEquals(rows(engine), Vector(
        Row(Kind, "YWxwaGE/0000000000000000001", first.json.noSpaces, columns(first.id, "reported", start)),
        Row(Kind, "YWxwaGE/0000000000000000002", declared.json.noSpaces, columns(declared.id, "declared", start.plusNanos(1000))),
        Row(Kind, "YWxwaGFiZXQ/0000000000000000001", second.json.noSpaces, columns(second.id, "reported", start))))
      // In units that only read: one range of the limit, the last adoption first.
      assertEquals(sent(wire)(engine.read(ledger.history(_, 7))).unsafeRunSync(), List("opening read", range(Kind, 7)))
      assertEquals(engine.read(view => (ledger.current(view), ledger.history(view, 7), longer.history(view, 7))).unsafeRunSync(),
        (Some(two), List(two, AdoptedManifest(first, Reported, start)), List(other)))
      assert(!ClickHouseRetrieval.Kinds.contains(Kind))
      List("", "n" * 129, "with\u0000nul").foreach(namespace => assertEquals(refusal(intercept[RetrievalError](new ClickHouseManifestLedger(namespace))), "invalid"))
    } })
  }

  /** The namespace as a binary of layout 1 left it: no row of the queue, no layout row, and no job that names one. */
  private def earlier(engine: ClickHouseEngine, namespace: String): Unit = engine.write { view =>
    val prefix = Names.base64(namespace) + "/"
    ClickHouseBackend.all(view, Names.Due, prefix).foreach(row => view.delete(Names.Due, row.key))
    ClickHouseBackend.all(view, Names.Job, prefix).foreach(row => view.put(row.copy(body = io.circe.parser.parse(row.body).toOption.get.mapObject(_.remove(JobRow.QueueField)).noSpaces)))
    if (view.get(Names.Layout, Names.base64(namespace)).nonEmpty) view.delete(Names.Layout, Names.base64(namespace))
  }.unsafeRunSync()

  store.test("a start with this release on a namespace that an earlier binary wrote: the layout by an index without a profile, the ledger read and the adoption, then the index of the adopted manifest's profile; the ledger changes no row of the index, and what the namespace held is found and claimed") { db =>
    long(Engines.engine(db, Engines.Units).use { engine => IO.blocking {
      val namespace = "deployed"
      val backend = new ClickHouseBackend(db, engine)
      // The deployment: an index of the configured profile with a publication and a job that waits, laid out as before the queue.
      val deployed = new ClickHouseRetrieval(namespace, Some(profile), Window, None)
      engine.createTables(deployed.tables).unsafeRunSync()
      val before = deployed.units(engine)
      before.unit(_.put(source("published", "alpha", Set("reader")))).unsafeRunSync()
      before.unit { unit => val claim = unit.claim(30, Instant.now()).get; unit.accept(claim, 0, List(vector)); unit.publish(claim) }.unsafeRunSync()
      before.unit(_.put(source("waiting", "alpha", Set("reader")))).unsafeRunSync()
      earlier(engine, namespace)

      // The start. First the layout, which needs no profile: the jobs of the earlier layout get their rows of the queue.
      val unprofiled = new ClickHouseRetrieval(namespace, None, Window, None)
      engine.createTables(unprofiled.tables).unsafeRunSync()
      unprofiled.migrate(engine).unsafeRunSync()
      assertEquals(backend.read(_.get(Names.Layout, Names.base64(namespace)).map(_.body)), Some(ClickHouseRetrieval.Layout.toString))
      val laidOut = indexRows(engine)
      // Then the ledger: nothing was adopted before this release; what the service declared until now is adopted.
      val ledger = new ClickHouseManifestLedger(namespace)
      assertEquals(engine.read(ledger.current).unsafeRunSync(), None)
      val adopted = ledger.units(engine).unit(held => held.adopt(Adoption.decide(held.current, Right(EmbeddingManifest(profile.space, None))).manifest, Declared, start)).unsafeRunSync()
      assertEquals(indexRows(engine), laidOut)
      // Then the index of the adopted manifest's profile, with the table of its vectors.
      val index = new ClickHouseRetrieval(namespace, Some(RetrievalProfile(adopted.manifest.space, profile.policy)), Window, None)
      engine.createTables(index.tables).unsafeRunSync()
      val store = index.units(engine)
      assertEquals(store.read(_.search(query(RetrievalMode.Semantic), Some(vector))).unsafeRunSync().hits.map(_.id), List("published"))
      assertEquals(store.claim(30, Instant.now()).unsafeRunSync().map(claim => (claim.sourceId, claim.profile)), Some(("waiting", profile.id)))
      backend.queue(namespace)
      // The next start reads the adoption and keeps it; a purge of the namespace's sources leaves it.
      assertEquals(ledger.units(engine).unit(held => held.adopt(Adoption.decide(held.current, Right(EmbeddingManifest(profile.space, None))).manifest, Declared, start.plusSeconds(60))).unsafeRunSync(), adopted)
      store.unit(_.purgeAll(List("published", "waiting"))).unsafeRunSync()
      assertEquals(engine.read(ledger.history(_, ManifestLedger.MaxHistory)).unsafeRunSync(), List(adopted))
    } })
  }

  store.test("two writers on one database: a unit that adopts after another writer committed since its head is refused conflict-with-writer and nothing of it exists; made again it answers that writer's adoption of the same id and sends no block, and with another id it is the later adoption") { db =>
    long(writers(db).use { (first, second, wire) =>
      val ledger = new ClickHouseManifestLedger("two-writers")
      val (here, beside) = (ledger.units(first), ledger.units(second))
      for {
        lost <- here.unit { held =>
          val mine = held.adopt(LedgerFixtures.first, Reported, start)
          // Beside this unit the other engine adopts a manifest of the same id: the head moves before this unit's block is sent.
          beside.unit(_.adopt(LedgerFixtures.first.copy(details = None), Declared, start.plusSeconds(1))).unsafeRunSync()
          mine
        }.attempt
        winner <- beside.unit(_.current)
        again <- IO.ref(Option.empty[AdoptedManifest])
        statements <- sent(wire)(here.unit(_.adopt(LedgerFixtures.first, Reported, start.plusSeconds(2))).flatMap(answer => again.set(Some(answer))))
        answered <- again.get
        // The same with manifests of two ids: the loser, made again, is adopted after the winner.
        lostAgain <- here.unit { held =>
          val mine = held.adopt(LedgerFixtures.second, Reported, start.plusSeconds(3))
          beside.unit(_.adopt(revision(3), Reported, start.plusSeconds(4))).unsafeRunSync()
          mine
        }.attempt
        between <- beside.unit(_.history(ManifestLedger.MaxHistory))
        later <- here.unit(_.adopt(LedgerFixtures.second, Reported, start.plusSeconds(5)))
        history <- beside.unit(_.history(ManifestLedger.MaxHistory))
        keys <- IO.blocking(rows(first).map(_.key))
      } yield {
        val one = AdoptedManifest(LedgerFixtures.first.copy(details = None), Declared, start.plusSeconds(1))
        val three = AdoptedManifest(revision(3), Reported, start.plusSeconds(4))
        assertEquals(lost, Left(conflict))
        assertEquals(winner, Some(one))
        // After another writer's commit the engine reads the headers it has not seen; of the ledger, one read and no block.
        assertEquals((answered, statements.filter(sent => sent == "block" || sent.contains(Kind))), (Some(one), List(range(Kind, 1))))
        assertEquals(lostAgain, Left(conflict))
        assertEquals(between, List(three, one))
        assertEquals(later, AdoptedManifest(LedgerFixtures.second, Reported, start.plusSeconds(5)))
        assertEquals(history, List(later, three, one))
        assertEquals(keys, Vector(1, 2, 3).map(place => s"${Names.base64("two-writers")}/000000000000000000$place"))
      }
    })
  }

  store.test("an adoption is part of its caller's unit: with a projection of the index and a row of the caller's it lands in one block, and none of the three exists when the unit throws or loses its slot to another writer") { db =>
    long(writers(db).use { (first, second, wire) => IO.blocking {
      val (index, ledger) = (new ClickHouseRetrieval("composed", None, Window, None), new ClickHouseManifestLedger("composed"))
      first.createTables(index.tables).unsafeRunSync()
      val Own = "test.own"
      def begin(view: WriteView): AdoptedManifest = {
        val adopted = ledger.on(view).adopt(LedgerFixtures.first, Reported, start)
        index.on(view).put(source("one", "alpha", Set("reader")))
        view.put(Engines.row(Own, "start", "done"))
        adopted
      }
      def held(): (Option[AdoptedManifest], Long, Option[String]) =
        second.read(view => (ledger.current(view), index.reads(view).search(query(RetrievalMode.Lexical), None).total, view.get(Own, "start").map(_.body))).unsafeRunSync()
      intercept[IllegalStateException](first.write { view => begin(view); throw new IllegalStateException("controlled failure") }.unsafeRunSync())
      assertEquals(held(), (None, 0L, None))
      val lost = first.write { view =>
        val adopted = begin(view)
        second.write(_.put(Engines.row(Own, "another writer", ""))).unsafeRunSync()
        adopted
      }.attempt.unsafeRunSync()
      assertEquals(lost, Left(conflict))
      assertEquals(held(), (None, 0L, None))
      val blocks = wire.commits.size
      val adopted = first.write(begin).unsafeRunSync()
      assertEquals(wire.commits.size, blocks + 1)
      assertEquals(held(), (Some(adopted), 1L, Some("done")))
    } })
  }

  store.test("current and history in a unit that only reads answer from the adoptions committed before it, while a unit that writes is open in the same engine") { db =>
    long(Engines.engine(db, Engines.Units).use { engine => IO.blocking {
      val ledger = new ClickHouseManifestLedger("readers")
      val one = ledger.units(engine).unit(_.adopt(first, Reported, start)).unsafeRunSync()
      val (two, during) = engine.write { view =>
        val adopted = ledger.on(view).adopt(second, Reported, start.plusSeconds(1))
        // This unit is open and has adopted: a unit that only reads does not wait for it and sees nothing of it.
        (adopted, engine.read(reader => (ledger.current(reader), ledger.history(reader, ManifestLedger.MaxHistory))).unsafeRunSync())
      }.unsafeRunSync()
      assertEquals(during, (Some(one), List(one)))
      assertEquals(engine.read(reader => (ledger.current(reader), ledger.history(reader, ManifestLedger.MaxHistory))).unsafeRunSync(), (Some(two), List(two, one)))
      assertEquals(refusal(intercept[RetrievalError](engine.read(ledger.history(_, 0)).unsafeRunSync())), "invalid")
    } })
  }

  store.test("the ledger is never pruned: after more adoptions than a history may ask, of two manifests in turn, every one has its row, and a history is the newest of them") { db =>
    long(Engines.engine(db, Engines.Units).use { engine => IO.blocking {
      val ledger = new ClickHouseManifestLedger("unpruned")
      val (adoptions, inUnit) = (ManifestLedger.MaxHistory + 3, 100)
      def turn(n: Int): EmbeddingManifest = if (n % 2 == 1) first else second
      val adopted = (1 to adoptions).toList.grouped(inUnit).flatMap(group => ledger.units(engine).unit(held => group.map(n => held.adopt(turn(n), Reported, start.plusSeconds(n)))).unsafeRunSync()).toList
      assertEquals(adopted, (1 to adoptions).toList.map(n => AdoptedManifest(turn(n), Reported, start.plusSeconds(n))))
      assertEquals(rows(engine).map(row => (row.key, row.columns.s1)), (1 to adoptions).toVector.map(n => (Names.base64("unpruned") + "/" + "%019d".format(n), turn(n).id)))
      // As many versions as rows: none was written twice, and none deleted.
      assertEquals(db.rows(s"SELECT count() AS versions, countIf(deleted = 1) AS deletes FROM control WHERE kind = '$Kind'").map(row => (row.whole("versions"), row.whole("deletes"))), Vector((adoptions.toLong, 0L)))
      assertEquals(engine.read(view => (ledger.current(view), ledger.history(view, ManifestLedger.MaxHistory))).unsafeRunSync(), (adopted.lastOption, adopted.reverse.take(ManifestLedger.MaxHistory)))
    } })
  }

  store.test("the longest history a call may ask, of manifests whose texts are at their greatest lengths, is one answer of the engine: the last adoption first") { db =>
    long(writers(db).use { (engine, _, wire) => IO.blocking {
      val ledger = new ClickHouseManifestLedger("longest")
      // Backslashes: a document writes each in two bytes, and so does the answer that carries the document.
      val text = "\\" * EmbeddingManifest.MaxNameLength; val prefix = "\\" * EmbeddingManifest.MaxPrefixLength
      def numbered(n: Int): EmbeddingManifest = {
        val manifest = EmbeddingManifest(EmbeddingSpace(text, text.drop(n.toString.length) + n, 4, false, prefix, prefix, "cosine"), Some(details.copy(name = text, runtime = text, dtype = text, pooling = text)))
        manifest.validate()
        manifest
      }
      val adopted = (1 to ManifestLedger.MaxHistory + 1).toVector.map(n => AdoptedManifest(numbered(n), Reported, start.plusSeconds(n)))
      // The rows as `adopt` writes them, put together: an adoption reads the unit's own rows beside the table's.
      engine.write { view =>
        adopted.zipWithIndex.foreach((adoption, at) => view.put(Row(Kind, Names.base64("longest") + "/" + "%019d".format(at + 1), adoption.manifest.json.noSpaces,
          columns(adoption.manifest.id, "reported", adoption.adoptedAt))))
      }.unsafeRunSync()
      assertEquals(sent(wire)(engine.read(ledger.history(_, ManifestLedger.MaxHistory)).map(history => assertEquals(history, adopted.reverse.take(ManifestLedger.MaxHistory).toList))).unsafeRunSync(),
        List("opening read", range(Kind, ManifestLedger.MaxHistory)))
      assertEquals(engine.read(ledger.current).unsafeRunSync(), adopted.lastOption)
      // The next adoption takes the place after the last.
      val next = ledger.units(engine).unit(_.adopt(first, Declared, start)).unsafeRunSync()
      assertEquals(rows(engine).last.key, Names.base64("longest") + "/" + "%019d".format(ManifestLedger.MaxHistory + 2))
      assertEquals(engine.read(ledger.history(_, 2)).unsafeRunSync(), List(next, adopted.last))
    } })
  }

  store.test("a row that the ledger did not write fails every call that reads it, in the words of the ledger on PostgreSQL; it is neither left out nor rewritten") { db =>
    long(Engines.engine(db, Engines.Units).use { engine => IO.blocking {
      val valid = first.json.noSpaces
      val unbounded = first.copy(space = first.space.copy(dimensions = 3))
      val noManifest = "retrieval invariant: a row of the manifest ledger holds no valid manifest"
      val otherText = "retrieval invariant: a row of the manifest ledger holds a text that is not its manifest's document"
      val noPlace = "retrieval invariant: a row of the manifest ledger names no place in the order"
      def place(ordinal: Int): String = "0" * (ClickHouseManifestLedger.PlaceDigits - 1) + ordinal
      def ledgerOf(name: String): (ClickHouseManifestLedger, ManifestLedgerStore, String) = {
        val ledger = new ClickHouseManifestLedger(name)
        (ledger, ledger.units(engine), Names.base64(name) + "/")
      }
      def rowsOf(prefix: String): Vector[Row] = rows(engine).filter(_.key.startsWith(prefix))
      val calls = List[ManifestLedger => Any](_.current, _.adopt(revision(8), Reported, start.plusSeconds(2)), _.history(1), _.history(ManifestLedger.MaxHistory))
      List[(String, String, String, String)](
        (first.id, "{", "reported", noManifest),
        (first.id, "[]", "reported", noManifest),
        (first.id, valid.replace(EmbeddingManifest.Format, "embedding-manifest-v0"), "reported", noManifest),
        (first.id, valid + " " * EmbeddingManifest.MaxBytes, "reported", noManifest),
        // Texts that a reader of JSON takes for the manifest of the id, and that are not its document: a member
        // stated twice (the reader keeps the last), spaces, and details stated as null.
        (first.id, "{\"format\":\"not-an-embedding-manifest\"," + valid.drop(1), "reported", otherText),
        (first.id, first.json.spaces2, "reported", otherText),
        (first.id, first.copy(details = None).json.noSpaces.dropRight(1) + ",\"details\":null}", "reported", otherText),
        (unbounded.id, unbounded.json.noSpaces, "reported", noManifest),
        (second.id, valid, "reported", "retrieval invariant: a row of the manifest ledger names another id than its document's"),
        (first.id, valid, "Reported", "retrieval invariant: a row of the manifest ledger names no known source")
      ).zipWithIndex.foreach { case ((id, document, source, message), n) =>
        val (ledger, store, prefix) = ledgerOf(s"faulty-$n")
        store.unit(_.adopt(revision(7), Reported, start)).unsafeRunSync()
        engine.write(_.put(Row(Kind, prefix + place(2), document, columns(id, source, start.plusSeconds(1))))).unsafeRunSync()
        val before = rowsOf(prefix)
        calls.foreach(call => assertEquals(intercept[IllegalStateException](store.unit(call).unsafeRunSync()).getMessage, message))
        assertEquals(intercept[IllegalStateException](engine.read(ledger.current).unsafeRunSync()).getMessage, message)
        assertEquals(rowsOf(prefix), before)
        // Behind a later adoption it fails the call that reaches it, and no other.
        engine.write(_.put(Row(Kind, prefix + place(3), second.json.noSpaces, columns(second.id, "declared", start.plusSeconds(3))))).unsafeRunSync()
        val last = AdoptedManifest(second, Declared, start.plusSeconds(3))
        assertEquals(store.unit(held => (held.current, held.history(1))).unsafeRunSync(), (Some(last), List(last)))
        assertEquals(intercept[IllegalStateException](store.unit(_.history(2)).unsafeRunSync()).getMessage, message)
        val next = store.unit(_.adopt(revision(8), Reported, start.plusSeconds(4))).unsafeRunSync()
        assertEquals(store.unit(_.history(2)).unsafeRunSync(), List(next, last))
        assertEquals(rowsOf(prefix).take(2), before)
      }
      // A key under the namespace that is no place: after the namespace's places in the order of the keys, it is the row every call reads first.
      List("2", "000000000000000000x", place(2) + "0").zipWithIndex.foreach { (digits, n) =>
        val (ledger, store, prefix) = ledgerOf(s"misplaced-$n")
        store.unit(_.adopt(revision(7), Reported, start)).unsafeRunSync()
        engine.write(_.put(Row(Kind, prefix + digits, valid, columns(first.id, "reported", start.plusSeconds(1))))).unsafeRunSync()
        val before = rowsOf(prefix)
        calls.foreach(call => assertEquals(intercept[IllegalStateException](store.unit(call).unsafeRunSync()).getMessage, noPlace, digits))
        assertEquals(rowsOf(prefix), before)
      }
      // A place before the first: the last adoption is read without it, the whole history is not.
      val (_, store, prefix) = ledgerOf("misplaced-first")
      val kept = store.unit(_.adopt(revision(7), Reported, start)).unsafeRunSync()
      engine.write(_.put(Row(Kind, prefix + "0" * ClickHouseManifestLedger.PlaceDigits, valid, columns(first.id, "reported", start.plusSeconds(1))))).unsafeRunSync()
      assertEquals(store.unit(held => (held.current, held.history(1))).unsafeRunSync(), (Some(kept), List(kept)))
      assertEquals(intercept[IllegalStateException](store.unit(_.history(2)).unsafeRunSync()).getMessage, noPlace)
    } })
  }
}

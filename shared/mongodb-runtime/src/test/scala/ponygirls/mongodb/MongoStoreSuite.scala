package ponygirls.mongodb

import com.mongodb.ConnectionString
import com.mongodb.client.model.{Collation, CollationStrength, Filters, Indexes, Updates}
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import org.bson.BsonDocument
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** What a [[MongoStore]] guarantees of its units, each sentence of its Scaladoc as a case on the owned server. */
class MongoStoreSuite extends ServerSuite {
  private def row(id: String, n: Int): BsonDocument = Doc("_id" -> Doc.text(id), "n" -> Doc.int(n))
  private def ns(rows: Vector[BsonDocument]): Vector[(String, Int)] = rows.map(found => Stored("t", found).id -> Stored("t", found).int("n"))
  private def failureClass(work: => Any): Option[StorageFailureClass] = try { work; None } catch { case failure: StorageFailure => Some(failure.failureClass) }
  private def kind(work: => Any): Option[MongoFailure.Kind] = try { work; None } catch { case failure: MongoFailure => Some(failure.kind) }
  private def background[A](work: => A): java.util.concurrent.Future[A] = {
    val executor = Executors.newSingleThreadExecutor()
    try executor.submit(() => work) finally executor.shutdown()
  }

  database.test("a writing unit's writes take effect together, and a unit whose work throws leaves nothing") { db =>
    val store = db.store()
    store.write { unit => unit.in("t").insert(row("a", 1)); unit.in("u").insert(row("b", 2)) }
    assertEquals(ns(db.rows("t")), Vector("a" -> 1))
    assertEquals(ns(db.rows("u")), Vector("b" -> 2))
    val thrown = intercept[IllegalArgumentException](store.write { unit => unit.in("t").insert(row("c", 3)); unit.in("t").put(row("a", 9)); throw new IllegalArgumentException("the work's own") })
    assertEquals(thrown.getMessage, "the work's own")
    assertEquals(ns(db.rows("t")), Vector("a" -> 1))
  }

  database.test("a unit that failed after it sent a write is settled by one killSessions before the store's next writing unit; a unit that failed before it wrote, a unit that only reads and a unit that committed are settled by none") { db =>
    val store = db.store()
    store.write(_.in("t").insert(row("a", 1)))
    def kills(work: => Any): Long = { val before = db.ran("killSessions"); work; db.ran("killSessions") - before }
    def failing(work: WriteUnit => Any): Unit = { intercept[IllegalStateException](store.write { unit => work(unit); throw new IllegalStateException("the work's own") }); () }
    assertEquals(kills(failing(_.in("t").put(row("a", 2)))), 0L, "the unit that fails sends none itself")
    assertEquals(kills(store.read(_.in("t").get("a"))), 0L, "a unit that only reads settles nothing")
    assertEquals(kills(store.write(_.in("t").put(row("a", 3)))), 1L, "the next writing unit")
    assertEquals(kills(store.write(_.in("t").put(row("a", 4)))), 0L, "a unit is settled once")
    assertEquals(kills { failing(_.in("t").get("a")); store.write(_.in("t").put(row("a", 5))) }, 0L, "a unit that failed before it wrote")
    assertEquals(kills { intercept[IllegalStateException](store.read { unit => unit.in("t").get("a"); throw new IllegalStateException("the work's own") }); store.write(_.in("t").put(row("a", 6))) }, 0L,
      "a unit that only reads and failed")
    assertEquals(ns(db.rows("t")), Vector("a" -> 6))
  }

  database.test("the settling of a failed unit ends no unit that is open meanwhile, and the units after it run as before") { db =>
    val store = db.store()
    store.write(_.in("t").insert(row("a", 1)))
    intercept[IllegalStateException](store.write { unit => unit.in("t").put(row("a", 2)); throw new IllegalStateException("the work's own") })
    // A reading unit that opens after the failed unit has ended and is open while the next writing unit settles it.
    val reading = new CountDownLatch(1); val written = new CountDownLatch(1)
    val read = background(store.read { unit =>
      val first = ns(unit.in("t").all(Query.all))
      reading.countDown()
      assert(written.await(30, TimeUnit.SECONDS))
      (first, ns(unit.in("t").all(Query.all)))
    })
    assert(reading.await(30, TimeUnit.SECONDS))
    store.write(_.in("t").put(row("a", 3)))
    written.countDown()
    assertEquals(read.get(30, TimeUnit.SECONDS), (Vector("a" -> 1), Vector("a" -> 1)))
    (4 to 8).foreach { n =>
      store.write(_.in("t").put(row("a", n)))
      assertEquals(store.read(unit => ns(unit.in("t").all(Query.all))), Vector("a" -> n))
    }
  }

  database.test("a unit reads one state, its own writes among it, whatever commits meanwhile") { db =>
    val store = db.store()
    store.write(_.in("t").insertAll(List(row("a", 1), row("b", 1))))
    val reading = new CountDownLatch(1); val written = new CountDownLatch(1)
    val read = background(store.read { unit =>
      val first = ns(unit.in("t").all(Query.all))
      reading.countDown()
      assert(written.await(30, TimeUnit.SECONDS))
      (first, ns(unit.in("t").all(Query.all.sorted(Indexes.ascending("_id")))), unit.in("t").count(Filters.empty(), None))
    })
    assert(reading.await(30, TimeUnit.SECONDS))
    // The reading unit is open and holds its state: the writing unit does not wait for it.
    store.write { unit => unit.in("t").put(row("a", 2)); unit.in("t").insert(row("c", 2)); assertEquals(ns(unit.in("t").all(Query.all.sorted(Indexes.ascending("_id")))), Vector("a" -> 2, "b" -> 1, "c" -> 2)) }
    written.countDown()
    val (first, again, count) = read.get(30, TimeUnit.SECONDS)
    assertEquals(first.sorted, Vector("a" -> 1, "b" -> 1))
    assertEquals(again, Vector("a" -> 1, "b" -> 1))
    assertEquals(count, 2L)
    // A unit that starts after the writing unit returned reads its writes.
    assertEquals(store.read(unit => ns(unit.in("t").all(Query.all.sorted(Indexes.ascending("_id"))))), Vector("a" -> 2, "b" -> 1, "c" -> 2))
  }

  database.test("every first read pins the snapshot without a transaction, including count and the database clock") { db =>
    val store = db.store()
    val beside = db.store()
    val matchAll = List(Doc("$match" -> Doc()))
    val firstReads: Vector[ReadUnit => Any] = Vector(
      _.in("t").get("a"), _.in("t").all(Query.all), _.in("t").count(Filters.empty(), None),
      _.in("t").aggregate(matchAll, None), _.now, _.head, _.in("missing").get("absent"))
    store.write(_.in("t").insert(row("a", 0)))
    val commands = Vector("commitTransaction", "abortTransaction", "killSessions")
    val before = commands.map(db.ran)
    firstReads.zipWithIndex.foreach { case (first, n) =>
      store.read { unit =>
        first(unit)
        beside.write(_.in("t").put(row("a", n + 1)))
        assertEquals(unit.in("t").get("a"), Some(row("a", n)))
        assertEquals(unit.in("t").count(Filters.eq("n", n), None), 1L)
        assertEquals(unit.in("t").aggregate(matchAll, None), Vector(row("a", n)))
      }
    }
    assertEquals(commands.map(db.ran).zip(before).map(_ - _), Vector(firstReads.size.toLong, 0L, 0L), "only the writers commit")
  }

  database.test("a first reply without a time is repeated after snapshot selection") { db =>
    val writer = db.store()
    writer.write(_.in("existing").insert(row("a", 1)))
    val connection = new ConnectionString(db.server.uri)
    val proxy = new CutProxy(connection.getHosts.get(0).split(":")(1).toInt)
    val reader = MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true", db.name, None),
      ServerSuite.Limits, "ponygirls-test")
    val selecting = new CountDownLatch(1); val written = new CountDownLatch(1)
    try {
      proxy.before("aggregate") {
        selecting.countDown()
        if (!written.await(20, TimeUnit.SECONDS)) throw new java.io.IOException("the fixture writer did not finish")
      }
      val pending = background(reader.read { unit =>
        val first = unit.in("missing").get("a")
        (first, unit.in("existing").get("a"), unit.in("missing").get("a"))
      })
      try {
        assert(selecting.await(20, TimeUnit.SECONDS))
        writer.write { unit => unit.in("missing").insert(row("a", 2)); unit.in("existing").put(row("a", 2)) }
      } finally written.countDown()
      val expected = Some(row("a", 2))
      assertEquals(pending.get(20, TimeUnit.SECONDS), (expected, expected, expected))
    } finally { reader.close(); proxy.close() }
  }

  private def through[A](db: TestDatabase, limits: MongoLimits, timeout: Option[FiniteDuration])(work: (MongoStore, CutProxy) => A): A = {
    val connection = new ConnectionString(db.server.uri)
    val proxy = new CutProxy(connection.getHosts.get(0).split(":")(1).toInt)
    val clientTimeout = timeout.fold("")(bound => s"&timeoutMS=${bound.toMillis}")
    val store = MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true$clientTimeout", db.name, None),
      limits, "ponygirls-test")
    try work(store, proxy) finally { store.close(); proxy.close() }
  }

  database.test("a lost snapshot reply does not repeat the read") { db =>
    db.store().write(_.in("t").insert(row("a", 1)))
    through(db, ServerSuite.Limits, None) { (store, proxy) =>
      assertEquals(store.read(_.in("t").get("a")), Some(row("a", 1)))
      val before = db.ran("find")
      proxy.onReply("find")(throw new java.io.IOException("the fixture lost this find reply"))
      assertEquals(kind(store.read(_.in("t").get("a"))), Some(MongoFailure.Kind.Unavailable))
      assertEquals(db.ran("find") - before, 1L)
    }
  }

  database.test("selecting and repeating a read share one client answer margin") { db =>
    db.store().write(_.in("t").insert(row("a", 1)))
    val limits = ServerSuite.Limits.copy(statement = 2.seconds, answerMargin = 1.second)
    through(db, limits, None) { (store, proxy) =>
      assertEquals(store.read(_.in("t").get("a")), Some(row("a", 1)))
      val repeated = new CountDownLatch(1)
      proxy.onReply("find")(Thread.sleep(1600))
      proxy.onReply("find") { repeated.countDown(); Thread.sleep(2900) }
      val started = System.nanoTime()
      assertEquals(kind(store.read(_.in("missing").get("a"))), Some(MongoFailure.Kind.Unavailable))
      val elapsed = (System.nanoTime() - started).nanos
      assertEquals(repeated.getCount, 0L, "the pinned repeat was sent")
      val clientBound = limits.statement + limits.answerMargin
      assert(elapsed >= clientBound - 2.millis && elapsed < clientBound + 1.second, elapsed.toString)
    }
  }

  private def expiresBeforeReply(store: MongoStore, proxy: CutProxy, bound: FiniteDuration, delay: FiniteDuration)(read: ReadUnit => Option[BsonDocument]): Unit = {
    assertEquals(store.read(_.in("t").get("a")), Some(row("a", 1)))
    proxy.onReply("find")(Thread.sleep(delay.toMillis))
    val started = System.nanoTime()
    val outcome = try Right(store.read(read)) catch { case failure: MongoFailure => Left(failure.kind) }
    val elapsed = (System.nanoTime() - started).nanos
    assertEquals(outcome, Left(MongoFailure.Kind.Unavailable), s"the delayed reply took $elapsed")
    assert(elapsed >= bound - 2.millis && elapsed < delay, elapsed.toString)
  }

  database.test("a long query bound does not extend the store's client answer bound") { db =>
    db.store().write(_.in("t").insert(row("a", 1)))
    val limits = ServerSuite.Limits.copy(statement = 1.second, answerMargin = 500.millis)
    through(db, limits, None) { (store, proxy) =>
      expiresBeforeReply(store, proxy, limits.statement + limits.answerMargin, 3.seconds)(_.in("t").first(Query.all.within(5.seconds)))
    }
  }

  database.test("a snapshot read honors a shorter positive timeoutMS on the endpoint") { db =>
    db.store().write(_.in("t").insert(row("a", 1)))
    val timeout = 1.second
    through(db, ServerSuite.Limits, Some(timeout)) { (store, proxy) =>
      expiresBeforeReply(store, proxy, timeout, 2.seconds)(_.in("t").get("a"))
    }
  }

  database.test("a read aggregate cannot write to an output collection") { db =>
    val store = db.store()
    store.write(_.in("t").insert(row("a", 0)))
    for (stage <- Vector("$out", "$merge")) {
      assertEquals(kind(store.read(_.in("t").aggregate(List(Doc(stage -> Doc.text("output"))), None))), Some(MongoFailure.Kind.Fault))
      assertEquals(db.rows("output"), Vector.empty)
    }
  }

  database.test("every unit that starts after a writing unit returned reads its writes, through this store and another") { db =>
    val one = db.store(); val other = db.store()
    one.write(_.in("t").insert(row("a", 0)))
    (1 to 200).foreach { n =>
      one.write(_.in("t").put(row("a", n)))
      assertEquals(one.read(unit => Stored("t", unit.in("t").get("a").get).int("n")), n)
      assertEquals(other.read(unit => Stored("t", unit.in("t").get("a").get).int("n")), n)
    }
  }

  database.test("the head counts the units that sent a write and committed; a unit that sent none moves none") { db =>
    val store = db.store()
    assertEquals(store.read(_.head), 0L)
    store.write(_.in("t").insert(row("a", 1)))
    assertEquals(store.write { unit => unit.in("t").get("a"); unit.wrote }, false)
    assertEquals(store.write { unit => val before = unit.wrote; unit.in("t").delete("none"); (before, unit.wrote) }, (false, true))
    assertEquals(store.read(_.head), 2L)
    assertEquals(store.write { unit => val before = unit.head; unit.in("t").put(row("a", 2)); (before, unit.head) }, (2L, 2L))
    intercept[IllegalStateException](store.write { unit => unit.in("t").put(row("a", 3)); throw new IllegalStateException("no commit") })
    assertEquals(store.read(_.head), 3L)
  }

  database.test("writing units of one store run one at a time, in the order they arrive") { db =>
    val store = db.store()
    store.write(_.in("t").insert(row("counter", 0)))
    val threads = 8; val each = 25
    val pool = Executors.newFixedThreadPool(threads)
    try {
      val tasks = (1 to threads).map(_ => pool.submit[Unit](() => (1 to each).foreach(_ => store.write { unit =>
        // Read, then write what was read plus one: lost updates would show as a smaller sum.
        val n = Stored("t", unit.in("t").get("counter").get).int("n")
        unit.in("t").put(row("counter", n + 1))
      })))
      tasks.foreach(_.get(120, TimeUnit.SECONDS))
    } finally pool.shutdown()
    assertEquals(ns(db.rows("t")), Vector("counter" -> threads * each))
    assertEquals(store.read(_.head), 1L + threads * each)
  }

  database.test("of two processes' units that read the same head one commits; the other is refused whatever it writes, and nothing of it exists") { db =>
    val one = db.store(); val other = db.store()
    one.write(_.in("t").insertAll(List(row("a", 0), row("b", 0))))
    val opened = new CountDownLatch(1); val overtaken = new CountDownLatch(1)
    // The first process's unit reads `a` and writes `b`; the second's reads `b` and writes `a`: no document in common.
    val slow = background(failureClass(one.write { unit =>
      val a = Stored("t", unit.in("t").get("a").get).int("n")
      opened.countDown()
      assert(overtaken.await(30, TimeUnit.SECONDS))
      unit.in("t").put(row("b", a + 1))
    }))
    assert(opened.await(30, TimeUnit.SECONDS))
    other.write { unit => val b = Stored("t", unit.in("t").get("b").get).int("n"); unit.in("t").put(row("a", b + 1)) }
    overtaken.countDown()
    assertEquals(slow.get(30, TimeUnit.SECONDS), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(ns(db.rows("t")), Vector("a" -> 1, "b" -> 0))
    // Made again, the refused unit reads the new state and commits.
    one.write { unit => val a = Stored("t", unit.in("t").get("a").get).int("n"); unit.in("t").put(row("b", a + 1)) }
    assertEquals(ns(db.rows("t")), Vector("a" -> 1, "b" -> 2))
  }

  database.test("of two processes' units that are open at once the one that ends first commits, and the other is refused where it ends") { db =>
    val one = db.store(); val other = db.store()
    val holding = new CountDownLatch(1); val release = new CountDownLatch(1)
    val held = background(failureClass(one.write { unit => unit.in("t").insert(row("a", 1)); holding.countDown(); assert(release.await(30, TimeUnit.SECONDS)) }))
    assert(holding.await(30, TimeUnit.SECONDS))
    // The open unit holds nothing the other needs: the other writes and commits beside it.
    other.write(_.in("t").insert(row("b", 1)))
    // A unit that only reads, and one that may write and writes nothing, wait for nobody and are refused by nobody.
    assertEquals(other.read(_.in("t").count(Filters.empty(), None)), 1L)
    assertEquals(other.write(_.in("t").count(Filters.empty(), None)), 1L)
    release.countDown()
    assertEquals(held.get(30, TimeUnit.SECONDS), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(ns(db.rows("t")), Vector("b" -> 1))
    // A write of a document that an open unit of another process wrote is refused at once.
    val again = new CountDownLatch(1); val let = new CountDownLatch(1)
    val second = background(failureClass(one.write { unit => unit.in("t").put(row("b", 2)); again.countDown(); assert(let.await(30, TimeUnit.SECONDS)) }))
    assert(again.await(30, TimeUnit.SECONDS))
    assertEquals(failureClass(other.write(_.in("t").put(row("b", 3)))), Some(StorageFailureClass.ConflictWithWriter))
    let.countDown()
    assertEquals(second.get(30, TimeUnit.SECONDS), None)
    assertEquals(ns(db.rows("t")), Vector("b" -> 2))
  }

  database.test("the store's clock is the server's, the same for every reading of a unit") { db =>
    val store = db.store()
    val before = java.time.Instant.now()
    val (first, again) = store.read { unit => val first = unit.now; Thread.sleep(50); (first, unit.now) }
    assertEquals(first, again)
    // The owned server runs on this host: its clock is this host's.
    assert(java.time.Duration.between(before, first).abs.toSeconds < 5, s"$before against $first")
    assert(!store.read(_.now).isBefore(first))
  }

  database.test("a unit older than the store's bound sends nothing more and fails unit-too-long; nothing of it exists") { db =>
    val store = db.store(ServerSuite.Limits.copy(unit = 300.millis)); store.direct.prepare()
    assertEquals(failureClass(store.write { unit => unit.in("t").insert(row("a", 1)); Thread.sleep(400); unit.in("t").insert(row("b", 1)) }), Some(StorageFailureClass.UnitTooLong))
    assertEquals(failureClass(store.write { unit => unit.in("t").insert(row("a", 1)); Thread.sleep(400) }), Some(StorageFailureClass.UnitTooLong))
    assertEquals(failureClass(store.read { unit => Thread.sleep(400); unit.in("t").get("a") }), Some(StorageFailureClass.UnitTooLong))
    assertEquals(db.rows("t"), Vector.empty)
  }

  database.test("reading and writing units expose their configured statement bound") { db =>
    val limits = ServerSuite.Limits.copy(statement = 3.seconds)
    val store = db.store(limits)
    store.direct.prepare()
    assertEquals(store.read(_.statementLimit), limits.statement)
    assertEquals(store.write(_.statementLimit), limits.statement)
  }

  database.test("a read that the server ends at its time bound fails the unit unit-too-long") { db =>
    val store = db.store()
    store.write(_.in("t").insertAll((1 to 20000).map(n => Doc("_id" -> Doc.text(n.toString), "v" -> Doc.array((1 to 64).map(i => Doc.double(i.toDouble)))))))
    val slow = List[org.bson.conversions.Bson](Doc("$project" -> Doc("s" -> Doc("$similarityCosine" -> Doc.array(List(Doc.text("$v"), Doc.text("$v")))))), Doc("$sort" -> Doc("s" -> Doc.int(1))), Doc("$limit" -> Doc.int(1)))
    assertEquals(failureClass(store.read(_.in("t").aggregate(slow, Some(1.milli)))), Some(StorageFailureClass.UnitTooLong))
    assertEquals(failureClass(store.read { unit =>
      assert(unit.in("t").get("1").isDefined)
      unit.in("t").aggregate(slow, Some(1.milli))
    }), Some(StorageFailureClass.UnitTooLong))
    assertEquals(store.read(_.in("t").aggregate(slow, None)).size, 1)
  }

  database.test("a statement that the server interrupts because its transaction outlived the server's bound fails the unit unit-too-long") { db =>
    val store = db.store()
    store.write(_.in("t").insert(row("a", 1)))
    val was = db.parameter("transactionLifetimeLimitSeconds", 1)
    try assertEquals(failureClass(store.write { unit => unit.in("t").put(row("a", 2)); unit.in("t").all(Query(Filters.where("sleep(5000); return true;"))) }), Some(StorageFailureClass.UnitTooLong))
    finally { db.parameter("transactionLifetimeLimitSeconds", was); () }
    assertEquals(ns(db.rows("t")), Vector("a" -> 1))
  }

  database.test("what a unit's stores declare adds up, and a declaration beyond the store's bound of a unit fails the unit unit-too-large; nothing of it exists") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 3, unitIndexEntries = 10)); store.direct.prepare()
    store.write { unit => unit.admit(2, 4); unit.in("t").insert(row("a", 1)); unit.admit(1, 6); unit.in("t").insert(row("b", 1)) }
    assertEquals(failureClass(store.write { unit => unit.admit(2, 4); unit.in("t").insert(row("c", 1)); unit.admit(2, 4) }), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(failureClass(store.write { unit => unit.admit(1, 4); unit.in("t").insert(row("d", 1)); unit.admit(1, 7) }), Some(StorageFailureClass.UnitTooLarge))
    // Every unit counts from nothing.
    store.write { unit => unit.admit(3, 10); unit.in("t").insert(row("e", 1)) }
    // A declaration that is refused counts nothing: the unit that goes on has what it had declared before.
    store.write { unit =>
      unit.admit(2, 4)
      assertEquals(failureClass(unit.admit(2, 1)), Some(StorageFailureClass.UnitTooLarge))
      assertEquals(failureClass(unit.admit(0, 7)), Some(StorageFailureClass.UnitTooLarge))
      unit.admit(1, 6)
      unit.in("t").insert(row("f", 1))
    }
    assertEquals(ns(db.rows("t")), Vector("a" -> 1, "b" -> 1, "e" -> 1, "f" -> 1))
    assertEquals((MongoLimits.production.unitDocuments, MongoLimits.production.unitIndexEntries), (25000, 100000))
  }

  database.test("a document of DocumentBytes is stored by a unit; one byte more fails the unit unit-too-large, and nothing of the unit exists") { db =>
    val store = db.store()
    def sized(id: String, bytes: Int): org.bson.BsonDocument = {
      def document(payload: Int) = Doc("_id" -> Doc.text(id), "b" -> Doc.bytes(new Array[Byte](payload)))
      def size(document: org.bson.BsonDocument) = new org.bson.RawBsonDocument(document, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining()
      val made = document(bytes - size(document(0)))
      assertEquals(size(made), bytes)
      made
    }
    store.write(_.in("t").insert(sized("whole", MongoStore.DocumentBytes)))
    assertEquals(db.rows("t").map(Stored("t", _).id), Vector("whole"))
    assertEquals(failureClass(store.write { unit => unit.in("t").insert(row("a", 1)); unit.in("t").insert(sized("large", MongoStore.DocumentBytes + 1)) }), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(db.rows("t").map(Stored("t", _).id), Vector("whole"))
  }

  database.test("a unique key that a write would duplicate fails the unit, and nothing of it exists") { db =>
    val store = db.store()
    store.direct.ensure("t", List(Index("t_n", Indexes.ascending("n"), unique = true)))
    store.direct.ensure("t", List(Index("t_n", Indexes.ascending("n"), unique = true)))
    store.write(_.in("t").insert(row("a", 1)))
    assertEquals(kind(store.write { unit => unit.in("t").insert(row("b", 2)); unit.in("t").insert(row("c", 1)) }), Some(MongoFailure.Kind.Fault))
    assertEquals(ns(db.rows("t")), Vector("a" -> 1))
    assertEquals(kind(store.direct.ensure("t", List(Index("t_n", Indexes.ascending("n"), unique = false)))), Some(MongoFailure.Kind.Fault))
  }

  database.test("ensure refuses index kinds the unit cannot count and names the kind before installing indexes") { db =>
    val store = db.store(); store.direct.ensure("t", Nil)
    for ((kind, key) <- Seq("text" -> Indexes.text("body"), "wildcard" -> Indexes.ascending("part.$**"), "hashed" -> Indexes.hashed("hash"),
      "2dsphere" -> Indexes.geo2dsphere("point"), "2d" -> Indexes.geo2d("point"))) {
      val error = intercept[IllegalArgumentException] { store.direct.ensure("t", Seq(Index("ordinary", Indexes.descending("n"), false), Index("unsupported", key, false))) }
      assert(error.getMessage.contains(kind)); assertEquals(db.indexes("t"), Set("_id_"))
    }
  }

  database.test("both declared and installed index paths reject a numeric component") { db =>
    val store = db.store(); store.direct.ensure("t", Nil)
    val key = Indexes.ascending("group", "a.0.value")
    val declared = intercept[IllegalArgumentException] { store.direct.ensure("t", Seq(Index("positional", key, false))) }
    assert(declared.getMessage.contains("a.0.value")); assertEquals(db.indexes("t"), Set("_id_"))
    scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.server.uri)) { client => client.getDatabase(db.name).getCollection("t").createIndex(key) }
    val installed = intercept[IllegalArgumentException] { store.write { unit =>
      unit.attempt(unit.in("t").insert(row("a", 1))) { case _ => fail("unsupported installed index treated as refusal") }
    } }
    assertEquals(installed.getMessage, declared.getMessage); assertEquals(db.rows("t"), Vector.empty)
  }

  database.test("a collection that was made with a collation of its own is refused store-layout where it is ensured, and no index of it is made: the keys of a store compare as their bytes; a collection that a store made costs no listing") { db =>
    val store = db.store()
    def listings(work: => Any): Long = { val before = db.ran("listCollections"); work; db.ran("listCollections") - before }
    db.create("t", Collation.builder().locale("en").collationStrength(CollationStrength.SECONDARY).build())
    assertEquals(listings {
      val refused = intercept[MongoFailure](store.direct.ensure("t", List(Index("t_n", Indexes.ascending("n"), unique = false))))
      assertEquals((refused.kind, refused.origin.map(_.getMessage)), (MongoFailure.Kind.Layout, Some("the collection t was made with a collation of its own")))
    }, 1L)
    assertEquals(kind(store.direct.ensure("t", Nil)), Some(MongoFailure.Kind.Layout))
    assertEquals(db.indexes("t"), Set("_id_"))
    // A collection that is not there, one that a store made and one that was made with the simple collation are a
    // store's, and the server is asked for the options of none of them.
    db.create("s", Collation.builder().locale("simple").build())
    assertEquals(listings {
      store.direct.ensure("u", List(Index("u_n", Indexes.ascending("n"), unique = false)))
      store.direct.ensure("u", List(Index("u_n", Indexes.ascending("n"), unique = false)))
      store.direct.ensure("s", List(Index("s_n", Indexes.ascending("n"), unique = false)))
    }, 0L)
    assertEquals((db.indexes("u"), db.indexes("s")), (Set("_id_", "u_n"), Set("_id_", "s_n")))
  }

  database.test("the writes of a unit: put, update, upsert, the updated document, delete") { db =>
    val store = db.store()
    store.write { unit =>
      val t = unit.in("t")
      t.insertAll(List(row("a", 1), row("b", 2), row("c", 3)))
      t.put(row("a", 10)); t.put(row("d", 4))
      assertEquals(t.update(Filters.eq("_id", "b"), Updates.inc("n", 5)), true)
      assertEquals(t.update(Filters.eq("_id", "none"), Updates.inc("n", 5)), false)
      assertEquals(t.updateAll(Filters.gte("n", 4), Updates.inc("n", 100)), 3L)
      t.upsert(Filters.eq("_id", "e"), Updates.set("n", 5))
      assertEquals(t.updated(Filters.eq("_id", "c"), Updates.set("n", 30)).map(Stored("t", _).int("n")), Some(30))
      assertEquals(t.updated(Filters.eq("_id", "none"), Updates.set("n", 30)), None)
      assertEquals(t.delete("e"), true); assertEquals(t.delete("e"), false)
      assertEquals(t.deleteAll(Filters.eq("n", 30)), 1L)
      assertEquals(t.first(Query(Filters.gt("n", 0)).sorted(Indexes.descending("n")).projected(Doc("n" -> Doc.int(1)))).map(Stored("t", _).int("n")), Some(110))
      assertEquals(ns(t.all(Query.all.sorted(Indexes.ascending("_id")).skipping(1).limited(1))), Vector("b" -> 107))
    }
    assertEquals(ns(db.rows("t")), Vector("a" -> 110, "b" -> 107, "d" -> 104))
    intercept[IllegalArgumentException](store.write(_.in("t").insert(Doc("n" -> Doc.int(1)))))
    intercept[IllegalArgumentException](store.write(_.in(MongoStore.StoreCollection)))
  }

  database.test("a vector is stored as single-precision numbers, read back as written, and compared by the server's cosine") { db =>
    val store = db.store()
    val random = new scala.util.Random(7)
    def made(): Array[Float] = Array.fill(1024)(random.nextGaussian().toFloat)
    val stored = Vector.fill(3)(made()); val asked = made()
    store.write(_.in("t").insertAll(stored.zipWithIndex.map { case (values, n) => Doc("_id" -> Doc.text(n.toString), "v" -> Doc.vector(values)) }))
    assertEquals(store.read(_.in("t").all(Query.all)).map(found => Stored("t", found).vector("v").toVector), stored.map(_.toVector))
    // A document whose field is plain bytes is no vector of this store.
    store.write(_.in("u").insert(Doc("_id" -> Doc.text("b"), "v" -> Doc.bytes(new Array[Byte](8)))))
    assertEquals(kind(Stored("u", store.read(_.in("u").get("b")).get).vector("v")), Some(MongoFailure.Kind.StoredRow))
    def cosine(a: Array[Float], b: Array[Float]): Double = {
      def dot(x: Array[Float], y: Array[Float]) = x.indices.foldLeft(0.0)((sum, i) => sum + x(i).toDouble * y(i).toDouble)
      dot(a, b) / math.sqrt(dot(a, a)) / math.sqrt(dot(b, b))
    }
    val scored = store.read(_.in("t").aggregate(List(Doc("$project" -> Doc("s" -> Doc("$similarityCosine" -> Doc.array(List(Doc.text("$v"), Doc.vector(asked)))))), Doc("$sort" -> Doc("_id" -> Doc.int(1)))), None))
    scored.map(Stored("t", _).double("s")).zip(stored).foreach { case (server, values) => assertEqualsDouble(server, cosine(values, asked), 1e-9) }
  }

  database.test("a database that no start laid out: a writing unit and a reading of the head fail store-layout") { db =>
    val store = db.store(ServerSuite.Limits)
    assertEquals(store.direct.prepared, false)
    assertEquals(kind(store.write(_.in("t").insert(row("a", 1)))), Some(MongoFailure.Kind.Layout))
    assertEquals(kind(store.read(_.head)), Some(MongoFailure.Kind.Layout))
    assertEquals(store.read(_.in("t").get("a")), None)
    store.direct.prepare(); store.direct.prepare()
    assertEquals(store.direct.prepared, true)
    store.write(_.in("t").insert(row("a", 1)))
    assertEquals(store.read(_.head), 1L)
  }

  database.test("a unit inside a unit of the same thread is refused") { db =>
    val store = db.store()
    intercept[IllegalStateException](store.write(_ => store.read(_.head)))
    intercept[IllegalStateException](store.read(_ => store.write(_.in("t").insert(row("a", 1)))))
    intercept[IllegalStateException](store.read(_ => store.direct.prepare()))
    assertEquals(db.rows("t"), Vector.empty)
  }

  database.test("the writers' queue: a unit beyond it is refused admission-full, one that waited its time admission-timeout; a closed store runtime-closed") { db =>
    val store = db.store(ServerSuite.Limits.copy(writers = AdmissionConfig(1, 1, 300.millis))); store.direct.prepare()
    val holding = new CountDownLatch(1); val release = new CountDownLatch(1)
    val held = background(store.write { unit => unit.in("t").insert(row("a", 1)); holding.countDown(); assert(release.await(30, TimeUnit.SECONDS)) })
    assert(holding.await(30, TimeUnit.SECONDS))
    def code(work: => Any): Option[String] = try { work; None } catch { case failure: RuntimeFailure => Some(failure.code) }
    val waiting = background(code(store.write(_.in("t").insert(row("b", 1)))))
    Thread.sleep(100)
    assertEquals(code(store.write(_.in("t").insert(row("c", 1)))), Some("admission-full"))
    assertEquals(waiting.get(30, TimeUnit.SECONDS), Some("admission-timeout"))
    release.countDown(); held.get(30, TimeUnit.SECONDS)
    store.close()
    assertEquals(code(store.write(_.in("t").insert(row("d", 1)))), Some("runtime-closed"))
    assertEquals(code(store.read(_.head)), Some("runtime-closed"))
    assertEquals(ns(db.rows("t")), Vector("a" -> 1))
  }

  database.test("a store that is closing refuses new units of both kinds from the call on, while the unit that runs goes on to its end") { db =>
    // A writing unit that arrives while another runs waits its turn for a short time here: until the store refuses, it is told admission-timeout.
    val store = db.store(ServerSuite.Limits.copy(writers = AdmissionConfig(1, 1, 100.millis))); store.direct.prepare()
    def code(work: => Any): Option[String] = try { work; None } catch { case failure: RuntimeFailure => Some(failure.code) }
    val holding = new CountDownLatch(1); val release = new CountDownLatch(1)
    val held = background(store.write { unit => unit.in("t").insert(row("a", 1)); holding.countDown(); assert(release.await(30, TimeUnit.SECONDS)) })
    assert(holding.await(30, TimeUnit.SECONDS))
    val closing = background(store.close())
    try {
      val refused = Iterator.continually(code(store.write(_.in("t").insert(row("b", 1))))).take(100).find(_ != Some("admission-timeout"))
      assertEquals(refused, Some(Some("runtime-closed")))
      // The writing unit still runs, and the store waits for it: a unit that only reads and a call outside units are refused as well.
      assertEquals(closing.isDone, false)
      assertEquals(code(store.read(_.in("t").get("a"))), Some("runtime-closed"))
      assertEquals(code(store.direct.prepared), Some("runtime-closed"))
    } finally release.countDown()
    held.get(30, TimeUnit.SECONDS)
    closing.get(30, TimeUnit.SECONDS)
    assertEquals(ns(db.rows("t")), Vector("a" -> 1))
  }

  test("a deployment that is away: a unit fails store-unavailable within the selection bound") {
    val socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress)
    val port = socket.getLocalPort
    socket.close()
    val store = MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:$port/?replicaSet=absent", "ponygirls_test_absent", None), ServerSuite.Limits.copy(selection = 500.millis), "ponygirls-test")
    try {
      val started = System.nanoTime()
      assertEquals(try { store.read(_.in("t").get("a")); None } catch { case failure: MongoFailure => Some(failure.kind) }, Some(MongoFailure.Kind.Unavailable))
      assertEquals(try { store.write(_.in("t").insert(Doc("_id" -> Doc.text("a")))); None } catch { case failure: MongoFailure => Some(failure.kind) }, Some(MongoFailure.Kind.Unavailable))
      assert((System.nanoTime() - started).nanos < 10.seconds)
    } finally store.close()
  }
}

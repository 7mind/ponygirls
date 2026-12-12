package ponygirls.runtime

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.sql.{Connection, SQLException}
import java.util.concurrent.{Callable, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import munit.FunSuite
import scala.concurrent.duration.*
import scala.util.{Try, Using}

// Behavioral/Active/Good-Communication. Same physical engine, no effects bridge.
final class BlockingPostgresSuite extends FunSuite {
  import PostgresFixture.*
  private def configured[A](f: JdbcConfig => A): A = config.use(c => IO.blocking(f(c))).unsafeRunSync()
  test("blocking facade uses same SQL deadlines, safe states and rollback engine") { configured { config =>
    Using.resource(new BlockingJdbcDatabase(config.copy(limits = config.limits.copy(statementTimeout = 100.millis)))) { db =>
      val expired = intercept[JdbcFailure](db.transaction(c => execute(c, "SELECT pg_sleep(2)")))
      assertEquals(expired.getSQLState, "57014"); assertEquals(expired.sqlState, Some("57014")); assertEquals(expired.getCause, null)
      val failure = intercept[JdbcFailure](db.transaction(c => execute(c, "SELECT pg_terminate_backend(pg_backend_pid())")))
      assertEquals(failure.getSuppressed.toList.map(_.asInstanceOf[JdbcFailure].code), List("database-rollback-failed"))
      assertEquals(db.transaction(c => integer(c, "SELECT 1")), 1)
    }
  } }
  test("an extended read-only transaction keeps both publication budgets") { configured { config =>
    val limits=config.limits.copy(maxConnections=1,statementTimeout=100.millis,socketTimeout=1.second)
    Using.resource(new BlockingJdbcDatabase(config.copy(limits=limits))) { db =>
      val ordinary=intercept[JdbcFailure](db.background.transaction(c => execute(c,"SELECT pg_sleep(0.25)")))
      assertEquals(ordinary.sqlState,Some("57014"))
      assertEquals(db.background.extendedReadOnlyTransaction(3.seconds) { c =>
        integer(c,"SELECT 1 FROM pg_sleep(1.25)")
      },1)
    }
  } }

  for(exit <- List("success","callback","timeout","rollback","attempted write"))
    test(s"return to read-write read-committed after an extended snapshot ends: $exit") { units { (witness,db) =>
      val rejected=new IllegalStateException("callback refused")
      var physical=0
      val outcome=Try(db.background.extendedReadOnlyTransaction(3.seconds) { c =>
        physical=pid(c)
        assertEquals(rows(c,"1, 2"),1)
        execute(witness,"INSERT INTO runtime_unit VALUES (2)")
        assertEquals(rows(c,"1, 2"),1)
        exit match {
          case "success" => ()
          case "callback" => throw rejected
          case "timeout" => execute(c,"SELECT pg_sleep(5)")
          case "rollback" => execute(c,"SELECT pg_terminate_backend(pg_backend_pid())")
          case "attempted write" => execute(c,"INSERT INTO runtime_unit VALUES (3)")
        }
      })
      exit match {
        case "success" => assert(outcome.isSuccess)
        case "callback" => assert(outcome.failed.get eq rejected)
        case "timeout" => assertEquals(outcome.failed.get.asInstanceOf[JdbcFailure].sqlState,Some("57014"))
        case "rollback" => assert(outcome.failed.get.getSuppressed.exists { case e: JdbcFailure => e.code=="database-rollback-failed"; case _ => false })
        case "attempted write" => assertEquals(outcome.failed.get.asInstanceOf[JdbcFailure].sqlState,Some("25006"))
      }
      val next=db.transaction { c =>
        val backend=pid(c)
        execute(c,"INSERT INTO runtime_unit VALUES (3)")
        assertEquals(rows(c,"1, 2, 3, 4"),3)
        execute(witness,"INSERT INTO runtime_unit VALUES (4)")
        assertEquals(rows(c,"1, 2, 3, 4"),4)
        backend
      }
      assertEquals(next==physical,exit!="rollback")
      assertEquals(rows(witness,"1, 2, 3, 4"),4)
    } }

  test("blocking admission bounds active plus queued and waiting expires without callback") { configured { config =>
    Using.resource(new BlockingJdbcDatabase(config.copy(limits = config.limits.copy(maxConnections = 1, maxQueued = 1, queueTimeout = 300.millis)))) { db =>
      val executor = Executors.newFixedThreadPool(2)
      val entered = new CountDownLatch(1); val finish = new CountDownLatch(1)
      try {
        val active = executor.submit(new Callable[Int] { def call(): Int = db.transaction(c => { entered.countDown(); finish.await(); integer(c, "SELECT 1") }) })
        assert(entered.await(3,TimeUnit.SECONDS))
        val waiting = executor.submit(new Callable[String] { def call(): String = intercept[RuntimeFailure](db.transaction(_ => fail("expired waiter must not run"))).code })
        Thread.sleep(50)
        assertEquals(intercept[RuntimeFailure](db.transaction(_ => ())).code,"admission-full")
        assertEquals(waiting.get(3,TimeUnit.SECONDS),"admission-timeout")
        finish.countDown(); assertEquals(active.get(3,TimeUnit.SECONDS),1)
        assertEquals(db.transaction(c => integer(c,"SELECT 2")),2)
      } finally { finish.countDown(); executor.shutdownNow(); executor.awaitTermination(3,TimeUnit.SECONDS) }
    }
  } }
  test("interrupting a queued blocking caller frees reservation without releasing active JDBC") { configured { config =>
    Using.resource(new BlockingJdbcDatabase(config.copy(limits = config.limits.copy(maxConnections = 1, maxQueued = 1)))) { db =>
      val entered = new CountDownLatch(1); val finish = new CountDownLatch(1)
      val executor = Executors.newSingleThreadExecutor()
      val interrupted = new java.util.concurrent.atomic.AtomicBoolean(false)
      val result = new java.util.concurrent.atomic.AtomicReference[String]()
      val waiting = new Thread(() => {
        try db.transaction(_ => fail("interrupted waiter must not run")) catch { case e: RuntimeFailure => result.set(e.code); interrupted.set(Thread.currentThread().isInterrupted) }
      })
      try {
        val active = executor.submit(new Callable[Int] { def call(): Int = db.transaction(c => { entered.countDown(); finish.await(); integer(c,"SELECT 1") }) })
        assert(entered.await(3,TimeUnit.SECONDS)); waiting.start(); Thread.sleep(50); waiting.interrupt(); waiting.join(3000)
        assert(!waiting.isAlive); assertEquals(result.get(),"admission-interrupted"); assert(interrupted.get())
        finish.countDown(); active.get(3,TimeUnit.SECONDS)
        assertEquals(db.transaction(c => integer(c,"SELECT 2")),2)
      } finally { finish.countDown(); waiting.interrupt(); waiting.join(3000); executor.shutdownNow(); executor.awaitTermination(3,TimeUnit.SECONDS) }
    }
  } }
  test("blocking shutdown drains live transaction and rejects new calls") { configured { config =>
    val db = new BlockingJdbcDatabase(config)
    val entered = new CountDownLatch(1); val finish = new CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(2)
    try {
      val active = executor.submit(new Callable[Int] { def call(): Int = db.transaction(c => { entered.countDown(); finish.await(); integer(c,"SELECT 1") }) })
      assert(entered.await(3,TimeUnit.SECONDS))
      val closing = executor.submit(new Callable[Unit] { def call(): Unit = db.close() })
      Thread.sleep(50); assert(!closing.isDone)
      assertEquals(intercept[RuntimeFailure](db.transaction(_ => ())).code,"runtime-closed")
      finish.countDown(); assertEquals(active.get(3,TimeUnit.SECONDS),1); closing.get(3,TimeUnit.SECONDS)
      assertEquals(intercept[RuntimeFailure](db.transaction(_ => ())).code,"runtime-closed")
    } finally { finish.countDown(); db.close(); executor.shutdownNow(); executor.awaitTermination(3,TimeUnit.SECONDS) }
  } }

  // A unit of work that PostgreSQL has marked failed (owner decision Q397): a statement of it failed, and nothing set it
  // back to a savepoint. Through each of the three entries, on a runtime of one connection, so that the next unit gets
  // the connection the one before used. No wait is a subject here: the bounds are those of PoolSuite's M1 cases (an
  // acquisition budget of 8 s; statement, lock, idle-in-transaction and socket waits, and each entry's own time, 30 s).
  private final case class Entry(name: String, unit: (BlockingJdbcTransactions, Connection => Int) => Int)
  private val entries = List(
    Entry("transaction", (db, work) => db.transaction(work)),
    Entry("extendedTransaction", (db, work) => db.extendedTransaction(30.seconds)(work)),
    Entry("transactionWithin", (db, work) => db.transactionWithin(Deadline.now + 30.seconds)(work)))
  private val duplicateKey = "23505"
  private def pid(c: Connection): Int = integer(c, "SELECT pg_backend_pid()")
  /** `runtime_unit` holding row 1 (inserting 1 again is the statement that fails), a session outside every pool that sees
    * what was committed, and the runtime of one connection. */
  private def units(body: (Connection, BlockingJdbcDatabase) => Unit): Unit = configured { config =>
    val limits = config.limits.copy(maxConnections = 1, connectTimeout = 8.seconds, statementTimeout = 30.seconds, lockTimeout = 30.seconds,
      idleTransactionTimeout = 30.seconds, socketTimeout = 30.seconds)
    Using.resources(plain(config), new BlockingJdbcDatabase(config.copy(limits = limits))) { (witness, db) =>
      execute(witness, "DROP TABLE IF EXISTS runtime_unit; CREATE TABLE runtime_unit(id int PRIMARY KEY); INSERT INTO runtime_unit VALUES (1)")
      body(witness, db)
    }
  }
  private def rows(witness: Connection, ids: String): Int = integer(witness, s"SELECT count(*)::int FROM runtime_unit WHERE id IN ($ids)")
  entries.foreach { entry =>
    test(s"a unit whose statement failed raises 25P02 although its work caught the error and returned a value: its write is not kept, and the next unit runs and commits on its connection [${entry.name}]") { units { (witness, db) =>
      val backend = new AtomicInteger
      val outcome = Try(entry.unit(db, { c =>
        backend.set(pid(c))
        execute(c, "INSERT INTO runtime_unit VALUES (2)")
        try { execute(c, "INSERT INTO runtime_unit VALUES (1)"); 0 } catch { case e: SQLException if e.getSQLState == duplicateKey => 7 }
      }))
      val written = rows(witness, "2")
      val next = entry.unit(db, c => { execute(c, "INSERT INTO runtime_unit VALUES (3)"); pid(c) })
      assertEquals((outcome.toEither, written, next == backend.get, rows(witness, "3")), (Left(JdbcFailure("database-unavailable", Some("25P02"))), 0, true, 1))
      assertEquals(outcome.failed.get.getSuppressed.toList, Nil)
    } }
    test(s"a unit that went back to its savepoint after a failed statement commits: its writes before the savepoint and after the rollback are kept [${entry.name}]") { units { (witness, db) =>
      val refused = new AtomicInteger
      val seen = entry.unit(db, { c =>
        execute(c, "INSERT INTO runtime_unit VALUES (2)")
        val savepoint = c.setSavepoint()
        try execute(c, "INSERT INTO runtime_unit VALUES (1)") catch { case e: SQLException if e.getSQLState == duplicateKey => refused.incrementAndGet(); c.rollback(savepoint) }
        execute(c, "INSERT INTO runtime_unit VALUES (3)")
        integer(c, "SELECT count(*)::int FROM runtime_unit")
      })
      assertEquals((refused.get, seen, rows(witness, "2, 3")), (1, 3, 2))
    } }
    test(s"a unit whose work throws ends as before: with the work's own exception, or with the failed statement's SQLSTATE; its writes are not kept [${entry.name}]") { units { (witness, db) =>
      val rejected = new IllegalStateException("rejected")
      val own = Try(entry.unit(db, { c =>
        execute(c, "INSERT INTO runtime_unit VALUES (2)")
        try { execute(c, "INSERT INTO runtime_unit VALUES (1)"); 0 } catch { case e: SQLException if e.getSQLState == duplicateKey => throw rejected }
      }))
      val statement = Try(entry.unit(db, c => { execute(c, "INSERT INTO runtime_unit VALUES (3)"); execute(c, "INSERT INTO runtime_unit VALUES (1)"); 0 }))
      assertEquals((own.toEither, statement.toEither, rows(witness, "2, 3")), (Left(rejected), Left(JdbcFailure("database-unavailable", Some(duplicateKey))), 0))
      assertEquals(rejected.getSuppressed.toList, Nil)
    } }
  }
}

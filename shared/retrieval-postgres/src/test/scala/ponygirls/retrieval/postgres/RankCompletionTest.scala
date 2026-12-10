package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.*
import scala.concurrent.duration.*

class RankCompletionTest extends munit.FunSuite {
  import Jdbc.*
  import RankCompletion.Pick

  private val window=3
  private val large=20001L
  private val names=List("hnsw.max_scan_tuples","hnsw.scan_mem_multiplier","hnsw.ef_search","hnsw.iterative_scan","statement_timeout")
  private val caller=List("4321","2","17","relaxed_order","0")
  private val first=List("200000","4","1000","strict_order","0")
  private def readSettings(c: Connection): List[String] = names.map(name => one(c,"SELECT current_setting(?)",name)(_.getString(1)).get)
  private def picks(n: Int): Vector[Pick] = Vector.tabulate(n)(Pick("install",_))
  private def result(n: Long): Ranked = Ranked(Nil,0,CountScope.CandidateWindow,Some(window.toLong),Some(n))
  private def fixture(run: Connection => Unit): Unit = PostgresBackend.tx { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,"SELECT vector_dims('[1]'::vector)")
    names.zip(caller).foreach((name,value) => exec(c,"SELECT set_config(?,?,true)",name,value))
    run(c)
  }
  private def select(c: Connection,filtered: Boolean,time: ReadDeadline.Running)(count: Long => Long,exact: () => Ranked,
    scan: () => Vector[Pick],integrity: () => Unit): Ranked =
    RankCompletion.rank(c,window,filtered,time)(count,exact,scan,integrity,p => result(p.size.toLong))
  private def never[A](): A = fail("branch must not run")
  private def noCount(cap: Long): Long = never()
  private def insufficient(run: => Any): Unit =
    assertEquals(intercept[RetrievalError](run).reason,Some(UnavailableReason.Incomplete))

  test("a full unfiltered first pass still checks integrity but never counts or retries") {
    fixture { c =>
      var calls=Vector.empty[String]
      val out=select(c,false,ReadDeadline.StoreDefault.start())(noCount,never,() => {
        calls :+= "first"; assertEquals(readSettings(c),first); picks(window)
      },() => { calls :+= "integrity" })
      assertEquals(out.legRows,Some(3L))
      assertEquals(calls,Vector("first","integrity"))
      assertEquals(readSettings(c),caller)
    }
  }

  test("a filtered scope under or at 20,000 is counted and exact without ever sending an ANN pass") {
    fixture { c =>
      for(n <- List(2L,20000L)) {
        var calls=Vector.empty[String]
        val out=select(c,true,ReadDeadline.StoreDefault.start())(cap => {
          calls :+= "count"; assertEquals(cap,large); n
        },() => { calls :+= "exact"; result(n.min(window.toLong)) },never,never)
        assertEquals(out.legRows,Some(n.min(window.toLong)))
        assertEquals(calls,Vector("count","exact"))
      }
    }
  }

  test("the cap and the filtered threshold do not overflow the largest legal window") {
    fixture { c =>
      val out=RankCompletion.rank(c,Int.MaxValue,true,ReadDeadline.StoreDefault.start())(cap => {
        assertEquals(cap,Int.MaxValue.toLong+1L); 2L
      },() => result(2L),never,never,_ => never())
      assertEquals(out.legRows,Some(2L))
    }
  }

  test("a short unfiltered pass is kept when sufficient, otherwise a small scope is recovered exactly") {
    fixture { c =>
      for(n <- List(2L,3L)) {
        var calls=Vector.empty[String]
        val out=select(c,false,ReadDeadline.StoreDefault.start())(cap => {
          calls :+= "count"; assertEquals(cap,large); n
        },() => { calls :+= "exact"; result(n) },() => { calls :+= "first"; picks(2) },() => { calls :+= "integrity" })
        assertEquals(out.legRows,Some(n))
        assertEquals(calls,Vector("first","count",if(n==2L) "integrity" else "exact"))
        assertEquals(readSettings(c),caller)
      }
    }
  }

  test("large filtered and unfiltered scopes try exactly one wider pass, keeping width and ordering") {
    fixture { c =>
      for(filtered <- List(true,false); finalRows <- List(3,2)) {
        var calls=Vector.empty[String]
        def attempt(): Ranked = select(c,filtered,ReadDeadline.StoreDefault.start())(cap => {
          calls :+= "count"; assertEquals(cap,large); large
        },never,() => {
          if(calls.contains("first")) {
            calls :+= "wider"
            assertEquals(readSettings(c),List("1000000","64","1000","strict_order","5s"))
            picks(finalRows)
          } else {
            calls :+= "first"
            assertEquals(readSettings(c),first)
            picks(2)
          }
        },() => { calls :+= "integrity" })
        if(finalRows==window) assertEquals(attempt().legRows,Some(3L)) else insufficient(attempt())
        val order=if(filtered) Vector("count","first","wider") else Vector("first","count","wider")
        assertEquals(calls,order++Option.when(finalRows==window)("integrity"))
        assertEquals(readSettings(c),caller)
      }
    }
  }

  test("a real retry timeout rolls back its savepoint and keeps caller writes and stricter timeout") {
    fixture { c =>
      exec(c,"CREATE TEMP TABLE rank_completion_timeout (n int)")
      exec(c,"INSERT INTO rank_completion_timeout VALUES (1)")
      exec(c,"SET LOCAL statement_timeout='100ms'")
      var passes=0
      insufficient(select(c,true,ReadDeadline.StoreDefault.start())(_ => large,never,() => {
        passes+=1
        if(passes==1) picks(2)
        else {
          assertEquals(readSettings(c).last,"100ms")
          exec(c,"INSERT INTO rank_completion_timeout VALUES (2)")
          // The CPU loop cannot return normally; PostgreSQL interrupts it without a sleep or disk spill.
          exec(c,"DO $$ BEGIN LOOP PERFORM 1; END LOOP; END $$")
          fail("query must time out")
        }
      },never))
      assertEquals(passes,2)
      assertEquals(readSettings(c),caller.updated(4,"100ms"))
      assertEquals(rows(c,"SELECT n FROM rank_completion_timeout")(_.getInt(1)),List(1))
      exec(c,"INSERT INTO rank_completion_timeout VALUES (3)")
    }
  }

  test("the caller budget tightens the wider pass and takes precedence over a late cancellation") {
    fixture { c =>
      val within=98.millis
      var now=0L
      var passes=0
      val time=new ReadDeadline.Running(0L,Some(within.toNanos),() => now)
      val error=intercept[RetrievalError](select(c,true,time)(_ => large,never,() => {
        passes+=1
        if(passes==1) { now=23.millis.toNanos; picks(2) }
        else {
          assertEquals(readSettings(c).last,"75ms")
          now=within.toNanos
          exec(c,"DO $$ BEGIN RAISE SQLSTATE '57014'; END $$")
          picks(2)
        }
      },never))
      assertEquals(passes,2)
      assertEquals(error.reason,Some(UnavailableReason.DeadlineExceeded))
      assertEquals(readSettings(c),caller)
    }
  }
}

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
  private def select(c: Connection,time: ReadDeadline.Running)(count: Long => Long,exact: () => Ranked,
    scan: () => Vector[Pick],finish: Vector[Pick] => Ranked): Ranked =
    RankCompletion.rank(c,window,time)(count,exact,() => (),scan,finish)
  private def never[A](): A = fail("branch must not run")
  private def insufficient(run: => Any): Unit =
    assertEquals(intercept[RetrievalError](run).reason,Some(UnavailableReason.Incomplete))

  test("a full first pass counts first and scores only its picks without retrying") {
    fixture { c =>
      var calls=Vector.empty[String]
      val out=select(c,ReadDeadline.StoreDefault.start())(cap => {
        calls :+= "count"; assertEquals(cap,large); large
      },never,() => {
        calls :+= "first"; assertEquals(readSettings(c),first); picks(window)
      },selected => {
        calls :+= "finish"; assertEquals(selected,picks(window)); result(selected.size.toLong)
      })
      assertEquals(out.legRows,Some(3L))
      assertEquals(calls,Vector("count","first","finish"))
      assertEquals(readSettings(c),caller)
    }
  }

  test("a small scope through 20,000 is counted and exact without ever sending an ANN pass") {
    fixture { c =>
      for(n <- List(0L,2L,20000L)) {
        var calls=Vector.empty[String]
        val out=select(c,ReadDeadline.StoreDefault.start())(cap => {
          calls :+= "count"; assertEquals(cap,large); n
        },() => { calls :+= "exact"; result(n.min(window.toLong)) },never,_ => never())
        assertEquals(out.legRows,Some(n.min(window.toLong)))
        assertEquals(calls,Vector("count","exact"))
        assertEquals(readSettings(c),caller)
      }
    }
  }

  test("the cap does not overflow the largest legal window") {
    fixture { c =>
      val out=RankCompletion.rank(c,Int.MaxValue,ReadDeadline.StoreDefault.start())(cap => {
        assertEquals(cap,Int.MaxValue.toLong+1L); 2L
      },() => result(2L),never,never,_ => never())
      assertEquals(out.legRows,Some(2L))
    }
  }

  test("ANN above the threshold can complete with fewer than leg size when that is all the count admitted") {
    fixture { c =>
      val want=large.toInt
      val out=RankCompletion.rank(c,want+1,ReadDeadline.StoreDefault.start())(cap => {
        assertEquals(cap,large+2); large
      },never,() => (),() => picks(want),selected => Ranked(Nil,0,CountScope.CandidateWindow,Some(want.toLong+1L),Some(selected.size.toLong)))
      assertEquals(out.legRows,Some(large))
    }
  }

  test("a large scope tries exactly one wider pass if short, keeping width and ordering") {
    fixture { c =>
      for(finalRows <- List(3,2)) {
        var calls=Vector.empty[String]
        def attempt(): Ranked = select(c,ReadDeadline.StoreDefault.start())(cap => {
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
        },selected => { calls :+= "finish"; result(selected.size.toLong) })
        if(finalRows==window) assertEquals(attempt().legRows,Some(3L)) else insufficient(attempt())
        assertEquals(calls,Vector("count","first","wider")++Option.when(finalRows==window)("finish"))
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
      insufficient(select(c,ReadDeadline.StoreDefault.start())(_ => large,never,() => {
        passes+=1
        if(passes==1) picks(2)
        else {
          assertEquals(readSettings(c).last,"100ms")
          exec(c,"INSERT INTO rank_completion_timeout VALUES (2)")
          // The CPU loop cannot return normally; PostgreSQL interrupts it without a sleep or disk spill.
          exec(c,"DO $$ BEGIN LOOP PERFORM 1; END LOOP; END $$")
          fail("query must time out")
        }
      },_ => never()))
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
      val error=intercept[RetrievalError](select(c,time)(_ => large,never,() => {
        passes+=1
        if(passes==1) { now=23.millis.toNanos; picks(2) }
        else {
          assertEquals(readSettings(c).last,"75ms")
          now=within.toNanos
          exec(c,"DO $$ BEGIN RAISE SQLSTATE '57014'; END $$")
          picks(2)
        }
      },_ => never()))
      assertEquals(passes,2)
      assertEquals(error.reason,Some(UnavailableReason.DeadlineExceeded))
      assertEquals(readSettings(c),caller)
    }
  }
}

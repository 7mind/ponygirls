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

  private val archive=ManifestCompletionBudget(selectiveExactSlots=125000,exactRescueSlots=500000)
  private def budgeted(c: Connection,time: ReadDeadline.Running)(count: Long => Long,exact: () => Ranked,
    scan: () => Vector[Pick],finish: Vector[Pick] => Ranked): Ranked =
    budgetedObserved(c,time)(count,exact,_ => scan(),finish)

  private def budgetedObserved(c: Connection,time: ReadDeadline.Running)(count: Long => Long,exact: () => Ranked,
    scan: Option[RankingRead.Observe] => Vector[Pick],finish: Vector[Pick] => Ranked): Ranked =
    RankCompletion.rank(c,window,time,Some(archive))(count,exact,() => (),scan,finish)

  test("D6 counts once across the inclusive selective and rescue boundaries") {
    fixture { c =>
      for(n <- List(0L,20000L,20001L,125000L,125001L,500000L,500001L)) {
        var calls=Vector.empty[String]
        def read(): Ranked = budgeted(c,ReadDeadline.StoreDefault.start())(cap => {
          calls :+= "count"
          assertEquals(cap,500001L)
          n
        },() => {
          calls :+= "exact"
          assertEquals(readSettings(c),caller)
          result(n.min(window.toLong))
        },() => { calls :+= "ann"; picks(1) },_ => never())
        if(n==500001L) insufficient(read()) else assertEquals(read().legRows,Some(n.min(window.toLong)))
        assertEquals(calls,if(n<=125000L) Vector("count","exact") else
          Vector("count","ann","ann")++Option.when(n==125001L || n==500000L)("exact"),s"declared slots: $n")
        assertEquals(readSettings(c),caller)
      }
      val max=RankCompletion.rank(c,Int.MaxValue,ReadDeadline.StoreDefault.start(),Some(archive))(cap => {
        assertEquals(cap,Int.MaxValue.toLong+1L)
        499999L
      },() => result(499999L),() => (),_ => picks(1),_ => never())
      assertEquals(max.legRows,Some(499999L))
    }
  }

  test("D6 above the rescue ceiling accepts a complete first or wider cut, never rescues a failed finish") {
    fixture { c =>
      for(n <- List(125001L,500001L); firstSize <- List(window,window-1); finishSize <- List(window,window-1)) {
        var scans=0
        var finishes=0
        def read(): Ranked = budgeted(c,ReadDeadline.StoreDefault.start())(_ => n,never,() => {
          scans+=1
          picks(if(scans==1) firstSize else window)
        },selected => {
          finishes+=1
          assertEquals(selected,picks(window))
          result(finishSize.toLong)
        })
        if(finishSize==window) assertEquals(read().legRows,Some(window.toLong)) else insufficient(read())
        assertEquals(scans,if(firstSize==window) 1 else 2)
        assertEquals(finishes,1)
      }
    }
  }

  test("D6 never treats a first-pass or unrelated wider SQL error as a shortage") {
    fixture { c =>
      for(failOn <- List(1,2)) {
        var scans=0
        val error=intercept[java.sql.SQLException](budgeted(c,ReadDeadline.StoreDefault.start())(_ => 125001L,never,() => {
          scans+=1
          if(scans==failOn) exec(c,"SELECT 1/0")
          picks(1)
        },_ => never()))
        assertEquals(error.getSQLState,"22012")
        assertEquals(scans,failOn)
        assertEquals(readSettings(c),caller)
      }
    }
  }

  test("D6 real cursor timeout rewinds only the wider pass before exact runs in the same snapshot") {
    val source="rank_rescue_snapshot_"+java.util.UUID.randomUUID().toString.replace("-","")
    PostgresBackend.tx { c =>
      exec(c,s"CREATE TABLE $source (n int)")
      exec(c,s"INSERT INTO $source VALUES (7)")
    }
    try fixture { c =>
      exec(c,"CREATE TEMP TABLE rescue_writes (n int)")
      exec(c,"INSERT INTO rescue_writes VALUES (1)")
      exec(c,"SET LOCAL statement_timeout='100ms'")
      val snapshot=one(c,"SELECT pg_current_snapshot()::text")(_.getString(1)).get
      var scans=0
      val time=ReadDeadline.StoreDefault.start()
      val out=budgetedObserved(c,time)(_ => 500000L,() => {
        assertEquals(readSettings(c),caller.updated(4,"100ms"))
        assertEquals(one(c,"SELECT pg_current_snapshot()::text")(_.getString(1)),Some(snapshot))
        assertEquals(rows(c,s"SELECT n FROM $source ORDER BY n")(_.getInt(1)),List(7))
        assertEquals(rows(c,"SELECT n FROM rescue_writes ORDER BY n")(_.getInt(1)),List(1))
        assertEquals(exec(c,"INSERT INTO rescue_writes VALUES (3)"),1)
        result(window.toLong)
      },observer => {
        scans+=1
        if(scans==2) {
          assertEquals(readSettings(c).last,"100ms")
          exec(c,"INSERT INTO rescue_writes VALUES (2)")
          RankingRead.stream(c,RetrievalPlan("SELECT pg_sleep(30)",Nil),"",time,observer)(_ => fail("cursor must time out"))
        } else PostgresBackend.tx(other => exec(other,s"INSERT INTO $source VALUES (8)"))
        picks(1)
      },_ => never())
      assertEquals(out.legRows,Some(window.toLong))
      assertEquals(scans,2)
      assertEquals(rows(c,"SELECT n FROM rescue_writes ORDER BY n")(_.getInt(1)),List(1,3))
      assertEquals(PostgresBackend.tx(other => rows(other,s"SELECT n FROM $source ORDER BY n")(_.getInt(1))),List(7,8))
    } finally PostgresBackend.tx(c => exec(c,s"DROP TABLE $source"))
  }

  test("D6 an operator cancelling an active wider FETCH does not start exact") {
    fixture { c =>
      exec(c,"CREATE TEMP TABLE rescue_cancel (n int)")
      exec(c,"INSERT INTO rescue_cancel VALUES (1)")
      val armed=4.seconds
      exec(c,s"SET LOCAL statement_timeout=${armed.toMillis}")
      val pid=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val inspector=java.sql.DriverManager.getConnection(PostgresBackend.url,"postgres","")
      scala.util.Using.resource(inspector) { other =>
        val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
        var scans=0
        var exacts=0
        var cancellation: java.util.concurrent.Future[Boolean]=null
        val time=ReadDeadline.StoreDefault.start()
        val traced=RankCompletionTrace.connection(c) { sql =>
          if(sql.startsWith("DECLARE ") && sql.contains("exact_probe")) exacts+=1
        }
        try {
          val refused=intercept[java.sql.SQLException](budgetedObserved(c,time)(_ => 125001L,() => {
            RankingRead.stream(traced,RetrievalPlan("SELECT 1 /* exact_probe */",Nil),"",time)(_ => ())
            result(window.toLong)
          },observer => {
            scans+=1
            if(scans==2) {
              exec(c,"INSERT INTO rescue_cancel VALUES (2)")
              cancellation=worker.submit(new java.util.concurrent.Callable[Boolean] {
                def call(): Boolean = {
                  val until=System.nanoTime()+(armed/2).toNanos
                  def fetching(): Boolean = one(other,"""SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE pid=?
                    AND wait_event='PgSleep' AND query LIKE 'FETCH FORWARD 1 FROM pony_rank_%')""",pid)(_.getBoolean(1)).get
                  var active=fetching()
                  while(!active && System.nanoTime()<until) {
                    java.util.concurrent.locks.LockSupport.parkNanos(2.millis.toNanos)
                    active=fetching()
                  }
                  active && one(other,"SELECT pg_cancel_backend(?)",pid)(_.getBoolean(1)).contains(true)
                }
              })
              RankingRead.stream(traced,RetrievalPlan("SELECT pg_sleep(30)",Nil),"",time,observer)(_ => fail("cancelled cursor returned a row"))
            }
            picks(1)
          },_ => never()))
          assert(cancellation.get(armed.toMillis,java.util.concurrent.TimeUnit.MILLISECONDS))
          assertEquals(refused.getSQLState,"57014")
          assertEquals(scans,2)
          assertEquals(exacts,0)
          assertEquals(readSettings(c),caller.updated(4,"4s"))
          assertEquals(rows(c,"SELECT n FROM rescue_cancel")(_.getInt(1)),List(1))
          assertEquals(exec(c,"INSERT INTO rescue_cancel VALUES (3)"),1)
        } finally {
          worker.shutdownNow()
          assert(worker.awaitTermination(armed.toMillis,java.util.concurrent.TimeUnit.MILLISECONDS))
        }
      }
    }
  }

  test("D6 a timeout closing the wider cursor after its final FETCH does not start exact") {
    fixture { c =>
      exec(c,"SET LOCAL statement_timeout='100ms'")
      val time=ReadDeadline.StoreDefault.start()
      var phases=Vector.empty[String]
      var scans=0
      var exacts=0
      val traced=RankCompletionTrace.connection(c) { sql =>
        if(sql.startsWith("FETCH ")) phases :+= "fetch"
        if(sql.startsWith("CLOSE ")) {
          phases :+= "close"
          exec(c,"SELECT pg_sleep(30)")
        }
      }
      val refused=intercept[java.sql.SQLException](budgetedObserved(c,time)(_ => 125001L,() => {
        exacts+=1
        result(window.toLong)
      },observer => {
        scans+=1
        if(scans==2) RankingRead.stream(traced,RetrievalPlan("SELECT 1",Nil),"",time,observer)(_ => ())
        picks(1)
      },_ => never()))
      assertEquals(refused.getSQLState,"57014")
      assertEquals(phases,Vector("fetch","fetch","close"))
      assertEquals(scans,2)
      assertEquals(exacts,0)
      assertEquals(readSettings(c),caller.updated(4,"100ms"))
    }
  }

  test("D6 a failed rewind or settings restoration abandons the caller, never entering exact") {
    for(undo <- List("rewind","restore")) fixture { c =>
      exec(c,"CREATE TEMP TABLE rescue_unwound (n int)")
      exec(c,"INSERT INTO rescue_unwound VALUES (1)")
      var scans=0
      var injected=false
      val state="XX000"
      def failOnce(): Nothing = {
        injected=true
        throw new java.sql.SQLException("injected transaction cleanup failure",state)
      }
      val traced=RankCompletionTrace.connection(c) { sql =>
        if(undo=="restore" && scans==2 && !injected && sql=="SELECT set_config(?,?,true)") failOnce()
      }
      val wrapped=java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,method,args) => {
        val parameters=Option(args).getOrElse(Array.empty[Object])
        if(undo=="rewind" && scans==2 && !injected && method.getName=="rollback" && parameters.nonEmpty) failOnce()
        try method.invoke(traced,parameters*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
      val error=intercept[java.sql.SQLException](budgeted(wrapped,ReadDeadline.StoreDefault.start())(_ => 125001L,never,() => {
        scans+=1
        if(undo=="rewind" && scans==2) exec(c,"DO $$ BEGIN RAISE SQLSTATE '57014'; END $$")
        picks(1)
      },_ => never()))
      assertEquals(scans,2)
      assert(injected)
      if(undo=="restore") assertEquals(error.getSQLState,state)
      else {
        assertEquals(error.getSQLState,"57014")
        assert(error.getSuppressed.exists { case e: java.sql.SQLException => e.getSQLState==state; case _ => false })
      }
      assertEquals(one(c,"SELECT to_regclass('rescue_unwound') IS NULL")(_.getBoolean(1)),Some(true))
    }
  }

  test("D6 exact rescue spends only the remaining deadline and expires before or during selection") {
    fixture { c =>
      for(expireAt <- List("never","entry","fetch")) {
        val within=16.seconds
        var now=0L
        var passes=0
        var releases=0
        var emitted=0
        val observed=java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,method,args) => {
          val parameters=Option(args).getOrElse(Array.empty[Object])
          val answer=try method.invoke(c,parameters*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
          if(method.getName=="releaseSavepoint") {
            releases+=1
            // The first two successful releases are the wider and then the first-pass settings scope.
            if(releases==2 && expireAt=="entry") now=within.toNanos
          }
          answer
        }).asInstanceOf[Connection]
        val cursor=RankCompletionTrace.connection(c) { sql =>
          if(sql.startsWith("DECLARE ")) assertEquals(readSettings(c).last,"4s")
          if(sql.startsWith("FETCH ") && emitted==1 && expireAt=="fetch") now=within.toNanos
        }
        val time=new ReadDeadline.Running(0L,Some(within.toNanos),() => now)
        def read(): Ranked = budgeted(observed,time)(_ => 125001L,() => {
          assertEquals(readSettings(c),caller)
          RankingRead.stream(cursor,RetrievalPlan("SELECT i FROM generate_series(1,3) i",Nil),"",time)(_ => emitted+=1)
          result(emitted.toLong)
        },() => {
          passes+=1
          if(passes==1) now=8.seconds.toNanos else {
            assertEquals(readSettings(c).last,"5s")
            now=12.seconds.toNanos
          }
          picks(1)
        },_ => never())
        if(expireAt=="never") assertEquals(read().legRows,Some(window.toLong))
        else assertEquals(intercept[RetrievalError](read()).reason,Some(UnavailableReason.DeadlineExceeded))
        assertEquals(emitted,Map("never" -> window,"entry" -> 0,"fetch" -> 1)(expireAt))
        assertEquals(passes,2)
        assertEquals(readSettings(c),caller)
      }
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

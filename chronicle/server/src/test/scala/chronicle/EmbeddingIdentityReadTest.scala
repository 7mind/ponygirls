package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.Connection
import java.util.concurrent.atomic.AtomicReference
import org.postgresql.core.{BaseConnection,TransactionState}
import ponygirls.retrieval.ManifestEvent
import ponygirls.runtime.{DatabaseWait,JdbcFailure,ServerTimeout}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.util.Using

/** The read of the stage `identity` (owner decision Q483): a start reads the adoption saved last on the connection on
  * which its wait for the database was answered, so the stages before its pool log in to the database once. What
  * that read is and what bounds it; what a read that fails and a wait that fails are reported as and what they leave;
  * that a reported block's embedding service is asked with no session of the start; and a start that is cancelled in
  * these stages. The sessions of a whole start are PoolWiringTest's.
  *
  * Chronicle's own stages (`Main.run`, `Main.served`) on the suite's database, which a start reaches through a relay
  * that counts its connections ([[SessionRelay]]): nothing is injected into the server. */
final class EmbeddingIdentityReadTest extends munit.FunSuite {
  import IdentityCases.*
  override val munitTimeout: Duration = 3.minutes
  private val ledgerLocked = "LOCK TABLE ch_embedding_manifests IN ACCESS EXCLUSIVE MODE"
  private def failed(stage: String,state: String,message: String): String = s"""chronicle failure stage=$stage code=jdbc-$state error=JdbcFailure message="$message""""
  /** `work` on a thread of its own. */
  private def beside[A](work: => A): java.util.concurrent.Future[A] = { val task=new java.util.concurrent.FutureTask[A](() => work); Thread.ofPlatform().daemon().start(task); task }
  /** The backends of the sessions that are open through `relay` and wait for a lock, as the database reports them
    * now. Each call is a transaction of its own on a connection of the suite's, never the transaction that holds the
    * lock: PostgreSQL shows a transaction the activity it found at its first look, so an observer inside one
    * transaction that looked before the reader's backend existed would never see it wait. */
  private def lockWaiters(store: PostgresStore,relay: SessionRelay): List[Int] =
    store.db.transaction(c => Sql.rows(c,s"SELECT pid FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND client_port IN (${(-1::relay.ports).mkString(",")})")(_.getInt(1)))
  /** Fails unless every connection through `relay` has ended. A start closes its connection before it returns, and
    * the relay learns of that at once; the bound is short, so that a connection which a start left open and which
    * its runtime's collector closes later is not taken for one the start closed. */
  private def noneOpen(relay: SessionRelay,clue: String): Unit = {
    val limit=5.seconds.fromNow
    while(relay.open>0 && limit.hasTimeLeft()) Thread.sleep(10)
    assertEquals(relay.open,0,clue)
  }
  /** `connection`, with the calls recorded that make a statement, decide a transaction or end the connection. */
  private def recorded(connection: Connection,calls: ListBuffer[String]): Connection = {
    val kept=Set("prepareStatement","createStatement","prepareCall","setAutoCommit","commit","rollback","close","abort")
    java.lang.reflect.Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
      val arguments=if(args==null) Array.empty[Object] else args
      if(kept(method.getName)) calls+=(method.getName+arguments.headOption.fold("")(" "+_))
      try method.invoke(connection,arguments*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
    }).asInstanceOf[Connection]
  }

  test("the read on the connection of the wait answers what a unit of the pool reads and refuses what it refuses, in one transaction that has ended and changed nothing, after the statement of the pool's reset has tightened the session's three timeouts to the file's and loosened none; a failure of the database leaves it as a storage failure") {
    scenario(identity) { (config,store,stub) =>
      val limits=config.databaseLimits.copy(statementTimeout=7.seconds,lockTimeout=3.seconds,idleTransactionTimeout=11.seconds)
      /** A connection as a start has it when its wait has been answered. */
      def waited(): Connection = DatabaseWait.connection(config.jdbcConfig,config.databaseStartWait,_ => ())
      def setting(c: Connection,name: String): String = Sql.one(c,"SELECT current_setting(?)",name)(_.getString(1)).get
      val timeouts=List("statement_timeout","lock_timeout","idle_in_transaction_session_timeout")
      try {
        // Something is saved: the fixture's start adopted the declared manifest of the configuration's space.
        val saved=store.db.transaction(EmbeddingLedger.saved)
        assertEquals(saved.map(_.manifest.id),Some(EmbeddingSpaceDescriptor.from(config.embedding).id))
        val rows=ledger(store.db)
        Using.resource(waited()) { connection =>
          assertEquals(timeouts.map(setting(connection,_)),List("0","0","0"),"the session of the suite's role has no timeout of its own")
          // A timeout the session has that is shorter than the file's stays.
          Sql.exec(connection,"SET lock_timeout='1500ms'")
          val calls=ListBuffer.empty[String]
          assertEquals(EmbeddingLedger.saved(recorded(connection,calls),limits),saved)
          // The reset's statement for the three timeouts, then one transaction of reads, committed; nothing else.
          val tightened="prepareStatement "+ServerTimeout.tightenSession(ServerTimeout.Statement,ServerTimeout.Lock,ServerTimeout.IdleInTransaction)
          val reads=calls.toList.drop(2).dropRight(1)
          assertEquals((calls.toList.take(2),calls.toList.takeRight(1)),(List(tightened,"setAutoCommit false"),List("commit")),calls.toString)
          assert(reads.nonEmpty && reads.forall(_.startsWith("prepareStatement SELECT ")),calls.toString)
          assertEquals((connection.isClosed,connection.getAutoCommit,connection.unwrap(classOf[BaseConnection]).getTransactionState),(false,false,TransactionState.IDLE),"the transaction has ended, and the connection is left to its caller")
          assertEquals(timeouts.map(setting(connection,_)),List("7s","1500ms","11s"))
        }
        assertEquals(ledger(store.db),rows,"the read changed nothing")
        // A row that the ledger did not write fails the read as it fails a unit of the pool.
        store.db.transaction(c => Sql.exec(c,"UPDATE ch_embedding_manifests SET source='other'"))
        val refused=intercept[IllegalStateException](store.db.transaction(EmbeddingLedger.saved)).getMessage
        assertEquals(Using.resource(waited())(connection => intercept[IllegalStateException](EmbeddingLedger.saved(connection,limits)).getMessage),refused)
        assert(refused.startsWith("retrieval invariant: "),refused)
        // No ledger table (the release before the ledger), and an empty ledger: none saved.
        withoutLedger(store.db)
        assertEquals(Using.resource(waited())(EmbeddingLedger.saved(_,limits)),None)
        store.db.initialize(); store.db.transaction(c => Sql.exec(c,"DELETE FROM ch_embedding_manifests"))
        assertEquals(Using.resource(waited())(EmbeddingLedger.saved(_,limits)),None)
        // A session that is gone before the read: the failure of the acquisition, as the pool's reset reported it.
        val gone=waited(); gone.close()
        assertEquals(intercept[StorageFailure](EmbeddingLedger.saved(gone,limits)),PostgresFailures.failure(JdbcFailure("connection-unavailable",Some("08003"))))
      } finally withoutLedger(store.db)
    }
  }

  test("a read that fails ends the start in the stage identity, as the failure of a unit of the PostgreSQL adapters, once, and leaves no session: with the ledger locked the read ends at the file's lock timeout, which is longer than the wait's bound and shorter than the file's socket timeout (jdbc-55P03, database-unavailable), and a read whose session the server ends is not made again (jdbc-57P01); one login, exit 1, and a reported block's service is not asked") {
    scenario(identity) { (config,store,stub) =>
      stub.serve(manifest(config))
      /** A start of `name` under `limited` through a relay while the suite holds the ledger: its exit, what it printed,
        * the connections it opened, and how often its embedding service was asked. `meanwhile` runs once the read
        * waits for the ledger. */
      def started(name: String,kind: String,limited: Config)(meanwhile: SessionRelay => Unit): (String,String,Int,String,List[String],Int,Int) = Using.resource(new SessionRelay(store)) { relay =>
        val relayed=limited.copy(jdbcUrl=relay.url); val asked=stub.manifestCalls.get
        val (exit,out,lines)=written(json(relayed,if(kind=="declared") declared(relayed) else reported(relayed,stub.manifestUrl))) { path =>
          store.db.transaction { c =>
            Sql.exec(c,ledgerLocked)
            // A look before the start exists: it must not keep a later one from finding the reader.
            assertEquals(lockWaiters(store,relay),Nil)
            val start=beside(command(name,path))
            awaited(s"$name, $kind: the read waits for the ledger: accepted=${relay.accepted} open=${relay.open}")(start.isDone || lockWaiters(store,relay).nonEmpty)
            meanwhile(relay)
            start.get(bound.toSeconds,java.util.concurrent.TimeUnit.SECONDS)
          }
        }
        noneOpen(relay,s"$name, $kind: connections the failed start left open")
        (name,kind,exit,out,lines,relay.accepted,stub.manifestCalls.get-asked)
      }
      val starts=List(("serve","declared"),("migrate","reported"))
      // The wait's bound is 5 s, so the socket timeout of the wait's login is 5 s; the file's are 7 s for a lock and
      // 12 s for the socket. The read waits for the ledger for those 7 s.
      val bounded=config.copy(databaseStartWaitMs=5000,databaseLimits=config.databaseLimits.copy(lockTimeout=7.seconds,socketTimeout=12.seconds))
      val timedOut=starts.map((name,kind) => started(name,kind,bounded)(_ => ()))
      // The server ends the session of the read while it waits: a state that the wait for the database waits out, and
      // the read is not the wait's. The fixture's own wait and timeouts, which are far (30 s and more).
      val ended=List("declared","reported").map(kind => started("migrate",kind,config) { relay =>
        val waiting=lockWaiters(store,relay)
        assertEquals(waiting.size,1,s"$kind: the one session of the start waits")
        assertEquals(store.db.transaction(c => Sql.one(c,"SELECT pg_terminate_backend(?)",waiting.head)(_.getBoolean(1))),Some(true))
      })
      assertEquals(timedOut++ended,
        starts.map((name,kind) => (name,kind,1,"",List(failed("identity","55P03","database-unavailable")),1,0))++
          List("declared","reported").map(kind => ("migrate",kind,1,"",List(failed("identity","57P01","database-unavailable")),1,0)))
    }
  }

  test("a reported block's embedding service is asked with no session of the start: when the manifest is asked, the one connection the start has opened is closed") {
    scenario(identity) { (config,store,stub) =>
      val served=manifest(config); stub.serve(served)
      Using.resource(new SessionRelay(store)) { relay =>
        val relayed=config.copy(jdbcUrl=relay.url)
        val seen=new AtomicReference[Option[(Int,Int)]](None)
        stub.beforeManifest = n => if(n==1) {
          // A start that closed its connection before it asked: the relay learns of the end at once. The bound ends the
          // wait for a start that holds its session while it asks.
          val limit=5.seconds.fromNow
          while(relay.open>0 && limit.hasTimeLeft()) Thread.sleep(10)
          seen.set(Some((relay.accepted,relay.open)))
        }
        val (exit,_,lines)=written(json(relayed,reported(relayed,stub.manifestUrl)))(path => command("migrate",path))
        noneOpen(relay,"connections the command left open")
        // When the manifest was asked: one connection opened, none open. The read had answered the adoption that the
        // fixture's start saved, so the manifest of the same id is kept. In all: the wait's connection and one of the
        // command's pool.
        assertEquals((exit,seen.get,lines.contains("chronicle "+ManifestEvent.Kept(served.id).line),relay.accepted),(0,Some((1,0)),true,2),lines.toString)
      }
    }
  }

  test("the bounding of the session before the read fails the start in the stage identity as the acquisition did whose resets failed, once: a statement that the server refuses (jdbc-42501, connection-unavailable), apart from a statement of the read; and a statement that stalls after the probe was answered is cut at the reset's cap, the start ends within it and its session is closed") {
    scenario(identity) { (config,store,stub) =>
      val role="identity_read_"+java.util.UUID.randomUUID().toString.replace("-",""); val shadow=role+"_shadow"
      val setConfig="pg_catalog.set_config(text,text,boolean)"
      /** `migrate` of a declared file as `role` through a relay: its exit, what it printed, its logins, its time. */
      def migrated(limited: Config): ((Int,String,List[String],Int),FiniteDuration) = Using.resource(new SessionRelay(store)) { relay =>
        val relayed=limited.copy(jdbcUrl=relay.url,databaseUser=role)
        val began=System.nanoTime()
        val (exit,out,lines)=written(json(relayed,declared(relayed)))(path => command("migrate",path))
        val took=(System.nanoTime()-began).nanos
        noneOpen(relay,"connections the failed start left open")
        ((exit,out,lines,relay.accepted),took)
      }
      // A role that answers the wait's probe and may not call the function of the reset's statement.
      store.db.transaction { c => Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${Fixtures.databasePassword}'"); Sql.exec(c,s"REVOKE EXECUTE ON FUNCTION $setConfig FROM PUBLIC") }
      try {
        val (refused,_)=migrated(config)
        // The role may call it again, and its search path puts a function of that name before the server's own, which
        // does not answer for 20 s: the probe is answered, the reset's statement stalls. The server ends the stalled
        // backend once its client has gone.
        store.db.transaction { c =>
          Sql.exec(c,s"GRANT EXECUTE ON FUNCTION $setConfig TO PUBLIC")
          Sql.exec(c,s"CREATE SCHEMA $shadow"); Sql.exec(c,s"GRANT USAGE ON SCHEMA $shadow TO $role")
          Sql.exec(c,s"CREATE FUNCTION $shadow.set_config(text,text,boolean) RETURNS text LANGUAGE plpgsql AS 'BEGIN PERFORM pg_sleep(20); RETURN $$2; END'")
          Sql.exec(c,s"ALTER ROLE $role SET search_path=$shadow,pg_catalog,public"); Sql.exec(c,s"ALTER ROLE $role SET client_connection_check_interval='100ms'")
        }
        // The reset's cap is a quarter of the connect timeout of 5 s; the file's socket timeout is 12 s.
        val cap=1250.millis
        val (stalled,took)=migrated(config.copy(databaseLimits=config.databaseLimits.copy(socketTimeout=12.seconds)))
        assertEquals((refused,stalled),((1,"",List(failed("identity","42501","connection-unavailable")),1),(1,"",List(failed("identity","08006","connection-unavailable")),1)))
        assert(took>=cap && took<cap+6.seconds,s"the start took ${took.toMillis} ms")
      } finally store.db.transaction { c =>
        Sql.exec(c,s"GRANT EXECUTE ON FUNCTION $setConfig TO PUBLIC"); Sql.exec(c,s"DROP SCHEMA IF EXISTS $shadow CASCADE"); Sql.exec(c,s"DROP OWNED BY $role"); Sql.exec(c,s"DROP ROLE $role")
      }
    }
  }

  test("a wait that fails ends the start in the stage database-wait whatever the block, and its service is not asked; a start that is cancelled while it waits ends at once, and one cancelled while its read waits ends with the read and leaves no session") {
    scenario(identity) { (config,store,stub) =>
      stub.serve(manifest(config))
      val unreachable="jdbc:postgresql://127.0.0.1:1/chronicle_unreachable"
      val away=config.copy(jdbcUrl=unreachable,databaseStartWaitMs=1000)
      val waitFailed=List("chronicle database-wait code=jdbc-08001",failed("database-wait","08001","database-wait-timeout"))
      val asked=stub.manifestCalls.get
      assertEquals(List("declared","reported").map(kind => (kind,written(json(away,if(kind=="declared") declared(away) else reported(away,stub.manifestUrl)))(path => command("migrate",path)))),
        List("declared","reported").map(kind => (kind,(1,"",waitFailed))))
      assertEquals(stub.manifestCalls.get,asked)
      // Cancelled while it waits for a database that does not come within 20 s: the wait is interrupted.
      val (err,original)=(new java.io.ByteArrayOutputStream(),System.err)
      val waiting=declaredFile(config.copy(jdbcUrl=unreachable,databaseStartWaitMs=20000))
      val (cancelled,took)=try {
        System.setErr(new java.io.PrintStream(err,true,UTF_8))
        (for {
          start <- Main.served(waiting,true,watch,PostgresTestGraph.module,PostgresTestGraph.activation).start
          _ <- IO.blocking(awaited(s"the start waits for its database: ${err.toString(UTF_8)}")(err.toString(UTF_8).contains(waitFailed.head))).onError(_ => start.cancel)
          began <- IO.monotonic
          _ <- start.cancel
          ended <- IO.monotonic
          outcome <- start.join
        } yield (outcome.isCanceled,ended-began)).unsafeRunSync()
      } finally System.setErr(original)
      assert(cancelled && took<5.seconds,s"cancelled=$cancelled after ${took.toMillis} ms")
      // Cancelled while its read waits for the ledger, which the suite holds: the read is not cut, it ends at the
      // file's lock timeout; then the start has ended, and its one connection is closed.
      Using.resource(new SessionRelay(store)) { relay =>
        val file=declaredFile(config.copy(jdbcUrl=relay.url,databaseLimits=config.databaseLimits.copy(lockTimeout=2.seconds)))
        val ended=store.db.transaction { c =>
          Sql.exec(c,ledgerLocked)
          assertEquals(lockWaiters(store,relay),Nil)
          (for {
            start <- Main.served(file,true,watch,PostgresTestGraph.module,PostgresTestGraph.activation).start
            _ <- IO.blocking(awaited(s"the read waits for the ledger: accepted=${relay.accepted} open=${relay.open}")(lockWaiters(store,relay).nonEmpty)).onError(_ => start.cancel)
            _ <- start.cancel
            outcome <- start.join
          } yield outcome.isCanceled).unsafeRunSync()
        }
        noneOpen(relay,"connections the cancelled start left open")
        assertEquals((ended,relay.accepted),(true,1))
      }
    }
  }
}

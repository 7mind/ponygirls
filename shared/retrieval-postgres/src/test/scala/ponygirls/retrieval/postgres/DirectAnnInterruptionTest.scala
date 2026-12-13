package ponygirls.retrieval.postgres

import java.io.{DataInputStream,DataOutputStream,IOException}
import java.net.{InetAddress,ServerSocket,Socket,URI}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager,SQLException}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,ExecutionException,FutureTask}
import scala.concurrent.duration.*
import scala.util.Using
import ponygirls.retrieval.RetrievalChecks

class DirectAnnInterruptionTest extends munit.FunSuite {
  import DirectAnnFixture.{Mixed,Store,withLexicalBacklog}
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  private val chunks="pony_retrieval_chunks"
  private val sources=SchemaSnapshot.SourcesTable
  private val ledger="pony_retrieval_migrations"
  private val graph=s"pony_retrieval_hnsw_d${Mixed.profile.space.dimensions}"
  private val waitBound=8.seconds

  private def pid(c: Connection): Int=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  private def result[A](task: FutureTask[A]): A=try task.get(waitBound.length,waitBound.unit) catch { case e: ExecutionException => throw e.getCause }
  private def start[A](body: => A): FutureTask[A] = {
    val task=new FutureTask[A](() => body); val thread=new Thread(task,"direct-ann-recovery"); thread.setDaemon(true); thread.start(); task
  }
  private def waitFor(predicate: => Boolean): Unit = {
    val until=waitBound.fromNow
    var seen=predicate
    while(!seen && until.hasTimeLeft()) seen=predicate
    assert(seen)
  }

  private def inventory(c: Connection) = rows(c,s"""SELECT i.indexrelid,pg_get_indexdef(i.indexrelid),i.indisvalid,i.indisready,i.indislive
    FROM pg_index i WHERE i.indrelid='$chunks'::regclass ORDER BY 1""")(r => (1 to 5).map(r.getString).toList)
  private def lexical(c: Connection) = one(c,s"""SELECT oid,pg_get_constraintdef(oid),convalidated,conenforced FROM pg_constraint
    WHERE conrelid='$chunks'::regclass AND contype='c'""")(r => (r.getLong(1),r.getString(2),r.getBoolean(3),r.getBoolean(4))).get
  private def snapshot(s: Store) = s.tx(c => (SchemaSnapshot.read(c,Set(Mixed.namespace)),inventory(c),lexical(c)))
  private def wires(c: Connection) = rows(c,s"""SELECT namespace,id,profile,vector_send(embedding) FROM $chunks ORDER BY namespace,id""")(
    r => (r.getString(1),r.getString(2),r.getString(3),r.getBytes(4).toVector))
  private def lexicalEnforced(s: Store): Unit = {
    val e=intercept[SQLException](s.tx(c => exec(c,s"UPDATE $chunks SET lex_build=NULL")))
    assertEquals(e.getSQLState,"23514")
  }

  private def proved(s: Store,prior: SchemaSnapshot,original: List[(String,String,String,Vector[Byte])]): Unit = s.tx { c =>
    exec(c,"SELECT pg_advisory_xact_lock(71393722)")
    val (version,sql)=DirectAnnMigration.step
    assertEquals(one(c,s"SELECT digest FROM $ledger WHERE version=?",version)(_.getString(1)),Some(RetrievalChecks.hash(sql)))
    assertEquals(wires(c),original)
    assertEquals(rows(c,s"""SELECT ch.namespace,ch.id,e.profile,vector_send(e.embedding) FROM $chunks ch
      JOIN $Entries e ON (e.namespace,e.id)=(ch.namespace,ch.$EntryId) ORDER BY ch.namespace,ch.id""")(
      r => (r.getString(1),r.getString(2),r.getString(3),r.getBytes(4).toVector)),original)
    val after=SchemaSnapshot.read(c,Set(Mixed.namespace)); assertEquals(after.rows(sources),prior.rows(sources))
    assert(inventory(c).forall(x => !x(1).contains(graph)))
    assertEquals(one(c,s"SELECT attnotnull FROM pg_attribute WHERE attrelid='$chunks'::regclass AND attname=?",EntryId)(_.getBoolean(1)),Some(true))
    assertEquals(one(c,s"""SELECT convalidated AND confdeltype='r' FROM pg_constraint
      WHERE conrelid='$chunks'::regclass AND confrelid='$Entries'::regclass AND contype='f'""")(_.getBoolean(1)),Some(true))
  }

  private def pauseStatement(s: Store,phase: String,gate: Long)(f: => Unit): Unit = {
    val hook=s"${s.schema}_pause"
    s.tx { c =>
      // Index authentication also fires DDL triggers while deparsing under a narrower search path.
      // Qualify these constants: PostgreSQL can resolve a regclass before testing the trigger tag.
      val (tag,completed)=phase match {
        case "NOT NULL" => "ALTER TABLE" -> s"""EXISTS(SELECT FROM pg_attribute WHERE attrelid='${s.schema}.$chunks'::regclass
          AND attname='$EntryId' AND attnotnull)"""
        case "foreign key" => "ALTER TABLE" -> s"""EXISTS(SELECT FROM pg_constraint WHERE conrelid='${s.schema}.$chunks'::regclass
          AND confrelid='${s.schema}.$Entries'::regclass AND contype='f' AND convalidated)"""
        case "reverse index" => "CREATE INDEX" -> s"to_regclass('${s.schema}.pony_retrieval_direct_ann_refs') IS NOT NULL"
        case _ => throw new IllegalArgumentException(phase)
      }
      exec(c,s"""CREATE FUNCTION $hook() RETURNS event_trigger LANGUAGE plpgsql AS $$$$ BEGIN
        IF current_schema()='${s.schema}' AND TG_TAG='$tag' AND $completed THEN
          IF to_regclass('${s.schema}.$graph') IS NOT NULL THEN RAISE EXCEPTION 'predecessor graph still present'; END IF;
          PERFORM pg_advisory_xact_lock($gate);
        END IF;
      END $$$$""")
      exec(c,s"CREATE EVENT TRIGGER $hook ON ddl_command_end EXECUTE FUNCTION $hook()")
    }
    try f finally s.tx(c => exec(c,s"DROP EVENT TRIGGER $hook"))
  }

  private def pauseFill(s: Store,gate: Long)(f: => Unit): Unit = {
    s.tx { c =>
      exec(c,s"""CREATE FUNCTION pause_fill() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
        IF to_regclass('${s.schema}.$graph') IS NOT NULL OR EXISTS (SELECT FROM pg_constraint WHERE conrelid=TG_RELID AND contype='c') THEN
          RAISE EXCEPTION 'fill entered without retiring predecessor graph and opening the lexical backlog';
        END IF;
        PERFORM pg_advisory_xact_lock($gate); RETURN NEW;
      END $$$$""")
      exec(c,s"CREATE TRIGGER pause_fill BEFORE UPDATE ON $chunks FOR EACH ROW EXECUTE FUNCTION pause_fill()")
    }
    try f finally s.tx(c => exec(c,s"DROP TRIGGER pause_fill ON $chunks"))
  }

  for((phase,disrupt) <- List(
    "fill" -> "cancel",
    "NOT NULL" -> "cancel",
    "foreign key" -> "cancel",
    "reverse index" -> "terminate")) {
    val point=if(phase=="fill") "during fill" else s"after $phase work, before commit"
    test(s"$disrupt conversion $point rolls back graph retirement, lexical CHECK and physical rows") {
      withLexicalBacklog { s =>
        val prior=snapshot(s); val original=s.tx(wires)
        lexicalEnforced(s)
        val gate=UUID.randomUUID().getLeastSignificantBits
        def attempt(): Unit = s.tx { holder =>
          exec(holder,"SELECT pg_advisory_xact_lock(?)",gate)
          val peer=new CompletableFuture[Int]()
          val task=start {
            Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
              c.setAutoCommit(false); s.prepare(c); peer.complete(pid(c)); DirectAnnMigration(c); c.commit()
            }
          }
          val worker=peer.get(waitBound.length,waitBound.unit)
          val blocker=pid(holder)
          waitFor {
            if(task.isDone) { result(task); fail(s"backend finished without blocking in $phase") }
            one(holder,"SELECT ?=ANY(pg_blocking_pids(?))",blocker,worker)(_.getBoolean(1)).get
          }
          val expect=if(disrupt=="terminate") {
            assert(one(holder,"SELECT pg_terminate_backend(?,?)",worker,waitBound.toMillis)(_.getBoolean(1)).contains(true)); "57P01"
          } else {
            assert(one(holder,"SELECT pg_cancel_backend(?)",worker)(_.getBoolean(1)).contains(true)); "57014"
          }
          val e=intercept[SQLException](result(task)); assertEquals(e.getSQLState,expect)
          waitFor {
            exec(holder,"SELECT pg_stat_clear_snapshot()")
            one(holder,"SELECT NOT EXISTS(SELECT FROM pg_stat_activity WHERE pid=?)",worker)(_.getBoolean(1)).get
          }
        }
        if(phase=="fill") pauseFill(s,gate)(attempt()) else pauseStatement(s,phase,gate)(attempt())
        assertEquals(snapshot(s),prior); assertEquals(s.tx(wires),original); lexicalEnforced(s)
        s.upgrade(); proved(s,prior._1,original); lexicalEnforced(s)
        val done=snapshot(s); s.upgrade(); assertEquals(snapshot(s),done)
      }
    }
  }

  test("a lost COMMIT acknowledgement is recovered from the digest and linked bytes, not a ledger rewind") {
    withLexicalBacklog { s =>
      val prior=snapshot(s); val original=s.tx(wires)
      val destination=URI.create(PostgresBackend.url.stripPrefix("jdbc:"))
      val loopback=InetAddress.getByName("127.0.0.1")
      require(destination.getHost==loopback.getHostAddress)
      Using.resource(new ServerSocket(0,1,loopback)) { listener =>
        listener.setSoTimeout(waitBound.toMillis.toInt)
        val observed=start {
          Using.resource(listener.accept()) { client => Using.resource(new Socket(loopback,destination.getPort)) { server =>
            server.setSoTimeout(waitBound.toMillis.toInt)
            val outbound=start {
              try { client.getInputStream.transferTo(server.getOutputStream); () }
              catch { case _: IOException if client.isClosed || server.isClosed => () }
            }
            try {
              val from=new DataInputStream(server.getInputStream)
              val to=new DataOutputStream(client.getOutputStream)
              var committed=false
              while(!committed) {
                val tag=from.readUnsignedByte(); val length=from.readInt()
                require(length>=4 && length<=1024*1024)
                val payload=new Array[Byte](length-4); from.readFully(payload)
                committed=tag=='C'.toInt && new String(payload,UTF_8)=="COMMIT\u0000"
                if(!committed) { to.writeByte(tag); to.writeInt(length); to.write(payload); to.flush() }
              }
              // PostgreSQL completed COMMIT; the JDBC caller never sees that success response.
            } finally { client.close(); server.close(); result(outbound) }
          }}
        }
        val proxy=s"jdbc:postgresql://127.0.0.1:${listener.getLocalPort}${destination.getPath}?sslmode=disable&gssEncMode=disable&socketTimeout=${waitBound.toSeconds}"
        Using.resource(DriverManager.getConnection(proxy,"postgres","")) { c =>
          c.setAutoCommit(false); s.prepare(c); DirectAnnMigration(c)
          assertEquals(intercept[SQLException](c.commit()).getSQLState,"08006")
        }
        result(observed)
      }
      proved(s,prior._1,original); lexicalEnforced(s)
      val confirmed=snapshot(s); s.upgrade(); assertEquals(snapshot(s),confirmed)
    }
  }
}

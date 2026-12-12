package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{CompletableFuture,ExecutionException,FutureTask,TimeUnit}
import ponygirls.retrieval.{Vectors as _,*}
import ponygirls.retrieval.contract.ControlledFixtures.{profile,provenance,query,source,vector}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

final class ManifestAnnContract extends munit.FunSuite {
  import Jdbc.*
  import PostgresBackend.tx

  private val waitBound=10.seconds
  private val piece=InputChunk("one","alpha",provenance)
  private val sourceId="source"
  private val ledgerTable="pony_retrieval_migrations"
  private val annVersion=PostgresRetrieval.migrationVersions.last
  private val oldVersions=PostgresRetrieval.migrationVersions.init

  private final class Store(val schema: String) {
    val manifest=PostgresRetrieval.manifest("manifest",None,CandidatePolicy.candidatesPerLeg,None)
    val direct=new PostgresRetrieval("direct",Some(profile),CandidatePolicy.candidatesPerLeg,SemanticScan.Exact)
    val ns=key(manifest.namespace)
    def work[A](f: Connection => A): A = transaction(Connection.TRANSACTION_READ_COMMITTED)(f)
    def repeatable[A](f: Connection => A): A = transaction(Connection.TRANSACTION_REPEATABLE_READ)(f)
    private def transaction[A](isolation: Int)(f: Connection => A): A = tx { c =>
      c.setTransactionIsolation(isolation)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      f(c)
    }
    def ledger(c: Connection): List[(Int,String)] = rows(c,s"SELECT version,digest FROM $ledgerTable ORDER BY version")(
      r => r.getInt(1) -> r.getString(2))
    def snapshot(c: Connection): SchemaSnapshot = SchemaSnapshot.read(c,Set(manifest.namespace,direct.namespace))
    def migrate(): Unit = work(PostgresRetrieval.migrate)
  }

  private def inSchema(run: Store => Unit): Unit = {
    val schema="ann_migration_"+UUID.randomUUID().toString.replace("-","")
    tx { c =>
      exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
      exec(c,s"CREATE SCHEMA $schema")
    }
    try run(new Store(schema))
    finally tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  private def legacy(run: Store => Unit): Unit = inSchema { store =>
    store.work(c => ManifestMigrationFixture.createLedger(c,oldVersions))
    run(store)
  }

  private def appendLegacyVector(store: Store,c: Connection): Unit = {
    val part="legacy-origin"
    val digest=StageProgress.append(StageProgress.Empty,piece,Some(vector)).digest
    assertEquals(exec(c,"INSERT INTO pony_retrieval_mf_parts VALUES(?,?,1,?)",store.ns,part,digest),1)
    assertEquals(exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(namespace,part,slot,chunk_id,body,provenance,embedding,offered,${LexicalColumns.names.tail.mkString(",")})
      VALUES(?,?,0,?,?,?,?::vector,?,?,?,?,?,?,?,?,?)""",
      (List[Value](store.ns,part,key(piece.id),bytes(piece.text),ManifestEncoding.provenance(piece.provenance),
        VectorText(Vectors.sql(vector,profile.space.dimensions)),ManifestEncoding.offered(Some(vector)))++LexicalColumns.values(piece))*),1)
  }

  private def vectorRefusal(e: SQLException): Unit =
    assert(e.getMessage.contains("existing Manifest piece with a vector"),e.getMessage)

  private def assertApplied(store: Store,before: List[(Int,String)]): Unit = {
    val after=store.work(store.ledger)
    assertEquals(after.dropRight(1),before)
    assertEquals(after.last._1,annVersion)
  }

  test("a persisted Manifest vector refuses the migration without changing any row or the ledger") {
    legacy { store =>
      store.work(c => appendLegacyVector(store,c))
      val before=store.work(store.snapshot)
      vectorRefusal(intercept[SQLException](store.migrate()))
      assertEquals(store.work(store.snapshot),before)
    }
  }

  test("the migration waits out a physical writer and then refuses its newly committed vector") {
    legacy { store =>
      val (before,migration)=store.work { c =>
        appendLegacyVector(store,c)
        store.snapshot(c) -> startBlocked[Unit](c,store.work)(PostgresRetrieval.migrate)
      }
      vectorRefusal(intercept[SQLException](result(migration)))
      assertEquals(store.work(store.snapshot),before)
    }
  }

  test("a repeatable-read upgrade sees the vector committed after its snapshot and leaves the store unchanged") {
    legacy { store =>
      var committed=Option.empty[SchemaSnapshot]
      val error=intercept[SQLException] {
        store.repeatable { c =>
          val prior=store.snapshot(c)
          store.work(other => appendLegacyVector(store,other))
          committed=Some(store.work(store.snapshot))
          assertEquals(store.snapshot(c),prior)
          PostgresRetrieval.migrate(c)
        }
      }
      vectorRefusal(error)
      assertEquals(Some(store.work(store.snapshot)),committed)
    }
  }

  test("a words-only Manifest install retains its head and pieces through the migration") {
    legacy { store =>
      val v="words"
      val writer=ManifestAuthority("writer",None)
      val end=StageProgress.append(StageProgress.Empty,piece,None)
      inSchema { donor =>
        donor.migrate()
        val pin=donor.work(c => PostgresRetrieval.joint(c,List(donor.manifest)) { j =>
          val u=j.view(donor.manifest)
          val life=u.createIncarnation(sourceId,Incarnation.Initial)(true)
          val desc=ManifestDescription(Vector.empty,Set.empty,true,false,None)
          val d=u.beginDescription(DescriptionSpec(sourceId,life,DescriptionTarget.Install(v,None,Set.empty),v,desc,0))
          val t=u.beginStage(StageSpec(sourceId,life,v,None,writer,LexicalRule.id,ManifestMode.WordsOnly,1,d,
            Set.empty,None,None,end.digest,None))(Some(writer))
          u.stagePart(t,StagePart.Chunks(0,Vector(piece),Vector(None)))(Some(writer))
          assert(u.sealStage(t,end,0)(Some(writer)).sealedVersion)
          u.installStage(t)(Some(writer))
        })
        store.work(c => ManifestMigrationFixture.copyManifestInstall(c,donor.schema))
        def read(from: Store) = from.work { c =>
          val reads=from.manifest.reads(c)
          (reads.manifestHead(sourceId),reads.manifestPieces(sourceId,pin,0,1))
        }
        val before=read(store)
        assertEquals(before,read(donor))
        assertEquals(before._1.map(_.pin),Some(pin))
        assertEquals(before._2.map(p => (p.chunkId,p.hasVector)),Vector(piece.id -> false))
        val prior=store.work(store.ledger)
        store.migrate()
        assertApplied(store,prior)
        assertEquals(read(store),before)
      }
    }
  }

  test("a repeatable-read upgrade preserves a Direct publication's rows and semantic results") {
    legacy { store =>
      inSchema { donor =>
        donor.work { c =>
          donor.direct.initialize(c)
          donor.direct.put(c,source(sourceId,piece.text,Set("reader")))
          val claim=donor.direct.claim(c,RetrievalUnit.MaxLeaseSeconds,Instant.now()).get
          donor.direct.accept(c,claim,0,List(vector))
          donor.direct.publish(c,claim)
        }
        store.work(c => ManifestMigrationFixture.copyRows(c,donor.schema,List("lex_rules","profiles","sources",
          "head_chunks","audience","attributes","extra_attributes","jobs","accepted","generations","chunks")))
      }
      def data = store.work(store.snapshot).rows.filter((table,rows) => table!=ledgerTable && rows.nonEmpty)
      def read = store.work(c => store.direct.search(c,query(RetrievalMode.Semantic),Some(vector)))
      val before=data; val page=read; val prior=store.work(store.ledger)
      assertEquals(page.hits.map(_.id),List(sourceId))
      store.repeatable { c =>
        assertEquals(store.ledger(c),prior)
        PostgresRetrieval.migrate(c)
      }
      assertApplied(store,prior)
      assertEquals(data,before)
      assertEquals(read,page)
    }
  }

  private def pid(c: Connection): Int = one(c,"SELECT pg_backend_pid()")(r => r.getInt(1)).get
  private def bound(c: Connection): Unit = { exec(c,s"SET LOCAL statement_timeout='${waitBound.toMillis}ms'"); () }
  private def result[A](task: FutureTask[A]): A = try task.get(waitBound.length,waitBound.unit)
    catch { case e: ExecutionException => throw e.getCause }
  private def startBlocked[A](holder: Connection,transaction: (Connection => A) => A)(run: Connection => A): FutureTask[A] = {
    val ahead=pid(holder)
    val behind=new CompletableFuture[Int]()
    val waiter=new FutureTask[A](() => transaction { c =>
      bound(c)
      behind.complete(pid(c))
      run(c)
    })
    val thread=new Thread(waiter,"manifest-ann-waiter")
    thread.setDaemon(true)
    thread.start()
    try {
      val waiting=behind.get(waitBound.length,waitBound.unit)
      val deadline=waitBound.fromNow
      def blocked = one(holder,"SELECT ?=ANY(pg_blocking_pids(?))",ahead,waiting)(_.getBoolean(1)).get
      var seen=blocked
      while(!seen && !waiter.isDone && deadline.hasTimeLeft()) seen=blocked
      if(!seen && waiter.isDone) result(waiter)
      assert(seen,"the server did not observe the caller waiting for the holder")
      waiter
    } catch { case e: Throwable => waiter.cancel(true); throw e }
  }

  private def namespace(): String = key(UUID.randomUUID().toString)

  test("two shared writers coexist; a failed exclusive try locks nothing even while its transaction stays open") {
    val ns=namespace()
    tx { losing =>
      bound(losing)
      tx { first =>
        ManifestAnn.writerGate(first,ns)
        tx { second =>
          bound(second)
          ManifestAnn.writerGate(second,ns)
          assert(!ManifestAnn.trySweepGate(losing,ns))
        }
      }
      tx { next => bound(next); assert(ManifestAnn.trySweepGate(next,ns)) }
    }
  }

  test("a shared writer waits on the server for an exclusive sweep and acquires the gate when it ends") {
    val ns=namespace()
    val acquiring=tx { collector =>
      assert(ManifestAnn.trySweepGate(collector,ns))
      startBlocked[Unit](collector,tx) { writer =>
        ManifestAnn.writerGate(writer,ns)
        tx { rival => bound(rival); assert(!ManifestAnn.trySweepGate(rival,ns)) }
      }
    }
    result(acquiring)
    tx(next => assert(ManifestAnn.trySweepGate(next,ns)))
  }

  test("the shared writer's lock deadline is classified as a writer conflict") {
    val ns=namespace()
    val interval=250.millis
    tx { collector =>
      assert(ManifestAnn.trySweepGate(collector,ns))
      val failure=intercept[StorageFailure] {
        tx { writer =>
          exec(writer,s"SET LOCAL lock_timeout='${interval.toMillis}ms'")
          val started=System.nanoTime()
          try ManifestAnn.writerGate(writer,ns)
          catch {
            case e: StorageFailure =>
              assert((System.nanoTime()-started).nanos>=interval,"the lock timeout expired early")
              throw e
          }
        }
      }
      assertEquals(failure.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(failure.origin.collect { case sql: SQLException => sql.getSQLState },Some("55P03"))
    }
  }
}

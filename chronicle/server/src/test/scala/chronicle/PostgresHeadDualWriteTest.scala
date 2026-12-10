package chronicle

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager}
import java.util.{Properties,UUID}
import java.util.concurrent.CountDownLatch
import ponygirls.runtime.JdbcConnectionFactory
import scala.collection.mutable.ListBuffer
import scala.util.Using

final class PostgresHeadDualWriteTest extends HeadDualWriteContract {
  test("independent first ingests do not contend for a heads namespace binding") { fixture { (f,arm) =>
    f.units.read { (_,pieces,heads) =>
      assertEquals(pieces.manifestRecords(None,1),Nil)
      assertEquals(heads.manifestRecords(None,1),Nil)
    }
    val a=Fixtures.snapshot(); val b=Fixtures.snapshot()
    val beforeCommit=new CountDownLatch(1); val release=new CountDownLatch(1)
    arm(() => { beforeCommit.countDown(); await(release) })
    val (_,first)=UploadHooks.started("first-head-a")(f.archive.ingest(owner,a))
    val second=try scala.util.Try {
      await(beforeCommit)
      val (_,other)=UploadHooks.started("first-head-b")(f.archive.ingest(owner,b))
      UploadHooks.outcome(other)
    } finally release.countDown()
    val committedA=UploadHooks.outcome(first)
    val committedB=second.get
    assertNotEquals(committedA.sessionId,committedB.sessionId)
    assertEquals((committedA.revision,committedB.revision),(1,1))
    f.units.read { (_,_,heads) =>
      assertEquals(heads.manifestRecords(None,3).map(held => held.source -> held.head.pin.version).toSet,
        Set(committedA.sessionId.toString -> "1",committedB.sessionId.toString -> "1"))
    }
  }}

  protected def fixture(run: (Store,(() => Unit) => Unit) => Unit): Unit = {
    PostgresAdapter.required()
    val config=Fixtures.config().copy(indexingPolicy=indexing)
    val catalog=IndexProfileCatalog.current(config)
    Fixtures.ownSchema(config,catalog) { (schema,_) =>
      val hook=new AfterHeadWrite
      Using.resource(Database.withFactory(config,catalog,connections(schema,hook))) { db =>
        db.initialize()
        val postgres=new PostgresArchive(db,config)
        run(new Store {
          val archive=postgres
          val uploads=new PostgresUploads(db,config,UploadPolicy.production)
          val units: PostgresSearchUnits=db.searchUnits
          def revisionAndAttemptCounts: (Long,Long) = db.transaction { c =>
            Sql.one(c,"SELECT (SELECT count(*) FROM ch_revisions),(SELECT count(*) FROM ch_uploads)")(r => (r.getLong(1),r.getLong(2))).get
          }
          def expire(attempt: UUID): Unit = db.transaction { c =>
            assertEquals(Sql.exec(c,"UPDATE ch_uploads SET expires_at=clock_timestamp() WHERE id=?",attempt),1)
          }
          def read[A](work: Reader[A]): A = units.readJoined { (c,_,pieces,heads) =>
            work(id => postgres.info(c,owner,id,None).revision,pieces,heads)
          }
          def readerAtBoundary(thread: Thread,inSnapshot: CountDownLatch): Unit = await(inSnapshot)
        },hook.arm)
      }
    }
  }

  /** Pause or fail before sending COMMIT, after the production adapter has executed every write. */
  private def connections(schema: String,hook: AfterHeadWrite): JdbcConnectionFactory = new JdbcConnectionFactory {
    def open(url: String,properties: Properties): Connection = {
      val options=new Properties(); options.putAll(properties); options.setProperty("currentSchema",s"$schema,public")
      val c=DriverManager.getConnection(url,options)
      val sent=ListBuffer.empty[String]
      Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,raw) => {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        method.getName match {
          case "prepareStatement" => sent+=args(0).asInstanceOf[String]
          case "commit" =>
            if(sent.exists(_.startsWith("INSERT INTO pony_retrieval_mf_heads"))) {
              if(java.lang.Boolean.getBoolean("chronicle.measureHeadDualWrites")) {
                val index=sent.dropWhile(!_.contains("pony_retrieval_mf_lives"))
                val pairs=index.find(_.startsWith("INSERT INTO pony_retrieval_mf_pairs")).get.count(_=='(')-1
                val creation=index.exists(_.startsWith("INSERT INTO pony_retrieval_mf_lives"))
                println(s"Head dual write: $pairs pairs, new=$creation, ${index.size+1} prepared statements (including the owner preference guard)")
              }
              hook.run()
            }
            sent.clear()
          case "rollback" if args.isEmpty => sent.clear()
          case _ => ()
        }
        try method.invoke(c,args*) catch { case error: InvocationTargetException => throw error.getCause }
      }).asInstanceOf[Connection]
    }
  }
}

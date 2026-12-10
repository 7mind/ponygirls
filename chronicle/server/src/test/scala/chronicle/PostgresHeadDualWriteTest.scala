package chronicle

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager}
import java.util.{Properties,UUID}
import java.util.concurrent.CountDownLatch
import ponygirls.runtime.JdbcConnectionFactory
import scala.collection.mutable.ListBuffer
import scala.util.Using

final class PostgresHeadDualWriteTest extends HeadDualWriteContract {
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
          // The 8 MiB part includes 1,362 bytes of slot framing, raw siblings and postings for this shape.
          val fieldCeiling=Some(8*1024*1024-1362)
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

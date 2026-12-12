package chronicle

import chronicle.api.*
import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager,PreparedStatement}
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*
import ReadSources.Query

final class PostgresManifestArchiveOrdinalPlansTest extends munit.FunSuite {
  private val owner="a"
  private val width=ArchiveClauses.maximum*2
  private val pageSize=10
  private val east=List(1d,0d,0d)
  private def elapsed(start: Long): Double=(System.nanoTime()-start)/1000000d
  private def load=scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.trim)
  // Logical parameters: UTF-8 strings and binary scalar widths, without JDBC framing.
  private def bytes(query: Query): Long=query.args.iterator.map {
    case x: String => x.getBytes(UTF_8).length.toLong
    case _: UUID => 16L
    case _: Int => 4L
    case _: Long => 8L
    case _: Boolean => 1L
  }.sum
  private def explain(c: Connection,label: String,query: Query): Unit = {
    val plan=Sql.one(c,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+query.sql,query.args*)(_.getString(1)).get
    println(s"ordinal-plan $label params=${query.args.size} bindBytes=${bytes(query)} args=${query.args} $plan")
  }
  private final class Statements extends ponygirls.runtime.JdbcConnectionFactory {
    val calls=scala.collection.mutable.ArrayBuffer.empty[String]
    val authority=scala.collection.mutable.ArrayBuffer.empty[Query]
    private def invoke(target: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
      try m.invoke(target,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A](tpe: Class[A])(run: (Method,Array[AnyRef]) => AnyRef): A =
      tpe.cast(Proxy.newProxyInstance(getClass.getClassLoader,Array(tpe),new InvocationHandler {
        def invoke(proxy: AnyRef,m: Method,args: Array[AnyRef]): AnyRef=run(m,args)
      }))
    def clear(): Unit={ calls.clear(); authority.clear() }
    def open(url: String,properties: java.util.Properties): Connection = {
      val conn=DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) =>
        val result=invoke(conn,method,args)
        if(method.getName!="prepareStatement") result else {
          val sql=args(0).asInstanceOf[String]
          val binds=scala.collection.mutable.TreeMap.empty[Int,Sql.Param]
          val probe=sql.contains("AS posting_id")
          proxy(classOf[PreparedStatement]) { (m,params) =>
            val name=m.getName
            if(probe && Set("setString","setInt","setLong","setBoolean","setObject")(name)) {
              val value=params(1) match {
                case x: String => x
                case x: UUID => x
                case x: java.lang.Integer => x.intValue
                case x: java.lang.Long => x.longValue
                case x: java.lang.Boolean => x.booleanValue
                case _ => fail("unrecognized posting query parameter")
              }
              binds(params(0).asInstanceOf[Int])=value
            }
            if(Set("execute","executeQuery","executeUpdate")(name)) {
              calls+=sql
              if(probe) authority+=Query(sql,binds.values.toList)
            }
            invoke(result,m,params)
          }
        }
      }
    }
  }

  test("one and thirty-two locators per returned row pay for the same number of binding statements") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val rows=Vector.tabulate(pageSize+1) { n =>
        val request=PublicationFixtures.request(List.tabulate(width)(i=>PublicationFixtures.message(s"m$i",i,s"copper $i")))
        val id=store.archive.ingest(owner,request.copy(metadata=request.metadata.copy(title=s"session $n"))).sessionId
        val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
        val chunks=request.messages.map(m=>Chunk(UUID.randomUUID(),id,m.text,"summary",Nil,List(Span(m.id,0,m.text.getBytes(UTF_8).length)),0d))
        assert(store.archive.publish(claim,chunks.map(IndexedChunk(_,east))))
        val pin=store.db.searchUnits.read((_,pieces,_)=>pieces.manifestHead(id.toString).get.pin)
        chunks.zipWithIndex.map { (chunk,slot) =>
          val ref=RankedRef(id.toString,pin.version,Some(pin.id),slot,chunk.id.toString,false,0L,Some(0.2),0.25,1)
          Candidate(slot/2,ref) -> chunk
        }.toVector
      }
      val trace=new Statements
      val db=Database.withFactory(store.config,store.catalog,trace)
      try {
        val archive=new PostgresArchive(db,store.config)
        val expression=(1 to ArchiveClauses.maximum).map(i=>s"copper$i").mkString(" OR ")
        val page=ManifestArchiveRules.page(Surface.Cards,owner,ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,pageSize,true))
        var bodiesFetched=0
        val joined=new PostgresManifestArchiveRead(archive,store.config.indexingPolicy,
          SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact),Clock.systemUTC(),
          (_,_,_,_)=>fail("no rank required for supplied facts"),()=>System.nanoTime(),new PostgresManifestArchiveRead.Observer {
            override def fetched(id: UUID): Unit={ bodiesFetched+=1 }
          })
        val bindCounts=Vector(1,width).map { locators =>
          trace.clear(); bodiesFetched=0; var charged=0L
          val budget=ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit={ charged+=n } })
          val facts=Facts(Vector.empty,rows.flatMap(_.take(locators).map(_._1)))
          val started=System.nanoTime()
          var finish=0; var binds=0
          val result=joined.joined(owner,page,budget) { snap =>
            val selected=snap.fields.finishClauses(facts)
            finish=trace.calls.size; binds=trace.authority.size
            val bodies=selected.page.rows.flatMap(row=>selected.places(row.head.id).map { place =>
              snap.hydration.piece(place.ref) match { case PieceRead.Available(chunk) => chunk; case _ => fail("retired piece") }
            })
            assertEquals(selected.page.total,(pageSize+1).toLong)
            assertEquals(selected.page.rows.size,pageSize)
            assertEquals(bodies.size,pageSize*math.min(locators,ArchiveSearchPolicy.maximumMatches))
            val expected=rows.map(_.take(math.min(locators,ArchiveSearchPolicy.maximumMatches)).map(_._2)).map(cs=>cs.head.sessionId->cs.toList).toMap
            assertEquals(bodies.groupBy(_.sessionId),expected.filter((id,_)=>selected.places.contains(id)))
            selected.page
          }
          val bindBytes=trace.authority.iterator.map(bytes).sum
          println(s"ordinal-traffic locators=$locators load=$load statements=${trace.calls.size} finish=$finish bind=$binds " +
            s"rechecks=${trace.authority.size-binds} bodyDeliveries=$bodiesFetched bindBytes=$bindBytes sourceCharge=$charged " +
            s"pageBytes=${JsonUtf8Size(Wire.encode(ArchiveResult.codecJson,result))} ms=${elapsed(started)}")
          store.db.transaction(c=>explain(c,s"actual-page/$locators",trace.authority.head))
          binds
        }
        assertEquals(bindCounts.distinct.size,1)
      } finally db.close()
    }
  }
}

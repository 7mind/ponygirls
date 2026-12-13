package chronicle

import chronicle.api.Chunk
import java.io.{ByteArrayInputStream,InputStream,Reader,StringReader,StringWriter}
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{CallableStatement,Connection,DatabaseMetaData,ParameterMetaData,PreparedStatement,ResultSet,ResultSetMetaData,Statement}
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.postgresql.core.BaseConnection
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using

final class PostgresHeldServingTest extends HeldServingContract(PostgresPiecesPreparationFixture) {
  protected def overwriteTerminal(t: Plant,damage: HeldServingDamage): Unit =
    writeThroughPreparation(t,damage)
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config) = {
    val pg=archive.asInstanceOf[PostgresArchive]; val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
    (new PostgresManifestSearch(pg,settings,ManifestSearchAdapter.clock),ManifestArchiveRanks.postgres(pg,config.indexingPolicy,settings,ManifestSearchAdapter.clock))
  }
  override def seed(archive: SessionArchive,generation: java.util.UUID): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=CASE WHEN ordinal=0 THEN NULL ELSE 37 END WHERE generation=?",generation),2)
  }
  def tiedMessages=List("n1","n0")
  def aggregateFence(t: Plant,change: () => Unit)=(t.door,ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit=change() }))
  def observeBodies[A](t: Plant,chunk: UUID)(work: (ManifestArchiveInterfaces.Joined,() => Int,() => Int) => A): A = {
    // Mark the legacy bodies after installation, not the raw source, shared index or receipt.
    val sentinel=s" rr-body-${UUID.randomUUID()}"
    val pg=t.active.asInstanceOf[PostgresArchive]
    pg.db.transaction { c =>
      val generation=t.view.generationId.get
      val bodies=Sql.rows(c,"SELECT value FROM ch_chunks WHERE generation=?",generation)(r=>Wire.decode(Chunk.codecJson,Sql.json(r,"value")))
      assert(bodies.exists(_.id==chunk))
      for(body <- bodies) {
        assertEquals(body.spans.size,1)
        // Keep UUID locators intact and preserve the lexical witness's byte offsets.
        val marked=body.copy(text=body.text+sentinel,summary=body.summary+sentinel,tags=body.tags.map(_+sentinel),
          spans=body.spans.map(s=>s.copy(messageId=s.messageId+sentinel,end=s.end+sentinel.getBytes(UTF_8).length)))
        assertEquals(Sql.exec(c,"UPDATE ch_chunks SET value=?::jsonb WHERE id=? AND generation=?",
          Wire.encode(Chunk.codecJson,marked).noSpaces,body.id,generation),1)
      }
    }
    val probe=new BodyProbe(t.deployed.jdbcUrl,sentinel)
    Using.resource(Database.withFactory(t.deployed,pg.db.profiles,probe)) { db =>
      val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
      val joined=ManifestArchiveRanks.postgres(new PostgresArchive(db,t.deployed),t.deployed.indexingPolicy,settings,ManifestSearchAdapter.clock)
      work(joined,()=>probe.delivered.get(),()=>probe.binds.get())
    }
  }

  // Detects stored body text handed out by a JDBC getter of a statement on the fixture's
  // connection, with only transaction state passed through the runtime's BaseConnection unwrap.
  // It cannot see PostgreSQL digests, lengths or slices omitting the sentinel, or other connections.
  private final class BodyProbe(ownedUrl: String,sentinel: String) extends JdbcConnectionFactory {
    val delivered=new AtomicInteger()
    val binds=new AtomicInteger()

    def open(url: String,properties: java.util.Properties): Connection = {
      require(url==ownedUrl)
      wrap(classOf[Connection],JdbcConnectionFactory.driverManager.open(url,properties))
    }

    private def count(text: String): Unit = if(text!=null && text.contains(sentinel)) { delivered.incrementAndGet(); () }
    private def inspect(value: AnyRef): AnyRef = value match {
      case null => null
      // Replay the small fixture value to the caller if JDBC exposes it as a stream.
      case input: InputStream =>
        val bytes=Using.resource(input)(_.readAllBytes())
        count(new String(bytes,UTF_8)); new ByteArrayInputStream(bytes)
      case reader: Reader =>
        val copy=new StringWriter()
        Using.resource(reader)(_.transferTo(copy))
        val text=copy.toString
        count(text); new StringReader(text)
      case bytes: Array[Byte] => count(new String(bytes,UTF_8)); bytes
      case other => count(other.toString); other
    }

    private def watch(value: AnyRef): AnyRef = value match {
      case rows: ResultSet =>
        // Metadata is used only for the positive binding control, never to classify bodies.
        val metadata=rows.getMetaData
        val columns=(1 to metadata.getColumnCount).map(metadata.getColumnLabel).toSet
        if(columns.contains("posting_id") && columns.contains("tie_ordinal")) binds.incrementAndGet()
        wrap(classOf[ResultSet],rows)
      case statement: CallableStatement => wrap(classOf[CallableStatement],statement)
      case statement: PreparedStatement => wrap(classOf[PreparedStatement],statement)
      case statement: Statement => wrap(classOf[Statement],statement)
      case metadata: DatabaseMetaData => wrap(classOf[DatabaseMetaData],metadata)
      case metadata: ResultSetMetaData => wrap(classOf[ResultSetMetaData],metadata)
      case metadata: ParameterMetaData => wrap(classOf[ParameterMetaData],metadata)
      case connection: Connection => wrap(classOf[Connection],connection)
      case other => other
    }

    private def stateOnly(connection: Connection): BaseConnection = {
      val driver=connection.unwrap(classOf[BaseConnection])
      classOf[BaseConnection].cast(Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[BaseConnection]),(_,method,_) => {
        if(method.getName=="getTransactionState") driver.getTransactionState
        else throw new UnsupportedOperationException(s"body probe transaction-state wrapper refuses ${method.getName}")
      }))
    }

    private def wrap[A <: AnyRef](face: Class[A],actual: A): A =
      face.cast(Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](face),(_,method,args) => {
        def stateRequest=face==classOf[Connection] && args(0)==classOf[BaseConnection]
        method.getName match {
          case "isWrapperFor" => Boolean.box(stateRequest)
          case "unwrap" if stateRequest => stateOnly(actual.asInstanceOf[Connection])
          case "unwrap" => throw new UnsupportedOperationException(s"body probe refuses ${face.getSimpleName}.unwrap")
          case _ =>
            val result=try method.invoke(actual,Option(args).getOrElse(Array.empty[AnyRef])*)
              catch { case e: InvocationTargetException => throw e.getCause }
            val getter=face==classOf[ResultSet] && method.getName.startsWith("get") && method.getParameterCount>0
            watch(if(getter) inspect(result) else result)
        }
      }))
  }
  protected def postingReader(archive: SessionArchive,id: UUID): () => Option[HeldPostingWriter] =
    () => archive.asInstanceOf[PostgresArchive].db.transaction { c =>
      Sql.one(c,"SELECT generation,revision FROM ch_search_chunks WHERE id=?",id)(r =>
        HeldPostingWriter(r.getObject(1,classOf[UUID]),Some(r.getInt(2))))
    }
  def damage(archive: SessionArchive,id: java.util.UUID,damage: HeldPostingDamage): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    val sql=damage match {
      case HeldPostingDamage.Misattribute(_) => "UPDATE ch_search_chunks SET revision=revision+1 WHERE id=?"
      case HeldPostingDamage.Delete => "DELETE FROM ch_search_chunks WHERE id=?"
    }
    assertEquals(Sql.exec(c,sql,id),1)
  }
  test("the physical terminal row must name the same stage as its checkpoint") { restored { t =>
    val db=t.f.archive.asInstanceOf[PostgresArchive].db
    assertEquals(db.transaction(c=>Sql.exec(c,"UPDATE ch_held_restore_preparation SET stage_id=? WHERE session_id=? AND attempt=?",
      java.util.UUID.randomUUID().toString,t.p.row.cursor.session,t.p.row.cursor.attempt)),1)
    assertEquals(intercept[DomainError](hit(t.door)).code,"projection")
  }}
  def claimCarried(archive: SessionArchive,id: java.util.UUID,child: java.util.UUID): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET generation=?,revision=2 WHERE id=?",child,id),1)
  }
  def lane(archive: SessionArchive)=new PostgresHeldRestoreSwitch(archive.asInstanceOf[PostgresArchive].db)
}

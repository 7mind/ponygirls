package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.JobState
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.sql.{Connection,PreparedStatement,ResultSet}
import java.util.{Properties,UUID}
import scala.util.Using
import scala.concurrent.duration.*
import ponygirls.runtime.JdbcConnectionFactory
import ponygirls.retrieval.*

final class PostgresPiecesPreparationTest extends PiecesPreparationContract(PostgresPiecesPreparationFixture) {
  for((count,tags) <- List((104,8),(2643,104),(20000,104))) test(s"768 dimensions: sealed whole preparation of $count pieces and $tags generated tags") {
    PostgresPiecesPreparationFixture.large(count,tags)
  }
}

private object PostgresPiecesPreparationFixture extends PiecesPreparationContract.Backend {
  import PiecesPreparationContract.{Owner,ReaderFault,Step,WidePiece}
  import PiecesPreparationJournal.Journal

  def use(config: Config,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    PostgresAdapter.database(config,form) { store =>
      val probe=new Probe
      Using.resource(Database.withFactory(config,store.catalog,probe)) { db =>
        work(new Fixture(store,db,probe))
      }
    }

  def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      store.db.transaction(c => PostgresAdapter.registered(c,catalog,SpaceForm.Piece))
      val probe=new Probe
      try Using.resource(Database.withFactory(config,catalog,probe))(db => work(new Fixture(store,db,probe)))
      finally store.db.transaction(c => Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0 WHERE owner=?",config.profile,Owner))
    }

  def large(count: Int,tags: Int): Unit = {
    PostgresAdapter.required()
    val base=Fixtures.config()
    val dimensions=768
    val provisioned=base.databaseLimits.copy(statementTimeout=1.second,lockTimeout=250.millis)
    val config=base.copy(embedding=base.embedding.copy(dimensions=dimensions),maxMessages=base.maxMessages.max(count),databaseLimits=provisioned)
    val catalog=IndexProfileCatalog.current(config)
    Fixtures.ownSchema(config,catalog) { (schema,admin) =>
      admin.initialize()
      val probe=new Probe
      val factory=new JdbcConnectionFactory {
        def open(url: String,properties: Properties): Connection = {
          val scoped=new Properties()
          scoped.putAll(properties)
          scoped.setProperty("currentSchema",s"$schema,public")
          probe.open(url,scoped)
        }
      }
      Using.resource(Database.withFactory(config,catalog,factory)) { db =>
        val archive=new PostgresArchive(db,config)
        val snapshot=PiecesPreparationContract.request(count,None,0)
        val received=archive.ingest(Owner,snapshot)
        val claim=archive.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
        val vector=List.tabulate(dimensions)(i => (i%43+1)/43.0)
        val rows=PiecesPreparationContract.rows(claim,tags,vector)
        val workMem=admin.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
        val host=java.lang.management.ManagementFactory.getOperatingSystemMXBean
        val load=host.getSystemLoadAverage
        val start=System.nanoTime()
        munit.Assertions.assert(archive.publishProblems(claim,rows))
        val wall=(System.nanoTime()-start)/1000000L
        val generation=archive.session(Owner,received.sessionId).view.generationId.get
        val last=admin.transaction(c => new PostgresPiecesPreparation(c).history(PiecesPreparationJournal.Key(received.sessionId,generation)).last)
        munit.Assertions.assertEquals(last.state,PiecesPreparationJournal.State.Sealed)
        munit.Assertions.assertEquals(last.appended.next,count)
        munit.Assertions.assertEquals(last.checked,count)
        if(count==104) munit.Assertions.assertEquals(probe.units,1)
        println(s"PIECES PREPARATION: rows=$count tags=$tags work_mem=$workMem load=$load/${host.getSystemLoadAverage} units=${probe.units} " +
          s"statements=${probe.statements} prepMs=${probe.nanos/1000000L} publicationMs=$wall")
      }
    }
  }

  private final class Fixture(store: PostgresStore,db: Database,probe: Probe) extends PiecesPreparationContract.Fixture {
    val archive=new PostgresArchive(db,store.config)
    // The test observes physical COMMIT before the original callback releases its lane permit.
    def competing: SessionArchive = store.postgres
    def read[A](work: PublicationPieces => A): A = store.db.transaction(c => work(new PostgresPublicationPieces(c)))
    def joined[A](work: (Journal,RetrievalUnit) => A): A = store.db.searchUnits.writePublicationJoined { (c,_,pieces,_) =>
      work(new PostgresPiecesPreparation(c),pieces)
    }
    def interrupted(step: Step,nth: Int)(work: => Boolean): Boolean = {
      val selected=step match {
        case Step.Begin => "INSERT INTO pony_retrieval_mf_stages"
        case Step.Pairs => "INSERT INTO pony_retrieval_mf_pairs"
        case Step.Leaf => "INSERT INTO pony_retrieval_mf_parts"
        case Step.Seal => "UPDATE pony_retrieval_mf_stages SET checked="
        case Step.Record => "INSERT INTO ch_pieces_preparation"
      }
      var calls=0
      // These writes can be part of a larger statement (insert and advance, or verify and seal).
      probe.statement=sql => if(sql.contains(selected)) {
        calls+=1
        if(calls==nth) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      }
      try work finally probe.statement=_ => ()
    }
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { probe.committed=action; try work finally probe.committed=() => () }
    def byteCeiling: Boolean = true
    def readWithFault(damage: ReaderFault)(work: => Boolean): Boolean = {
      if(damage==ReaderFault.NonFinite) {
        val refusal=scala.util.Try(store.db.transaction(c => Sql.exec(c,"SELECT '[NaN,0,0]'::vector")))
        munit.Assertions.assert(refusal.isFailure,"pgvector must reject a non-finite physical component")
      }
      probe.fault=Some(damage)
      try work finally probe.fault=None
    }
    def job(id: UUID): JobState = store.job(id).state
    def verdict(id: UUID): Option[String] = store.job(id).error
    def overlapping[A](claim: Claim)(work: => A): A = {
      def set(state: String): Unit = store.db.transaction(c => { Sql.exec(c,"UPDATE ch_jobs SET state=? WHERE id=?",state,claim.jobId); () })
      set("Complete")
      try work finally set("Running")
    }
    def expire(claim: Claim): Unit = store.db.transaction(c => { Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",claim.jobId); () })
    def sweep(claim: Claim): Unit = {
      store.db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET state='Failed',lease_until=NULL WHERE id=?",claim.jobId))
      new PostgresMaintenance(store.db,logstage.IzLogger()).sweepStaged.unsafeRunSync()
    }
    def indexing(on: Boolean): Unit = store.chooseIndexing(Owner,on)
    def retarget(profile: String,epoch: Long): Unit = store.db.transaction(c => { Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=? WHERE owner=?",profile,epoch,Owner); () })
    def abandoned(key: PiecesPreparationJournal.Key): Boolean = store.db.transaction(c =>
      Sql.one(c,"SELECT generation=run_id FROM ch_staged_generations WHERE generation=?",key.candidate)(_.getBoolean(1)).contains(true))
    def staged(claim: Claim): UUID = store.staged(claim.jobId).get
  }

  /** A proxy of the owned database, not an adapter substitute. Faults happen after the named real statement,
    * or after JDBC has sent and observed COMMIT (lost response). The reader fault leaves physical rows intact. */
  private final class Probe extends JdbcConnectionFactory {
    var statement: String => Unit = _ => ()
    var committed: () => Unit = () => ()
    var fault=Option.empty[ReaderFault]
    var units=0
    var statements=0L
    var nanos=0L
    def open(url: String,properties: Properties): Connection = {
      val physical=JdbcConnectionFactory.driverManager.open(url,properties)
      var preparation=false
      var started=0L
      var sent=0
      wrap(classOf[Connection],physical) { (method,args) =>
        val result=call(physical,method,args)
        method.getName match {
          case "setAutoCommit" if args(0)==java.lang.Boolean.FALSE => started=System.nanoTime(); sent=0; result
          case "commit" =>
            val notify=preparation
            preparation=false
            if(notify) {
              units+=1; statements+=sent; nanos+=System.nanoTime()-started
              committed()
            }
            result
          case "rollback" if args.isEmpty => preparation=false; result
          case "prepareStatement" =>
            val sql=args(0).toString
            if(sql.startsWith("SELECT * FROM ch_pieces_preparation WHERE")) preparation=true
            val prepared=result.asInstanceOf[PreparedStatement]
            wrap(classOf[PreparedStatement],prepared) { (method,args) =>
              val value=call(prepared,method,args)
              if(method.getName.startsWith("execute")) { sent+=1; statement(sql) }
              val piecePage=sql.startsWith("WITH slots AS MATERIALIZED")
              val stageState=sql.startsWith("SELECT g.id,g.revision,g.profile,g.lineage,st.resume")
              val searched=sql.startsWith("SELECT count(*) FROM ch_chunks ch JOIN ch_search_chunks s ON s.id=ch.id")
              if(fault.nonEmpty && method.getName=="executeQuery" && (piecePage || stageState || searched)) {
                val rows=value.asInstanceOf[ResultSet]
                wrap(classOf[ResultSet],rows) { (method,args) =>
                  val value=call(rows,method,args)
                  val position=args.headOption
                  fault match {
                    case Some(ReaderFault.NonFinite) if piecePage && method.getName=="getBytes" && position.contains(Integer.valueOf(6)) =>
                      val bytes=value.asInstanceOf[Array[Byte]].clone()
                      java.nio.ByteBuffer.wrap(bytes).putInt(2*java.lang.Short.BYTES,java.lang.Float.floatToRawIntBits(Float.NaN))
                      bytes
                    case Some(ReaderFault.Oversized) if piecePage && method.getName=="getString" && position.contains("value") =>
                      Wire.parse(value.toString).mapObject(_.add("text",io.circe.Json.fromString(WidePiece))).noSpaces
                    case Some(ReaderFault.OverCount) if stageState && method.getName=="getLong" && position.contains(Integer.valueOf(6)) =>
                      java.lang.Long.valueOf(RetrievalUnit.MaxSourceChunks.toLong+1)
                    case Some(ReaderFault.OverCount) if searched && method.getName=="getLong" && position.contains(Integer.valueOf(1)) =>
                      java.lang.Long.valueOf(RetrievalUnit.MaxSourceChunks.toLong+1)
                    case Some(ReaderFault.OverCount) if piecePage => throw new AssertionError("pieces read despite the count refusal")
                    case _ => value
                  }
                }
              } else value
            }
          case _ => result
        }
      }
    }
    private def wrap[A <: AnyRef](kind: Class[A],target: A)(handle: (Method,Array[AnyRef]) => AnyRef): A =
      kind.cast(Proxy.newProxyInstance(kind.getClassLoader,Array[Class[?]](kind),(_,method,raw) => handle(method,Option(raw).getOrElse(Array.empty[AnyRef]))))
    private def call(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,args*) catch { case wrapped: InvocationTargetException => throw wrapped.getCause }
  }
}

package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock,Instant,ZoneOffset}
import java.util.UUID
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** The form in which a store's configured embedding space is registered
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R26). */
enum SpaceForm { case Piece,Text }
object SpaceForm {
  /** The form in which a start registers the embedding space of `config` where the space has no row. */
  def registered(config: Config): SpaceForm = IndexProfiles.registers(EmbeddingSpaceDescriptor.from(config.embedding)) match {
    case StoredVector.Piece => Piece
    case _: StoredVector.Text => Text
  }
}
/** PostgreSQL through the production adapters, on the database the runner owns (CHRONICLE_TEST_JDBC). The SQL a case needs
  * beside the ports to arrange or observe state is in this file, not in the suites. */
object PostgresAdapter extends StoreAdapter {
  /** The down scripts are public-schema programs. Give them a database newly created on the owned runner's cluster. */
  private[chronicle] def placementDownDatabase(run: (Config,Database) => Unit): Unit = {
    required()
    val config=Fixtures.config()
    val name="file_down_"+UUID.randomUUID().toString.replace("-","")
    val url=config.jdbcUrl.take(config.jdbcUrl.lastIndexOf('/')+1)+name
    def admin[A](at: String)(work: java.sql.Connection => A): A =
      scala.util.Using.resource(java.sql.DriverManager.getConnection(at,config.databaseUser,Fixtures.databasePassword))(work)
    admin(config.jdbcUrl)(c => Sql.exec(c,s"CREATE DATABASE $name"))
    try {
      admin(url) { c => Sql.exec(c,"CREATE EXTENSION vector"); Sql.exec(c,"CREATE EXTENSION pg_trgm") }
      // No automatic ANALYZE or VACUUM of a table of this database (it would hold SHARE UPDATE EXCLUSIVE against a freeze's
      // 250 ms): each ordinary table gets autovacuum_enabled=false as its CREATE TABLE ends. The function lives in a schema of its own.
      admin(url) { c =>
        Sql.exec(c,s"CREATE SCHEMA quiet_$name")
        Sql.exec(c,s"CREATE FUNCTION quiet_$name.no_autovacuum() RETURNS event_trigger LANGUAGE plpgsql SET search_path = pg_catalog AS "+"""$$ DECLARE created oid; BEGIN
          FOR created IN SELECT d.objid FROM pg_event_trigger_ddl_commands() d JOIN pg_class r ON r.oid = d.objid WHERE d.classid = 'pg_class'::regclass AND NOT d.in_extension AND r.relkind = 'r' AND r.relpersistence <> 't'
          LOOP EXECUTE format('ALTER TABLE %s SET (autovacuum_enabled = false, toast.autovacuum_enabled = false)', created::regclass); END LOOP; END $$""")
        Sql.exec(c,s"CREATE EVENT TRIGGER no_autovacuum ON ddl_command_end WHEN TAG IN ('CREATE TABLE','CREATE TABLE AS','SELECT INTO') EXECUTE FUNCTION quiet_$name.no_autovacuum()")
      }
      val copied=config.copy(jdbcUrl=url)
      scala.util.Using.resource(new Database(copied,IndexProfileCatalog.current(copied))) { db =>
        db.initialize()
        run(copied,db)
      }
    } finally admin(config.jdbcUrl)(c => Sql.exec(c,s"DROP DATABASE $name WITH (FORCE)"))
  }
  private[chronicle] def placementDown(config: Config,script: String): CheckChild.Result = {
    import scala.concurrent.duration.*
    val psql=java.nio.file.Path.of(sys.env("POSTGRES_HOME"),"bin","psql").toString
    val url=java.net.URI.create(config.jdbcUrl.stripPrefix("jdbc:"))
    val database=url.getPath.stripPrefix("/")
    val env=Map("PGHOST"->url.getHost,"PGPORT"->url.getPort.toString,"PGDATABASE"->database,
      "PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGOPTIONS"->"-c search_path=down_nowhere")
    CheckChild.run(List(psql,"-X","-q","-v","VERBOSITY=verbose","-v","mode=apply","-v","apply_irreversible=yes",
      "-v",s"confirm_database=$database","-v",s"expect_plan=${UUID.randomUUID().toString.replace("-","")}",
      "-v","backup_reference=test-copy:none","-f",s"scripts/$script"),sys.env,env,90.seconds)
  }
  private[chronicle] def placementDownCensus(c: java.sql.Connection): Vector[List[String]] =
    Vector("ch_schema_migrations","ch_uploads","ch_epochs","ch_revisions","ch_file_sources","ch_file_epochs",
      "ch_file_generations","ch_file_tails","ch_file_segments","ch_file_objects","ch_file_manifest").map { table =>
      Sql.rows(c,s"SELECT to_jsonb(t)::text FROM $table t ORDER BY 1")(_.getString(1))
    }
  private[chronicle] def placementExternalUpload(c: java.sql.Connection,root: storage.files.RootBinding): UUID = {
    val id=UUID.randomUUID()
    Sql.exec(c,"""INSERT INTO ch_uploads(id,owner,source_key,request_id,attempt,session_id,declaration,declaration_digest,
      epoch,append,base_count,base_raw_bytes,base_records,base_message_bytes,base_fragment_count,raw_state,message_chain,
      phase,expires_at,files_binding) VALUES(?,'a',?,?,1,?,'{}'::jsonb,'synthetic',?,false,0,0,0,0,0,
      decode(?,'hex'),decode(?,'hex'),'Open',clock_timestamp()+interval '1 hour',decode(?,'hex'))""",
      id,id.toString,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),PostgresFileRows.hex(ResumableSha256().state),
      PostgresFileRows.hex(MessageChain.initial),PostgresFileRows.hex(root.encode))
    id
  }
  private[chronicle] def placementRemoveUpload(c: java.sql.Connection,id: UUID): Unit = {
    Sql.exec(c,"DELETE FROM ch_uploads WHERE id=?",id); ()
  }

  /** Placement tests already own an isolated schema via Fixtures.ownSchema; use an independent pool for peers. */
  private[chronicle] def placementPeer(config: Config,schema: String,profiles: IndexProfileCatalog,
      commitReply: Option[Boolean]=None): Database = {
    val url=s"${config.jdbcUrl}?currentSchema=$schema,public"
    admit(own,url)
    val lose=new java.util.concurrent.atomic.AtomicBoolean(commitReply.isDefined)
    Database.withFactory(config,profiles,new ponygirls.runtime.JdbcConnectionFactory {
      def open(ignored: String,properties: java.util.Properties): java.sql.Connection = {
        val actual=java.sql.DriverManager.getConnection(url,properties)
        commitReply.fold(actual) { commit => java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,
          Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
            def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
              if(method.getName=="commit" && lose.compareAndSet(true,false)) {
                if(commit) actual.commit() else actual.rollback()
                throw new java.sql.SQLException("lost commit reply","08006")
              }
              try method.invoke(actual,Option(raw).getOrElse(Array.empty[AnyRef])*)
              catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
            }
          }).asInstanceOf[java.sql.Connection] }
      }
    })
  }
  private[chronicle] def placementPid(c: java.sql.Connection): Int =
    Sql.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  private[chronicle] def placementRevision(c: java.sql.Connection,source: UUID,revision: Int,
      root: storage.files.RootBinding,fileCount: Int,epoch: Option[(UUID,Long,Array[Byte])]=None): UUID = {
    val binding=PostgresFileRows.hex(root.encode)
    Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,'a',?,?) ON CONFLICT(id) DO UPDATE SET revision=EXCLUDED.revision",
      source,source.toString,revision)
    val key=UUID.randomUUID()
    epoch match {
      case None => Sql.exec(c,"""INSERT INTO ch_revisions(session_id,revision,binding_id,snapshot,files_binding,files_count)
        VALUES(?,?,?,'{"messages":[]}'::jsonb,decode(?,'hex'),?)""",source,revision,key,binding,fileCount)
      case Some((id,size,sha)) =>
        Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES(?,?,'external') ON CONFLICT(id) DO NOTHING",id,source)
        Sql.exec(c,"""INSERT INTO ch_revisions(session_id,revision,binding_id,epoch,envelope,message_count,record_count,raw_bytes,
          message_bytes,fragment_count,raw_state,message_chain,files_binding,files_count)
          VALUES(?,?,?,?,'{}'::jsonb,0,0,?,0,0,decode(?,'hex'),decode(?,'hex'),decode(?,'hex'),?)""",
          source,revision,key,id,size,PostgresFileRows.hex(sha),PostgresFileRows.hex(MessageChain.initial),binding,fileCount)
    }
    key
  }
  private[chronicle] def placementRevisionBinding(c: java.sql.Connection,source: UUID,revision: Int): Option[UUID] =
    Sql.one(c,"SELECT binding_id FROM ch_revisions WHERE session_id=? AND revision=?",source,revision)(_.getObject(1,classOf[UUID]))
  private[chronicle] def placementColumn(c: java.sql.Connection,source: UUID,revision: Int): Option[storage.files.RootBinding] =
    Sql.one(c,"SELECT files_binding FROM ch_revisions WHERE session_id=? AND revision=?",source,revision)(r =>
      PostgresFileRows.decodeBinding(r.getBytes(1))).flatten
  private[chronicle] def placementInline(c: java.sql.Connection,source: UUID,revision: Int): (Boolean,Long,Option[Array[Byte]]) =
    Sql.one(c,"""SELECT coalesce(snapshot ?? 'files',false), (SELECT count(*) FROM ch_epoch_raw WHERE epoch=r.epoch),raw_state
      FROM ch_revisions r WHERE session_id=? AND revision=?""",source,revision)(r => (r.getBoolean(1),r.getLong(2),Option(r.getBytes(3)))).get
  private[chronicle] def placementMoveManifest(c: java.sql.Connection,revision: UUID,view: storage.files.LogicalView): Unit = {
    Sql.exec(c,"UPDATE ch_file_manifest SET epoch=?,committed_end=? WHERE revision_binding=? AND file_index=?",
      view.epoch,view.committedEnd,revision,view.fileIndex); ()
  }
  private[chronicle] def placementDefiniteClaimFailure(c: java.sql.Connection): Unit = {
    Sql.exec(c,"SELECT 1/0"); ()
  }
  private[chronicle] def placementMoveObject(c: java.sql.Connection,id: storage.files.ObjectId,start: Long): Unit = {
    Sql.exec(c,"UPDATE ch_file_objects SET start_offset=? WHERE object_id=decode(?,'hex')",start,id.hex); ()
  }
  private[chronicle] def placementAnchorWork(c: java.sql.Connection,tail: UUID,offset: Long): Long = {
    Sql.exec(c,"ANALYZE ch_file_objects")
    val explain=Sql.one(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+PostgresFileRows.anchorQuery,tail,offset)(r => Wire.parse(r.getString(1))).get
    def observed(plan: io.circe.HCursor): Long = {
      val here=plan.get[Long]("Actual Rows").toOption.get*plan.get[Long]("Actual Loops").toOption.get+
        plan.get[Long]("Rows Removed by Filter").getOrElse(0L)
      here+plan.downField("Plans").focus.flatMap(_.asArray).toVector.flatten.map(p => observed(p.hcursor)).sum
    }
    observed(explain.asArray.get.head.hcursor.downField("Plan").success.get)
  }
  private[chronicle] def placementEraseSchema(c: java.sql.Connection): Unit = {
    Sql.exec(c,"DROP TABLE ch_file_manifest,ch_file_objects,ch_file_segments,ch_file_tails,ch_file_generations,ch_file_epochs,ch_file_sources")
    Sql.exec(c,"DROP TRIGGER ch_immutable_files ON ch_revisions")
    Sql.exec(c,"DROP TRIGGER ch_immutable_files ON ch_uploads")
    Sql.exec(c,"ALTER TABLE ch_revisions DROP COLUMN files_binding,DROP COLUMN files_count")
    Sql.exec(c,"ALTER TABLE ch_uploads DROP COLUMN files_binding")
    Sql.exec(c,"DROP FUNCTION ch_immutable_files()")
    Sql.exec(c,"DROP FUNCTION ch_has_external_file_placement()")
    Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version IN (?,?)",PostgresLifecycle.filePlacementVersion,PostgresLifecycle.fileReservationsVersion)
    ()
  }
  private[chronicle] final class FileIntegration(val config: Config,val schema: String,val db: Database,val gate: PostgresFilePlacement.Gate,
      val root: storage.files.RootBinding,val diskPath: java.nio.file.Path,val bytes: storage.files.ObservedImmutableBytes) {
    import storage.files.*
    val selection=new PostgresFileWrites.External(root,bytes)
    def archive(at: Database=db,setting: Config=config,selected: PostgresFileWrites.External=selection,writerGate: PostgresFilePlacement.Gate=gate): PostgresArchive =
      selected.archive(at,setting,RevisionLayoutPolicy.Epochs,RawStream.Policy.production,logstage.IzLogger(),writerGate)
    def uploads(at: Database=db,selected: PostgresFileWrites.External=selection): PostgresUploads =
      selected.uploads(at,config,UploadPolicy.production,gate)
    def peer[A](run: Database => A): A = scala.util.Using.resource(placementPeer(config,schema,db.profiles))(run)
    def constructGateWith(limits: ponygirls.runtime.JdbcLimits): Unit =
      scala.util.Using.resource(placementPeer(config.copy(databaseLimits=limits),schema,db.profiles)) { sessions =>
        val _=new PostgresFilePlacement.Gate(sessions)
      }
    def connection[A](run: java.sql.Connection => A): A = {
      val url=s"${config.jdbcUrl}?currentSchema=$schema,public"
      admit(own,url)
      scala.util.Using.resource(java.sql.DriverManager.getConnection(url,config.databaseUser,Fixtures.databasePassword))(run)
    }
    def controlled[A](run: (Database,FileConnectionStops) => A): A = controlledAt(config)(run)
    private def controlledAt[A](settings: Config)(run: (Database,FileConnectionStops) => A): A = {
      val url=s"${settings.jdbcUrl}?currentSchema=$schema,public"
      admit(own,url)
      val stops=new FileConnectionStops
      scala.util.Using.resource(Database.withFactory(settings,db.profiles,new ponygirls.runtime.JdbcConnectionFactory {
        def open(ignored: String,properties: java.util.Properties): java.sql.Connection =
          stops.wrap(java.sql.DriverManager.getConnection(url,properties))
      }))(run(_,stops))
    }
    def controlledGate[A](run: (PostgresFilePlacement.Gate,FileConnectionStops) => A): A =
      controlledGateWith(config.databaseLimits)(run)
    def controlledGateWith[A](limits: ponygirls.runtime.JdbcLimits)(run: (PostgresFilePlacement.Gate,FileConnectionStops) => A): A =
      controlledAt(config.copy(databaseLimits=limits))((sessions,stop) => run(new PostgresFilePlacement.Gate(sessions),stop))
    def purge(at: Database,id: UUID): Boolean = ownedPurge(at,id,Some(selection))
    def draft(id: UUID): Option[PostgresFileRows.Tail] = db.transaction { c =>
      Sql.one(c,"SELECT session_id FROM ch_uploads WHERE id=?",id)(_.getObject(1,classOf[UUID])).flatMap(source =>
        PostgresFileRows.privateTail(c,ExtentOwner(OwnerIdentity(source,OwnerScope.Attempt,id),0)))
    }
    def attempt(id: UUID): (Boolean,Int,java.time.OffsetDateTime,Int,Option[UUID]) = db.transaction { c =>
      Sql.one(c,"""SELECT u.cleaned,u.parts,u.expires_at,octet_length(u.raw_state),e.tail_upload
        FROM ch_uploads u JOIN ch_epochs e ON e.id=u.epoch WHERE u.id=?""",id) { r =>
        (r.getBoolean(1),r.getInt(2),r.getObject(3,classOf[java.time.OffsetDateTime]),r.getInt(4),Option(r.getObject(5,classOf[UUID])))
      }.get
    }
    def named: Set[ObjectId] = db.transaction(c => Sql.rows(c,"SELECT object_id FROM ch_file_objects WHERE tail IS NOT NULL AND NOT erased")(
      r => ObjectId.fromBytes(r.getBytes(1))).toSet)
    def reserved: Set[ObjectId] = db.transaction(c => Sql.rows(c,"""SELECT object_id FROM ch_file_objects
      WHERE tail IS NULL AND first_observed_at IS NULL AND ticket IS NULL AND NOT erased""")(
      r => ObjectId.fromBytes(r.getBytes(1))).toSet)
    def names(id: ObjectId): (Boolean,Boolean) = {
      val dest=DiskByteFixture.finalPath(diskPath,id)
      def exists(path: java.nio.file.Path): Boolean = java.nio.file.Files.exists(path,java.nio.file.LinkOption.NOFOLLOW_LINKS)
      (exists(dest),exists(dest.resolveSibling(FileLayout.temporaryName(id))))
    }
    def committed(receipt: IngestReceipt): (Int,Int,Option[String]) = {
      val sql=db.transaction { c =>
        val refs=Sql.one(c,"""SELECT revision,(SELECT count(*) FROM ch_jobs j WHERE j.session_id=s.id AND j.id=? AND j.revision=s.revision),
          (SELECT count(*) FROM ch_ingest_receipts r WHERE r.owner=s.owner AND r.source_key=s.source_key AND r.request_id=?)
          FROM ch_sources s WHERE s.id=?""",receipt.jobId,receipt.requestId,receipt.sessionId)(r => (r.getInt(1),r.getInt(2),r.getInt(3))).get
        assert(refs._3==1)
        (refs._1,refs._2)
      }
      (sql._1,sql._2,db.searchUnits.read((_,_,heads) => heads.manifestHead(receipt.sessionId.toString).map(_.pin.version)))
    }
    def hidden(identity: SourceIdentity): Boolean = db.transaction(c => Sql.one(c,
      "SELECT NOT EXISTS(SELECT 1 FROM ch_sources WHERE owner='a' AND source_key=?)",Uploads.sourceKey(identity))(_.getBoolean(1)).get)
    def notPublished(id: UUID): Boolean = db.searchUnits.read { (_,_,heads) =>
      heads.manifestHead(id.toString).isEmpty
    }
    def blockedBy(pid: Int): Boolean = sweepBlocks(db,pid)
    def blockedSql(prefix: String): Boolean = db.transaction(c => Sql.one(c,
      "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?)",
      prefix+"%")(r => r.getBoolean(1)).get)
    def nativeSweep(id: UUID): Boolean = db.transaction(c => PostgresUploads.sweep(c,id))
    def maintenance(at: Database,selected: PostgresFileWrites.External=selection): StorageMaintenance =
      PostgresMaintenance.external(at.maintenance,logstage.IzLogger(),java.time.Clock.systemUTC(),new PostgresFileWrites.Staging(selected,gate),armUnnamedReclaim=false)
    def seedSource(owner: String,key: String,id: UUID): Unit = db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key) VALUES(?,?,?)",id,owner,key); ()
    }
    def holdInventory[A](at: Database,source: UUID)(work: => A): A = at.transaction { c =>
      assert(PostgresFileRows.source(c,source,lock=true).nonEmpty)
      work
    }
    def tailFiles(tail: UUID): Vector[ObjectId] = db.transaction(c => Sql.rows(c,
      "SELECT object_id FROM ch_file_objects WHERE tail=? ORDER BY start_offset",tail)(r => ObjectId.fromBytes(r.getBytes(1))).toVector)
    def fileState(source: UUID): Vector[(ObjectId,Option[UUID],Boolean)] = db.transaction(c => Sql.rows(c,
      "SELECT object_id,ticket,erased FROM ch_file_objects JOIN ch_file_tails USING(tail) WHERE source=? ORDER BY object_id",source)(r =>
      (ObjectId.fromBytes(r.getBytes(1)),Option(r.getObject(2,classOf[UUID])),r.getBoolean(3))).toVector)
    def ownedPurge(at: Database,source: UUID,selected: Option[PostgresFileWrites.External]): Boolean = {
      val units=new PostgresAccountUnits(at)
      val mutations=selected.fold(new PostgresOwnerMutations(units))(files => new PostgresOwnerMutations(units,Some(files)))
      mutations.mutate("a")(_.purge(source))
    }

  }
  private[chronicle] final class FileConnectionStops {
    import java.sql.{Connection,PreparedStatement,ResultSet,SQLException}
    import java.lang.reflect.{InvocationTargetException,Method,Proxy}
    import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
    private val fileRows=new AtomicReference[AtomicInteger]()
    private val statementTrace=new AtomicReference[java.util.concurrent.ConcurrentLinkedQueue[String]]()
    def traceSql[A](work: => A): (A,Vector[String]) = {
      import scala.jdk.CollectionConverters.*
      val commands=new java.util.concurrent.ConcurrentLinkedQueue[String]()
      assert(statementTrace.compareAndSet(null,commands))
      try (work,commands.iterator().asScala.toVector) finally statementTrace.set(null)
    }
    private val afterQuery=new AtomicReference[(String,Connection => Unit)]()
    def afterSql(prefix: String)(work: Connection => Unit): Unit = assert(afterQuery.compareAndSet(null,(prefix,work)))
    private def afterStatement(statement: PreparedStatement,work: => Unit): PreparedStatement =
      Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[PreparedStatement]),(_,method,args) => {
        val result=called(statement,method,args)
        if(method.getName=="executeQuery" || method.getName=="executeUpdate") work
        result
      }).asInstanceOf[PreparedStatement]
    private val nextUpdate=new AtomicReference[(String,(Connection,() => Int) => Int)]()
    def aroundUpdate(prefix: String)(work: (Connection,() => Int) => Int): Unit =
      assert(nextUpdate.compareAndSet(null,(prefix,work)))
    private def intercepted(p: PreparedStatement,c: Connection,work: (Connection,() => Int) => Int): PreparedStatement =
      Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[PreparedStatement]),(_,method,args) => {
        if(method.getName=="executeUpdate") Int.box(work(c,() => called(p,method,args).asInstanceOf[Int]))
        else called(p,method,args)
      }).asInstanceOf[PreparedStatement]
    val aborted=new java.util.concurrent.ConcurrentLinkedQueue[Int]()
    private val beforePurgeSwitch=new AtomicReference[() => Unit]()
    def onPurgeSwitch(work: () => Unit): Unit = assert(beforePurgeSwitch.compareAndSet(null,work))
    def countFileRows[A](work: => A): (A,Int) = {
      val count=new AtomicInteger()
      assert(fileRows.compareAndSet(null,count))
      try (work,count.get()) finally fileRows.set(null)
    }
    private def called(value: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(value,Option(args).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    private def observed(statement: PreparedStatement,rows: AtomicInteger): PreparedStatement =
      Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[PreparedStatement]),
        (_,method,args) => called(statement,method,args) match {
          case results: ResultSet if method.getName=="executeQuery" =>
            Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[ResultSet]),(_,step,params) => {
              val value=called(results,step,params)
              if(step.getName=="next" && value==java.lang.Boolean.TRUE) rows.incrementAndGet()
              value
            })
          case value => value
        }).asInstanceOf[PreparedStatement]
    private val nextCommit=new java.util.concurrent.atomic.AtomicReference[Connection => Unit]()
    private val nextRollback=new java.util.concurrent.atomic.AtomicReference[Connection => Unit]()
    private val beforeRenew=new java.util.concurrent.atomic.AtomicReference[Connection => Unit]()
    def onCommit(f: Connection => Unit): Unit = assert(nextCommit.compareAndSet(null,f))
    def loseReply(commits: Boolean): Unit = onCommit { c =>
      if(commits) c.commit() else c.rollback()
      throw new SQLException("lost fixture reply","08006")
    }
    def rollback(): Unit = onCommit { c => c.rollback(); throw new SQLException("fixture rejected commit","23514") }
    def loseRollback(): Unit = assert(nextRollback.compareAndSet(null,c => {
      c.close()
      throw new SQLException("lost fixture rollback connection","08006")
    }))
    def expireAtRenewal(id: UUID): Unit = assert(beforeRenew.compareAndSet(null,c => {
      Sql.exec(c,"UPDATE ch_uploads SET expires_at=clock_timestamp() WHERE id=?",id); ()
    }))
    def wrap(actual: Connection): Connection = java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,
      Array[Class[?]](classOf[Connection]),new java.lang.reflect.InvocationHandler {
        def invoke(self: AnyRef,method: java.lang.reflect.Method,args: Array[AnyRef]): AnyRef = {
          val trace=statementTrace.get()
          if(trace!=null) method.getName match {
            case "prepareStatement" => trace.add(args(0).toString)
            case "commit" => trace.add("COMMIT")
            case _ => ()
          }
          if(method.getName=="abort") aborted.add(actual.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID)
          if(method.getName=="commit") Option(nextCommit.getAndSet(null)).foreach(_(actual))
          if(method.getName=="rollback" && (args==null || args.isEmpty)) Option(nextRollback.getAndSet(null)).foreach(_(actual))
          if(method.getName=="prepareStatement" && args(0).toString.startsWith("UPDATE ch_uploads SET parts=parts+1"))
            Option(beforeRenew.getAndSet(null)).foreach(_(actual))
          if(method.getName=="prepareStatement" && args(0).toString.startsWith("UPDATE ch_sources SET tombstone=true"))
            Option(beforePurgeSwitch.getAndSet(null)).foreach(_())
          val result=called(actual,method,args)
          if(method.getName=="prepareStatement") {
            val sql=args(0).toString
            val update=nextUpdate.get()
            val measuring=fileRows.get()
            val armed=afterQuery.get()
            if(update!=null && sql.startsWith(update._1) && nextUpdate.compareAndSet(update,null))
              intercepted(result.asInstanceOf[PreparedStatement],actual,update._2)
            else if(armed!=null && sql.startsWith(armed._1) && afterQuery.compareAndSet(armed,null))
              afterStatement(result.asInstanceOf[PreparedStatement],armed._2(actual))
            else if(measuring!=null && List("FROM ch_file_manifest","FROM ch_file_epochs").exists(sql.contains(_)))
              observed(result.asInstanceOf[PreparedStatement],measuring)
            else result
          } else result
        }
      }).asInstanceOf[Connection]
  }
  private[chronicle] def fileIntegration(run: FileIntegration => Unit): Unit = fileIntegrationWithGate(Fixtures.databaseLimits)(run)
  private[chronicle] def fileIntegrationWithGate(limits: ponygirls.runtime.JdbcLimits)(run: FileIntegration => Unit): Unit =
    fileIntegrationWithStops(limits)(_ => ())(run)
  private[chronicle] def fileIntegrationWithStops(limits: ponygirls.runtime.JdbcLimits)
      (before: storage.files.DiskByteFixture.InstallStep => Unit)(run: FileIntegration => Unit): Unit = {
    required()
    val config=Fixtures.config()
    Fixtures.ownSchema(config,IndexProfileCatalog.current(config)) { (schema,db) =>
      db.initialize()
      import storage.files.DiskByteFixture
      DiskByteFixture.bound { (disk,root) =>
        scala.util.Using.resource(disk.openWithStops(root)(before)) { bytes =>
          scala.util.Using.resource(placementPeer(config.copy(databaseLimits=limits),schema,db.profiles)) { sessions =>
            run(new FileIntegration(config,schema,db,new PostgresFilePlacement.Gate(sessions),root,disk.path,DiskByteFixture.observed(bytes)))
          }
        }
      }
    }
  }

  private[chronicle] def unnamedReclaimFixture(before: storage.files.DiskByteFixture.ReclaimStep => Unit)
      (run: (FileIntegration,storage.files.DiskByteFixture.Root,storage.files.DiskImmutableBytes) => Unit): Unit = {
    required()
    val config=Fixtures.config()
    Fixtures.ownSchema(config,IndexProfileCatalog.current(config)) { (schema,db) =>
      db.initialize()
      val archive=db.transaction(c => Sql.one(c,"SELECT archive FROM ch_transfer_control")(_.getObject(1,classOf[UUID])).get)
      import storage.files.DiskByteFixture
      DiskByteFixture.unbound { disk =>
        val root=disk.reserve(archive)
        disk.adopt(root)
        scala.util.Using.resource(disk.openForReclaim(root)(before)) { bytes =>
          val limits=config.databaseLimits.copy(maxConnections=2,maxQueued=0)
          scala.util.Using.resource(placementPeer(config.copy(databaseLimits=limits),schema,db.profiles)) { sessions =>
            run(new FileIntegration(config,schema,db,new PostgresFilePlacement.Gate(sessions),root,disk.path,DiskByteFixture.observed(bytes)),disk,bytes)
          }
        }
      }
    }
  }

  // Pieces-sweep race and cost probes, only on the owned preparation fixture's database.
  private[chronicle] def sweepBlocks(db: Database,pid: Int): Boolean = db.transaction(c =>
    Sql.one(c,"SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))",pid)(_.getBoolean(1)).get)

  private[chronicle] def hasPiecesPrune(db: Database,session: java.util.UUID): Boolean = db.transaction(c =>
    Sql.one(c,"SELECT 1 FROM ch_pieces_prune WHERE session_id=? LIMIT 1",session)(_ => true).nonEmpty)

  private[chronicle] def withPruneReceiptLock[A](db: Database,key: PiecesPreparationJournal.Key,number: Int)(work: => A): A =
    db.transaction { c =>
      admit(own,c.getMetaData.getURL)
      Check(Sql.one(c,"SELECT 1 FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND attempt=? FOR UPDATE",
        key.session,key.candidate,number)(_ => true).nonEmpty,"internal","missing receipt to lock")
      work
    }

  private[chronicle] def withPruneNoticeLock[A](db: Database,key: PiecesPreparationJournal.Key)(work: => A): A =
    db.transaction { c =>
      admit(own,c.getMetaData.getURL)
      Check(Sql.one(c,"SELECT 1 FROM ch_pieces_prune WHERE session_id=? AND specific AND candidate=? FOR UPDATE",
        key.session,key.candidate)(_ => true).nonEmpty,"internal","missing predecessor notice to lock")
      work
    }

  private[chronicle] def baseSettlePurgedFill(db: Database,key: PiecesPreparationJournal.Key): Unit = db.transaction { c =>
    admit(own,c.getMetaData.getURL)
    Check(Sql.one(c,"SELECT tombstone FROM ch_sources WHERE id=? FOR NO KEY UPDATE NOWAIT",key.session)(_.getBoolean(1)).contains(true) &&
      PostgresPiecesFill.tryCheckpoint(c,key),"internal","missing base sweep authority")
    val journal=new PostgresPiecesPreparation(c)
    val last=journal.latest(key).get
    val open=journal.lockOpen(PiecesSweep.Position.of(last)).get
    Check(open.binding.origin==PiecesPreparationJournal.Origin.PublishedFill && open.description.isEmpty && open.stage.isEmpty,
      "internal","expected an open tokenless fill checkpoint")
    // The base sweeper's settle statement is unchanged; it makes this marker without the new lane's requeue.
    journal.settle(open,true,false)
  }

  private[chronicle] def removePruneSchema(db: Database): Unit = db.transaction { c =>
    admit(own,c.getMetaData.getURL)
    Sql.exec(c,"DROP TRIGGER ch_pieces_prune_notice ON ch_sources")
    Sql.exec(c,"DROP FUNCTION ch_pieces_prune_notice()")
    Sql.exec(c,"DROP INDEX ch_pieces_preparation_prunable")
    Sql.exec(c,"DROP TABLE ch_pieces_prune,ch_pieces_prune_seed")
    Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",PostgresLifecycle.piecesPruneVersion)
    ()
  }

  private[chronicle] def seedRetainedPruneReceipts(db: Database,key: PiecesPreparationJournal.Key,count: Int): Unit = db.transaction { c =>
    admit(own,c.getMetaData.getURL)
    Check(Sql.exec(c,"""WITH keys AS MATERIALIZED(SELECT gen_random_uuid() AS session,gen_random_uuid() AS generation FROM generate_series(1,?)),
        template AS (SELECT * FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND remaining_epoch IS NOT NULL),
        sources AS (INSERT INTO ch_sources(id,owner,source_key,published,revision)
          SELECT k.session,t.owner,k.session::text,k.generation,t.revision FROM keys k CROSS JOIN template t),
        generations AS (INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,lineage,lineage_version)
          SELECT k.generation,k.session,t.revision,t.profile,g.passage_format,k.generation,g.lineage_version
          FROM keys k CROSS JOIN template t JOIN ch_generations g ON g.id=t.candidate)
      INSERT INTO ch_pieces_preparation
      SELECT (jsonb_populate_record(NULL::ch_pieces_preparation,to_jsonb(t)||jsonb_build_object('session_id',k.session,'candidate',k.generation))).*
      FROM keys k CROSS JOIN template t""",count,key.session,key.candidate)==count,"internal","retained prune measurement receipts not seeded")
    Sql.exec(c,"ANALYZE ch_pieces_preparation")
    ()
  }

  private[chronicle] def hasPiecesAttempt(db: Database,key: PiecesPreparationJournal.Key,number: Int): Boolean = db.transaction { c =>
    admit(own,c.getMetaData.getURL)
    Sql.one(c,"SELECT 1 FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND attempt=?",
      key.session,key.candidate,number)(_ => true).nonEmpty
  }

  private[chronicle] def tombstoneBeforeSearchDetach(db: Database,id: UUID): Unit = db.transaction { c =>
    admit(own,c.getMetaData.getURL)
    Check(Sql.exec(c,"UPDATE ch_sources SET tombstone=true,published=NULL WHERE id=? AND NOT tombstone",id)==1,
      "internal","missing live source for tombstone repair fixture")
  }

  private[chronicle] def seedRetainedPruneAnchors(db: Database,anchor: PiecesPreparationJournal.Attempt,count: Int): Unit = db.transaction { c =>
    admit(own,c.getMetaData.getURL)
    Check(Sql.exec(c,"""INSERT INTO ch_pieces_preparation
      SELECT (jsonb_populate_record(NULL::ch_pieces_preparation,to_jsonb(a)||jsonb_build_object(
        'attempt',a.attempt+i+1,'version',a.candidate::text||'.'||lpad(to_hex(i),64,'0'),
        'content_digest',lpad(to_hex(i),64,'0'),'stage_token',md5(i::text)))).*
      FROM ch_pieces_preparation a CROSS JOIN generate_series(1,?) i
      WHERE a.session_id=? AND a.candidate=? AND a.attempt=? AND a.state='abandoned' AND a.stage_token IS NOT NULL""",
      count,anchor.key.session,anchor.key.candidate,anchor.number)==count,"internal","retained prune measurement anchors not seeded")
    Sql.exec(c,"ANALYZE ch_pieces_preparation")
    ()
  }

  private[chronicle] def seedSweepReceipts(db: Database,receipt: PiecesPreparationJournal.Key,count: Int): Unit = db.transaction { c =>
    Check(Sql.exec(c,"""INSERT INTO ch_pieces_preparation
      SELECT (jsonb_populate_record(NULL::ch_pieces_preparation,to_jsonb(a)||jsonb_build_object('candidate',gen_random_uuid()))).*
      FROM ch_pieces_preparation a CROSS JOIN generate_series(1,?) WHERE a.session_id=? AND a.candidate=? AND a.remaining_epoch IS NOT NULL""",
      count,receipt.session,receipt.candidate)==count,"internal","sweep measurement receipts not seeded")
    Sql.exec(c,"ANALYZE ch_pieces_preparation")
    ()
  }

  /** The variable in which a runner names the JDBC URL of the database it owns. */
  private val runnerDatabase = "CHRONICLE_TEST_JDBC"
  /** How a runner shows which databases are its own, in the form of the ClickHouse fixture's interlock
    * (ponygirls.clickhouse.OwnedServer): the variable names the runner's root directory, and the file `markerFile` of
    * that directory names every database that the runner made and serves, one line each, the word `Marker` and the
    * JDBC URL. chronicle/scripts/test-postgres.sh writes the file beside its clusters. */
  private val runnerRoot = "PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT"
  private val markerFile = ".owned-test-only"
  val Marker = "ponygirls-owned-chronicle-postgres-test-v1"
  /** The refusal of a database that the runner's marker does not name: the message of the failure that it raises,
    * which is no [[DomainError]], so that no case takes it for a refusal of the product that it expects. */
  val unowned = s"refused: no database of this run's own: chronicle/scripts/test-postgres.sh names the databases that it made in the file $markerFile of its root directory ($runnerRoot), and Chronicle's PostgreSQL fixtures, which migrate and empty a database, open no other"
  /** What a suite of this test tree writes before `jdbc:postgresql://` in a URL that it opens: the prefix of a JDBC
    * driver that the suite registers in front of PostgreSQL's, and that takes its prefix off before it gives the rest
    * to PostgreSQL's driver. A closed list, each as its suite states it: SourceProbe's (ReadSourceFixture), and those
    * of CheckpointSnapshotBudgetTest, IndexedSearchSnapshotTest, AccountHttpCharacterisationTest and
    * LoginAttemptsHttpTest. */
  private val wrappers = Set("jdbc:chronicle-source:","jdbc:measure-source:","jdbc:chronicle-snapshot:","jdbc:chronicle-account-characterisation:","jdbc:chronicle-login-attempts:")
  /** The same of the drivers that a case registers under a name of its own: the text listed here, then
    * `ownName`. RetryFailedActionsTest's four, OwnerReindexActionsTest's and BrowserWebSocketTest's. */
  private val ownWrappers = Set("jdbc:chronicle-counted:","jdbc:chronicle-delayed:","jdbc:chronicle-postwrite:","jdbc:chronicle-rollback-failure:","jdbc:owner-actions-","jdbc:heartbeat-")
  /** A UUID as java.util.UUID prints one, and the colon that ends a prefix. */
  private val ownName = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:".r
  /** The names of the parameters that the fixtures of this test tree append to a URL that they open. A closed list:
    * the schemas of a connection's path (Fixtures.ownSchema, this adapter's fixtures of the activity and of the
    * hints, RetryFailedJobsTest, EmbeddingIdentityStartTest, IndexProfilesTest), settings of its session
    * (ArchiveIndexTest, ArchiveSearchTest, ArchiveHeadCandidateTest, EmbeddingIdentityStartTest, EpochSchemaTest),
    * and the session's name with what the driver is to assume of the server's version (ArchiveHeadCandidateTest).
    * None is a name by which PostgreSQL's driver takes a host, a port, a database, a service file or a socket
    * factory. */
  private val parameters = Set("currentSchema","options","ApplicationName","assumeMinServerVersion")
  /** The safety interlock, decided in this one place for every fixture: whether a JDBC URL names a database that the
    * runner of `environment` made. A start migrates a database, and a reset empties it and removes its registry and
    * its users, so the fixtures open only what the marker file of the runner's root names: without a root, without
    * the file, and for a URL that no line of the file names, nothing. A URL is taken as a configuration states it or
    * as a driver reports it of a connection, and it names a database of the runner's only where all three hold.
    * Before `jdbc:postgresql://` stands nothing, or exactly the prefix of a wrapping driver of this test tree
    * (`wrappers`, `ownWrappers`). The text from there up to the first `?` is a line of the file. And every parameter
    * after that `?` has a name of `parameters`: PostgreSQL's driver takes its destination from parameters as well
    * as from the text before them, under more names than a list of them would hold, so any name outside the list
    * makes the URL name no database of the runner's, whatever its value. The parameters are read as that driver
    * reads them: they are divided at `&`, a parameter's name ends at its first `=` or is the whole of it, and names
    * are compared exactly, letter case included. A parameter with nothing in it, which the driver passes over, has
    * no name of the list and is refused. Pure, but for reading the file. */
  private[chronicle] def owned(environment: String => Option[String]): String => Boolean = {
    val named=environment(runnerRoot).map(java.nio.file.Path.of(_,markerFile)).filter(java.nio.file.Files.isRegularFile(_))
      .fold(Set.empty[String])(file => java.nio.file.Files.readAllLines(file).asScala.collect { case line if line.startsWith(s"$Marker ") => line.stripPrefix(s"$Marker ") }.toSet)
    def wrapper(prefix: String): Boolean = wrappers(prefix) || ownWrappers.exists(stated => prefix.startsWith(stated) && ownName.matches(prefix.stripPrefix(stated)))
    url => {
      val from=url.indexOf("jdbc:postgresql://")
      from>=0 && (from==0 || wrapper(url.take(from))) && {
        val (database,query)=url.substring(from).span(_!='?')
        named(database) && (query.isEmpty || query.tail.split("&",-1).forall(parameter => parameters(parameter.takeWhile(_!='='))))
      }
    }
  }
  /** The decision for this JVM: its environment and its runner's marker, read once. */
  private lazy val own: String => Boolean = owned(sys.env.get)
  /** Fails the calling case unless `owns` says that the runner made the database that `url` names. */
  private def admit(owns: String => Boolean,url: String): Unit = if(!owns(url)) throw new IllegalStateException(unowned)
  /** The JDBC URL of the database that the runner names for this JVM, where a suite first asks for its database: the
    * fixtures' configuration takes it from here (Fixtures.config, the one place of the test tree where the variable
    * becomes a URL). None outside a runner. A URL that the runner's marker does not name is refused here: a failure
    * and never a skip, before anything opens that database. */
  def named(): Option[String] = { val url=sys.env.get(runnerDatabase); url.foreach(admit(own,_)); url }
  /** Chronicle's convention for a missing database: outside the runners a PostgreSQL case is skipped, explicitly; the
    * runners set CHRONICLE_REQUIRE_POSTGRES, under which it fails. A database that is named and is not the runner's
    * own fails the case ([[named]]). */
  def required(): Unit = if(named().isEmpty) {
    Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required")
    munit.Assertions.assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh")
  }
  /** Empties a started database of what earlier cases and suites left, so that no suite depends on the one before it:
    * sources, epochs, uploads, ingest receipts, rebuild requests, sharing groups, sessions, tokens, mutation receipts and
    * collector reports, with every table that references one of them (CASCADE: revisions, jobs and their checkpoints and
    * annotation ledger, generations and what they publish, members and invitations); the stored readings of the models
    * (migration 041's three tables); the owners' indexing choices; and
    * every owner target, set to `config`'s profile at epoch 0; and every registered profile and embedding space but
    * `config`'s own, with the records of a retargeting, and every user that `config` does not declare
    * ([[unregistered]]). What a start writes alike for every case stays: the users of `config`, its profile and its
    * space, the schema ledger, and the security epoch, which only grows.
    * A configured static token goes with the tokens; a case that needs one starts the database again. Reached through
    * [[database]] only, which has refused every database but the runner's by then. */
  private def empty(db: Database,config: Config): Unit = db.transaction { c =>
    PostgresFaults.drop(c)
    Sql.exec(c,"TRUNCATE ch_sources,ch_epochs,ch_uploads,ch_ingest_receipts,ch_reindex_requests,ch_groups,ponygirls_account_sessions,ponygirls_account_tokens,ch_mutations,ch_collector_progress,ch_model_minutes,ch_model_hours,ch_model_adoptions CASCADE")
    Sql.exec(c,"TRUNCATE ch_pieces_prune,ch_pieces_prune_seed")
    // Manifest incarnations have no Chronicle FK. Leave the namespace bindings, but reset data in this owned fixture.
    Sql.exec(c,"""TRUNCATE pony_retrieval_mf_lives,pony_retrieval_mf_versions,pony_retrieval_mf_stages,pony_retrieval_mf_parts,
      pony_retrieval_mf_verified,pony_retrieval_mf_descriptions,pony_retrieval_mf_pair_pages,pony_retrieval_mf_pairs,
      pony_retrieval_mf_heads,pony_retrieval_mf_queue,pony_retrieval_mf_checkpoint,pony_retrieval_mf_ann_entries CASCADE""")
    unchosen(c)
    Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
    unregistered(c,config)
    // Startup reconciled admission before this reset changed the directory.
    db.searchUnits.reconcileAdmission(c)
  }
  /** Removes what starts under other configurations than `config` left for a start and a job of this one to act on:
    * every registered profile but `config`'s one, every embedding space but that profile's, and the records of a
    * retargeting (the rows of ch_embedding_space_changes). A start registers the profiles it is given and never
    * removes one, so a profile of another embedding space that a case registered (a start under another `embedding`
    * block, a second deployment's start, a planted row) would stay for every case and suite that follows in the
    * group's database, and what is registered decides what a start and a job do there: whether a second embedding
    * space of an annotation identity is registered, and whether a retargeting is on record
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R1, U7.R8, U7.R11, U7.R31). So a case
    * finds the registry of its own configuration alone and no record, and one that needs a second space registers it
    * itself. With them go the users that `config` does not declare ([[undeclared]]): a case begins with the users of
    * its own configuration alone. Called in the caller's transaction by every reset that follows a start of `config`:
    * this adapter's ([[empty]]) and that of each suite that has a fixture of its own, where the sources are emptied.
    * The runs that jobs continue (ch_run_continuations) go with their jobs, where the sources are emptied. Nothing
    * references a registry row by a foreign key: a target, a job or a generation that is left naming a removed profile
    * names an unregistered one. Refused before its first statement on a connection of a database that the runner's
    * marker does not name ([[owned]]): the connection's own URL decides, as its driver reports it, whatever
    * configuration the caller built and whatever it asked before. */
  def unregistered(c: java.sql.Connection,config: Config): Unit = { admit(own,c.getMetaData.getURL); registry(c,config); unstored(c,config); undeclared(c,config) }
  /** The registry's part of [[unregistered]]: the profiles, the embedding spaces and the records. Alone it is what
    * this adapter takes back when a case ends, for what the case's starts registered: the case's sources are still
    * there then, and no user is removed. */
  private def registry(c: java.sql.Connection,config: Config): Unit = {
    val configured=EmbeddingSpaceDescriptor.from(config.embedding).id
    // The tables of a space of the form `text` exist for as long as its row does: they go with the spaces that go.
    // What a case left of the configured space's two tables after it took one away goes too, and then the space's
    // profile and its row: the start that follows registers the space and makes its five objects, where it would
    // refuse a space that had its row and not all of them, or none (SV.R21 as the specification's amendment A15 has
    // it). Until that start the case's targets and generations name an unregistered profile, as those of every
    // other profile that goes here do.
    TextVectorInvariant.registered(c).filter(text => text.space!=configured || !TextVectorInvariant.established(c,text)).foreach(dropped(c,_))
    Sql.exec(c,"DELETE FROM ch_embedding_space_changes")
    Sql.exec(c,"DELETE FROM ch_index_profiles WHERE profile<>?",config.profile)
    Sql.exec(c,"DELETE FROM ch_embedding_spaces WHERE id<>?",configured)
    TextVectorInvariant.registered(c).filterNot(TextVectorInvariant.established(c,_)).foreach { lost => Sql.exec(c,"DELETE FROM ch_index_profiles WHERE embedding_space=?",lost.space); Sql.exec(c,"DELETE FROM ch_embedding_spaces WHERE id=?",lost.space) }
  }
  /** The two tables of a space of the form `text`, dropped where they are, with their indexes and the trigger. */
  private def dropped(c: java.sql.Connection,text: StoredVector.Text): Unit = { Sql.exec(c,s"DROP TABLE IF EXISTS ${text.pieces}"); Sql.exec(c,s"DROP TABLE IF EXISTS ${text.vectors}"); () }
  /** The stored vectors' part of [[unregistered]], where the sources are emptied: the vectors of the configured space,
    * if it is of the form `text` (SV.R26), and the queue of the keys to erase. A vector belongs to an owner's text and
    * to no source, so emptying the sources leaves it, and a later case that publishes the same text for the same
    * owner would be served by an earlier case's vector (SV.R6). The space's references go with it: those that the
    * emptied sources left are of no chunk a case reads. */
  private def unstored(c: java.sql.Connection,config: Config): Unit = {
    StoredVector.of(c,EmbeddingSpaceDescriptor.from(config.embedding).id).collect { case text: StoredVector.Text if TextVectorInvariant.established(c,text) => Sql.exec(c,s"TRUNCATE ${text.pieces},${text.vectors}") }
    Sql.exec(c,"DELETE FROM ch_text_erasures"); ()
  }
  /** The configured embedding space of `config` taken out of the registry, with its profiles and, where it is of the
    * form `text`, its tables: the next start registers it anew, in the form in which a start registers a space. Only
    * on a store that [[empty]] has emptied: no target and no generation is left to name the profile. */
  private def unplanted(c: java.sql.Connection,config: Config): Unit = {
    val configured=EmbeddingSpaceDescriptor.from(config.embedding).id
    TextVectorInvariant.registered(c).filter(_.space==configured).foreach(dropped(c,_))
    Sql.exec(c,"DELETE FROM ch_index_profiles WHERE embedding_space=?",configured)
    Sql.exec(c,"DELETE FROM ch_embedding_spaces WHERE id=?",configured); ()
  }
  /** The row of the configured embedding space of `config` in `form`, in place of the one that the fixture's start
    * registered: the start that follows finds the space registered in `form`. Of the form `text` the row is as a start
    * registers a space from the unit's slice 7 on; of the form `piece` it is written by the statement of the release
    * before the unit, which names no form (IndexProfiles.register at 1936d9ca7), so that it is as migration 044 leaves
    * a space that was registered before it. */
  private def planted(c: java.sql.Connection,config: Config,form: SpaceForm): Unit = { unplanted(c,config); inserted(c,EmbeddingSpaceDescriptor.from(config.embedding),form) }
  private def inserted(c: java.sql.Connection,space: EmbeddingSpaceDescriptor,form: SpaceForm): Unit = {
    form match {
      case SpaceForm.Text => Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES(?,?::jsonb,'text')",space.id,space.json.noSpaces)
      case SpaceForm.Piece => Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb) ON CONFLICT DO NOTHING",space.id,space.json.noSpaces)
    }
    ()
  }
  /** The row of the embedding space of `declared` in `form`, where the space has no row: a process that a case starts
    * beside its store, or a registration that it makes there (PostgresStore.under, register), then finds the space
    * registered in `form`, as the case's own store finds its configured one ([[planted]]). A space that has a row
    * keeps it: a form is of a space for good. Nothing is planted in the form in which a start registers a space:
    * that start, or that registration, registers the space so itself, with its tables, and a start refuses a space
    * of the form `text` that had its row before it and has none of them (the specification's amendment A15).
    * Refused on a connection of a database that the runner's marker does not name, as [[unregistered]] is. */
  private[chronicle] def planting(c: java.sql.Connection,declared: Config,form: SpaceForm): Unit = {
    admit(own,c.getMetaData.getURL)
    val space=EmbeddingSpaceDescriptor.from(declared.embedding)
    if(form!=SpaceForm.registered(declared) && StoredVector.of(c,space.id).isEmpty) inserted(c,space,form)
  }
  /** A registration as a start makes one, for a case that registers a catalog by itself beside its store
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R21): the registry's rows
    * (IndexProfileCatalog.register) and, of each of its spaces that is of the form `text`, the space's two tables
    * with their indexes and its trigger, by the start's own function: made for a space that this registration
    * registers, refused for one that had its row before it and has not all of them (the specification's amendment
    * A15). The tables of a
    * registered space of the form `text` exist for as long as its row does, and the fixture's oracle of I1T names a
    * space that is without them. A space of `catalog` that has no row is registered in `form`, as [[planting]]
    * registers one: of the form `piece` by the statement of the release before the unit. In the caller's
    * transaction; refused on a connection of a database that the runner's marker does not name. */
  def registered(c: java.sql.Connection,catalog: IndexProfileCatalog,form: SpaceForm): Unit = {
    admit(own,c.getMetaData.getURL)
    val registers=catalog.profiles.map(_.embedding.id).distinct.filter(id => StoredVector.of(c,id).isEmpty).toSet
    catalog.profiles.map(_.embedding).distinct.foreach(space => if(StoredVector.of(c,space.id).isEmpty) inserted(c,space,form))
    catalog.register(c)
    catalog.profiles.foreach(profile => StoredVector.of(c,profile.embedding.id).collect { case text: StoredVector.Text => text.establish(c,registers(text.space)) })
  }
  /** Removes every user that `config` does not declare, with what refers to it. A start writes the users it is given
    * and never removes one: a user that an earlier case or suite declared (a store whose own configuration has more
    * users, a start on a pool of a case's own) stays in the group's database, disabled by the next start, with its
    * owner target, and a later case that counts owners finds it. Which suites share a database follows from the list
    * of all suites (project/TestGroups.scala), so without this a case passed or failed by the suites that happened to
    * run before it. An imperative account is no declared user and goes alike, with its projection.
    *
    * What refers to a user, and goes here in this order. By a foreign key to ch_users: the members of its rebuild
    * requests and the requests, its memberships, the invitations to it, its groups (with their members and
    * invitations), its mutation receipts, ingest receipts, collector reports, uploads (with their parts) and
    * its owner target. By the owner's id without a foreign key: its browser sessions and its tokens (the shared
    * account library's tables), the enrollments of its name and its imperative account, and its fingerprint in the
    * shared directory (ponygirls_account_users). By a hash of the
    * owner's id: its indexing choice. Then its row of ch_users. Its sources refer to it too, with everything of
    * theirs: a reset calls this where the sources are emptied, and a source that is left refuses the removal (the
    * foreign key). */
  private def undeclared(c: java.sql.Connection,config: Config): Unit = {
    val declared=c.createArrayOf("text",config.users.map(_.id).toArray[AnyRef])
    def removed(statement: String): Unit = scala.util.Using.resource(c.prepareStatement(statement)) { delete => delete.setArray(1,declared); delete.executeUpdate(); () }
    List("ch_reindex_members" -> "owner","ch_reindex_requests" -> "owner","ch_members" -> "user_id","ch_invites" -> "target","ch_groups" -> "owner","ponygirls_account_tokens" -> "owner","ch_mutations" -> "owner",
      "ch_ingest_receipts" -> "owner","ch_collector_progress" -> "owner","ch_uploads" -> "owner","ch_owner_targets" -> "owner","ponygirls_account_sessions" -> "owner",
      "ponygirls_imperative_enrollments" -> "username","ponygirls_imperative_users" -> "id","ponygirls_account_users" -> "id")
      .foreach((table,column) => removed(s"DELETE FROM $table WHERE $column<>ALL(?::text[])"))
    removed(s"DELETE FROM ponygirls_indexing_preferences WHERE service='chronicle' AND owner_key NOT IN(SELECT ${ponygirls.auth.IndexingPreferenceSql.ownerKeySql("declared.id")} FROM unnest(?::text[]) declared(id))")
    removed("DELETE FROM ch_users WHERE id<>ALL(?::text[])")
  }
  /** Removes the owners' indexing choices: every owner's indexing is the configuration's default again. */
  private def unchosen(c: java.sql.Connection): Unit = { Sql.exec(c,"DELETE FROM ponygirls_indexing_preferences WHERE service='chronicle'"); () }
  /** The database started with `config` and emptied, for one case; its pool is closed afterwards. The owners' indexing
    * choices that the case made are removed when it ends, as they are before it starts: the suite that follows in the
    * group's database may have a fixture of its own that does not reset them, and would find an owner's indexing off.
    * So are the profiles and embedding spaces that the case's starts registered beyond `config`'s own, and the
    * records that they left of a retargeting ([[registry]]): the suite that follows may not reset them either,
    * and its first start would act on them. */
  def database(config: Config)(run: PostgresStore => Unit): Unit = { required(); database(config,sys.env.get(runnerDatabase),own,None)(run) }
  /** [[database]] with the configured embedding space registered in `form`, whichever form a start registers a space
    * in (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26). Where that is another form, the
    * space's row is planted in `form` before the start that the case's store is made by ([[planted]]), which then
    * finds the space registered: of the form `text` it makes the space's tables, of the form `piece` it builds the
    * index over the search rows. When the case ends the store is emptied and the planted space is taken out of the
    * registry with its tables ([[unplanted]]): the suite that follows in the group's database, whose own fixture may
    * not reset the registry, starts on a space that it registers itself. */
  def database(config: Config,form: SpaceForm)(run: PostgresStore => Unit): Unit = { required(); database(config,sys.env.get(runnerDatabase),own,Some(form))(run) }
  /** For a suite that has a fixture of its own (its own start, and its own emptying of the tables): the configured
    * embedding space of `config` in the form `form`, whichever form a start registers a space in
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26). Called after the fixture's start and its
    * emptying of the sources: where `form` is not the form of a start's registration, the space's row is put in that
    * form in the place of the registered one ([[planted]]) and the database is started again, so that a start makes
    * the space's tables, or its index over the search rows. The fixture calls [[unformed]] when it ends. Refused on
    * a database that the runner's marker does not name. */
  def formed(db: Database,config: Config,form: SpaceForm): Unit = if(form!=SpaceForm.registered(config)) {
    db.transaction { c => admit(own,c.getMetaData.getURL); planted(c,config,form) }
    db.initialize()
  }
  /** What [[formed]] planted, taken back when the fixture ends: the configured space out of the registry, with its
    * profiles and, of the form `text`, its tables, so that the suite that follows in the group's database starts on a
    * space that it registers itself. The store is emptied first, as [[database]] does when a case of a planted form
    * ends: no target and no generation is left to name the profile. */
  def unformed(db: Database,config: Config,form: SpaceForm): Unit = if(form!=SpaceForm.registered(config)) { db.transaction(c => admit(own,c.getMetaData.getURL)); empty(db,config); db.transaction(unplanted(_,config)) }
  /** For a suite's own SQL that wrote chunks and search rows with their vectors in their rows, as a space of the form
    * `piece` holds them: where the configured space of `config` is of the form `text`, each such vector is moved to
    * where that form stores it (SV.R5, SV.R6, SV.R26). The first chunk of each text of an owner, in the order of
    * generations, places and ids, gives that owner's vector of the text; every chunk that had a vector has a
    * reference; and no row of a chunk or of a search row holds a vector. Of the form `piece` nothing is done. In the
    * caller's transaction.
    *
    * The vector is stored as the store converts one (the specification's section 17, A14: its unit vector, rounded
    * to 2-byte floats), here by PostgreSQL's arithmetic and not by the server's function, since the rows are the
    * suite's SQL: `l2_normalize` of the row's 4-byte value, which divides in 8-byte floats and rounds to a 4-byte
    * one, then the cast, which rounds that to a 2-byte one. That is the value that the index of a space of the form
    * `piece` is given for the row. */
  def settled(c: java.sql.Connection,config: Config): Unit = {
    admit(own,c.getMetaData.getURL)
    val space=EmbeddingSpaceDescriptor.from(config.embedding).id
    StoredVector.of(c,space) match {
      case Some(text: StoredVector.Text) =>
        val placed="FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation JOIN ch_index_profiles p ON p.profile=g.profile JOIN ch_sources s ON s.id=g.session_id WHERE p.embedding_space=? AND ch.embedding IS NOT NULL"
        val key="sha256(convert_to(ch.value->>'text','UTF8'))"
        Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) SELECT DISTINCT ON(s.owner,$key) s.owner,$key,l2_normalize(ch.embedding)::${text.parameter} $placed ORDER BY s.owner,$key,ch.generation,ch.ordinal,ch.id ON CONFLICT(owner,text_key) DO NOTHING",space)
        Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) SELECT ch.id,s.owner,$key $placed ON CONFLICT(chunk) DO NOTHING",space)
        Sql.exec(c,s"UPDATE ch_search_chunks sc SET embedding=NULL FROM ${text.pieces} r WHERE r.chunk=sc.id AND sc.embedding IS NOT NULL")
        Sql.exec(c,s"UPDATE ch_chunks ch SET embedding=NULL FROM ${text.pieces} r WHERE r.chunk=ch.id AND ch.embedding IS NOT NULL"); ()
      case _ => ()
    }
  }
  /** In a statement of a suite's own, the stored vector of the chunk that the row `alias` is of (a row of ch_chunks or
    * of ch_search_chunks), as the text of its type, where `stored` keeps it (SV.R5, SV.R26): of the form `piece` the
    * row's own column; of the form `text` the vector of the chunk's owner and text that the chunk's reference names,
    * NULL for a chunk without a reference. */
  def vectorText(stored: StoredVector,alias: String): String = stored match {
    case StoredVector.Piece => s"$alias.embedding::text"
    case text: StoredVector.Text => s"(SELECT v.embedding::text FROM ${text.pieces} r JOIN ${text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key WHERE r.chunk=$alias.id)"
  }
  /** The stored vector of each chunk of `generation`, as the text of its type and in the order of the chunks' places,
    * read where the form of the configured embedding space of `config` stores it (SV.R5, SV.R26): of the form `piece`
    * from the chunk's own row; of the form `text` the vector of the chunk's owner and text that the chunk's reference
    * names, and none for a chunk without a reference. In the caller's transaction. */
  def vectors(c: java.sql.Connection,config: Config,generation: UUID): List[Option[String]] =
    StoredVector.of(c,EmbeddingSpaceDescriptor.from(config.embedding).id).getOrElse(throw DomainError("test","the configured embedding space is not registered")) match {
      case StoredVector.Piece => Sql.rows(c,"SELECT ch.embedding::text FROM ch_chunks ch WHERE ch.generation=? ORDER BY ch.ordinal,ch.id",generation)(r => Option(r.getString(1)))
      case text: StoredVector.Text => Sql.rows(c,s"SELECT (SELECT v.embedding::text FROM ${text.pieces} r JOIN ${text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key WHERE r.chunk=ch.id) FROM ch_chunks ch WHERE ch.generation=? ORDER BY ch.ordinal,ch.id",generation)(r => Option(r.getString(1)))
    }
  /** The stored form of the vectors of the configured embedding space of `config`, read from the space's row on `db`:
    * what a suite gives the builders of the statements of a search by meaning, which the adapters take from the read
    * that verifies the space's descriptor (IndexProfiles.semantic). */
  def stored(db: Database,config: Config): StoredVector =
    db.transaction(StoredVector.of(_,EmbeddingSpaceDescriptor.from(config.embedding).id)).getOrElse(throw DomainError("test","the configured embedding space is not registered"))
  /** The refusal of a configuration that names another database than the runner's. */
  val foreignDatabase = s"the configuration's JDBC URL is not the one $runnerDatabase names: this fixture starts and empties only the runner's database"
  /** [[database]] for a runner that names the JDBC URL `runner` (none: the variable is unset) and whose marker
    * decides `owned` ([[owned]]). The safety interlock: a start migrates and the reset empties, so `config` is refused
    * before its database is opened unless it names that URL exactly, whatever configuration a caller builds, and
    * unless the runner made that database. */
  private[chronicle] def database(config: Config,runner: Option[String],owned: String => Boolean)(run: PostgresStore => Unit): Unit = database(config,runner,owned,None)(run)
  /** `form`: the form of the configured space that the case states; None: the one a start registers it in. */
  private def database(config: Config,runner: Option[String],owned: String => Boolean,form: Option[SpaceForm])(run: PostgresStore => Unit): Unit =
    database(config,runner,owned,form,None)(run)

  private[chronicle] final case class FileProbe(writers: PostgresFileWrites.Staging,root: java.nio.file.Path) {
    def held(id: storage.files.ObjectId): Boolean =
      java.nio.file.Files.exists(storage.files.DiskByteFixture.finalPath(root,id),java.nio.file.LinkOption.NOFOLLOW_LINKS)
  }
  private[chronicle] def fileDatabase(config: Config,form: Option[SpaceForm])(run: PostgresStore => Unit): Unit = {
    required()
    val runner=named()
    Check(runner.contains(config.jdbcUrl),"test",foreignDatabase)
    admit(own,config.jdbcUrl)
    scala.util.Using.resource(new Database(config,IndexProfileCatalog.current(config))) { sessions =>
      val gate=new PostgresFilePlacement.Gate(sessions)
      storage.files.DiskByteFixture.bound { (disk,root) =>
        scala.util.Using.resource(disk.open(root)) { bytes =>
          val writers=new PostgresFileWrites.Staging(new PostgresFileWrites.External(root,bytes),gate)
          database(config,runner,own,form,Some(FileProbe(writers,disk.path)))(run)
        }
      }
    }
  }
  private def database(config: Config,runner: Option[String],owned: String => Boolean,form: Option[SpaceForm],
      files: Option[FileProbe])(run: PostgresStore => Unit): Unit = {
    Check(runner.contains(config.jdbcUrl),"test",foreignDatabase)
    admit(owned,config.jdbcUrl)
    val catalog=IndexProfileCatalog.current(config); val db=new Database(config,catalog)
    val planting=form.filter(_!=SpaceForm.registered(config))
    try {
      db.initialize(); empty(db,config)
      planting.foreach { stated => db.transaction(planted(_,config,stated)); db.initialize(); empty(db,config) }
      db.transaction(TextVectorInvariant.watch)
      val store=new PostgresStore(config,catalog,db,new PostgresStore.Case(config,form,files))
      // A case of the accounts is taken back to what the database held before it ([[restore]]): not by [[forget]],
      // which deletes a user the case declared whether or not the database had it before. Every other case as before.
      try {
        run(store)
        // Invariant I1T when a case ends (SV.R5), of every space of the form `text` that the case left registered.
        if(!store.broke) { val broken=db.transaction(TextVectorInvariant.broken); if(broken.nonEmpty) throw new AssertionError(s"the case ended with invariant I1T of a text space broken: ${broken.mkString("; ")}") }
      } finally {
        try {
          store.close(); store.accountsHeld.fold(forget(db,config,store.declaredBeyond))(held => restore(db,config,held)); db.transaction { c => unchosen(c); registry(c,config); TextVectorInvariant.unwatch(c) }
          planting.foreach { _ => empty(db,config); db.transaction(unplanted(_,config)) }
        } finally files.foreach(_ => db.transaction { c => Sql.exec(c,"TRUNCATE ch_file_sources CASCADE"); () })
      }
    } finally db.close()
  }
  /** The tables in which a unit of the account units writes a row that [[empty]] leaves, each with the key of its
    * rows: the projection of the directory with the owners' targets (before the users they refer to), and the shared
    * account library's fingerprints, imperative accounts, identities of provider sign-in, invitations and indexing preferences. The library's
    * sessions and tokens are emptied; the security epoch only grows. */
  private val accountTables=List("ch_owner_targets" -> "owner","ch_users" -> "id","ponygirls_account_users" -> "id","ponygirls_imperative_enrollments" -> "id",
    "ponygirls_imperative_users" -> "id","ponygirls_account_identities" -> "key","ponygirls_indexing_preferences" -> "service||' '||owner_key")
  /** The rows the database held in [[accountTables]] at one moment, by their keys: a JSON array for each table. */
  final class AccountsHeld private[PostgresAdapter] (private[PostgresAdapter] val keys: List[String])
  /** What the database holds in [[accountTables]] now: read once for a case, before it does anything to the
    * accounts (PostgresStore: at its first declaration to start, or its first use of the account units or of an
    * `Auth`). */
  private[chronicle] def accountsHeld(db: Database): AccountsHeld =
    new AccountsHeld(db.transaction(c => accountTables.map((table,key) => Sql.one(c,s"SELECT coalesce(jsonb_agg($key),'[]'::jsonb)::text FROM $table")(_.getString(1)).get)))
  /** Takes back what a case that asked for the account units or for an `Auth` (ContractStore.accounts, auth) may have
    * left, so that the next case and the next suite in the database, whatever its fixture, find what a case without
    * accounts leaves. Everything the case made through the account units is deleted, whichever `Auth` it made it
    * through (the store's own, or one the case built over the units) and also what it made by the units' own
    * members, and what its own starts made before it asked: every row of [[accountTables]] that was not there
    * before the case did anything to the accounts (`held`), so an imperative account with its projection row and its
    * target, an invitation, a projection row a unit activated, a fingerprint (of a user the case declared, too: a
    * retained name), an indexing preference. A row that was there stays, also the row, the target and the
    * fingerprint of a user that the case declared again: an earlier fixture's own, which [[forget]] would delete (it
    * is not run for such a case). The store is emptied first (the sessions, the tokens and the receipts the
    * case made, and every row that refers to a user), and its own declaration is started again afterwards (its users
    * as its configuration has them, whatever the case wrote of them or a start of it declared), when no row of the
    * case is left to collide with it; then emptied again, so that no configured token is left either. A case that
    * asked for neither is sent none of these statements. */
  private def restore(db: Database,config: Config,held: AccountsHeld): Unit = {
    empty(db,config)
    db.transaction(c => accountTables.zip(held.keys).foreach { case ((table,key),keys) => Sql.exec(c,s"DELETE FROM $table WHERE $key NOT IN(SELECT jsonb_array_elements_text(?::jsonb))",keys) })
    db.initialize(); empty(db,config)
  }
  /** Takes back the users a case's starts declared beyond `config` (ContractStore.declaration) when the case ends:
    * the store emptied again, which removes every user that `config` does not declare ([[undeclared]]), so that a
    * suite that follows with a fixture of its own, which may not reset the users, finds those of the fixtures'
    * configuration alone. For a case that asked for neither the account units nor an `Auth`; one that did is taken
    * back by [[restore]]. */
  private def forget(db: Database,config: Config,users: Set[String]): Unit = if(users.nonEmpty) empty(db,config)
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = {
    required()
    Check(named().contains(config.jdbcUrl),"test",foreignDatabase)
    val catalog=IndexProfileCatalog.current(config)
    Fixtures.ownSchema(config,catalog) { (schema,_) =>
      // Do not fall back to public: the runner's database may already have another case's Chronicle tables there.
      val isolated=config.copy(jdbcUrl=s"${config.jdbcUrl}?currentSchema=$schema")
      scala.util.Using.resource(Fixtures.database(isolated,catalog)) { db =>
        run(new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,None),_ => ()),new PostgresEpochs(db))
      }
    }
  }
  def store(config: Config)(run: ContractStore => Unit): Unit = database(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ActivitySchema.seeded(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = HintSchema.seeded(seed)((provided,_) => run(provided))
  /** As `hints`, for a case that also works on the schema's database. */
  def hintsDatabase(seed: HintTestData.Seed)(run: (HintFixture,Database) => Unit): Unit = HintSchema.seeded(seed)(run)
  /** The stored head revision, through the archive's authorization. */
  def headSnapshot(archive: PostgresArchive,reader: String,id: UUID): IngestRequest = archive.db.transaction { c =>
    archive.authorized(c,reader,id)
    val revision=Sql.one(c,"SELECT revision FROM ch_sources WHERE id=?",id)(_.getInt(1)).get
    RevisionContent.request(c,RevisionContent.resolve(c,id,revision).get)
  }
}
/** [[PostgresAdapter]] with the configured embedding space of every store registered in the form `stated`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): the PostgreSQL leg of a contract suite on
  * a stated form, whichever form a start registers a space in. The Activity and the hint fixtures are the adapter's:
  * they hold no vector. */
final class PostgresFormAdapter(stated: SpaceForm) extends StoreAdapter {
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = PostgresAdapter.unstarted(config)(run)
  override def form(config: Config): SpaceForm = stated
  def store(config: Config)(run: ContractStore => Unit): Unit = PostgresAdapter.database(config,stated)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = PostgresAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = PostgresAdapter.hints(seed)(run)
}
extension (archive: PostgresArchive) {
  /** The head revision as it was stored (no production read materializes a whole revision). */
  def headSnapshot(reader: String,id: UUID): IngestRequest = PostgresAdapter.headSnapshot(archive,reader,id)
}
/** One emptied database for one case. `db` and `postgres` are for the cases that only PostgreSQL has. */
final class PostgresStore private[chronicle] (val config: Config,val catalog: IndexProfileCatalog,val db: Database,shared: PostgresStore.Case) extends ContractStore {
  /** The store of a case: the process of `config` on the case's database. */
  def this(config: Config,catalog: IndexProfileCatalog,db: Database) = this(config,catalog,db,new PostgresStore.Case(config,None))
  /** The same of a case that states the form of its store's spaces (PostgresAdapter.database with a form): the
    * configured space is of that form, and so is each space that a process beside the store, or a registration,
    * brings ([[under]], [[register]]). None: each space has the form in which a start registers one. */
  def this(config: Config,catalog: IndexProfileCatalog,db: Database,form: Option[SpaceForm]) = this(config,catalog,db,new PostgresStore.Case(config,form))
  private val fileProbe=shared.files
  private val files=fileProbe.map(_.writers)
  private def archiveOn(at: Database): PostgresArchive = files.fold(new PostgresArchive(at,config)) { writers =>
    writers.selected.archive(at,config,RevisionLayoutPolicy.production,RawStream.Policy.production,logstage.IzLogger(),writers.gate)
  }
  val postgres: PostgresArchive = archiveOn(db)
  /** Whether the case said that it leaves invariant I1T of a space of the form `text` broken on purpose
    * ([[breaking]]), to this store or to one of a process beside it: the adapter then does not assert it when the
    * case ends. */
  private[chronicle] def broke: Boolean = shared.broke
  /** A case that plants a break of I1T, or leaves one that it has asserted, says so. */
  def breaking(): Unit = shared.broke=true
  def archive: SessionArchive & SessionReads = postgres
  /** The pool of the Lost faults, once a case asked for one: archives opened afterwards work on it. */
  private var lossy=Option.empty[(LossyConnections,Database)]
  def opened(): SessionArchive = archiveOn(lossy.fold(db)(_._2))
  def failing(fault: StoreFault): FaultNames = synchronized {
    db.transaction(PostgresFaults.drop); lossy.foreach(_._1.disarm())
    fault.effect match {
      case FaultEffect.Refused => db.transaction(PostgresFaults.refuse(_,fault))
      case FaultEffect.Lost =>
        val connections=lossy.getOrElse { val created=new LossyConnections; val value=(created,Database.withFactory(config,catalog,created)); lossy=Some(value); value }._1
        connections.arm(fault)
    }
    FaultNames(classOf[ponygirls.runtime.JdbcFailure].getName,PostgresFaults.state(fault))
  }
  /** Ends the faults: the trigger of a refused one, the pool of a lost one; and the pools of the processes that the
    * case started beside its store ([[under]]). */
  def close(): Unit = try ended() finally shared.close()
  private def ended(): Unit = synchronized { try db.transaction(PostgresFaults.drop) finally lossy.foreach(_._2.close()) }
  /** ContractStore.under: a store of `declared` on this database, on a pool of its own, its start made. Its faults
    * and its pool end with the case's store. */
  def under(declared: Config): PostgresStore = beside(declared,shared.stated)
  /** [[under]] with the embedding space of `declared` registered in `form`, where it has no row yet: a process whose
    * space is of another form than the store's
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R16, SV.R22: a change between two forms). */
  def under(declared: Config,form: SpaceForm): PostgresStore = beside(declared,Some(form))
  private def beside(declared: Config,form: Option[SpaceForm]): PostgresStore = {
    Check(declared.jdbcUrl==config.jdbcUrl,"test","a process beside a store is one on the store's database")
    val executed=IndexProfileCatalog.current(declared); val pool=new Database(declared,executed)
    val process=new PostgresStore(declared,executed,pool,shared)
    shared.beside(() => try process.ended() finally pool.close())
    form.foreach(stated => db.transaction(PostgresAdapter.planting(_,declared,stated)))
    process.lifecycle.start(process.declaration(declared),_ => ())
    db.transaction(TextVectorInvariant.watch)
    process
  }
  /** ContractStore.register. As a start, it makes the tables of a space of the form `text` that it registers and
    * refuses one that had its row before it and has not all of them (StoredVector.Text.establish, the start's own
    * function; the specification's amendment A15). */
  def register(declared: Config): Unit = db.transaction { c =>
    val declaring=IndexProfileCatalog.current(declared)
    val registers=declaring.profiles.map(_.embedding.id).distinct.filter(id => StoredVector.of(c,id).isEmpty).toSet
    shared.stated.foreach(PostgresAdapter.planting(c,declared,_))
    declaring.register(c)
    declaring.profiles.foreach(profile => StoredVector.of(c,profile.embedding.id).collect { case text: StoredVector.Text => text.establish(c,registers(text.space)) })
    TextVectorInvariant.watch(c)
  }
  def run(job: UUID): UUID = db.transaction(c => Sql.one(c,"SELECT run_id FROM ch_jobs WHERE id=?",job)(_.getObject(1,classOf[UUID])).get)
  def continuations: Map[(UUID,UUID),(UUID,UUID)] = db.transaction(c => Sql.rows(c,"SELECT job_id,run_id,ended_job,ended_run FROM ch_run_continuations") { r =>
    (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID])) -> (r.getObject(3,classOf[UUID]),r.getObject(4,classOf[UUID]))
  }.toMap)
  def spaceChanges: List[EmbeddingSpaceChange.Record] = db.transaction(c => Sql.rows(c,s"SELECT ${EmbeddingSpaceChange.Record.columns} FROM ch_embedding_space_changes ORDER BY id")(EmbeddingSpaceChange.Record.read))
  val reindex: OwnerReindex = new PostgresOwnerReindex(db)
  val collectors: CollectorProgressStore = new PostgresCollectorProgressStore(db)
  val search: PostgresSearch = new PostgresSearch(db,postgres,config)
  val archiveIndex: PostgresArchiveIndex = new PostgresArchiveIndex(db,postgres,config)
  def storePublication(claim: Claim,chunks: List[IndexedChunk]): Unit = TestPublications.stored(db,claim,chunks)
  /** The stored form of the configured space, read from its row. */
  private def stored(c: java.sql.Connection): StoredVector =
    StoredVector.of(c,EmbeddingSpaceDescriptor.from(config.embedding).id).getOrElse(throw DomainError("test","the configured embedding space of the store is not registered"))
  def form: SpaceForm = db.transaction(stored) match { case StoredVector.Piece => SpaceForm.Piece; case _: StoredVector.Text => SpaceForm.Text }
  def textVectors: Set[(String,String)] = db.transaction { c =>
    stored(c) match {
      case StoredVector.Piece => Set.empty
      case text: StoredVector.Text => Sql.rows(c,s"SELECT owner,encode(text_key,'hex') FROM ${text.vectors}")(r => (r.getString(1),r.getString(2))).toSet
    }
  }
  /** ContractStore.ingestLegacy. The port's ingest of the request with a start of the domain writes every row of the
    * revision; then, in one transaction, the request's own start is put wherever a release kept a revision's start,
    * each value from the production encoder of its column: the revision's snapshot (the layout before epochs) or its
    * envelope, the metadata of its info row with the last timestamp ArchiveProjection.latest derives from the request
    * (the start itself where no message has a time and the metadata no end), and the receipt's digest of the request.
    * Nothing else a release stored depends on the start (the projection's fragments are of the other metadata values).
    * The revision's row is immutable to the product (ch_immutable_revision): the triggers are off for these
    * statements alone, which the fixture's superuser may ask. */
  def ingestLegacy(owner: String,request: IngestRequest): IngestReceipt = {
    val receipt=postgres.ingest(owner,LegacyStart.judged(request))
    val stored=SnapshotProjection(request); val latest=ArchiveProjection.latest(stored.metadata,stored.messages.iterator)
    db.transaction { c =>
      def one(rows: Int): Unit = Check(rows==1,"test",s"a legacy start is planted in one row of a table, not in $rows")
      Sql.exec(c,"SET LOCAL session_replication_role=replica")
      one(Sql.exec(c,"UPDATE ch_revisions SET snapshot=CASE WHEN epoch IS NULL THEN ?::jsonb END,envelope=CASE WHEN epoch IS NOT NULL THEN ?::jsonb END WHERE session_id=? AND revision=?",
        Wire.encode(IngestRequest.codecJson,stored).noSpaces,EpochWriter.envelope(stored),receipt.sessionId,receipt.revision))
      val (timestamp,order,times)=latest.fold(("NULL","NULL",List.empty[Sql.Param]))(time => ("?","?::numeric",List[Sql.Param](time.toString,ArchiveProjection.timestampOrder(time))))
      one(Sql.exec(c,s"UPDATE ch_revision_info SET metadata=?::jsonb,last_timestamp=$timestamp,last_timestamp_order=$order WHERE session_id=? AND revision=?",
        (List[Sql.Param](Wire.encode(Metadata.codecJson,stored.metadata).noSpaces)++times++List[Sql.Param](receipt.sessionId,receipt.revision))*))
      one(Sql.exec(c,"UPDATE ch_ingest_receipts SET digest=? WHERE owner=? AND source_key=? AND request_id=?",
        Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson,request))),owner,postgres.sourceKey(request),request.requestId))
    }
    receipt
  }
  val epochs: AccessEpochs = new PostgresEpochs(db)
  /** As the server wires it: on the view of long background work. */
  val maintenance: StorageMaintenance = files.fold(new PostgresMaintenance(db.maintenance,logstage.IzLogger()))(writers =>
    PostgresMaintenance.external(db.maintenance,logstage.IzLogger(),java.time.Clock.systemUTC(),writers,armUnnamedReclaim=false))
  /** Each call is a process's: its lifecycle is under the embedding identity the configuration declares, decided on
    * the adoption the ledger holds then, as a start reads it before it is built. */
  val lifecycle: ArchiveLifecycle = new ArchiveLifecycle {
    private def process: PostgresLifecycle = new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => ())
    def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = process.start(declaration,report)
    def reseedClaimOrder(): ClaimOrderReseed = process.reseedClaimOrder()
    def activeImperativeAccounts(): Int = process.activeImperativeAccounts()
    def imperativeAccountsSealedByAnotherKey(keyId: String): Int = process.imperativeAccountsSealedByAnotherKey(keyId)
  }
  /** The users that declarations of this case named and the configuration of the case's store does not. */
  def declaredBeyond: Set[String] = shared.declaredBeyond
  def declaration(declared: Config): ArchiveDeclaration = {
    // Before the case's first start of a declaration of its own: what the accounts' tables hold now is not the case's.
    baseline()
    shared.declared(declared)
    ArchiveDeclaration.of(declared,IndexProfileCatalog.current(declared))
  }
  private def filesHeld(c: java.sql.Connection,where: String,id: UUID): Boolean = fileProbe.exists { probe =>
    Sql.rows(c,s"SELECT object_id FROM ch_file_tails t JOIN ch_file_objects o USING(tail) WHERE $where",id)(
      r => storage.files.ObjectId.fromBytes(r.getBytes(1))).exists(probe.held)
  }
  def leftBehind(source: UUID): Int = db.transaction { c =>
    val epochs=Sql.one(c,"SELECT count(*) FROM ch_epochs WHERE session_id=?",source)(_.getInt(1)).get
    if(epochs==0 && fileProbe.nonEmpty && Sql.one(c,"SELECT tombstone FROM ch_sources WHERE id=?",source)(_.getBoolean(1)).contains(true) &&
      filesHeld(c,"t.source=?",source)) 1 else epochs
  }
  def changePiecesOriginVector(pin: ponygirls.retrieval.ManifestPin,components: String): Unit = db.transaction { c =>
    Check(Sql.exec(c,"""UPDATE pony_retrieval_mf_pieces p SET embedding=?::vector FROM pony_retrieval_mf_ranges r
      WHERE r.token=? AND r.first=0 AND p.namespace=r.namespace AND p.part=r.part AND p.slot=r.part_first""",components,pin.id)==1,
      "test","the owned fixture could not locate the first installed origin")
  }
  def retirements: Int = db.transaction(c => Sql.one(c,"SELECT (SELECT count(*) FROM ch_generation_retirements)+(SELECT count(*) FROM ch_lineage_retirements)+(SELECT count(*) FROM ch_search_retirements)")(_.getInt(1)).get)
  def searchRows: SearchRows = db.transaction(c => Sql.one(c,"SELECT (SELECT count(*) FROM ch_search_chunks),(SELECT count(*) FROM ch_lineage_tags)+(SELECT count(*) FROM ch_generation_tags t JOIN ch_generations g ON g.id=t.generation WHERE g.lineage IS NULL)")(r => SearchRows(r.getInt(1),r.getInt(2))).get)
  /** Of the search rows that hold a vector, the vector's width; and of those that have a reference in a registered
    * space of the form `text`, the width of the vector that the reference names. */
  def vectorWidths(session: UUID): Set[Int] = db.transaction { c =>
    val inRows=Sql.rows(c,s"SELECT DISTINCT ${StoredVector.Piece.dimensionsOf}(${StoredVector.Piece.column}) FROM ch_search_chunks WHERE session_id=? AND ${StoredVector.Piece.column} IS NOT NULL",session)(_.getInt(1))
    val referred=TextVectorInvariant.registered(c).filter(TextVectorInvariant.established(c,_)).flatMap { text =>
      Sql.rows(c,s"SELECT DISTINCT vector_dims(v.embedding) FROM ch_search_chunks s JOIN ${text.pieces} r ON r.chunk=s.id JOIN ${text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key WHERE s.session_id=?",session)(_.getInt(1))
    }
    (inRows++referred).toSet
  }
  def activity(view: ActivityClaimOrderView,clock: Clock): ActivityIndex = new PostgresActivity(db,clock,view)
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView,Clock) => ActivityIndex) => Unit): Unit =
    scala.util.Using.resource(new Database(config,executed))(other => run((view,clock) => new PostgresActivity(other,clock,view)))
  /** Sharing is membership of one group: a group of its own for each pair. */
  private def group(owner: String,reader: String): UUID = UUID.nameUUIDFromBytes(Json.arr(Json.fromString(owner),Json.fromString(reader)).noSpaces.getBytes(UTF_8))
  def share(owner: String,reader: String): Unit = db.transaction { c =>
    Sql.exec(c,"INSERT INTO ch_groups VALUES(?,?,'synthetic') ON CONFLICT DO NOTHING",group(owner,reader),owner)
    Sql.exec(c,"INSERT INTO ch_members VALUES(?,?),(?,?) ON CONFLICT DO NOTHING",group(owner,reader),owner,group(owner,reader),reader); ()
  }
  def revokeSharing(owner: String,reader: String): Unit = db.transaction { c => Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id=?",group(owner,reader),reader); () }
  def disable(user: String): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id=?",user); () }
  /** What the database held of the accounts before the case did anything to them (PostgresAdapter.accountsHeld):
    * read once, when the case first asks for a declaration to start ([[declaration]]), for the account units or for
    * an `Auth`, whichever comes first. So a row that the case's own starts made before it asked for the accounts (a
    * fingerprint of a user it declared and then no longer declared, which is a retained name) is the case's and not
    * the database's. A case that asks for none of the three is sent nothing. */
  private var held=Option.empty[PostgresAdapter.AccountsHeld]
  private def baseline(): Unit = synchronized { if(held.isEmpty) held=Some(PostgresAdapter.accountsHeld(db)) }
  /** Whether the case asked for the account units or for an `Auth`. Such a case leaves sessions and tokens and
    * users' rows as it wrote them, may have started other declarations and may have made accounts, invitations and
    * projection rows, through the store's `Auth`, through one it built over the units or through a unit itself: all
    * of which the fixture then takes back (PostgresAdapter.restore), to what the database held before the case. A
    * case that only started declarations is not taken back so: it is as it was before the accounts had a port. */
  private var asked=false
  def accountsHeld: Option[PostgresAdapter.AccountsHeld] = synchronized(held.filter(_ => asked))
  private val units=new PostgresAccountUnits(db)
  def accounts: AccountUnits = { synchronized { baseline(); asked=true }; units }
  private def authOn(declared: Config,jobs: JobBudget): Auth = {
    val clock=java.time.Clock.systemUTC()
    if(files.isEmpty) new Auth(db,declared,jobs,clock) else Auth.over(units,selectedMutations,declared,jobs,clock)
  }
  def auth(declared: Config): Auth = { synchronized { baseline(); asked=true }; authOn(declared,new JobBudget(JobLimits.production,java.time.Clock.systemUTC())) }
  def auth(declared: Config,jobs: JobBudget): Auth = { synchronized { baseline(); asked=true }; authOn(declared,jobs) }
  private def selectedMutations: PostgresOwnerMutations = new PostgresOwnerMutations(units,files.map(_.selected))
  def mutations: OwnerMutations = { synchronized { baseline(); asked=true }; selectedMutations }
  def receipts(owner: String): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_mutations WHERE owner=?",owner)(_.getInt(1)).get)
  /** The fixture's own statement: the row's end becomes the `now()` of this transaction, which no later transaction's
    * `now()` precedes. */
  def endInvitation(invitation: UUID): Unit = db.transaction { c =>
    Check(Sql.exec(c,"UPDATE ch_invites SET expires=now() WHERE id=?",invitation)==1,"test","no such invitation"); ()
  }
  def now: Instant = db.transaction(c => Sql.one(c,"SELECT clock_timestamp()")(_.getTimestamp(1).toInstant).get)
  /** The database's clock runs on by itself: every stored end of a lease or a hold moves back instead, and with them
    * the lease ends of the Open upload attempts and the times at which the ended ones ended. */
  def advance(duration: FiniteDuration): Unit = db.transaction { c =>
    Sql.exec(c,"UPDATE ch_jobs SET lease_until=lease_until-?*interval '1 microsecond' WHERE lease_until IS NOT NULL",duration.toMicros)
    Sql.exec(c,"UPDATE ch_jobs SET prefix_until=prefix_until-?*interval '1 microsecond' WHERE prefix_until IS NOT NULL",duration.toMicros)
    Sql.exec(c,"UPDATE ch_uploads SET expires_at=expires_at-?*interval '1 microsecond' WHERE phase='Open'",duration.toMicros)
    Sql.exec(c,"UPDATE ch_uploads SET terminal_at=terminal_at-?*interval '1 microsecond' WHERE terminal_at IS NOT NULL",duration.toMicros); ()
  }
  def uploads(config: Config,policy: UploadPolicy): UploadStore = files.fold(new PostgresUploads(db,config,policy))(writers =>
    writers.selected.uploads(db,config,policy,writers.gate))
  def uploadRecord(upload: UUID): Option[UploadRecord] =
    db.transaction(c => Sql.one(c,"SELECT attempt,phase,cleaned FROM ch_uploads WHERE id=?",upload)(r => UploadRecord(r.getInt(1),UploadPhase.parse(r.getString(2)).get,r.getBoolean(3))))
  /** The message rows past every committed count of the attempt's epoch, while the attempt owns them (`tail_upload`). */
  def stagedMessages(upload: UUID): Int = db.transaction { c =>
    val messages=Sql.one(c,"""SELECT count(*) FROM ch_uploads u JOIN ch_epochs e ON e.id=u.epoch AND e.tail_upload=u.id JOIN ch_epoch_messages m ON m.epoch=e.id
      WHERE u.id=? AND m.position>=(SELECT coalesce(max(r.message_count),0) FROM ch_revisions r WHERE r.epoch=e.id)""",upload)(_.getInt(1)).get
    if(messages==0 && fileProbe.nonEmpty && Sql.one(c,"SELECT cleaned AND phase<>'Committed' FROM ch_uploads WHERE id=?",upload)(_.getBoolean(1)).contains(true) &&
      filesHeld(c,"t.scope='Attempt' AND t.owner_id=?",upload)) 1 else messages
  }
  def liveUploads(owner: String): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_uploads WHERE owner=? AND phase='Open' AND expires_at>clock_timestamp()",owner)(_.getInt(1)).get)
  /** The sessions of this database that wait for a lock. */
  private def lockWaits(like: String): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?",like)(_.getInt(1)).get)
  /** The table whose first insert by the unit a held transaction's SHARE lock stops: every point is past the unit's
    * reads and checks and before anything of the unit can be seen by another transaction. */
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = {
    val table=point match { case UploadPoint.Open => "ch_uploads"; case UploadPoint.Part => "ch_epoch_fragments"; case UploadPoint.Commit => "ch_archive_fragments" }
    val running=new java.util.concurrent.atomic.AtomicReference[java.util.concurrent.Future[A]]()
    try db.transaction { holder =>
      Sql.exec(holder,s"LOCK TABLE $table IN SHARE MODE")
      val (_,task)=UploadHooks.started("postgres-store-held")(unit)
      running.set(task)
      Check(UploadHooks.await(lockWaits(s"INSERT INTO $table%")>0 || task.isDone) && !task.isDone,"test",s"the unit ended without reaching $point")
      meanwhile
    } catch { case failed: Throwable =>
      // The lock went with the holder's transaction: the unit ends before the case's failure is raised.
      Option(running.get).foreach(task => scala.util.Try(UploadHooks.outcome(task))); throw failed
    }
    UploadHooks.outcome(running.get)
  }
  def arriving[A](unit: => A): Arrival[A] = {
    val before=lockWaits("%")
    val (_,task)=UploadHooks.started("postgres-store-arriving")(unit)
    Check(UploadHooks.await(lockWaits("%")>before || task.isDone) && !task.isDone,"test","the arriving unit does not wait for the unit in flight")
    new Arrival(task)
  }
  def passLease(upload: UUID): Unit = {
    def passed: Boolean = db.transaction(c => Sql.one(c,"SELECT expires_at<=clock_timestamp() FROM ch_uploads WHERE id=?",upload)(_.getBoolean(1)).getOrElse(throw DomainError("test","no such upload attempt")))
    Check(UploadHooks.await(passed),"test","the attempt's lease did not pass: a case opens such an attempt with a lease of seconds")
  }
  /** The archive's own retry of the job for its owner (PostgresArchive.retry: the owner's target profile executable here,
    * then Jobs.retry), as the suites called it before they asked a store. */
  def retry(job: UUID): Unit = postgres.retry(db.transaction(c => Sql.one(c,"SELECT s.owner FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id WHERE j.id=?",job)(_.getString(1)).get),job)
  def retarget(owner: String,profile: String): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=epoch+1 WHERE owner=?",profile,owner); () }
  private def instant(r: java.sql.ResultSet,column: Int): Option[Instant] = Option(r.getObject(column,classOf[java.time.OffsetDateTime])).map(_.toInstant)
  private def flag(r: java.sql.ResultSet,column: Int): Option[Boolean] = Option(r.getObject(column,classOf[java.lang.Boolean])).map(_.booleanValue)
  private def count(r: java.sql.ResultSet,column: Int): Option[Int] = Option(r.getObject(column,classOf[java.lang.Integer])).map(_.intValue)
  private def queueRow(c: java.sql.Connection,job: UUID,lock: String): QueueRow =
    Sql.one(c,s"SELECT state,attempts,fence,lease_until,indexing_epoch,waiting_since,bulk,total_windows,completed_windows,error,transient_failures FROM ch_jobs WHERE id=?$lock",job) { r =>
      QueueRow(JobState.parse(r.getString(1)).get,r.getInt(2),r.getLong(3),instant(r,4),r.getLong(5),instant(r,6),flag(r,7),count(r,8),r.getInt(9),Option(r.getString(10)),r.getInt(11))
    }.get
  def queueRow(job: UUID): QueueRow = db.transaction(queueRow(_,job,""))
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = db.transaction { c =>
    val row=change(queueRow(c,job," FOR UPDATE"))
    // A NULL has no parameter (Sql.Param): each optional column is a placeholder or the literal.
    def optional[A](value: Option[A],placeholder: String)(param: A => Sql.Param): (String,List[Sql.Param]) = value.fold(("NULL",List.empty[Sql.Param]))(present => (placeholder,List(param(present))))
    val columns=List[(String,(String,List[Sql.Param]))]("state" -> ("?",List(row.state.toString)),"attempts" -> ("?",List(row.attempts)),"fence" -> ("?",List(row.fence)),
      "lease_until" -> optional(row.until,"?::timestamptz")(_.toString),"indexing_epoch" -> ("?",List(row.indexingEpoch)),"waiting_since" -> optional(row.waitingSince,"?::timestamptz")(_.toString),
      "bulk" -> optional(row.bulk,"?")(identity),"total_windows" -> optional(row.total,"?")(identity),"completed_windows" -> ("?",List(row.completed)),"error" -> optional(row.error,"?")(identity),
      "transient_failures" -> ("?",List(row.consecutive)))
    Sql.exec(c,s"UPDATE ch_jobs SET ${columns.map((name,value) => s"$name=${value._1}").mkString(",")} WHERE id=?",(columns.flatMap(_._2._2):+(job: Sql.Param))*); ()
  }
  def queue: QueueSnapshot = db.transaction { c =>
    val now=Sql.one(c,"SELECT clock_timestamp()")(instant(_,1).get).get
    val rows=Sql.rows(c,"""SELECT j.id,s.id,j.revision,j.profile,j.state,j.attempts,j.lease_until,j.indexing_epoch,j.total_windows,j.waiting_since,j.bulk,s.owner,s.revision,s.tombstone
      FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id""") { r =>
      QueueSnapshot.Row(ClaimRule.Job(r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getInt(3),r.getString(4),JobState.parse(r.getString(5)).get,r.getInt(6),instant(r,7),r.getLong(8),count(r,9),instant(r,10),flag(r,11)),
        r.getString(12),r.getInt(13),r.getBoolean(14))
    }
    val owners=Sql.rows(c,"SELECT u.id,u.enabled,t.profile,t.epoch FROM ch_users u JOIN ch_owner_targets t ON t.owner=u.id")(r => (r.getString(1),r.getBoolean(2),r.getString(3),r.getLong(4))).map { (id,enabled,profile,epoch) =>
      val eligibility=ChronicleIndexing.read(c,db.indexingDefaultEnabled,id)
      id -> QueueSnapshot.Owner(id,enabled,profile,epoch,eligibility.enabled,eligibility.epoch)
    }.toMap
    // The claim's statements ask the owners by `ORDER BY t.owner`, in the collation of the database: C in the lanes'
    // database (`initdb --no-locale`), where text orders by its bytes, which is the order of its code points.
    QueueSnapshot(now,rows,owners,TextOrder.codePoints)
  }
  def targetEpoch(owner: String,epoch: Long): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_owner_targets SET epoch=? WHERE owner=?",epoch,owner); () }
  def indexing(owner: String,allowed: Boolean,epoch: Long): Unit = db.transaction { c =>
    Sql.exec(c,"INSERT INTO ponygirls_indexing_preferences(service,owner_key,user_choice,admin_override,epoch) VALUES('chronicle',?,?,NULL,?) ON CONFLICT(service,owner_key) DO UPDATE SET user_choice=excluded.user_choice,admin_override=NULL,epoch=excluded.epoch",
      ponygirls.auth.IndexingPreferenceSql.ownerKey(owner),allowed,epoch); ()
  }
  /** The account's own write of the choice (IndexingPreferences.setChoice). */
  def chooseIndexing(owner: String,on: Boolean): Unit = db.transaction { c =>
    ponygirls.auth.IndexingPreferenceSql.store(c,ponygirls.auth.IndexingService.Chronicle,config.indexingPolicy).setChoice(owner,if(on) ponygirls.auth.IndexingChoice.Enable else ponygirls.auth.IndexingChoice.Disable); ()
  }
  def enable(user: String): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_users SET enabled=true WHERE id=?",user); () }
  /** The preview, at the isolation it requires, then the confirmed apply. */
  def retryFailed(owner: String): Long = {
    val plan=db.transaction { c => c.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ); RetryFailedJobs.preview(c,owner,db.indexingDefaultEnabled) }
    db.transaction(c => RetryFailedJobs(c,owner,UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true,db.indexingDefaultEnabled).retried)
  }
  /** The mutation the dashboard sends, in a browser session of the source's owner (the password of Fixtures.config's users). */
  def purge(id: UUID): Unit = {
    val owner=db.transaction(c => Sql.one(c,"SELECT owner FROM ch_sources WHERE id=?",id)(_.getString(1)).get)
    val auth=authOn(config,new JobBudget(JobLimits.production,java.time.Clock.systemUTC()))
    val identity=auth.browser(Fixtures.signIn(auth,LoginRequest(config.users.find(_.id==owner).get.login,"synthetic"))._2)
    auth.mutate(identity,ClientEnvelope(UUID.randomUUID(),Operation.Purge(id))); ()
  }
  def retire(generation: UUID): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_generations SET retired=true WHERE id=?",generation); () }
  def leftover(generation: UUID)(body: => Unit): Unit = Fixtures.leftover(db,generation)(body)
  def headSnapshot(reader: String,id: UUID): IngestRequest = if(files.isEmpty) PostgresAdapter.headSnapshot(postgres,reader,id) else {
    val (request,revision)=db.transaction { c =>
      c.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ)
      postgres.authorized(c,reader,id)
      val head=Sql.one(c,"SELECT revision FROM ch_sources WHERE id=?",id)(_.getInt(1)).get
      val stored=RevisionContent.resolve(c,id,head).get
      val (envelope,_,_)=RevisionContent.claimed(c,stored)
      val messages=stored.messages
      val transcript=Sql.rows(c,s"SELECT m.value FROM ${messages.sql} m ORDER BY m.position",messages.args*)(r =>
        Wire.decode(Message.codecJson,Sql.json(r,"value")))
      (envelope.copy(messages=transcript),head)
    }
    request.copy(files=raw(reader,id,revision).files)
  }
  def raw(reader: String,id: UUID,revision: Int): RawResult = postgres.raw(reader,id,Some(revision))
  def raws(windowBytes: Int): RawStore = new PostgresRawStore(db,postgres,config,RawStream.Policy(windowBytes,windowBytes,RawStream.maxStreams),files.map(_.selected))
  def messagesWithin(reader: String,id: UUID,offset: Int,limit: Int,view: ContentView,pageBytes: Long): MessagesResult = postgres.messages(reader,id,offset,limit,Some(view),ReadBudget.unrestricted,pageBytes)
  def job(id: UUID): JobRecord = db.transaction { c =>
    Sql.one(c,"SELECT state,attempts,error,failure_stage,transient_failures,lease_until FROM ch_jobs WHERE id=?",id) { r =>
      JobRecord(JobState.parse(r.getString(1)).get,r.getInt(2),Option(r.getString(3)),Option(r.getString(4)).map(IndexingStage.valueOf),r.getInt(5),Option(r.getTimestamp(6)).map(_.toInstant))
    }.get
  }
  def ledger(job: UUID,window: Int): List[LedgerRecord] = db.transaction(c => Sql.rows(c,"""SELECT rejection_reason,continued_kept_hash IS NOT NULL,accepted_continuations
      FROM ch_annotation_attempts WHERE job_id=? AND window_ordinal=? ORDER BY retry_epoch,attempt""",job,window) { r =>
    LedgerRecord(Option(r.getString(1)),r.getBoolean(2),Option(r.getObject(3)).map(_ => r.getInt(3)))
  })
  def partials(job: UUID): List[PartialRecord] = db.transaction(c => Sql.rows(c,"""SELECT window_ordinal,covered_fragments,continuations,array_to_string(stops,','),chain_id,attempt
      FROM ch_annotation_partials WHERE job_id=? ORDER BY run_id,retry_epoch,window_ordinal""",job) { r =>
    PartialRecord(r.getInt(1),r.getInt(2),r.getInt(3),r.getString(4).split(',').toList.map(_.toInt),r.getObject(5,classOf[UUID]),r.getInt(6))
  })
  def chainMarkers(job: UUID): List[Option[UUID]] = db.transaction(c => Sql.rows(c,"SELECT active_chain FROM ch_annotation_active_chains WHERE job_id=? ORDER BY window_ordinal",job)(r => Option(r.getObject(1,classOf[UUID]))))
  /** The job row, the ledger, partials and markers, and the accepted checkpoints. */
  def written(job: UUID): List[String] = db.transaction { c =>
    Sql.rows(c,"SELECT concat_ws('|',state,attempts,fence,error,failure_stage,transient_failures,transient_range,lease_until,completed_windows,total_windows) FROM ch_jobs WHERE id=?",job)(_.getString(1))++
      Sql.rows(c,"SELECT concat_ws('|',retry_epoch,window_ordinal,attempt,fence,rejection_reason,accepted_continuations,continued_kept_hash,chain_id) FROM ch_annotation_attempts WHERE job_id=? ORDER BY 1",job)(_.getString(1))++
      Sql.rows(c,"SELECT row_to_json(p)::text FROM ch_annotation_partials p WHERE job_id=? ORDER BY 1",job)(_.getString(1))++
      Sql.rows(c,"SELECT row_to_json(m)::text FROM ch_annotation_active_chains m WHERE job_id=? ORDER BY 1",job)(_.getString(1))++
      Sql.rows(c,"SELECT concat_ws('|',stage,window_ordinal,part,output_hash) FROM ch_index_checkpoints WHERE job_id=? ORDER BY 1",job)(_.getString(1))
  }
  def failureStage(job: UUID): Option[IndexingStage] = db.transaction(c => Sql.one(c,"SELECT failure_stage FROM ch_jobs WHERE id=?",job)(r => Option(r.getString(1)).map(IndexingStage.valueOf)).flatten)
  def acceptedParts(job: UUID,stage: IndexingStage): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND stage=?",job,stage.toString)(_.getInt(1)).get)
  def references(job: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = db.transaction(c => Sql.rows(c,"""SELECT r.stage,r.window_ordinal,r.part,r.source_job,r.source_window,r.source_part
      FROM ch_index_checkpoint_refs r JOIN ch_jobs j ON j.id=r.job_id AND j.run_id=r.run_id WHERE r.job_id=?""",job) { r =>
    (IndexingStage.valueOf(r.getString(1)),r.getInt(2),r.getInt(3)) -> (r.getObject(4,classOf[UUID]),r.getInt(5),r.getInt(6))
  }.toMap)
  def references(job: UUID,run: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = db.transaction(c => Sql.rows(c,"SELECT stage,window_ordinal,part,source_job,source_window,source_part FROM ch_index_checkpoint_refs WHERE job_id=? AND run_id=?",job,run) { r =>
    (IndexingStage.valueOf(r.getString(1)),r.getInt(2),r.getInt(3)) -> (r.getObject(4,classOf[UUID]),r.getInt(5),r.getInt(6))
  }.toMap)
  def resumeHint(job: UUID): Option[String] = db.transaction(c => Sql.one(c,"SELECT transient_range::text FROM ch_jobs WHERE id=?",job)(r => Option(r.getString(1))).flatten)
  def staged(job: UUID): Option[UUID] = db.transaction(c => Sql.one(c,"SELECT st.generation FROM ch_staged_generations st JOIN ch_jobs j ON j.id=st.job_id AND j.run_id=st.run_id WHERE st.job_id=?",job)(_.getObject(1,classOf[UUID])))
  def evidence(job: UUID): WorkerEvidence = db.transaction { c =>
    val claims=Sql.one(c,"SELECT attempts FROM ch_jobs WHERE id=?",job)(_.getInt(1)).get
    Sql.one(c,"SELECT count(*),count(rejection_reason) FROM ch_annotation_attempts WHERE job_id=?",job)(r => WorkerEvidence(claims,r.getInt(1),r.getInt(2))).get
  }
}
object PostgresStore {
  /** What the stores of one case share, the case's own and those of the processes it started beside it
    * (ContractStore.under): the users that their declarations named beyond the configuration `own` of the case's
    * store, which the adapter takes back when the case ends; and what ends each of those processes (its faults, its
    * pool), run when the case's store is closed. */
  private[chronicle] final class Case(own: Config,val stated: Option[SpaceForm],val files: Option[PostgresAdapter.FileProbe]) {
    def this(own: Config,stated: Option[SpaceForm]) = this(own,stated,None)
    @volatile var broke=false
    private val beyond=scala.collection.mutable.Set.empty[String]
    private val endings=scala.collection.mutable.ListBuffer.empty[() => Unit]
    def declaredBeyond: Set[String] = synchronized(beyond.toSet)
    def declared(config: Config): Unit = synchronized { beyond++=config.users.map(_.id).filterNot(own.users.map(_.id).toSet); () }
    def beside(end: () => Unit): Unit = synchronized { endings+=end; () }
    /** Every process ended, each whatever the one before it raised; the first failure is raised afterwards. */
    def close(): Unit = {
      val open=synchronized { val all=endings.toList; endings.clear(); all }
      val failed=open.flatMap(end => try { end(); None } catch { case failure: Throwable => Some(failure) })
      failed.headOption.foreach(throw _)
    }
  }
}
/** The faults PostgreSQL raises for a case (ContractStore.failing). A refused one is a row trigger on the table the
  * operation writes that raises the SQLSTATE with which PostgreSQL ends a statement for the class, counted by a sequence
  * (a sequence is not rolled back with the statement); a lost one is a connection that commits and then fails
  * ([[LossyConnections]]). Either way the failure reaches the caller through the driver, the runtime and the boundary of
  * the production adapters. */
private object PostgresFaults {
  /** The SQLSTATE of a refused statement of each class; of a lost reply the driver's state, if it gives one. The classes
    * without one are the runtime's and the adapter's own (a closing runtime, a deadline's try, a job's leftover staging):
    * no statement of these operations ends with them. */
  def state(fault: StoreFault): Option[String] = (fault.effect,fault.failureClass) match {
    // A part of a publication is refused whole: a lost reply is told by the statement's text alone, which names no part.
    case (FaultEffect.Lost,_) if StoreOperation.staged(fault.operation) => throw DomainError("test",s"PostgreSQL loses no reply of ${fault.operation}")
    case (_,StorageFailureClass.Unavailable) => Some("08006")
    case (FaultEffect.Lost,StorageFailureClass.Fault) => None
    case (FaultEffect.Refused,StorageFailureClass.Fault) => Some("XX000")
    case (FaultEffect.Refused,StorageFailureClass.Overloaded) => Some("53300")
    case (FaultEffect.Refused,StorageFailureClass.DeadlineExceeded) => Some("57014")
    case (FaultEffect.Refused,StorageFailureClass.LockTimeout) => Some("55P03")
    case _ => throw DomainError("test",s"PostgreSQL ends no statement of ${fault.operation} ${fault.effect} with ${fault.failureClass}")
  }
  /** The rows a hold's record writes, held or terminal: the claim's Running job under its fence, with a count (`fail`
    * records none). */
  private val held="OLD.state='Running' AND NEW.state IN('Queued','Failed') AND NEW.fence=OLD.fence AND NEW.transient_failures>0"
  /** The statement of each operation: its table, its event and the rows it writes. */
  private def statement(operation: StoreOperation): (String,String,Option[String]) = operation match {
    case StoreOperation.Claim => ("ch_jobs","UPDATE",Some("NEW.state='Running' AND NEW.fence<>OLD.fence"))
    case StoreOperation.Fail => ("ch_jobs","UPDATE",Some("OLD.state='Running' AND NEW.state IN('Queued','Failed') AND NEW.error IS NOT NULL AND NEW.lease_until IS NULL AND NEW.fence=OLD.fence AND NEW.transient_failures=0"))
    case StoreOperation.HoldTransient => ("ch_jobs","UPDATE",Some(s"$held AND NEW.error='${Jobs.transientCode}'"))
    case StoreOperation.HoldProvider => ("ch_jobs","UPDATE",Some(s"$held AND NEW.error<>'${Jobs.transientCode}'"))
    case StoreOperation.ReserveAnnotation => ("ch_annotation_attempts","INSERT",None)
    case StoreOperation.RejectAnnotation => ("ch_annotation_attempts","UPDATE",Some("OLD.rejection_reason IS NULL AND NEW.rejection_reason IS NOT NULL AND NEW.continued_kept_hash IS NULL"))
    // The parts of a publication: the statement that inserts the row of that ordinal ends its part's transaction.
    case StoreOperation.StagePassages(ordinal) => ("ch_problem_passages","INSERT",Some(s"NEW.ordinal=$ordinal"))
    case StoreOperation.StagePieces(ordinal) => ("ch_chunks","INSERT",Some(s"NEW.ordinal=$ordinal"))
    case StoreOperation.SearchEntries(ordinal) => ("ch_search_chunks","INSERT",Some(s"NEW.ordinal=$ordinal"))
  }
  /** The text with which each operation's statement starts, for a connection that only sees SQL. */
  def starts(operation: StoreOperation)(sql: String): Boolean = operation match {
    case StoreOperation.Claim => sql.startsWith("UPDATE ch_jobs SET state='Running'")
    case StoreOperation.Fail => sql.startsWith("UPDATE ch_jobs SET state=CASE WHEN attempts>=")
    case StoreOperation.ReserveAnnotation => sql.startsWith("INSERT INTO ch_annotation_attempts(")
    case StoreOperation.RejectAnnotation => sql.startsWith("UPDATE ch_annotation_attempts SET rejection_reason=?") && !sql.startsWith("UPDATE ch_annotation_attempts SET rejection_reason=?,")
    case StoreOperation.HoldTransient => sql.startsWith("UPDATE ch_jobs SET state='Queued',attempts=attempts-1,error=?") || sql.startsWith("UPDATE ch_jobs SET state='Failed',attempts=attempts-1,lease_until=NULL,error=?")
    case StoreOperation.HoldProvider => sql.startsWith("UPDATE ch_jobs SET state='Queued',attempts=attempts-?,error=?") || sql.startsWith("UPDATE ch_jobs SET state='Failed',lease_until=NULL,attempts=attempts-?,error=?")
    case StoreOperation.StagePassages(_) | StoreOperation.StagePieces(_) | StoreOperation.SearchEntries(_) => false
  }
  def drop(c: java.sql.Connection): Unit = { Sql.exec(c,"DROP FUNCTION IF EXISTS ch_test_fault() CASCADE"); Sql.exec(c,"DROP SEQUENCE IF EXISTS ch_test_faults"); () }
  def refuse(c: java.sql.Connection,fault: StoreFault): Unit = {
    val (table,event,rows)=statement(fault.operation); val sqlState=state(fault).get
    Check(sqlState.matches("[0-9A-Z]{5}") && fault.times>=0,"test","invalid fault")
    Sql.exec(c,"CREATE SEQUENCE ch_test_faults")
    Sql.exec(c,s"CREATE FUNCTION ch_test_fault() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN IF nextval('ch_test_faults')<=${fault.times} THEN RAISE EXCEPTION 'synthetic storage fault' USING ERRCODE='$sqlState'; END IF; RETURN NEW; END $$$$")
    Sql.exec(c,s"CREATE TRIGGER ch_test_fault BEFORE $event ON $table FOR EACH ROW ${rows.fold("")(condition => s"WHEN ($condition) ")}EXECUTE FUNCTION ch_test_fault()"); ()
  }
}
/** A pool's logins for the Lost faults: a transaction that prepared the armed operation's statement commits, and then its
  * COMMIT fails as if the reply were lost (with the SQLSTATE of the fault's class, if the driver gives one for it). */
private final class LossyConnections extends ponygirls.runtime.JdbcConnectionFactory {
  @volatile private var armed=Option.empty[StoreFault]
  private val left=new java.util.concurrent.atomic.AtomicInteger(0)
  def arm(fault: StoreFault): Unit = { PostgresFaults.state(fault); left.set(fault.times); armed=Some(fault) }
  def disarm(): Unit = armed=None
  def open(url: String,properties: java.util.Properties): java.sql.Connection = {
    val c=java.sql.DriverManager.getConnection(url,properties); val wrote=new java.util.concurrent.atomic.AtomicBoolean(false)
    java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
      def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        if(method.getName=="prepareStatement") args.headOption.foreach { case sql: String => if(armed.exists(fault => PostgresFaults.starts(fault.operation)(sql))) wrote.set(true); case _ => () }
        val result=try method.invoke(c,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        if(args.isEmpty && (method.getName=="commit" || method.getName=="rollback")) {
          val lost=wrote.getAndSet(false) && method.getName=="commit" && armed.exists(_ => left.getAndUpdate(count => math.max(0,count-1))>0)
          if(lost) throw PostgresFaults.state(armed.get).fold(new java.sql.SQLException("the reply to the commit was lost"))(state => new java.sql.SQLException("the reply to the commit was lost",state))
        }
        result
      }
    }).asInstanceOf[java.sql.Connection]
  }
}
/** A schema of its own in the owned database with the tables Activity reads, created by this DDL and not by the migrations,
  * holding `seed`'s rows; dropped afterwards. */
private object ActivitySchema {
  import ActivityTestData.*
  def seeded(seed: Seed)(f: ActivityIndex => Unit): Unit = {
    PostgresAdapter.required()
    val config=Fixtures.config(); val admin=Fixtures.database(config,IndexProfileCatalog.current(config))
    val schema="activity_test_"+UUID.randomUUID().toString.replace("-","")
    admin.transaction(c => Sql.exec(c,s"CREATE SCHEMA $schema"))
    try {
      val separator=if(config.jdbcUrl.contains("?")) "&" else "?"
      val db=Fixtures.database(config.copy(jdbcUrl=config.jdbcUrl+separator+"currentSchema="+schema),IndexProfileCatalog.current(config.copy(jdbcUrl=config.jdbcUrl+separator+"currentSchema="+schema)))
      db.transaction { c =>
        val ddl="""CREATE TABLE ch_users(id text PRIMARY KEY,login text UNIQUE NOT NULL,enabled boolean NOT NULL,credential text NOT NULL);
          CREATE TABLE ch_sources(id uuid PRIMARY KEY,owner text REFERENCES ch_users(id),source_key text NOT NULL,revision integer NOT NULL,published uuid,tombstone boolean NOT NULL,UNIQUE(owner,source_key));
          CREATE TABLE ch_revisions(session_id uuid REFERENCES ch_sources(id),revision integer,snapshot jsonb NOT NULL,PRIMARY KEY(session_id,revision));
          CREATE TABLE ch_revision_info(session_id uuid,revision integer,metadata jsonb NOT NULL,source jsonb NOT NULL,completion text NOT NULL,redacted boolean NOT NULL,last_timestamp text,last_timestamp_order numeric,message_count integer NOT NULL,PRIMARY KEY(session_id,revision),FOREIGN KEY(session_id,revision) REFERENCES ch_revisions(session_id,revision) ON DELETE CASCADE);
          CREATE TABLE ch_generations(id uuid PRIMARY KEY,session_id uuid,revision integer,profile text);
          CREATE TABLE ch_jobs(id uuid PRIMARY KEY,session_id uuid REFERENCES ch_sources(id),revision integer NOT NULL,profile text NOT NULL,state text NOT NULL,attempts integer NOT NULL,fence bigint NOT NULL,lease_until timestamptz,error text,completed_windows integer NOT NULL,total_windows integer,failure_stage text,indexing_epoch bigint NOT NULL DEFAULT 0,UNIQUE(session_id,revision,profile));
          CREATE TABLE ch_security_epoch(singleton boolean PRIMARY KEY,indexing_revision bigint NOT NULL);
          INSERT INTO ch_security_epoch VALUES(true,0);
          CREATE TABLE ch_collector_progress(owner text REFERENCES ch_users(id),collector_id text,sequence bigint NOT NULL CHECK(sequence>0),report jsonb NOT NULL,received_at timestamptz NOT NULL,PRIMARY KEY(owner,collector_id));
          CREATE TABLE ch_groups(id uuid PRIMARY KEY,owner text REFERENCES ch_users(id),name text NOT NULL);
          CREATE TABLE ch_members(group_id uuid REFERENCES ch_groups(id),user_id text REFERENCES ch_users(id),PRIMARY KEY(group_id,user_id));"""
        scala.util.Using.resource(c.createStatement())(_.execute(ddl))
        ponygirls.auth.IndexingPreferenceSql.initialize(c)
        scala.util.Using.resource(getClass.getResourceAsStream("/007_owner_profiles.sql")) { stream =>
          val sql=scala.util.Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString)
          scala.util.Using.resource(c.createStatement())(_.execute(sql))
        }
        // The registry as migration 044 leaves it: with the form of a space.
        Sql.exec(c,"ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text NOT NULL DEFAULT 'piece' CHECK(vector_form IN('piece','text'))")
        db.profiles.register(c)
        List("a","b","c").foreach(owner => Sql.exec(c,"INSERT INTO ch_users VALUES(?,?,?,'synthetic')",owner,owner,!seed.disabled.contains(owner)))
        Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile) SELECT id,? FROM ch_users",target)
        Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'a','shared')",id(1000))
        List("a","b").foreach(owner => Sql.exec(c,"INSERT INTO ch_members VALUES(?,?)",id(1000),owner))
        seed.heads.foreach { h =>
          Sql.exec(c,"INSERT INTO ch_sources VALUES(?,?,?,?,NULL,?)",h.id,h.owner,h.id.toString,h.revision,h.tombstone)
          (1 to h.revision).foreach { revision =>
            Sql.exec(c,"INSERT INTO ch_revisions VALUES(?,?,?::jsonb)",h.id,revision,"{\"notAnIngestRequest\":true,\"files\":[\"must not decode snapshots\"]}")
            val metadataJson=Wire.encode(Metadata.codecJson,metadata(h,revision)).noSpaces
            val sourceJson=Wire.encode(SourceIdentity.codecJson,source(h,revision)).noSpaces
            val at=activity(h,revision)
            val timestamp=at.fold("NULL")(_ => "?")
            val numeric=at.fold("NULL")(_ => "?::numeric")
            val params=List[Sql.Param](h.id,revision,metadataJson,sourceJson)++at.toList.flatMap(t => List[Sql.Param](t.toString,ArchiveProjection.timestampOrder(t)))
            Sql.exec(c,s"INSERT INTO ch_revision_info VALUES(?,?,?::jsonb,?::jsonb,'Quiescent',false,$timestamp,$numeric,0)",params*)
          }
        }
        seed.jobs.foreach { j =>
          val i=j.info
          val lease=j.lease.fold("NULL")(_ => "?::timestamptz")
          val error=i.error.fold("NULL")(_ => "?")
          val windows=i.totalWindows.fold("NULL")(_ => "?")
          val params=List[Sql.Param](i.id,i.sessionId,i.revision,j.profile,i.state.toString,i.attempts)++j.lease.map(_.toString).toList++i.error.toList++List[Sql.Param](i.completedWindows)++i.totalWindows.toList
          Sql.exec(c,s"INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,fence,lease_until,error,completed_windows,total_windows) VALUES(?,?,?,?,?,?,1,$lease,$error,?,$windows)",params*)
        }
        seed.reports.foreach { r => Sql.exec(c,"INSERT INTO ch_collector_progress VALUES(?,?,?,?::jsonb,?::timestamptz)",r.owner,r.value.collectorId,r.value.sequence,Wire.encode(CollectorProgressUpdate.codecJson,r.value).noSpaces,r.received.toString) }
      }
      try f(new PostgresActivity(db,Clock.fixed(seed.observedAt,ZoneOffset.UTC))) finally db.close()
    } finally try admin.transaction(c => Sql.exec(c,s"DROP SCHEMA $schema CASCADE")) finally admin.close()
  }
}
/** A schema of its own in the owned database with the migrations' tables and `seed`'s rows, written without the archive
  * (revisions have no content); dropped afterwards. */
private object HintSchema {
  import HintTestData.*
  def seeded(seed: Seed)(f: (HintFixture,Database) => Unit): Unit = {
    PostgresAdapter.required()
    val base=Fixtures.config()
    val config=base.copy(users=seed.users.zipWithIndex.map { case (id,n) => UserConfig(id,"hint-login-"+n,base.users.head.passwordHashFile,true,false) })
    val admin=Fixtures.database(config,IndexProfileCatalog.current(config))
    val schema="hint_test_"+UUID.randomUUID().toString.replace("-","")
    admin.transaction { c => Sql.exec(c,"CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public"); Sql.exec(c,"CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public"); Sql.exec(c,s"CREATE SCHEMA $schema") }
    try {
      val separator=if(config.jdbcUrl.contains("?")) "&" else "?"
      val scoped=config.copy(jdbcUrl=config.jdbcUrl+separator+"currentSchema="+schema+",public")
      val db=Fixtures.database(scoped,IndexProfileCatalog.current(scoped)); db.initialize()
      def revision(c: java.sql.Connection,id: UUID,value: Revision): Unit = {
        Sql.exec(c,"INSERT INTO ch_revisions VALUES(?,?,?::jsonb)",id,value.number,"{\"mustNotDecodeRawSnapshot\":true}")
        Sql.exec(c,"INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,last_timestamp,last_timestamp_order,message_count,lexical_version) VALUES(?,?,?::jsonb,?::jsonb,'Quiescent',false,?,?::numeric,0,1)",id,value.number,Wire.encode(Metadata.codecJson,value.metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,value.source).noSpaces,value.time,ArchiveProjection.timestampOrder(Instant.parse(value.time)))
      }
      def setSharing(reader: String,owner: String,enabled: Boolean): Unit = db.transaction { c =>
        val group=UUID.nameUUIDFromBytes(Json.arr(Json.fromString(reader),Json.fromString(owner)).noSpaces.getBytes(UTF_8))
        Sql.exec(c,"DELETE FROM ch_groups WHERE id=?",group)
        if(enabled) { Sql.exec(c,"INSERT INTO ch_groups VALUES(?,?,?)",group,owner,"synthetic hint sharing"); Sql.exec(c,"INSERT INTO ch_members VALUES(?,?),(?,?)",group,reader,group,owner) }
      }
      def putReport(owner: String,collector: String): Unit = db.transaction { c =>
        val value=CollectorProgressUpdate(collector,1,id(1000),CollectorPhase.Idle,now.toString,CollectorCounters(0,0,0,0,0,0,0,0,0,0,0,0,0),0,0,None,None)
        Sql.exec(c,"INSERT INTO ch_collector_progress(owner,collector_id,sequence,report,received_at) VALUES(?,?,1,?::jsonb,?::timestamptz) ON CONFLICT(owner,collector_id) DO UPDATE SET report=excluded.report,received_at=excluded.received_at",owner,collector,Wire.encode(CollectorProgressUpdate.codecJson,value).noSpaces,now.toString)
      }
      db.transaction { c =>
        Sql.exec(c,"UPDATE ch_owner_targets SET profile=?",target)
        seed.disabled.foreach(user => Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id=?",user))
        seed.heads.foreach { head =>
          Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,tombstone) VALUES(?,?,?,?,?)",head.id,head.owner,head.id.toString,head.current.number,head.tombstone)
          head.revisions.foreach(revision(c,head.id,_))
          if(head.publishedTags.nonEmpty) {
            val generation=UUID.randomUUID()
            Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) VALUES(?,?,?,?,'ContextAwareProblems')",generation,head.id,1,target)
            Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,head.id)
            head.publishedTags.foreach(tag => Sql.exec(c,"INSERT INTO ch_generation_tags VALUES(?,?)",generation,tag))
          }
        }
        seed.jobs.foreach { job => Sql.exec(c,"INSERT INTO ch_jobs(id,session_id,revision,profile,state,error) VALUES(?,?,?,?,'Failed',?)",job.id,job.session,job.revision,job.profile,job.reason) }
      }
      seed.shared.foreach { case (reader,owner) => setSharing(reader,owner,true) }
      seed.reports.foreach(r => putReport(r.owner,r.collector))
      val provided=new HintFixture {
        private val archive=new PostgresArchive(db,scoped)
        val index: ExpressionHintIndex = new PostgresExpressionHintIndex(db,archive,Clock.fixed(now,ZoneOffset.UTC))
        def ingest(owner: String,request: IngestRequest): IngestReceipt = archive.ingest(owner,request)
        def sharing(reader: String,owner: String,enabled: Boolean): Unit = setSharing(reader,owner,enabled)
        def enabled(user: String,value: Boolean): Unit = db.transaction(c => { Sql.exec(c,"UPDATE ch_users SET enabled=? WHERE id=?",value,user); () })
        def purge(id: UUID): Unit = db.transaction(c => { Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",id); () })
        def append(id: UUID,project: String): Unit = db.transaction { c =>
          val head=seed.heads.find(_.id==id).get
          val next=head.current.copy(number=head.current.number+1,metadata=head.current.metadata.copy(project=Some(project)))
          revision(c,id,next); Sql.exec(c,"UPDATE ch_sources SET revision=? WHERE id=?",next.number,id); ()
        }
        def report(owner: String,collector: String): Unit = putReport(owner,collector)
        def target(owner: String,profile: String): Unit = db.transaction(c => { Sql.exec(c,"UPDATE ch_owner_targets SET profile=? WHERE owner=?",profile,owner); () })
      }
      try f(provided,db) finally db.close()
    } finally try admin.transaction(c => { Sql.exec(c,s"DROP SCHEMA $schema CASCADE"); () }) finally admin.close()
  }
}

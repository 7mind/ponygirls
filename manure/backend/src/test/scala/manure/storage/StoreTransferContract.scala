package manure.storage

import cats.effect.{ExitCode,IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.time.{Clock,Instant}
import java.sql.Connection
import scala.concurrent.Future
import manure.*
import manure.storage.postgres.PostgresTransfer
import io.circe.Json
import io.circe.syntax.*
import ponygirls.auth.{AccountSession,AttemptLimiter}
import ponygirls.auth.sso.{IdentityKey,ProviderName}
import ponygirls.retrieval.{EmbeddingManifest,EmbeddingSpace,ManifestSource}
import ponygirls.retrieval.postgres.{ManureLegacyCutoverCorpus as Historical,RetrievalTables}
import ponygirls.runtime.JdbcDatabase
import ponygirls.storage.Files as PayloadFiles

private[manure] object TransferPostgresFixture:
  type Source = Resource[IO,(Config,String,String)]
  type Identities = java.util.concurrent.atomic.AtomicReference[Map[String,Long]]
  type Tracked = Resource[IO,(Config,String,String,Option[Identities])]
  def sources: Vector[(String,Source)] = trackedSources.map { (name,r) => name -> r.map((c,t,o,_) => (c,t,o)) }
  def trackedSources: Vector[(String,Tracked)] =
    if sys.env.contains("PONYGIRLS_OWNED_FIXTURE_ROOT") then Vector("role schema" -> owned)
    else Vector("public" -> BackendFixture.configuration,"role schema" -> BackendFixture.configurationInRoleSchema)
      .map((name,r) => name -> r.map((c,t,o) => (c,t,o,None)))

  private def owned: Tracked = ownedWith((binding,_) => binding.migrate())

  private[manure] def ownedWith(migrate: (PostgresRootBinding,JdbcDatabase) => IO[Unit]): Tracked =
    for
      section <- Resource.eval(IO.blocking(descriptor))
      temp <- BackendFixture.temporary
      token <- Resource.eval(IO(SecretCodec.token()))
      other <- Resource.eval(IO(SecretCodec.token()))
      config <- Resource.eval(IO.blocking {
        val _ = BackendFixture.config(temp,section.hcursor.get[String]("jdbcUrl").toOption.get,token,other,21474836480L)
        val path = temp.resolve("config.json")
        val base = CurrentWire.parse(Files.readString(path))
        Files.writeString(path,base.mapObject(_.add("database",section)).noSpaces)
        Config.load(path)
      })
      // No idle fixture session may remain open during the test's root-identity commands.
      known <- Resource.make(prepare(config,migrate).map(new Identities(_))) { known =>
        JdbcDatabase.resource(config.database).use(_.transaction(c => cleanup(c,known.get)))
      }
    yield (config,token,other,Some(known))

  private def prepare(config: Config,migrate: (PostgresRootBinding,JdbcDatabase) => IO[Unit]): IO[Map[String,Long]] = JdbcDatabase.resource(config.database).use { db =>
    val search = new PostgresSearch(PostgresSearch.ledger,config.indexingPolicy,new SearchProjection(config))
    search.open(None)
    val transactions = new JdbcTransactions:
      def transaction[A](work: Connection => A): IO[A] = db.transaction(work)
    val binding = new PostgresRootBinding(db,transactions,search)
    db.transaction(c => require(PostgresTransfer.layout(c).relations.isEmpty,"transfer requires an empty owned source")) *>
      // Establish the table identities with the product bootstrap, without claiming a filesystem root.
      migrate(binding,db) *> binding.initialize(_ => ()) *> db.transaction { c =>
        val layout = PostgresTransfer.layout(c)
        require(layout.missing.isEmpty && layout.unexpected.isEmpty,"bootstrap did not establish the owned source")
        layout.relations
      }
  }

  /** Replace the owned Direct donor only. Keep the finalizer's original OIDs for every other relation;
    * hand it the OIDs of the historical retrieval objects created in this committed transaction. */
  def historical(db: JdbcDatabase,known: Option[Identities],install: Connection => Unit): IO[Unit] = IO.uncancelable { _ =>
    db.transaction { c =>
      val schema=Jdbc.rows(c,"SELECT quote_ident(current_schema())")(_.getString(1)).head
      val names=RetrievalTables.names.map(n => s"$schema.$n")
      val old=PostgresTransfer.layout(c).relations.filter((name,_) => names(name))
      require(old.keySet==names && known.forall(k => old.forall((n,id) => k.get.get(n).contains(id))),"not the owned retrieval donor")
      install(c)
      val made=PostgresTransfer.layout(c).relations.filter((name,_) => names(name))
      names -> made
    }.flatMap { (names,made) => IO(known.foreach(k => k.set((k.get -- names) ++ made))) }
  }

  private[manure] def cleanup(c: Connection,known: Map[String,Long]): Unit =
    val layout = PostgresTransfer.layout(c)
    require(layout.unexpected.isEmpty,"unexpected table in owned source")
    val rootReceipt = "manure.root_identity_migrations"
    val retirement = "manure.store_retirement"
    // These two tables are created only within their product commands; prove their installed guards or receipt.
    val newTables = layout.relations.filterNot((table,oid) => known.get(table).contains(oid)).keySet
    require(newTables.forall {
      case `retirement` => layout.tables.subsetOf(layout.guarded)
      case `rootReceipt` => PostgresRootSql.read(c).nonEmpty
      case _ => false
    },"unrecognized relation in owned source")
    if layout.views.nonEmpty then Jdbc.exec(c,s"DROP VIEW ${layout.views.toVector.sorted.mkString(",")}")
    if layout.tables.nonEmpty then
      Jdbc.exec(c,s"DROP TABLE ${layout.tables.toVector.sorted.mkString(",")}")
      val schema = Jdbc.rows(c,"SELECT quote_ident(current_schema())")(_.getString(1)).head
      Jdbc.exec(c,s"DROP FUNCTION ${RetrievalTables.functions.map(name => s"$schema.$name").mkString(",")}")
    if newTables(retirement) then Jdbc.exec(c,"DROP FUNCTION manure.manure_store_retired()")
    if newTables(rootReceipt) then Jdbc.exec(c,"DROP FUNCTION manure.manure_root_identity_immutable()")

  private def descriptor: Json =
    def refuse: Nothing = throw new IllegalStateException("transfer tests require the owned PostgreSQL fixture")
    val root = Path.of(sys.env.getOrElse("PONYGIRLS_OWNED_FIXTURE_ROOT",refuse))
    if !root.isAbsolute || root.toRealPath() != root || !root.getFileName.toString.startsWith("ponygirls-owned-pg-") ||
      Files.readString(root.resolve(".owned-test-only")) != "ponygirls-owned-test-v1\n" then refuse
    val policy = CurrentWire.parse(Files.readString(root.resolve("provider.json"))).hcursor
    val port = policy.get[Int]("port").getOrElse(refuse)
    val state = root.resolve("cluster")
    if !policy.get[String]("stateDirectory").contains(state.toString) then refuse
    val pid = Files.readAllLines(state.resolve("data/postmaster.pid"))
    if pid.size() < 4 || pid.get(3) != port.toString || !ProcessHandle.of(pid.get(0).toLong).isPresent then refuse
    val expected = policy.downField("databases").downField("manure")
    val name = expected.get[String]("name").getOrElse(refuse)
    val user = expected.get[String]("user").getOrElse(refuse)
    val password = expected.get[String]("passwordFile").getOrElse(refuse)
    val section = CurrentWire.parse(sys.env.getOrElse("PONYGIRLS_TEST_DATABASE_MANURE",refuse))
    val c = section.hcursor
    if !c.get[String]("jdbcUrl").contains(s"jdbc:postgresql://127.0.0.1:$port/$name") || !c.get[String]("user").contains(user) ||
      !c.get[String]("passwordFile").contains(password) || !Path.of(password).toRealPath().startsWith(root) then refuse
    section

/** Protocol probes for the two cut-overs. Only the cursors are mutable; the snapshots are supplied by each case. */
final class TransferCutoverMemorySuite extends munit.FunSuite:
  private val origin = "1" * 64
  private val destination = "e" * 64
  private val verified = TransferFence(37L,Some("snapshot"),Some(18L))
  private case object Interrupted extends RuntimeException
  private final case class Progress(retired: Option[ImportSource],mark: Option[ImportMarker],payload: PayloadProgress)
  private val empty = Progress(None,None,PayloadProgress.initial)

  private final class Probe(progress: cats.effect.Ref[IO,Progress],before: ExportView,after: ExportView,
    confirm: IO[Unit],write: PayloadChange => IO[Unit]):
    val source: StoreRetirement = new StoreRetirement:
      def exporting[A](work: ExportView => IO[A]) = work(before)
      def freeze(prepare: (String,Option[ImportSource],ExportView,Artifact => UploadBudget) => IO[ImportSource]) =
        progress.get.flatMap(p => prepare(origin,p.retired,before,_ => UploadBudget(0L,0L,true,0L)))
          .flatTap(source => progress.update(_.copy(retired=Some(source))))

    val target: PayloadStoreImport = new PayloadStoreImport:
      def state = progress.get.map(_.mark.fold[ImportState](ImportState.Empty)(ImportState.Present(_)))
      def validateArtifact(artifact: Artifact,receipts: Long) = ()
      def begin(source: ImportSource) = progress.update { p =>
        assertEquals(p.mark,None)
        p.copy(mark=Some(ImportMarker(source,ImportMarker.initial,false)))
      }
      def confirmReservation(source: ImportSource) = progress.get.flatMap { p =>
        assertEquals(p.mark.map(_.source),Some(source))
        confirm
      }
      def take(mark: ImportMarker,page: TransferPage) = progress.update { p =>
        assertEquals(p.retired,Some(mark.source))
        assertEquals(p.mark,Some(mark))
        p.copy(mark=Some(mark.copy(progress=mark.progress.next(page))))
      }
      def exporting[A](work: ExportView => IO[A]) = work(after)
      def complete(mark: ImportMarker,fence: TransferFence) = progress.update { p =>
        assertEquals(fence,verified)
        assertEquals(p.mark,Some(mark))
        assert(mark.progress.finished)
        p.copy(mark=Some(mark.copy(complete=true)))
      }
      val payloadLimits = Limits()
      def preparePayloads(mark: ImportMarker) = progress.get.map(p => assertEquals(p.retired,Some(mark.source)))
      def payloadProgress(mark: ImportMarker) = progress.get.map(_.payload)
      def takePayload(mark: ImportMarker,held: PayloadProgress,next: PayloadProgress,change: PayloadChange) =
        progress.get.flatMap { p =>
          assertEquals(p.mark,Some(mark))
          assertEquals(p.payload,held)
          write(change) *> progress.update(_.copy(payload=next))
        }

  test("a rejected reservation aborts freeze; after root handover only the reserved target can finish") {
    MemoryLeg.deployment.use { deployment => RootDirectories.resource(deployment.config,true).use { files =>
      val root = TransferRow.Root(RootBinding.physical(files.payload),None,None)
      def snapshot(head: Option[TransferFence]): ExportView = new ExportView:
        val fence = head
        def page(kind: TransferKind,after: Option[String]) = IO.pure(TransferPage(Vector(root).filter(_.kind == kind),None))
      val refusal = TransferFailure.Changed
      for
        progress <- IO.ref(empty)
        reject <- IO.ref(true)
        probe = new Probe(progress,snapshot(None),snapshot(Some(verified)),reject.get.flatMap(IO.raiseWhen(_)(refusal)),_ => IO(fail("unexpected payload")))
        checked = StoreCommands.verifyRoot(deployment.config,files,None)
        migrate = (at: TransferStep => IO[Unit]) => new StoreMigration(probe.source,probe.target,files,destination,checked,at).run
        failed <- migrate(_ => IO.unit).attempt
        _ = assertEquals(failed,Left(refusal))
        reserved <- progress.get
        _ = assert(reserved.mark.nonEmpty && reserved.retired.isEmpty)
        _ <- IO.blocking(assertEquals(TransferRoot.read(files.payload),None))
        _ <- reject.set(false)
        interrupted <- migrate(step => IO.raiseWhen(step == TransferStep.TransferredRoot)(Interrupted)).attempt
        _ = assertEquals(interrupted,Left(Interrupted))
        pending <- progress.get
        _ = assertEquals(pending.retired,reserved.mark.map(_.source))
        _ = assert(pending.mark.exists(m => m.progress.finished && !m.complete))
        _ <- IO.blocking(assertEquals(TransferRoot.read(files.payload),pending.retired.map(_.owner)))
        wrong <- new StoreMigration(probe.source,probe.target,files,"a" * 64,checked,_ => IO.unit).run.attempt
        _ = assertEquals(wrong.left.toOption.collect { case failure: TransferFailure => failure.code },Some(TransferFailure.Occupied.code))
        _ <- progress.get.map(assertEquals(_,pending))
        _ <- migrate(_ => IO.unit)
        done <- progress.get
        _ = assertEquals(done.mark,pending.mark.map(_.copy(complete=true)))
      yield ()
    }}.unsafeToFuture()
  }

  test("resume from a committed payload block and refuse completion until the read-back bytes match") {
    val pageBytes = PayloadTransfer.PageBytes
    val bytes = Array.tabulate[Byte](pageBytes + 33)(_.toByte)
    val copied = new Array[Byte](bytes.length)
    val file = ManifestEntry("example",false,bytes.length,SecretCodec.sha256(bytes))
    val sample = Artifact("b" * 32,"sample",ArtifactKind.File,Visibility.Internal,"owner","token","2026-01-01T00:00:00Z",0,
      None,None,UploadState.Ready,bytes.length,1,0,None,0,Manifest.encode(Vector(file)),Vector.empty,None,None)
    val node = PayloadNode(file.path,false,Some(bytes.length.toLong),"entry")
    def snapshot(content: Array[Byte],head: Option[TransferFence]): PayloadSourceView = new PayloadSourceView:
      val fence = head
      def page(kind: TransferKind,after: Option[String]) =
        val rows = if kind == TransferKind.Artifacts && after.isEmpty then Vector(TransferRow.ArtifactRow(sample)) else Vector.empty
        IO.pure(TransferPage(rows,None))
      def artifact(id: String) = IO.pure(sample)
      def admission(a: Artifact,limits: Limits,receiptCapacity: Long) = IO.pure(PayloadAdmission(Set.empty,true,0))
      def metadataShape(a: Artifact) = IO.pure(PayloadMetadataShape(0,false,false))
      def storeAdmission(limits: Limits) = IO.pure(Vector.empty)
      def validateReceipts = IO.unit
      def tree(a: Artifact) = IO.pure(new PayloadTree {
        def entries(after: Option[PayloadNode]) = IO.pure(if after.isEmpty then Vector(node) else Vector.empty)
        def entry(path: String) = IO.pure(node)
        def read(n: PayloadNode,offset: Long,length: Int) = IO(content.slice(offset.toInt,offset.toInt + length))
      })
    (for
      progress <- IO.ref(empty)
      writes <- IO.ref(Vector.empty[Long])
      probe = new Probe(progress,snapshot(bytes,None),snapshot(copied,Some(verified)),IO.unit,{
        case PayloadChange.Block(_,_,offset,data) => IO(Array.copy(data,0,copied,offset.toInt,data.length)) *> writes.update(_ :+ offset)
        case _ => IO.unit
      })
      migrate = (at: TransferStep => IO[Unit]) => new StorePayloadMigration(probe.source,probe.target,destination,at).run
      lost <- migrate(step => progress.get.flatMap(p => IO.raiseWhen(step == TransferStep.PayloadPage && p.payload.offset == pageBytes)(Interrupted))).attempt
      _ = assertEquals(lost,Left(Interrupted))
      corrupt <- migrate(step => IO.whenA(step == TransferStep.PayloadsCopied)(IO(copied(0) = (copied(0) + 1).toByte))).attempt
      _ = assertEquals(corrupt.left.toOption.collect { case failure: TransferFailure => failure.code },Some(TransferFailure.Differs.code))
      pending <- progress.get
      _ = assert(pending.payload.finished && pending.mark.exists(!_.complete))
      _ <- IO(copied(0) = bytes(0))
      _ <- migrate(_ => IO.unit)
      _ <- writes.get.map(assertEquals(_,Vector(0L,pageBytes.toLong)))
      _ <- progress.get.map(p => assert(p.mark.exists(_.complete)))
    yield ()).unsafeToFuture()
  }

private[manure] abstract class StoreTransferContract extends munit.FunSuite:
  protected case object Interrupted extends RuntimeException("interrupted at checkpoint")
  private val targetId = "1" * 64
  private val path = "payload.txt"
  private val bytes = Exact.utf8("unchanged filesystem payload")
  private val sha = SecretCodec.sha256(bytes)
  private val one = SecretCodec.sha256("one-time-fixture")
  private val reusable = SecretCodec.sha256("reusable-fixture")
  private val adopted = EmbeddingManifest(EmbeddingSpace("transfer","1",4,false,"query:","doc:","cosine"),None)

  protected final case class Target(settings: StoreConfig,section: (String,Json),
    open: (Config,RootLease) => Resource[IO,StoreImport], bump: IO[Unit])
  protected def target: Resource[IO,Target]

  protected final def transferTest(name: String)(run: TransferPostgresFixture.Source => Future[Unit])(using munit.Location): Unit =
    TransferPostgresFixture.sources.foreach { (shape,source) =>
      test(s"$name [$shape]")(run(source))
    }

  protected def code(result: Either[Throwable,?]): String = result match
    case Left(error) =>
      val (cause,_) = Main.failureLine(error)
      cause match
        case f: TransferFailure => f.code
        case other => throw other
    case Right(_) => fail("expected a transfer refusal")

  protected def run(source: Config,target: Target,at: TransferStep => IO[Unit],provider: Option[RootAuthorityProvider] = None): IO[Unit] =
    RootDirectories.resource(source,true).use { files =>
      val from = JdbcDatabase.resource(source.database).map(db => new PostgresTransfer(db,source))
      (from,target.open(source.copy(store=target.settings),files.lease)).tupled.use { (pg,to) =>
        new StoreMigration(pg,to,files,targetId,StoreCommands.verifyRoot(source,files,provider),at).run
      }
    }

  protected def started(config: Config): IO[Either[Throwable,Unit]] = Main.resources(config).use(_ => IO.unit).attempt
  protected def owner(config: Config): IO[Option[String]] = RootDirectories.resource(config,true).use(files => IO.blocking(TransferRoot.read(files.payload)))

  private def sourceOwnership(config: Config): IO[(Option[RootBinding],Option[String])] =
    JdbcDatabase.resource(config.database).use(_.transaction { c =>
      val binding = PostgresRootSql.stored(c).map(RootBinding.decode)
      val retired = Jdbc.rows(c,"SELECT to_regclass('manure.store_retirement') IS NOT NULL")(_.getBoolean(1)).head
      val owner = if retired then Jdbc.rows(c,"SELECT owner FROM manure.store_retirement WHERE singleton")(_.getString(1)).headOption else None
      (binding,owner)
    })

  private def targetState(config: Config,to: Target): IO[ImportState] =
    to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.state)

  private val StemSearch = api.SearchQuery("transfers",api.SearchMode.Lexical,
    api.SearchFilter(None,None,None,Nil,None,None),10,None)
  private final case class Seed(ready: String,upload: String,identity: Identity,password: String,session: AccountSession,lexical: List[String])
  private def seed(config: Config,token: String): IO[Seed] = Main.resources(config).use { service =>
    val request = InitUpload("transfer",ArtifactKind.File,Visibility.External,
      Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector("transfer"),Some("example.test"),Some("repo"))
    for
      identity <- service.accounts.bearer(token).map(_.getOrElse(fail("fixture bearer was refused")))
      external <- service.artifacts.init(identity,request)
      id = external.artifact.id
      _ <- service.artifacts.putChunk(identity,id,path,0,bytes,sha)
      _ <- service.artifacts.finish(identity,id)
      uploading <- service.artifacts.init(identity,request.copy(visibility=Visibility.Public,expiresInSeconds=Some(3600)))
      _ <- service.artifacts.putChunk(identity,uploading.artifact.id,path,0,bytes,sha)
      _ <- service.artifacts.setEditable(identity,id,true)
      _ <- service.artifacts.putValues(identity,id,ValueChange(Vector(ValueEntry("key","true")),Vector.empty))
      login <- new AttemptLimiter(10,10,Clock.systemUTC()).signIn("127.0.0.1")(
        service.accounts.login(_,"owner","fixture-password",None))(_ => true)
      (_,session) = login.toOption.getOrElse(fail("fixture sign in was not admitted"))
      _ <- service.metadata.transaction { tx =>
        val now = SystemDomainClock.now
        tx.putOneTime(OneTimeGrant(one,id,"transfer",now + 3600,false,None,None,None))
        tx.putContent(ContentGrant(reusable,id,now + 3600,now,None,None,None,None))
      }
      _ <- service.postgresDiagnostics.get.database.transaction { c =>
        PostgresSearch.ledger.on(c).adopt(adopted,ManifestSource.Declared,Instant.parse("2026-01-02T03:04:05Z"))
        // An identity of provider sign-in, as the account library's table keeps one: the transfer carries the
        // library's rows through the library, and a target that dropped this one differs from the source by its digest.
        Jdbc.exec(c,"""INSERT INTO ponygirls_account_identities(key,provider,scope,subject,account,login,name,email,outcome,rule,created_at,checked_at)
          VALUES (?,'acme','tenant-transfer','subject-transfer',NULL,'transfer.login',NULL,NULL,'admit',NULL,
          '2026-01-02T03:04:05.678901Z','2026-01-03T04:05:06.789012Z')""",IdentityKey(ProviderName.parse("acme").get,"tenant-transfer","subject-transfer").digest)
        for table <- Vector("enabled_accounts","memberships","source_admission","extra_attributes") do
          assertEquals(Jdbc.rows(c,s"SELECT count(*) FROM pony_retrieval_$table")(_.getLong(1)).head,0L,table)
      }
      found <- service.search.query(identity,StemSearch,config.apiOrigin)
      lexical = found.hits.map(_.artifact.artifactId)
      _ = assertEquals(lexical,List(id))
    yield Seed(id,uploading.artifact.id,identity,external.externalPassword.get,session,lexical)
  }

  for
    (shape,source) <- TransferPostgresFixture.trackedSources
    (history,install) <- List[(String,Connection => Unit)]("backlog" -> Historical.backlogStore,"manifest entries" -> Historical.manifestAnnStore,
      "linked Direct" -> Historical.linkPublications)
  do test(s"a transfer retired under the $history retrieval schema resumes with the same content [$shape]") {
    (source,target).tupled.use { case ((config,token,_,known),to) =>
      for
        _ <- seed(config,token)
        current <- JdbcDatabase.resource(config.database).use { db =>
          for
            seen <- IO.ref(Vector.empty[TransferDigest.Kind])
            // Read the current layout's export and abort the snapshot before installing retirement.
            result <- new PostgresTransfer(db,config).freeze { (_,_,view,_) =>
              TransferDigest.read(view,_ => ()).flatMap(seen.set) *> IO.raiseError(Interrupted)
            }.attempt
            _ = assertEquals(result,Left(Interrupted))
            content <- seen.get
            _ = assert(content.forall(_.count > 0) && content.nonEmpty)
            _ <- TransferPostgresFixture.historical(db,known,install)
          yield content
        }
        stopped <- run(config,to,step => IO.raiseWhen(step == TransferStep.Retired)(Interrupted)).attempt
        _ = assertEquals(stopped,Left(Interrupted))
        restart <- started(config)
        _ = assertEquals(code(restart),TransferFailure.Retired.code)
        _ <- run(config,to,_ => IO.unit)
        stored <- RootDirectories.resource(config,true).use(files =>
          to.open(config.copy(store=to.settings),files.lease).use(_.exporting(view => TransferDigest.read(view,_ => ()))))
        _ = assertEquals(stored,current)
      yield ()
    }.unsafeToFuture()
  }

  test("the pre-fence service ledger with Manifest retrieval resumes without a serving migration") {
    def migrate(db: JdbcDatabase) = db.migrate("manure",PostgresRootBinding.preFenceMigrations)
    val source: TransferPostgresFixture.Tracked = if sys.env.contains("PONYGIRLS_OWNED_FIXTURE_ROOT") then
      TransferPostgresFixture.ownedWith((_,db) => migrate(db))
    else BackendFixture.configurationInRoleSchema.map((config,token,other) => (config,token,other,None))
    (source,target).tupled.use { case ((config,token,_,known),to) =>
      val runtime = JdbcDatabase.resource(config.database)
      val ledger = runtime.use(_.transaction { c =>
        Jdbc.rows(c,"SELECT version,name,checksum,applied_at FROM ponygirls_runtime_migrations WHERE namespace='manure' ORDER BY version")(
          r => (r.getInt(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant))
      })
      val retrieval = runtime.use(_.transaction(c => Jdbc.rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(
        r => r.getInt(1) -> r.getString(2))))
      for
        artifact <- RootDirectories.resource(config,true).use { dirs => runtime.use { db =>
          val search = new PostgresSearch(PostgresSearch.ledger,config.indexingPolicy,new SearchProjection(config))
          search.open(None)
          val transactions = new manure.plugins.RuntimeTransactions(db,dirs.lease)
          val binding = new PostgresRootBinding(db,transactions,search)
          val auth = new Auth(config.users,config.accounts)
          val meta = new PostgresMetadata(transactions,dirs.lease,search)
          val identity = auth.authenticate(token).getOrElse(fail("fixture bearer was refused"))
          for
            _ <- migrate(db)
            _ <- binding.initialize(_.adopt(RootBinding.physical(dirs.payload)))
            _ <- AccountFixture.accounts(meta,auth,LaterParts.classified).initialize()
            gate <- cats.effect.std.Semaphore[IO](1L)
            artifacts = TestArtifacts(meta,new FilesystemPayloads(dirs.payload,config.limits),config.limits,
              SystemDomainClock,auth,dirs.lease,gate,NoFaults)
            _ <- artifacts.initialize()
            upload <- artifacts.init(identity,InitUpload("pre-fence payload",ArtifactKind.File,Visibility.Public,
              Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector("prior"),None,None))
            _ <- artifacts.putChunk(identity,upload.artifact.id,path,0,bytes,sha)
            ready <- artifacts.finish(identity,upload.artifact.id)
            _ <- TransferPostgresFixture.historical(db,known,Historical.manifestAnnStore)
          yield ready
        }}
        before <- ledger
        oldRetrieval <- retrieval
        seen <- IO.ref(Option.empty[(String,Vector[TransferDigest.Kind])])
        snapshot <- runtime.use(db => new PostgresTransfer(db,config).freeze { (origin,_,view,_) =>
          TransferDigest.read(view,_ => ()).flatMap(digest => seen.set(Some(origin -> digest))) *> IO.raiseError(Interrupted)
        }).attempt
        _ = assertEquals(snapshot,Left(Interrupted))
        expected <- seen.get.map(_.get)
        earlier = before.head
        rename = (checksum: String) => runtime.use(_.transaction(c => Jdbc.exec(c,
          "UPDATE ponygirls_runtime_migrations SET checksum=? WHERE namespace='manure' AND version=?",checksum,earlier._1)))
        _ <- Resource.make(rename("0" * 64))(_ => rename(earlier._3)).use { _ => for
          corrupt <- ledger
          refused <- run(config,to,_ => IO(fail("altered history reached a transfer step"))).attempt
          _ = assertEquals(code(refused),TransferFailure.SourceLayout.code)
          empty <- targetState(config,to)
          _ = assertEquals(empty,ImportState.Empty)
          held <- ledger
          _ = assertEquals(held,corrupt)
        yield () }
        stopped <- run(config,to,step => IO.raiseWhen(step == TransferStep.Retired)(Interrupted)).attempt
        _ = assertEquals(stopped,Left(Interrupted))
        reserved <- targetState(config,to)
        mark = reserved match
          case ImportState.Present(value) => value
          case _ => fail("retirement did not preserve the reservation")
        _ = assertEquals(mark.source.origin,expected._1)
        _ = assertEquals(mark.source.digest,TransferDigest.id(expected._2))
        retired <- ledger
        _ = assertEquals(retired.dropRight(1),before)
        suffix = retired.last
        alter = (checksum: String) => runtime.use(_.transaction { c =>
          Jdbc.exec(c,"ALTER TABLE ponygirls_runtime_migrations DISABLE TRIGGER manure_store_retired")
          Jdbc.exec(c,"UPDATE ponygirls_runtime_migrations SET checksum=? WHERE namespace='manure' AND version=?",checksum,suffix._1)
          Jdbc.exec(c,"ALTER TABLE ponygirls_runtime_migrations ENABLE ALWAYS TRIGGER manure_store_retired")
        })
        _ <- Resource.make(alter("0" * 64))(_ => alter(suffix._3)).use { _ => for
          refused <- run(config,to,_ => IO(fail("altered retirement reached a transfer step"))).attempt
          _ = assertEquals(code(refused),TransferFailure.SourceLayout.code)
          unchanged <- targetState(config,to)
          _ = assertEquals(unchanged,reserved)
        yield () }
        _ <- run(config,to,_ => IO.unit)
        actual <- to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.exporting(view => TransferDigest.read(view,_ => ())))
        _ = assertEquals(actual,expected._2)
        completed <- targetState(config,to)
        _ = assert(completed match
          case ImportState.Present(value) => value.complete && value.source == mark.source
          case _ => false)
        _ <- Main.resources(config.copy(store=to.settings)).use(_.artifacts.openContent(artifact.id,path,None,None,None).use { (_,file) =>
          IO.blocking(assert(file.read(0,bytes.length).sameElements(bytes)))
        })
        after <- ledger
        _ = assertEquals(after,retired)
        retained <- retrieval
        _ = assertEquals(retained,oldRetrieval)
      yield ()
    }.unsafeToFuture()
  }

  transferTest("a fractional service fence cannot authorize copying or retirement") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      for
        _ <- seed(config,token)
        before <- targetState(config,to)
        _ <- JdbcDatabase.resource(config.database).use(_.transaction { c =>
          Jdbc.exec(c,"ALTER TABLE ponygirls_runtime_migrations ALTER COLUMN version TYPE numeric")
          Jdbc.exec(c,"""UPDATE ponygirls_runtime_migrations SET version=version+0.5 WHERE namespace='manure'
            AND version=(SELECT max(version) FROM ponygirls_runtime_migrations WHERE namespace='manure')""")
        })
        rejected <- run(config,to,_ => IO.unit).attempt
        after <- targetState(config,to)
        (_,retired) <- sourceOwnership(config)
        _ = assertEquals(code(rejected),TransferFailure.SourceLayout.code)
        _ = assertEquals(after,before)
        _ = assertEquals(retired,None)
      yield ()
    }.unsafeToFuture()
  }

  transferTest("every step resumes; the verified head completes once, and the same files, credentials and metadata still work") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      val targetConfig = config.copy(store=to.settings)
      for
        seeded <- seed(config,token)
        original <- sourceOwnership(config).map(_._1)
        _ <- Vector(TransferStep.Validated,TransferStep.Began,TransferStep.Retired,TransferStep.Piece,TransferStep.Verified,TransferStep.TransferredRoot,TransferStep.Completed).traverse_ { step =>
          for
            result <- run(config,to,found => if found == step then IO.raiseError(Interrupted) else IO.unit).attempt
            found <- if result.left.toOption.contains(Interrupted) then IO.pure(Set.empty[String])
              else JdbcDatabase.resource(config.database).use(_.transaction(c => PostgresTransfer.layout(c).unexpected))
            _ <- IO(assert(result.left.toOption.contains(Interrupted),
              s"interrupting at $step gave $result; the source's tables outside the guarded set: ${found.toVector.sorted}"))
            selected <- owner(config)
            (sourceBinding,retiredFor) <- sourceOwnership(config)
            state <- targetState(config,to)
            _ <- IO {
              assert(original.nonEmpty)
              assertEquals(sourceBinding,original)
              val targetOwner = state match
                case ImportState.Present(mark) =>
                  assert(step != TransferStep.Validated)
                  assertEquals(mark.complete,step == TransferStep.Completed)
                  Some(mark.source.owner)
                case ImportState.Empty if step == TransferStep.Validated => None
                case _ => fail("expected exactly one matching target reservation")
              assertEquals(retiredFor,if step.ordinal >= TransferStep.Retired.ordinal then targetOwner else None)
              assertEquals(selected,if step.ordinal >= TransferStep.TransferredRoot.ordinal then targetOwner else None)
            }
            _ <- IO.whenA(step.ordinal >= TransferStep.Retired.ordinal)(started(config).map(r => assertEquals(code(r),"store-retired")))
            _ <- step match
              case TransferStep.Validated => started(targetConfig).map(r =>
                assert(r.left.toOption.exists(error => Main.failureLine(error)._1 match
                  case d: DomainError => d.code == "migration-required"
                  case _ => false)))
              case TransferStep.Completed => IO.unit
              case _ => started(targetConfig).map(r => assertEquals(code(r),"store-importing"))
          yield ()
        }
        _ <- run(config,to,_ => IO(fail("a completed migration must have no further step")))
        _ <- RootDirectories.resource(config,true).use { files =>
          val from = JdbcDatabase.resource(config.database).map(db => new PostgresTransfer(db,config))
          (from,to.open(targetConfig,files.lease)).tupled.use { (pg,imported) =>
            for
              source <- pg.exporting(view => TransferDigest.read(view,_ => ()))
              stored <- imported.exporting(view => TransferDigest.read(view,_ => ()))
              _ <- IO { assertEquals(stored,source); assert(source.forall(_.count > 0)) }
            yield ()
          }
        }
        _ <- Main.resources(targetConfig).use { service => for
          found <- service.search.query(seeded.identity,StemSearch,targetConfig.apiOrigin)
          _ <- IO(assertEquals(found.hits.map(_.artifact.artifactId),seeded.lexical))
          fromCookie <- service.accounts.session(seeded.session.secret)
          _ <- IO(assert(fromCookie.exists(_.userId == seeded.session.credential.userId)))
          pw <- service.artifacts.externalPassword(seeded.identity,seeded.ready)
          _ <- IO(assert(pw.contains(seeded.password)))
          _ <- service.artifacts.openContent(seeded.ready,path,None,pw,None).use { (_,file) =>
            IO.blocking(assert(file.read(0,bytes.length).sameElements(bytes)))
          }
          progress <- service.artifacts.status(seeded.identity,seeded.upload)
          _ <- IO(assertEquals(progress.files.head.receivedBytes,bytes.length.toLong))
          _ <- service.artifacts.putChunk(seeded.identity,seeded.upload,path,0,bytes,sha)
          ready <- service.artifacts.finish(seeded.identity,seeded.upload)
          _ <- IO(assertEquals(ready.state,UploadState.Ready))
          _ <- service.metadata.read { tx =>
            assert(tx.oneTime(one).exists(_.artifactId == seeded.ready))
            assert(tx.content(reusable).exists(_.artifactId == seeded.ready))
            assertEquals(tx.values(seeded.ready),Vector(ValueEntry("key","true")))
            assertEquals(tx.edits(seeded.ready,None,1).map(_.revision),Vector(1L))
          }
        yield () }
      yield ()
    }.unsafeToFuture()
  }

  transferTest("a write after verification cannot make an importing target servable") { source =>
    (source,target).tupled.use { case ((config,_,_),to) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        attempted <- run(config,to,step => IO.whenA(step == TransferStep.Verified)(to.bump)).attempt
        _ <- IO(assertEquals(code(attempted),"transfer-changed"))
        pending <- started(config.copy(store=to.settings))
        _ <- IO(assertEquals(code(pending),"store-importing"))
        _ <- owner(config).map(value => assert(value.nonEmpty))
        _ <- run(config,to,_ => IO.unit)
        _ <- Main.resources(config.copy(store=to.settings)).use(_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }

  transferTest("a retired source cannot authorize an empty replacement target") { source =>
    (source,target,target).tupled.use { case ((config,_,_),reserved,replacement) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        stopped <- run(config,reserved,step => IO.whenA(step == TransferStep.Retired)(IO.raiseError(Interrupted))).attempt
        _ <- IO(assert(stopped.left.toOption.contains(Interrupted)))
        // Both adapters are offered with the same configured target name. Only the reserved one has its marker.
        refused <- run(config,replacement,_ => IO(fail("replacement reached a mutation checkpoint"))).attempt
        _ <- IO(assertEquals(code(refused),"target-occupied"))
        state <- replacement.open(config.copy(store=replacement.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
        _ <- run(config,reserved,_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }

  transferTest("the target holds the same portable binding and applied root-identity receipt") { source =>
    (source,target).tupled.use { case ((config,_,_),to) =>
      val provider = new RootAuthorityProvider:
        def resource(path: Path): Resource[IO,RootVolumeAuthority] = Resource.pure(new RootVolumeAuthority:
          def observe(root: ConfinedDirectory): RootVolumeWitness =
            root.physicalIdentity
            RootVolumeWitness(RootVolume("storage.example.test","transfer-fixture"),
              RootAuthorityFixture.PodUid,RootAuthorityFixture.PvcUid,RootAuthorityFixture.PvUid,path))
      val pg = PostgresRootMigration.resource(config)
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        plan <- RootIdentityMigration.prepare(config,pg,provider,"transfer fixture")
        _ <- RootIdentityMigration.applyPlan(config,pg,provider,plan,plan.sha256,RootMigrationCheckpoints.quiet)
        _ <- run(config,to,_ => IO.unit,Some(provider))
        _ <- Main.resourcesWithAuthority(config.copy(store=to.settings),provider).use(_.binding.observe().map { state =>
          assertEquals(state.binding,Some(plan.portable))
          assert(state.migration.exists(receipt => receipt.plan == plan && receipt.status == StoredRootMigration.Applied))
          assert(state.transferOwner.nonEmpty)
        })
      yield ()
    }.unsafeToFuture()
  }

  transferTest("oversized stored receipt sets are refused before PostgreSQL retirement") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      val capacity = to.settings match
        case _: StoreConfig.ClickHouse => UnitBound.Engine.receiptsPerArtifact
        case _: StoreConfig.Mongo => manure.storage.mongodb.MongoStorage.uploadReceiptCapacity
        case _ => fail("not a transfer target")
      for
        upload <- Main.resources(config).use { service => for
          identity <- service.accounts.bearer(token).map(_.get)
          result <- service.artifacts.init(identity,InitUpload("bounded",ArtifactKind.File,Visibility.Internal,
            Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
        yield result.artifact.id }
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(c => Jdbc.exec(c,
          """INSERT INTO manure.receipts(artifact_id,path,"offset",length,sha256)
             SELECT ?,?,n,1,? FROM generate_series(0::bigint,?) n""",Exact.utf8(upload),Exact.utf8(path),Exact.utf8(sha),capacity)))
        oversize <- run(config,to,_ => IO(fail("oversized upload reached a mutation checkpoint"))).attempt
        _ <- IO(assertEquals(code(oversize),"transfer-artifact-too-large"))
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(PostgresTransfer.requireActive))
        state <- to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
      yield ()
    }.unsafeToFuture()
  }

  transferTest("an unfinished upload whose remaining chunks exceed the target budget is refused before retirement") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      val capacity = to.settings match
        case _: StoreConfig.ClickHouse => UnitBound.Engine.receiptsPerArtifact
        case _: StoreConfig.Mongo => manure.storage.mongodb.MongoStorage.uploadReceiptCapacity
        case _ => fail("not a transfer target")
      val requestedBytes = Math.multiplyExact(capacity + 1,config.limits.chunkBytes.toLong)
      val intake = config.copy(limits=config.limits.copy(maxFileBytes=requestedBytes,maxArtifactBytes=requestedBytes,storageQuotaBytes=requestedBytes))
      for
        _ <- Main.resources(intake).use { service => for
          identity <- service.accounts.bearer(token).map(_.get)
          upload <- service.artifacts.init(identity,InitUpload("too many remaining chunks",ArtifactKind.File,Visibility.Internal,
            Vector(ManifestEntry(path,false,requestedBytes,sha)),None,Vector.empty,None,None))
          received <- service.metadata.read(_.receiptCount(upload.artifact))
          _ <- IO(assertEquals(received,0L))
        yield () }
        refused <- run(config,to,_ => IO(fail("oversized unfinished upload reached a mutation checkpoint"))).attempt
        _ <- IO(assertEquals(code(refused),"transfer-artifact-too-large"))
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(PostgresTransfer.requireActive))
        state <- to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
      yield ()
    }.unsafeToFuture()
  }

  transferTest("a real PostgreSQL store-backed payload is refused, even if the transfer config claims filesystem placement") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      val stored = config.copy(files=PayloadFiles.InStore,payloadDirectory=None,nativeMode="linked",posixLibrary=None)
      def read(id: String): IO[Vector[Byte]] = Main.resources(stored).use(_.artifacts.openContent(id,path,None,None,None)
        .use((_,file) => IO.blocking(file.read(0,bytes.length).toVector)))
      def storedState: IO[Vector[String]] = JdbcDatabase.resource(config.database).use(_.transaction { c =>
        val tables = Vector("artifacts","payload_versions","payload_entries","payload_pieces")
        tables.map(table => Jdbc.rows(c,s"SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)),'[]')::text FROM manure.$table t")(_.getString(1)).head)
      })
      for
        id <- Main.resources(stored).use { service => for
          identity <- service.accounts.bearer(token).map(_.get)
          upload <- service.artifacts.init(identity,InitUpload("stored payload",ArtifactKind.File,Visibility.Public,
            Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
          _ <- service.artifacts.putChunk(identity,upload.artifact.id,path,0,bytes,sha)
          ready <- service.artifacts.finish(identity,upload.artifact.id)
        yield ready.id }
        before <- read(id)
        storedBefore <- storedState
        disguised <- run(config,to,_ => IO(fail("stored payload reached a transfer checkpoint"))).attempt
        _ <- IO {
          assertEquals(code(disguised),TransferFailure.Filesystem.code)
          assert(disguised.left.toOption.exists { case failure: TransferFailure => failure.detail == TransferFailure.Filesystem.detail; case _ => false })
        }
        storedAfter <- storedState
        _ <- IO(assert(storedBefore == storedAfter,"a refused transfer changed PostgreSQL metadata or bytes"))
        after <- read(id)
        _ <- IO(assertEquals((before,after),(bytes.toVector,bytes.toVector)))
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(PostgresTransfer.requireActive))
        state <- to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
      yield ()
    }.unsafeToFuture()
  }

  transferTest("Main selects the configured target and reports success after completing") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        settings <- MainHttpFixture.configure(config,token)(_.mapObject { json =>
          val database = json("database").get.mapObject(_.add("user",config.database.user.asJson)
            .add("passwordFile",config.database.passwordFile.toString.asJson))
          json.add("database",database).add("storage",to.section._1.asJson).add(to.section._1,to.section._2)
        })
        first <- Main.run(List("migrate-store",settings.path.toString))
        second <- Main.run(List("migrate-store",settings.path.toString))
        _ <- IO(assertEquals((first,second),(ExitCode.Success,ExitCode.Success)))
        _ <- Main.resources(Config.load(settings.path)).use(_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }

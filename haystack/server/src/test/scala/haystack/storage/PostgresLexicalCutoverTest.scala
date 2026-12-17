package ponygirls.retrieval.postgres {
  import cats.effect.IO
  import ponygirls.runtime.JdbcDatabase
  import java.sql.Connection
  import java.time.Instant
  import io.circe.Json
  import ponygirls.retrieval.*
  import scala.util.Using

  object HaystackLegacyCutoverCorpus {
    import Jdbc.*

    // The service corpus was committed by real service calls. Copy its Direct rows into a clean layout
    // created from the historical SQL (not a current table made to look older by removing columns).
    // The role can create tables in its schema but need not have database CREATE or TEMPORARY.
    private def replaceRetrieval(c: Connection,end: String): Unit = {
      require(RetrievalTables.transferLayout(c)==RetrievalTables.TransferLayout.Installed(RetrievalTables.current))
      val tables=List("lex_rules","profiles","sources","manifests","model_minutes","model_hours","model_adoptions",
        "head_chunks","parked_chunks","jobs","accepted","generations","chunks","attributes","extra_attributes","audience",
        "enabled_accounts","memberships","source_admission").map("pony_retrieval_"+_)
      val tag="donor_"+java.util.UUID.randomUUID().toString.replace("-","").take(12)+"_"
      tables.foreach(t => exec(c,s"CREATE TABLE $tag$t AS TABLE ONLY $t"))
      exec(c,s"DROP VIEW ${RetrievalTables.views.toList.sorted.mkString(",")}")
      exec(c,s"DROP TABLE ${RetrievalTables.tables.toList.sorted.mkString(",")}")
      exec(c,s"DROP FUNCTION ${RetrievalTables.functions.mkString(",")}")
      val last=Schema.migrations.find(_._2==end).get
      Schema.migrate(c,Schema.migrations.takeWhile(_!=last) :+ last)
      tables.foreach { t =>
        val cols=rows(c,"SELECT quote_ident(attname) FROM pg_attribute WHERE attrelid=to_regclass(?) AND attnum>0 AND NOT attisdropped ORDER BY attnum",t)(_.getString(1)).mkString(",")
        exec(c,s"INSERT INTO $t($cols) SELECT $cols FROM $tag$t"); exec(c,s"DROP TABLE $tag$t")
      }
    }
    def linkPublications(c: Connection): Unit=DirectAnnMigration(c)
    def backlogStore(c: Connection): Unit=replaceRetrieval(c,ManifestSchema.backlogDdl)
    def manifestAnnStore(c: Connection): Unit=replaceRetrieval(c,ManifestSchema.annDdl)
    def unsupportedHeldStore(c: Connection): Unit=replaceRetrieval(c,ManifestSchema.heldDdl)
    def scopedStore(c: Connection): Unit=replaceRetrieval(c,Schema.v7)


    private val provenance = ChunkProvenance("body",None,None,None)
    private val owner = "legacy-owner"
    private val reader = "legacy-reader"
    private val OldVersion = "published-v1"
    val Generation = "legacy-publication"
    private val Job = "legacy-in-flight"
    private val Run = "legacy-run"
    private val Epoch = 2L
    private val Fence = 4L
    private val Attempt = 2
    private val paths = List("sources","attributes","audience","jobs","accepted","generations","head_chunks","parked_chunks","chunks","profiles")
    private val lexFields = "ARRAY['lex_build','segments','terms','frequencies','lex_keys','plain_starts','plain_places','parts_starts','parts_places']"

    def projection(id: String, body: String, filler: Int = 0): SourceProjection =
      SourceProjection(id,"current-v2",InputChunk("x",body,provenance) :: List.tabulate(filler)(i => InputChunk(s"extra-$i","the!",provenance)),
        Vector.empty,Set(reader),true,false,None,Set(owner))
    val Indexed = projection("A","Red fox runs runs")
    val Parked = projection("C","red the fox")
    val Pending = projection("B","fox red running",PostgresLexicalRebuild.BatchRows)

    def query(text: String, mode: RetrievalMode): RetrievalQuery =
      RetrievalQuery(Principals.of(Set(reader)),text,mode,Vector.empty,false,0,10,EpochSeconds.fromInstant(Instant.now()))
    def vector(profile: RetrievalProfile): List[Double] = 1.0 :: List.fill(profile.space.dimensions-1)(0.0)

    // The input digest and the INSERT shapes of the pre-lexical writer at e0eb189296.
    private def provenanceJson(p: ChunkProvenance): String = Json.arr(Json.fromString(p.field),p.pointer.fold(Json.Null)(Json.fromString),p.start.fold(Json.Null)(Json.fromInt),p.end.fold(Json.Null)(Json.fromInt)).noSpaces
    private def legacyDigest(chunks: List[InputChunk]): String = RetrievalChecks.hash(Json.arr(chunks.map(ch => Json.arr(Json.fromString(ch.id),Json.fromString(ch.text),Json.fromString(provenanceJson(ch.provenance))))*).noSpaces)
    def layout(c: Connection): Unit = {
      exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
      exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
      Schema.migrations.takeWhile(_._1<6).foreach { (version,ddl) =>
        Using.resource(c.createStatement())(_.execute(ddl))
        exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,RetrievalChecks.hash(ddl))
      }
    }
    def plant(c: Connection, namespace: String, profile: RetrievalProfile, item: SourceProjection): Unit = {
      val ns = key(namespace)
      val owners = ponygirls.auth.IndexingPreferenceSql.ownerKey(owner)
      val v = VectorText(vector(profile).mkString("[",",","]"))
      exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",ns,profile.id,profile.space.id,profile.space.json.noSpaces,bytes(profile.policy))
      val d = profile.space.dimensions
      exec(c,s"CREATE INDEX IF NOT EXISTS pony_retrieval_hnsw_d$d ON pony_retrieval_chunks USING hnsw ((l2_normalize(embedding)::halfvec($d)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$d")
      for (s <- List(Indexed,Parked,Pending,item)) {
        val id = key(s.id)
        val parked = s==Parked
        exec(c,"""INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation,published,owner_keys,head_parked)
          VALUES(?,?,?,?,?,?,?,NULLIF(?,''),string_to_array(?,','),?)""",ns,id,key(s.version),legacyDigest(s.chunks),profile.id,Epoch,s"head-${s.id}",
          if(s==Indexed) Generation else "",s.owners.toList.map(ponygirls.auth.IndexingPreferenceSql.ownerKey).sorted.mkString(","),parked)
        s.audience.foreach(p => exec(c,"INSERT INTO pony_retrieval_audience VALUES(?,?,?)",ns,id,key(p)))
        s.attributes.foreach(a => exec(c,"INSERT INTO pony_retrieval_attributes VALUES(?,?,?,?)",ns,id,a.key.value,bytes(a.value.value)))
        for ((ch,i) <- s.chunks.zipWithIndex) {
          val sql = if(parked) "INSERT INTO pony_retrieval_parked_chunks VALUES(?,?,?,?,?,?,?)" else "INSERT INTO pony_retrieval_head_chunks VALUES(?,?,?,?,?,?,to_tsvector('english',?))"
          exec(c,sql,ns,id,i,key(ch.id),bytes(ch.text),bytes(provenanceJson(ch.provenance)),ch.text)
        }
      }
      exec(c,"INSERT INTO pony_retrieval_generations VALUES(?,?,?,?,?,?,?,ARRAY[?::text])",ns,Generation,key(Indexed.id),key(OldVersion),profile.id,profile.space.id,bytes(profile.policy),owners)
      val old = "red the fox"
      exec(c,"INSERT INTO pony_retrieval_chunks VALUES(?,?,?,?,?,0,?,?,to_tsvector('english',?),?::vector,?)",
        ns,Generation,key(Indexed.id),key(Indexed.id)+":"+key("x"),key("x"),bytes(old),bytes(provenanceJson(provenance)),old,v,profile.id)
      exec(c,"""INSERT INTO pony_retrieval_jobs(namespace,id,source_id,epoch,profile,run_id,state,fence,attempts,lease_until,preference_epoch)
        VALUES(?,?,?,?,?,?,'Running',?,?,clock_timestamp()+make_interval(secs=>?),0)""",ns,Job,key(Pending.id),Epoch,profile.id,Run,Fence,Attempt,RetrievalUnit.MaxLeaseSeconds)
      val digest = RetrievalChecks.hash(Json.arr(vector(profile).map(Json.fromDoubleOrNull)*).noSpaces)
      exec(c,"INSERT INTO pony_retrieval_accepted VALUES(?,?,0,?,?::vector)",ns,Job,digest,v)
      ()
    }
    def snapshot(c: Connection, namespace: String): List[List[String]] = paths.map { suffix =>
      rows(c,s"SELECT (to_jsonb(t)-$lexFields-'${ManifestAnn.EntryId}')::text AS row FROM pony_retrieval_$suffix t WHERE namespace=? ORDER BY row",key(namespace))(_.getString(1))
    }


    final class Rehearsal(db: JdbcDatabase, index: PostgresRetrieval, profile: RetrievalProfile, suite: munit.FunSuite) {
      import suite.*
      private val tx = new RetrievalTransactions {
        def transaction[A](run: Connection => A): IO[A] = db.transaction(run)
      }
      private def held = db.transaction(c => snapshot(c,index.namespace))
      val store: RetrievalStore = index.units(tx)
      private def page(held: RetrievalStore, text: String, mode: RetrievalMode): IO[RetrievalPage] =
        held.read(_.search(query(text,mode),Option.when(mode==RetrievalMode.Hybrid)(vector(profile))))

      def prepare(item: SourceProjection): IO[List[List[String]]] = {
        val interrupted = new IllegalStateException("interrupted after a committed lexical batch")
        for {
          _ <- db.transaction { c => layout(c); plant(c,index.namespace,profile,item) }
          old <- held
          _ <- db.transaction(DirectAnnMigration.apply)
          failed <- PostgresLexicalRebuild.run(index.namespace,tx)(p => IO {
            assertEquals(p.done,PostgresLexicalRebuild.BatchRows.toLong)
            assert(!p.complete)
            throw interrupted
          }).attempt
          _ = assertEquals(failed,Left(interrupted))
          blockedRead <- page(store,"runs running run",RetrievalMode.Lexical).attempt
          blockedWrite <- store.unit(_.put(Indexed)).attempt
          _ = List(blockedRead,blockedWrite).foreach {
            case Left(e: RetrievalError) => assertEquals(e.code,"config")
            case result => fail(s"an incomplete namespace was not refused: $result")
          }
        } yield old
      }

      def verify(old: List[List[String]], opened: RetrievalStore): IO[Unit] = for {
        linked <- db.transaction(c => rows(c,s"""SELECT e.profile,e.space,vector_send(ch.embedding)=vector_send(e.embedding) AND e.digest=sha256(vector_send(ch.embedding))
          FROM pony_retrieval_chunks ch LEFT JOIN ${ManifestAnn.Entries} e ON e.namespace=ch.namespace AND e.id=ch.${ManifestAnn.EntryId}
          WHERE ch.namespace=? AND ch.generation=?""",key(index.namespace),Generation)(r => (r.getString(1),r.getString(2),r.getBoolean(3))))
        _ = assertEquals(linked,List((profile.id,profile.space.id,true)))
        stemming <- page(opened,"runs running run",RetrievalMode.Lexical)
        phrase <- page(opened,"\"red the fox\"",RetrievalMode.Lexical)
        published <- page(opened,"\"red the fox\"",RetrievalMode.Hybrid)
        _ = assertEquals(stemming.hits.map(h => h.id -> h.score),List("A" -> 2.0,"B" -> 1.0))
        _ = assertEquals(phrase.hits.map(h => h.id -> h.score),List("C" -> 2.0))
        _ = assertEquals(published.hits.map(h => (h.generation,h.version,h.chunk.text,h.score)),List((Generation,OldVersion,"red the fox",2d/61)))
        rebuilt <- held
        _ = assertEquals(rebuilt,old)
        _ <- opened.unit(_.put(Indexed))
        replayed <- held
        _ = assertEquals(replayed,old)
      } yield ()
    }
  }
}

package haystack.storage {
  import cats.effect.{IO, Resource}
  import cats.effect.unsafe.implicits.global
  import haystack.{ControlledEmbedding, EmbeddingConfig, EmbeddingStart, RetrievalConfig}
  import haystack.retrieval.ProjectionPolicy
  import haystack.storage.postgres.{PostgresItemRepository, PostgresStorage}
  import java.nio.file.Files
  import ponygirls.auth.{IndexingPolicy, IndexingService}
  import ponygirls.retrieval.*
  import ponygirls.retrieval.postgres.{HaystackLegacyCutoverCorpus, PostgresRetrieval, SemanticScan}
  import scala.concurrent.duration.*

  final class HaystackPostgresLexicalCutoverTest extends munit.FunSuite {
    test("the PostgreSQL projection start resumes the pre-rule namespace before opening the index") {
      val endpoint = Resource.fromAutoCloseable(IO(new ControlledEmbedding))
      val credential = Resource.make(IO.blocking(Files.createTempFile("haystack-cutover-credential-", ".txt")))(p => IO.blocking(Files.delete(p)))
      TestSupport.emptyDatabase.use { db => endpoint.use { server => credential.use { file =>
        val policy = ProjectionPolicy("legacy-cutover",true,Vector.empty,4096)
        val indexing = IndexingPolicy.defaults
        val manifest = ControlledEmbedding.manifest("legacy-cutover",3)
        val space = manifest.space
        val profile = RetrievalProfile(space,policy.id)
        val configured = EmbeddingEndpoint(server.operationUrl,space.model,space.revision,space.dimensions,space.sendDimensions,
          space.documentPrefix,space.queryPrefix,space.normalization,file.toString,5.seconds,16384,16,8192,16384)
        val retrieval = RetrievalConfig(policy,Some(EmbeddingConfig.Declared(configured)),1,0,4)
        val index = new PostgresRetrieval(HaystackStorage.IndexNamespace,Some(profile),IndexingService.Haystack,indexing,SemanticScan.Exact)
        val rehearsal = new HaystackLegacyCutoverCorpus.Rehearsal(db,index,profile,this)
        val storage = PostgresStorage(db,policy,Some(profile),indexing)
        val rawItems = new PostgresItemRepository(db)
        val operation = TestSupport.op(document=TestSupport.doc("unchanged projected item"))
        for {
          _ <- IO(server.serve(manifest))
          _ <- storage.migrate(TestSupport.Activity)
          _ <- rawItems.commit(operation,TestSupport.Alice,TestSupport.Now)
          item <- rawItems.current(operation.key).map(_.get)
          old <- rehearsal.prepare(policy.project(item))
          _ <- EmbeddingStart(retrieval,storage.saved,EmbeddingStart.Timing(1.hour,5.seconds),IO.realTimeInstant,_ => IO.unit,ponygirls.retrieval.HttpEmbeddingService.declared).use { started =>
            val start = started.get
            storage.openIndex(start.record).flatMap(project => start.opened *> project) *> rehearsal.verify(old,storage.index)
          }
          _ = assertEquals(server.inputs,Nil)
        } yield ()
      }}}.unsafeRunSync()
    }
  }
}

package ponygirls.retrieval.postgres {
  import cats.effect.{IO,Resource}
  import ponygirls.runtime.JdbcDatabase
  import java.sql.Connection
  import java.time.Instant
  import io.circe.Json
  import ponygirls.retrieval.*
  import scala.util.Using

  object BlabberLegacyCutoverCorpus {
    import Jdbc.*

    private def install(c: Connection,end: String): Unit = {
      val last=Schema.migrations.find(_._2==end).get
      Schema.migrate(c,Schema.migrations.takeWhile(_!=last) :+ last)
    }
    def linkPublications(c: Connection): Unit=DirectAnnMigration(c)
    def backlogStore(c: Connection): Unit=install(c,ManifestSchema.backlogDdl)
    def manifestAnnStore(c: Connection): Unit=install(c,ManifestSchema.annDdl)
    def unsupportedHeldStore(c: Connection): Unit=install(c,ManifestSchema.heldDdl)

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
    def plant(c: Connection, namespace: String, profile: RetrievalProfile): Unit = {
      val ns = key(namespace)
      val owners = ponygirls.auth.IndexingPreferenceSql.ownerKey(owner)
      val v = VectorText(vector(profile).mkString("[",",","]"))
      exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",ns,profile.id,profile.space.id,profile.space.json.noSpaces,bytes(profile.policy))
      val d = profile.space.dimensions
      exec(c,s"CREATE INDEX IF NOT EXISTS pony_retrieval_hnsw_d$d ON pony_retrieval_chunks USING hnsw ((l2_normalize(embedding)::halfvec($d)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$d")
      for (s <- List(Indexed,Parked,Pending)) {
        val id = key(s.id)
        val parked = s==Parked
        exec(c,"""INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation,published,owner_keys,head_parked)
          VALUES(?,?,?,?,?,?,?,NULLIF(?,''),ARRAY[?::text],?)""",ns,id,key(s.version),legacyDigest(s.chunks),profile.id,Epoch,s"head-${s.id}",
          if(s==Indexed) Generation else "",owners,parked)
        exec(c,"INSERT INTO pony_retrieval_audience VALUES(?,?,?)",ns,id,key(reader))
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
    private def discardOwnedAdapter(c: Connection): Unit = {
      val schema = one(c,"SELECT quote_ident(current_schema())")(_.getString(1)).get
      def qualified(names: Iterable[String]): String = names.toVector.sorted.map(name => s"$schema.$name").mkString(",")
      exec(c,s"DROP VIEW IF EXISTS ${qualified(RetrievalTables.views)}")
      exec(c,s"DROP TABLE IF EXISTS ${qualified(RetrievalTables.tables)}")
      exec(c,s"DROP FUNCTION IF EXISTS ${qualified(RetrievalTables.functions)}")
      ()
    }


    /** The lane owns one database; its role cannot create another database or schema. The caller has
      * truncated the adapter before acquisition. Later suites must find the registered layout, even if
      * this rehearsal fails partway through installing or rebuilding its historical data. */
    def historicalAdapter(db: JdbcDatabase): Resource[IO,Unit] =
      Resource.make(db.transaction(discardOwnedAdapter))(_ => db.transaction { c =>
        discardOwnedAdapter(c); PostgresRetrieval.migrate(c)
      })

    final class Rehearsal(db: JdbcDatabase, index: PostgresRetrieval, profile: RetrievalProfile, suite: munit.FunSuite) {
      import suite.*
      private val tx = new RetrievalTransactions {
        def transaction[A](run: Connection => A): IO[A] = db.transaction(run)
      }
      private def held = db.transaction(c => snapshot(c,index.namespace))
      val store: RetrievalStore = index.units(tx)
      private def page(held: RetrievalStore, text: String, mode: RetrievalMode): IO[RetrievalPage] =
        held.read(_.search(query(text,mode),Option.when(mode==RetrievalMode.Hybrid)(vector(profile))))

      def prepare: IO[List[List[String]]] = {
        val interrupted = new IllegalStateException("interrupted after a committed lexical batch")
        for {
          _ <- db.transaction { c => layout(c); plant(c,index.namespace,profile) }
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

package blabber.storage {
  import blabber.{EmbeddingConfig, IndexStart, ManifestTiming, RetrievalConfig}
  import blabber.support.{Fixtures, ManifestServer, NoAccounts, PostgresAdapter, TempPaths}
  import cats.effect.{IO, Resource}
  import cats.effect.unsafe.implicits.global
  import ponygirls.auth.IndexingPolicy
  import ponygirls.retrieval.postgres.{BlabberLegacyCutoverCorpus, PostgresRetrieval}
  import scala.concurrent.duration.*

  final class BlabberPostgresLexicalCutoverTest extends munit.FunSuite {
    test("the opening's layout step resumes a v5 namespace before the serving index opens") {
      val temp = new TempPaths
      val credential = Resource.make(IO(temp.file("blabber-cutover-credential", "")))(_ => IO(temp.release()))
      PostgresAdapter.database(PostgresAdapter.config).use { db => ManifestServer.resource.use { server => credential.use { file =>
        val manifest = ManifestServer.manifest("legacy-cutover",3)
        val policy = Fixtures.Projection
        val profile = ponygirls.retrieval.RetrievalProfile(manifest.space,policy.id)
        val indexing = IndexingPolicy.defaults
        val index = PostgresBlabberStorage.index(policy,Some(manifest.space),indexing)
        val opening = PostgresBlabberStorage.opening(db,policy,indexing,NoAccounts)
        val rehearsal = new BlabberLegacyCutoverCorpus.Rehearsal(db,index,profile,this)
        val configured = EmbeddingConfig.Declared(ManifestServer.declared(server.operationUrl,file,manifest.space))
        val start = new IndexStart(opening,RetrievalConfig(policy,Some(configured),1,0,4,120,500.millis),ManifestTiming.Production,
          IO.realTimeInstant,_ => IO.unit,_ => PartialFunction.empty)
        BlabberLegacyCutoverCorpus.historicalAdapter(db).use { _ =>
          for {
            old <- rehearsal.prepare
            _ <- server.serve(manifest)
            _ <- Resource.eval(start.layout).flatMap(_.opened).use(indexed => rehearsal.verify(old,indexed.storage.index.get))
            inputs <- server.received
            _ = assertEquals(inputs,Vector.empty[String])
          } yield ()
        }
      }}}.unsafeRunSync()
    }
  }
}

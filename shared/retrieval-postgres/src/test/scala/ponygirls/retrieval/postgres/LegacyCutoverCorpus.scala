package ponygirls.retrieval.postgres

import java.sql.Connection
import java.time.Instant
import io.circe.Json
import ponygirls.retrieval.*
import scala.util.Using

private[postgres] object LegacyCutoverCorpus {
  import Jdbc.*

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
  def claim(profile: RetrievalProfile): WorkClaim = WorkClaim(Job,Pending.id,Pending.version,Epoch,Fence,Run,profile.id,Pending.chunks,Attempt)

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
  def registerProfile(c: Connection, ns: String, profile: RetrievalProfile): Unit = {
    exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",ns,profile.id,profile.space.id,profile.space.json.noSpaces,bytes(profile.policy))
    val d = profile.space.dimensions
    exec(c,s"CREATE INDEX IF NOT EXISTS pony_retrieval_hnsw_d$d ON pony_retrieval_chunks USING hnsw ((l2_normalize(embedding)::halfvec($d)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$d")
    ()
  }
  def plant(c: Connection, namespace: String, profile: RetrievalProfile): Unit = {
    val ns = key(namespace)
    val owners = ponygirls.auth.IndexingPreferenceSql.ownerKey(owner)
    val v = VectorText(vector(profile).mkString("[",",","]"))
    registerProfile(c,ns,profile)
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
}

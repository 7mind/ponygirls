package ponygirls.retrieval.postgres

import io.circe.Json
import java.nio.ByteBuffer
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures

/** An owned schema for an upgrade, or a linked corpus opened independently by either the writer or reader
  * suite. Never initialize an adapter to read it: doing so also installs every registered migration. */
private[postgres] object DirectAnnFixture {
  import Jdbc.*
  import ControlledFixtures.{provenance,source,query}

  final case class Publication(namespace: String,binding: RetrievalProfile,projection: SourceProjection,vectors: List[List[Double]]) {
    def pin: String="pin:"+key(projection.id)
    def wire(ordinal: Int): Vector[Byte] = {
      val v=vectors(ordinal); val b=ByteBuffer.allocate(4+4*v.size)
      b.putShort(v.size.toShort).putShort(0.toShort); v.foreach(x => b.putFloat(x.toFloat)); b.array().toVector
    }
  }
  final case class Answer(query: RetrievalQuery,vector: List[Double],hits: List[(String,String)],total: Long,pending: Long,limit: Int)
  private def item(ns: String,p: RetrievalProfile,id: String,vs: List[List[Double]],visible: Boolean): Publication = {
    val owner=if(visible) "reader" else "hidden"
    val chunks=vs.indices.map(k => InputChunk(s"chunk-$k",s"$id text $k",provenance)).toList
    Publication(ns,p,source(id,"alpha",Set(owner)).copy(chunks=chunks,admissionOwner=Some(owner)),vs)
  }

  object Window {
    val namespace="axis-window"
    val dimensions=8
    val profile=RetrievalProfile(EmbeddingSpace("controlled-window","immutable-v1",dimensions,false,"","","cosine"),"controlled-metadata-v1")
    private def leaning(shifts: (Int,Double)*): List[Double] = {
      val v=List.tabulate(dimensions)(i => (if(i==0) 1d else 0d)+shifts.collect { case (`i`,delta) => delta }.sum)
      val norm=math.sqrt(v.map(x => x*x).sum); v.map(_/norm)
    }
    private val duplicates=(0 until 4).map(i => s"duplicate-$i").toList
    val targets=(0 until 8).map(j => s"target-$j" -> leaning((1+j/2) -> (if(j%2==0) 0.15 else -0.15))).toList
    val publications=duplicates.map(id => item(namespace,profile,id,List.fill(100)(leaning()),true)) ++
      (0 until 4).map(i => item(namespace,profile,s"distinct-$i",List.tabulate(100) { k =>
        val angle=2*math.Pi*(100*i+k)/400; leaning(5 -> (0.3*math.cos(angle)),6 -> (0.3*math.sin(angle)))
      },true)) ++ targets.map((id,v) => item(namespace,profile,id,List(v),true))
    val answers: List[Answer]=for {
      (id,v) <- targets
      (mode,limit) <- List(RetrievalMode.Semantic -> CandidatePolicy.candidatesPerLeg,RetrievalMode.Hybrid -> (2*CandidatePolicy.candidatesPerLeg))
      (offset,ids) <- List(0 -> List(id),1 -> duplicates.sortBy(key))
    } yield Answer(query(mode).copy(text="",offset=offset,limit=ids.size),v,ids.map(_ -> "chunk-0"),publications.size,0,limit)
  }

  object Mixed {
    val namespace="generations"; val other="other-namespace"
    val profile=ControlledFixtures.profile
    val changed=profile.copy(space=profile.space.copy(revision="incompatible"))
    val retired=profile.copy(policy="retired-policy")
    val vector=List(1d,0d,0d)
    val publications=List(
      item(namespace,profile,"serving",List(vector,List(1d,0.99999,0d),List(1d,1d,0d)),true),
      item(namespace,profile,"hidden",List(vector,List(1d,-0.0,0d)),false),
      item(namespace,profile,"detached",List(vector),true),item(namespace,changed,"incompatible",List(vector),true),
      item(namespace,retired,"retired",List(vector),true),item(other,profile,"serving",List(vector),true)
    ).map { p =>
      if(p.projection.id!="serving") p else p.copy(projection=p.projection.copy(chunks=p.projection.chunks.map(_.copy(text="one text"))))
    }
    val legacyDescriptor=Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("b"*64))++retired.space.json.asArray.get.tail)*)
    val legacySpace=RetrievalChecks.hash(legacyDescriptor.noSpaces)
    val legacyProfile=RetrievalChecks.hash(Json.arr(Json.fromString("retrieval-profile-v1"),Json.fromString(legacySpace),Json.fromString(retired.policy)).noSpaces)
    def storedBinding(p: Publication): (String,String) =
      if(p.binding==retired) legacyProfile -> legacySpace else p.binding.id -> p.binding.space.id
  }

  final class Store private[DirectAnnFixture](val schema: String) {
    def prepare(c: Connection): Unit = { exec(c,s"SET LOCAL search_path TO $schema,public"); () }
    def tx[A](f: Connection => A): A = PostgresBackend.tx { c => prepare(c); f(c) }
    def reader(namespace: String,binding: RetrievalProfile,scan: SemanticScan): PostgresRetrieval =
      new PostgresRetrieval(namespace,Some(binding),CandidatePolicy.candidatesPerLeg,scan)
    def upgrade(): Unit=tx(DirectAnnMigration.apply)

    /** Stage real heads, claims and accepted vectors. The final INSERT names the predecessor's columns;
      * the fixture does not need a publisher that works under both schemas. */
    def plant(ps: List[Publication]): Unit = tx { c =>
      ps.map(p => p.namespace -> p.binding).distinct.foreach { (ns,p) =>
        val index=reader(ns,p,SemanticScan.Exact); index.bindRule(c)
        LegacyCutoverCorpus.registerProfile(c,key(ns),p)
        index.setAdmissionEnabled(c,"reader",true)
      }
      ps.foreach { p =>
        val index=reader(p.namespace,p.binding,SemanticScan.Exact); val ns=key(p.namespace); val id=key(p.projection.id)
        index.put(c,p.projection)
        val claim=index.claim(c,RetrievalUnit.MaxLeaseSeconds,Instant.now()).get
        require(claim.sourceId==p.projection.id); index.accept(c,claim,0,p.vectors)
        exec(c,"""INSERT INTO pony_retrieval_generations(namespace,id,source_id,version,profile,space,policy,owner_keys)
          SELECT namespace,?,id,version,?,?,?,owner_keys FROM pony_retrieval_sources WHERE namespace=? AND id=?""",
          p.pin,p.binding.id,p.binding.space.id,bytes(p.binding.policy),ns,id)
        require(exec(c,s"""INSERT INTO pony_retrieval_chunks(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile)
          SELECT h.namespace,?,h.source_id,h.source_id||':'||h.chunk_id,h.chunk_id,h.ordinal,h.body,h.provenance,${LexicalColumns.qualified("h")},a.embedding,?
          FROM pony_retrieval_head_chunks h JOIN pony_retrieval_accepted a ON a.namespace=h.namespace AND a.job_id=? AND a.ordinal=h.ordinal
          WHERE h.namespace=? AND h.source_id=? ORDER BY h.ordinal""",p.pin,p.binding.id,claim.jobId,ns,id)==p.vectors.size)
        exec(c,"UPDATE pony_retrieval_sources SET published=? WHERE namespace=? AND id=?",p.pin,ns,id)
        exec(c,"UPDATE pony_retrieval_jobs SET state='Complete',lease_until=NULL WHERE namespace=? AND id=?",ns,claim.jobId)
      }
    }
    def plantMixed(): Unit = {
      import Mixed.*
      plant(publications)
      tx { c =>
        val ns=key(namespace)
        val index=reader(namespace,profile,SemanticScan.Exact)
        index.put(c,publications.head.projection.copy(version="replacement"))
        exec(c,"UPDATE pony_retrieval_sources SET published=NULL WHERE namespace=? AND id=?",ns,key("detached"))
        exec(c,"UPDATE pony_retrieval_profiles SET id=?,space=?,descriptor=? WHERE namespace=? AND id=?",legacyProfile,legacySpace,legacyDescriptor.noSpaces,ns,retired.id)
        exec(c,"UPDATE pony_retrieval_sources SET target_profile=? WHERE namespace=? AND target_profile=?",legacyProfile,ns,retired.id)
        exec(c,"UPDATE pony_retrieval_jobs SET profile=? WHERE namespace=? AND profile=?",legacyProfile,ns,retired.id)
        exec(c,"UPDATE pony_retrieval_generations SET profile=?,space=? WHERE namespace=? AND profile=?",legacyProfile,legacySpace,ns,retired.id)
        exec(c,"UPDATE pony_retrieval_chunks SET profile=? WHERE namespace=? AND profile=?",legacyProfile,ns,retired.id)
      }
    }
  }

  private def inSchema[A](f: Store => A): A = {
    val schema="direct_ann_"+UUID.randomUUID().toString.replace("-","")
    PostgresBackend.tx { c => exec(c,"CREATE EXTENSION IF NOT EXISTS vector"); exec(c,s"CREATE SCHEMA $schema") }
    val store=new Store(schema)
    try f(store) finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }
  private def predecessor(c: Connection): Unit = {
    val before=Schema.migrations.takeWhile(_._2!=ManifestSchema.annDdl)
    Schema.migrate(c,before :+ Schema.migrations.find(_._2==ManifestSchema.annDdl).get)
  }
  def withPredecessor[A](f: Store => A): A = inSchema { store => store.tx(predecessor); f(store) }
  def withLexicalBacklog[A](f: Store => A): A = inSchema { store =>
    store.tx { c => LegacyCutoverCorpus.layout(c); LegacyCutoverCorpus.plant(c,Mixed.namespace,Mixed.profile) }
    store.tx(predecessor); f(store)
  }
  def withLinked[A](f: Store => A): A = withPredecessor { store =>
    store.plant(Window.publications); store.plantMixed(); store.upgrade(); f(store)
  }
}

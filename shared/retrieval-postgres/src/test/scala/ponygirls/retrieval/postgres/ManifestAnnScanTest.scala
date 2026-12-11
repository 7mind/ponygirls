package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID
import io.circe.Json
import io.circe.parser.parse
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,profile,provenance,vector}

class ManifestAnnScanTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestRankAdmissionFixture.*
  import RankCompletion.Pick

  private val reader="reader"
  private val dimensions=profile.space.dimensions
  private val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(vector,dimensions))
  private val opposite=List(-1d,0d,0d)
  private val orthogonal=List(0d,1d,0d)
  private val rebuilds=12

  private def fixture(window: Int)(run: (Connection,String,PostgresRetrieval) => Unit): Unit = PostgresBackend.tx { c =>
    val schema="manifest_ann_"+UUID.randomUUID().toString.replace("-","")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,s"CREATE SCHEMA $schema")
    exec(c,s"SET LOCAL search_path TO $schema,public")
    val exact=index(schema,profile,window)
    exact.initialize(c)
    try run(c,schema,exact)
    finally {
      c.rollback()
      exec(c,s"DROP SCHEMA IF EXISTS $schema CASCADE")
    }
  }

  private def row(id: String,v: List[Double]) = InputChunk(id,"searchable",provenance) -> Some(v)
  private def publish(u: RetrievalUnit,id: String,owner: String,rows: Vector[(InputChunk,Option[List[Double]])],
    desc: ManifestDescription = header): ManifestPin =
    install(u,id,"whole",owner,desc,mode,rows,
      rows.grouped(ManifestEncoding.PageRows).zipWithIndex.map((page,i) => pieces(i*ManifestEncoding.PageRows,page)).toVector,None)

  // This unit does not have the append hook yet. Intern the pieces installed by the ordinary write path.
  private def link(c: Connection,index: PostgresRetrieval): Int = {
    val ns=key(index.namespace)
    exec(c,s"""INSERT INTO ${ManifestAnn.Entries}(namespace,profile,space,digest,embedding)
      SELECT ?,?,?,sha256(bits),embedding FROM (
        SELECT DISTINCT ON (vector_send(embedding)) vector_send(embedding) AS bits,embedding
        FROM pony_retrieval_mf_pieces WHERE namespace=? AND embedding IS NOT NULL ORDER BY bits
      ) vectors ORDER BY bits""",ns,profile.id,profile.space.id,ns)
    exec(c,s"""UPDATE pony_retrieval_mf_pieces p SET ${ManifestAnn.EntryId}=e.id FROM ${ManifestAnn.Entries} e
      WHERE p.namespace=? AND e.namespace=p.namespace AND e.profile=? AND e.space=?
        AND e.digest=sha256(vector_send(p.embedding)) AND vector_send(e.embedding)=vector_send(p.embedding)""",
      ns,profile.id,profile.space.id)
  }

  private def allowed(owners: String): String = IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,owners)
  private def scan(index: PostgresRetrieval,r: RankRequest): RetrievalPlan = {
    val ns=key(index.namespace)
    val scoped=ScopeSql.rankedSources(ns,r.scope,manifest=true)
    val keySql=r.sourceOrder match {
      case SourceOrder.Encoded => "convert_to(s.id,'UTF8')"
      case SourceOrder.Utf8 => "decode(translate(s.id,'-_','+/')||repeat('=',(4-length(s.id)%4)%4),'base64')"
    }
    val base=RetrievalPlan(s"""SELECT s.published AS publication,$keySql AS source_key FROM (${scoped.sql}) s
      WHERE ${allowed("s.owner_keys")} AND s.profile=? AND s.space=?""",scoped.args++List(profile.id,profile.space.id))
    ManifestAnnScan.entryScan(ns,base,r,profile,wanted,index.candidatesPerLeg)
  }
  private def picks(c: Connection,plan: RetrievalPlan): Vector[Pick] =
    rows(c,plan.sql,plan.args*)(r => Pick(r.getString("publication"),r.getInt("ordinal"))).toVector

  private def checkExact(c: Connection,index: PostgresRetrieval,r: RankRequest,selected: Vector[Pick]): Unit = {
    val exact=index.rank(c,r,Some(vector))
    val ranking=new RankingSql(key(index.namespace),index.candidatesPerLeg,index.controlsIndexing,allowed,manifest=true)
    val finished=ranking.completed(r,profile,wanted,selected)
    val witnesses=rows(c,finished.sql+" ORDER BY page_order,place",finished.args*) { row =>
      assert(row.getBoolean("complete"))
      assertEquals(Some(row.getLong("leg_rows")),exact.legRows)
      assertEquals(row.getLong("total"),exact.total)
      (row.getString("publication"),row.getInt("ordinal"),unkey(row.getString("chunk_id")),row.getDouble("distance"))
    }
    assertEquals(witnesses,exact.refs.map(ref => (ref.publication.get,ref.ordinal,ref.chunkId,ref.distance.get)))
  }

  private def build(c: Connection): Unit = {
    exec(c,ManifestAnnIndex.createSql(dimensions))
    exec(c,ManifestAnnIndex.analyzeSql)
    exec(c,"ANALYZE pony_retrieval_mf_pieces")
    exec(c,"ANALYZE pony_retrieval_mf_ranges")
    ()
  }

  private def graphPlan(c: Connection): Unit = {
    // Tiny fixtures deliberately exercise the index; on these tables PostgreSQL can prefer a sort over a seq scan.
    exec(c,"SET LOCAL enable_seqscan=off")
    exec(c,"SET LOCAL enable_sort=off")
    ()
  }
  private def shape(c: Connection,plan: RetrievalPlan): Json = {
    val raw=one(c,"EXPLAIN (FORMAT JSON, COSTS OFF) "+plan.sql,plan.args*)(_.getString(1)).get
    parse(raw).toOption.get.hcursor.downArray.get[Json]("Plan").toOption.get
  }
  private def children(node: Json): Vector[Json] = node.hcursor.get[Vector[Json]]("Plans").getOrElse(Vector.empty)
  private def nodes(node: Json): Vector[Json] = node +: children(node).flatMap(nodes)
  private def fieldOf(node: Json,field: String): String = node.hcursor.get[String](field).getOrElse("")
  private def orderedGraph(plan: Json): Unit = {
    val name=ManifestAnn.indexName(dimensions)
    val hits=nodes(plan).find(n => fieldOf(n,"Subplan Name")=="CTE hits").getOrElse(fail(plan.spaces2))
    val orderedPath=Iterator.iterate(Option(hits))(_.flatMap(n => children(n).find(fieldOf(_,"Parent Relationship")=="Outer")))
      .takeWhile(_.nonEmpty).flatten.toVector
    assertEquals(fieldOf(hits,"Node Type"),"Limit",plan.spaces2)
    assert(!orderedPath.exists(n => fieldOf(n,"Node Type").endsWith("Sort")),plan.spaces2)
    val ann=orderedPath.find(n => fieldOf(n,"Index Name")==name).getOrElse(fail(plan.spaces2))
    assertEquals(fieldOf(ann,"Node Type"),"Index Scan",plan.spaces2)
    assert(fieldOf(ann,"Order By").contains("<=>"),plan.spaces2)
    assert(nodes(hits).exists(n => fieldOf(n,"Index Name")==ManifestAnn.Refs && fieldOf(n,"Index Cond").contains(ManifestAnn.EntryId)),plan.spaces2)
  }

  test("every fresh index build fills the admitted window beside a large equal-vector group") {
    val window=CandidatePolicy.candidatesPerLeg
    val count=PostgresCandidatePolicy.exactScanChunks+1
    fixture(window) { (c,schema,exact) =>
      val admitted=unit(c,exact) { u =>
        u.setAdmissionEnabled("hidden",true)
        u.setAdmissionEnabled(reader,true)
        publish(u,"hidden","hidden",Vector(row("private",vector)))
        publish(u,"padding",reader,Vector.tabulate(count)(i => row(s"padding-$i",opposite)))
      }
      assertEquals(link(c,exact),count+1)
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      val r=request(reader)
      val plan=scan(exact,r)
      val expected=Vector.tabulate(window)(i => Pick(admitted.id,i))
      val outcomes=Vector.tabulate(rebuilds) { i =>
        exec(c,s"SET LOCAL search_path TO $schema,public")
        build(c)
        graphPlan(c)
        exec(c,s"SET LOCAL hnsw.ef_search=${PostgresCandidatePolicy.efSearch}")
        exec(c,"SET LOCAL hnsw.iterative_scan=strict_order")
        exec(c,s"SET LOCAL hnsw.max_scan_tuples=${PostgresCandidatePolicy.maxScanTuples}")
        exec(c,s"SET LOCAL hnsw.scan_mem_multiplier=${PostgresCandidatePolicy.scanMemoryMultiplier}")
        val result=try {
          if(i==0) orderedGraph(shape(c,plan))
          val found=picks(c,plan)
          if(found.size==window) {
            assertEquals(found,expected)
            if(i==0) checkExact(c,exact,r,found)
            "full"
          } else "short"
        } catch { case e: RetrievalError if e.reason.contains(UnavailableReason.Incomplete) => "refused" }
        c.rollback()
        result
      }
      val totals=outcomes.groupMapReduce(identity)(_ => 1)(_+_).withDefaultValue(0)
      println(s"Manifest ANN equal-vector builds: full=${totals("full")} short=${totals("short")} refused=${totals("refused")}")
      assertEquals(totals("full"),rebuilds)
    }
  }

  test("iterative graph scan continues after a nearer entry has no admitted slots") {
    fixture(1) { (c,_,exact) =>
      val far=unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        publish(u,"hidden","stranger",Vector(row("hidden",vector)))
        publish(u,"visible",reader,Vector(row("far",orthogonal)))
      }
      link(c,exact)
      build(c)
      graphPlan(c)
      exec(c,"SET LOCAL hnsw.ef_search=1")
      val r=request(reader)
      val plan=scan(exact,r)
      exec(c,"SET LOCAL hnsw.iterative_scan=off")
      orderedGraph(shape(c,plan))
      assertEquals(picks(c,plan),Vector.empty[Pick])
      exec(c,"SET LOCAL hnsw.iterative_scan=strict_order")
      val found=picks(c,plan)
      assertEquals(found,Vector(Pick(far.id,0)))
      checkExact(c,exact,r,found)
    }
  }

  test("entry admission is per current piece for readers and audiences, including consent and install compatibility") {
    fixture(4) { (c,_,exact) =>
      val active=header.copy(attributes=attributes("active"),audience=Set("team"))
      val near=List(1d,0.2,0d)
      unit(c,exact) { u =>
        for(owner <- List(reader,"peer-1","peer-2","opt-out")) u.setAdmissionEnabled(owner,true)
        for(owner <- List(reader,"peer-1","opt-out","disabled")) u.setAdmissionMembership(owner,"one",true)
        for(owner <- List(reader,"peer-1","peer-2")) u.setAdmissionMembership(owner,"two",true)
        publish(u,"00-hidden-nearer","stranger",Vector(row("private",vector)),active.copy(audience=Set("private")))
        publish(u,"01-hidden-mixed","stranger",Vector(row("private",near)),active.copy(audience=Set("private")))
        publish(u,"02-opt-out","opt-out",Vector(row("private",near)),active)
        publish(u,"03-disabled","disabled",Vector(row("private",near)),active.copy(audience=Set("private")))
        publish(u,"04-incompatible",reader,Vector(row("private",near)),active)
      }
      unit(c,exact) { u =>
        val changes=List("05-expired" -> active.copy(expiresAt=Some(EpochSeconds(BigDecimal(1)))),
          "06-ineligible" -> active.copy(eligible=false),"07-archived" -> active.copy(archived=true),
          "08-filtered" -> active.copy(attributes=attributes("other")))
        for((id,changed) <- changes) {
          val pin=publish(u,id,reader,Vector(row("private",near)),active)
          u.describe(id,pin.version,changed.attributes,changed.audience,changed.eligible,changed.archived,changed.expiresAt)
        }
      }
      val expected=unit(c,exact) { u =>
        Vector(publish(u,"a",reader,Vector(row("self",near)),active),
          publish(u,"b","peer-1",Vector(row("two-shared-groups",near)),active),
          publish(u,"c","peer-2",Vector(row("one-shared-group",near)),active),
          publish(u,"d",reader,Vector(row("farther",orthogonal)),active)).map(pin => Pick(pin.id,0))
      }
      IndexingPreferenceSql.store(c,service,policy).setChoice("opt-out",IndexingChoice.Disable)
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_heads SET space=? WHERE namespace=? AND source_id=?",
        "other-space",key(exact.namespace),key("04-incompatible")),1)
      link(c,exact)
      build(c)
      val broad=request(reader)
      val r=broad.copy(scope=broad.scope.copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("active")))))
      val principals=r.copy(scope=r.scope.copy(admission=Principals.one("team")))
      for(req <- List(r,principals)) {
        val found=picks(c,scan(exact,req))
        assertEquals(found,expected)
        checkExact(c,exact,req,found)
      }
      ScopeSql.setEnabled(c,key(exact.namespace),reader,false)
      assertEquals(picks(c,scan(exact,r)),Vector.empty[Pick])
    }
  }

  test("after the first group's allotment a large entry supplies precisely the first 37 remaining ties") {
    val first=4
    val left=37
    fixture(first+left) { (c,_,exact) =>
      val (near,group)=unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        val near=publish(u,"near",reader,Vector.tabulate(first)(i => row(s"near-$i",vector)))
        publish(u,"z",reader,Vector(row("later-source",orthogonal)))
        val group=publish(u,"a",reader,Vector.tabulate(2*ManifestEncoding.PageRows) { i =>
          row(if(i==2) "\ue000" else if(i==3) "\ud800\udc00" else s"group-$i",orthogonal)
        })
        (near,group)
      }
      // A held legacy ordinal can be unknown (last), or shared by two chunks distinguished by Java's ID order.
      assertEquals(exec(c,"""UPDATE pony_retrieval_mf_pieces p SET legacy_tie=true,tie_ordinal=CASE WHEN slot>=2 THEN 0 END
        FROM pony_retrieval_mf_ranges r WHERE r.token=? AND r.namespace=p.namespace AND r.part=p.part AND r.first=0 AND p.slot<4""",group.id),4)
      link(c,exact)
      build(c)
      val r=request(reader)
      val found=picks(c,scan(exact,r))
      val ties=Vector(3,2)++(4 until left+2)
      assertEquals(found,Vector.tabulate(first)(i => Pick(near.id,i))++ties.map(Pick(group.id,_)))
      checkExact(c,exact,r,found)
    }
  }

  test("retained entries tie by the requested source key, not by their IDs or the graph's tie order") {
    fixture(3) { (c,_,exact) =>
      val (positive,negative)=unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        (publish(u,"🦄",reader,Vector(row("pos-0",vector),row("pos-1",vector))),
          publish(u,"a",reader,Vector(row("neg-0",List(1d,-0d,0d)))))
      }
      link(c,exact)
      val order=rows(c,s"""SELECT DISTINCT r.token,p.${ManifestAnn.EntryId} FROM pony_retrieval_mf_ranges r
        JOIN pony_retrieval_mf_pieces p USING(namespace,part) WHERE r.namespace=? ORDER BY p.${ManifestAnn.EntryId}""",
        key(exact.namespace))(_.getString(1))
      assertEquals(order,List(positive.id,negative.id))
      build(c)
      val pos=Vector(Pick(positive.id,0),Pick(positive.id,1))
      val neg=Vector(Pick(negative.id,0))
      for((order,expected) <- List(SourceOrder.Utf8 -> (neg++pos),SourceOrder.Encoded -> (pos++neg))) {
        val r=request(reader).copy(sourceOrder=order)
        val found=picks(c,scan(exact,r))
        assertEquals(found,expected)
        checkExact(c,exact,r,found)
      }
    }
  }

  test("selected slots are ordered by inline distance even when the halfvec distances tie") {
    fixture(2) { (c,_,exact) =>
      val (far,near)=unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        (publish(u,"a",reader,Vector(row("far",List(1d,0.20001,0d)))),
          publish(u,"z",reader,Vector(row("near",List(1d,0.2,0d)))))
      }
      link(c,exact)
      val surrogateDistances=rows(c,s"""SELECT l2_normalize(embedding)::halfvec(3) <=> ?::halfvec(3)
        FROM ${ManifestAnn.Entries} WHERE namespace=?""",wanted,key(exact.namespace))(_.getDouble(1))
      assertEquals(surrogateDistances.distinct.size,1)
      build(c)
      val r=request(reader)
      val found=picks(c,scan(exact,r))
      assertEquals(found,Vector(Pick(near.id,0),Pick(far.id,0)))
      checkExact(c,exact,r,found)
    }
  }

  test("the carried origin is reached once at the child's translated slot, never the superseded parent's slots") {
    fixture(3) { (c,_,exact) =>
      val child=unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        val original=Vector(row("clipped",vector),row("clipped-middle",vector),row("kept",vector),row("clipped-tail",vector))
        val first=publish(u,"a",reader,original)
        val lead=Vector(row("lead",orthogonal))
        val tail=Vector(row("tail",opposite))
        install(u,"a","child",reader,header,mode,lead++original.slice(2,3)++tail,
          Vector(pieces(0,lead),StagePart.Carried(1,1,2),pieces(2,tail)),Some(first))
      }
      link(c,exact)
      build(c)
      val r=request(reader)
      val found=picks(c,scan(exact,r))
      assertEquals(found,Vector(Pick(child.id,1),Pick(child.id,0),Pick(child.id,2)))
      checkExact(c,exact,r,found)
    }
  }
}

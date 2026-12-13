package ponygirls.retrieval.postgres

import java.security.MessageDigest
import java.sql.{Connection,SQLException}
import java.time.Instant
import java.util.UUID
import ponygirls.auth.{IndexingPolicy,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*

private[postgres] object DirectAnnWritePlant {
  import DirectAnnFixture.{Publication,Store}
  import Jdbc.*
  final case class Job(ns: String,source: String,fresh: DirectAnnMutation.Fresh,claim: WorkClaim,uncontrolled: PostgresRetrieval) {
    def replace(c: Connection): Unit=DirectAnnMutation.fenced(c,ns)(_.replace(source,fresh))
  }
  /** Stage inputs, not a publication. The generation row is the FK target expected by the physical writer;
    * there is deliberately no simulated pointer switch, savepoint, completion or lease check here. */
  def stage(c: Connection,p: Publication): Job = {
    val ns=key(p.namespace); val id=key(p.projection.id)
    val index=new PostgresRetrieval(p.namespace,Some(p.binding),IndexingService.Manure,IndexingPolicy.defaults,SemanticScan.Exact)
    IndexingPreferenceSql.initialize(c); index.bindRule(c)
    if(one(c,"SELECT 1 FROM pony_retrieval_profiles WHERE namespace=? AND id=?",ns,p.binding.id)(_.getInt(1)).isEmpty)
      LegacyCutoverCorpus.registerProfile(c,ns,p.binding)
    index.put(c,p.projection.copy(owners=p.projection.audience))
    val claim=index.claim(c,RetrievalUnit.MaxLeaseSeconds,Instant.now()).get
    require(claim.sourceId==p.projection.id)
    val cut=p.vectors.size/2
    for((first,batch)<-List(cut->p.vectors.drop(cut),0->p.vectors.take(cut)) if batch.nonEmpty) index.accept(c,claim,first,batch)
    val generation=UUID.randomUUID().toString
    exec(c,"""INSERT INTO pony_retrieval_generations(namespace,id,source_id,version,profile,space,policy,owner_keys)
      SELECT namespace,?,id,version,?,?,?,owner_keys FROM pony_retrieval_sources WHERE namespace=? AND id=?""",
      generation,p.binding.id,p.binding.space.id,bytes(p.binding.policy),ns,id)
    Job(ns,id,DirectAnnMutation.Fresh(claim.jobId,p.binding,generation,claim.chunks.size),claim,new PostgresRetrieval(p.namespace,Some(p.binding),CandidatePolicy.candidatesPerLeg,SemanticScan.Exact))
  }
  def empty[A](run: Store => A): A=DirectAnnFixture.withPredecessor { s => s.upgrade(); run(s) }
  def snapshot(c: Connection,tables: String*): List[List[String]]=tables.toList.map(t => rows(c,s"SELECT to_jsonb(t)::text FROM pony_retrieval_$t t ORDER BY 1")(_.getString(1)))
}

final class DirectAnnWriteTest extends munit.FunSuite {
  import DirectAnnFixture.*
  import DirectAnnWritePlant.*
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  test("an unprovisioned namespace fence refuses the write without changing links") {
    withPredecessor { s =>
      s.upgrade(); val job=s.tx(c => stage(c,Mixed.publications.head))
      s.tx(c => exec(c,s"DROP TABLE ${DirectAnnMutation.FenceTable}"))
      def physical=s.tx(c => snapshot(c,"chunks","mf_ann_entries")); val before=physical
      val refused=intercept[SQLException](s.tx { c =>
        exec(c,s"SET LOCAL search_path TO ${s.schema}")
        job.uncontrolled.publish(c,job.claim)
      })
      assertEquals(refused.getSQLState,"42P01"); assertEquals(physical,before)
    }
  }
  test("physical links use each accepted ordinal's full stored bytes and binding, independent of owner") {
    empty { store =>
      val inputs=Mixed.publications.map { p =>
        if(p.projection.id!="hidden") p else p.copy(vectors=p.vectors:+p.vectors.head,
          projection=p.projection.copy(chunks=p.projection.chunks:+p.projection.chunks.head.copy(id="again")))
      }
      val jobs=inputs.map(p => p -> store.tx(c => stage(c,p)))
      def read=store.tx(c => rows(c,s"""SELECT ch.namespace,ch.source_id,ch.generation,ch.ordinal,ch.chunk_id,ch.body,
        ch.profile,g.space,vector_send(ch.embedding),e.profile,e.space,vector_send(e.embedding),e.digest,e.id,array_to_string(g.owner_keys,',')
        FROM pony_retrieval_chunks ch LEFT JOIN $Entries e ON e.namespace=ch.namespace AND e.id=ch.$EntryId
        LEFT JOIN pony_retrieval_generations g ON g.namespace=ch.namespace AND g.id=ch.generation""") { r =>
        val k=(r.getString(1),r.getString(2),r.getString(3),r.getInt(4)); val wire=r.getBytes(9).toVector
        val parent=(r.getString(10),r.getString(11),r.getBytes(12).toVector,r.getBytes(13).toVector)
        (k,(r.getString(5),r.getBytes(6).toVector,r.getString(7),r.getString(8),wire,parent,r.getString(15)),r.getLong(14))
      })
      jobs.foreach((_,j) => store.tx(j.replace))
      val expected=for((p,j)<-jobs; (chunk,i)<-p.projection.chunks.zipWithIndex) yield {
        val k=(j.ns,j.source,j.fresh.generation,i); val wire=p.wire(i); val binding=p.binding
        val digest=MessageDigest.getInstance("SHA-256").digest(wire.toArray).toVector
        k -> (key(chunk.id),bytes(chunk.text).toVector,binding.id,binding.space.id,wire,(binding.id,binding.space.id,wire,digest),IndexingPreferenceSql.ownerKey(p.projection.audience.head))
      }
      val actual=read
      assertEquals(actual.map((k,v,_) => k->v).sortBy(_._1),expected.sortBy(_._1))
      val classes=expected.groupBy { case (k,v) => (k._1,v._3,v._4,v._5) }.values.map(_.map(_._1).toSet).toSet
      assertEquals(actual.groupBy(_._3).values.map(_.map(_._1).toSet).toSet,classes)
      val (original,prior)=jobs.head
      val replacement=store.tx(c => stage(c,original.copy(projection=original.projection.copy(version="same bytes"))))
      store.tx(replacement.replace)
      val moved=actual.map { case (k,v,id) =>
        val next=if(k._1==prior.ns && k._2==prior.source) (k._1,k._2,replacement.fresh.generation,k._4) else k
        (next,v,id)
      }
      assertEquals(read.sortBy(_._1),moved.sortBy(_._1))
      assertEquals(store.tx(c => one(c,s"SELECT count(*) FROM $Entries")(_.getInt(1)).get),classes.size)
    }
  }
  test("a zero-chunk replacement leaves neither the previous chunk nor its private entry") {
    empty { s =>
      val p=Mixed.publications.head
      def publish(c: Connection,p: Publication): String = {
        val job=stage(c,p); job.uncontrolled.publish(c,job.claim)
      }
      s.tx(c => publish(c,p))
      s.tx(c => publish(c,p.copy(vectors=Nil,projection=p.projection.copy(chunks=Nil,version="empty"))))
      assertEquals(s.tx(c => snapshot(c,"chunks","mf_ann_entries")),List(Nil,Nil))
    }
  }
  for(fault<-List("digest impostor","missing head with full acceptance")) test(s"refuse $fault without a partial replacement") {
    empty { s =>
      val p=Mixed.publications.head
      s.tx(c => stage(c,p).replace(c)); val next=p.copy(projection=p.projection.copy(version="next"),vectors=List(List(0d,1d,0d),p.vectors.head,List(0d,0d,1d)))
      val job=s.tx(c => stage(c,next))
      s.tx { c => if(fault=="digest impostor") exec(c,s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
        SELECT namespace,?,?,sha256(vector_send(embedding)),'[1,1,1]'::vector FROM pony_retrieval_accepted WHERE namespace=? AND job_id=? AND ordinal=0""",p.binding.id,p.binding.space.id,job.ns,job.fresh.job)
        else exec(c,"DELETE FROM pony_retrieval_head_chunks WHERE namespace=? AND source_id=? AND ordinal=0",job.ns,job.source)
      }
      def state=s.tx(c => snapshot(c,"chunks","mf_ann_entries","sources","generations","accepted","jobs","head_chunks","parked_chunks"))
      val before=state; intercept[IllegalStateException](s.tx(job.replace)); assertEquals(state,before)
    }
  }
}

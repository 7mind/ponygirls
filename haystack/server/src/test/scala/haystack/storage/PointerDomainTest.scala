package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.ItemApi
import haystack.application.{TestItems, TestQueries}
import haystack.domain.*
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import io.circe.Json
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import java.util.Random
import TestSupport.*

/** What the pointer cases share: a policy that approves every field, and a field key wider than any index key. */
private[storage] object PointerFixtures {
  val policy=ProjectionPolicy("synthetic-explicit-all-fields",false,Vector(""),64)
  val body="pointerdomainneedle exact 🦄 slice"
  private val alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-/~"
  val wide={
    val random=new Random(0x504f494e544552L)
    Vector.fill(4096)(alphabet.charAt(random.nextInt(alphabet.length))).mkString
  }
  def pointer(key:String):String="/"+key.replace("~","~0").replace("/","~1")
  def document(key:String):String=doc("synthetic pointer fixture",Json.obj(key->Json.fromString(body)).noSpaces)
}

/** Behavioral-Active / Blackbox-Atomic: the projection itself, which reaches no store. */
class PointerProjectionTest extends ContractSuite {
  import PointerFixtures.*
  test("approved policy and write admission retain a 4096 ASCII field key and exact provenance") {
    assert(policy.approved(Vector(wide)))
    val accepted=op(key="p:wide",document=document(wide))
    assert(accepted.document.isRight)
    val item=Mutation.decide(accepted,Alice,Now,None).toOption.get
    val projected=policy.project(item)
    assertEquals(projected.chunks.size,1)
    assertEquals(projected.chunks.head.text,body)
    assertEquals(projected.chunks.head.provenance.pointer,Some(pointer(wide)))
    assertEquals(projected.audience,Set("authenticated"))
  }
}

/** Behavioral-Active / Blackbox-GoodCommunication: admitted field keys retain
  * exact provenance through the actual transactional repository and its index, on each storage.
  */
abstract class PointerDomainContract(adapter:StorageAdapter) extends ContractSuite {
  import PointerFixtures.*
  private def ready(f:(StoreUnderTest,HaystackStorage,TestQueries,ItemApi)=>IO[Unit]):Unit=
    run(adapter.store.use { store=>for{
      storage<-IO(store.open(policy,None,IndexingPolicy.defaults))
      _<-storage.migrate(Activity)
      retrieval=TestQueries(new HaystackRetrieval(policy,None,storage.index,storage.background,None,16))
      _<-storage.initializeProjection
      service=TestItems(storage.items,(_,_)=>IO.unit,IO.pure(Now))
      _<-f(store,storage,retrieval,service)
    }yield() })
  private def exact(storage:HaystackStorage,retrieval:TestQueries,field:String,id:String):IO[Unit]=for{
    page<-retrieval.search("pointerdomainneedle",RetrievalMode.Lexical,Some("p"),false,0,20)
    hit=page.hits.find(_.id==id)
    _=assert(hit.nonEmpty,"committed item missing from lexical retrieval")
    _=assertEquals(hit.get.chunk.text,body)
    _=assertEquals(hit.get.chunk.provenance,ChunkProvenance("fields",Some(pointer(field)),Some(0),Some(body.length)))
    filtered<-retrieval.search("pointerdomainneedle",RetrievalMode.Lexical,Some("other-project"),false,0,20)
    _=assert(filtered.hits.isEmpty,"project filter bypassed")
    denied<-storage.index.unit(_.search(RetrievalQuery(Principals.one("not-authenticated"),"pointerdomainneedle",RetrievalMode.Lexical,Vector.empty,false,0,20,EpochSeconds.fromInstant(Now)),None))
    _=assert(denied.hits.isEmpty,"retrieval audience filter bypassed")
  }yield()

  test("short approved key commits and replays with exact content under live retrieval filters ["+adapter.label+"]") { ready { (_,storage,retrieval,service)=>for{
    request<-IO(requestId())
    first<-service.put("p:short",document("public/~literal"),0L,request,Alice).rethrow
    _=assert(first.revision==1L && !first.replayed)
    replay<-service.put("p:short",document("public/~literal"),0L,request,Alice).rethrow
    _=assert(replay.replayed && replay.revision==1L)
    _<-exact(storage,retrieval,"public/~literal","p:short")
  }yield() } }

  test("approved incompressible 4096 ASCII key PUT and lexical retrieval preserve exact document and pointer ["+adapter.label+"]") { ready { (_,storage,retrieval,service)=>for{
    request<-IO(requestId())
    first<-service.put("p:wide",document(wide),0L,request,Alice).rethrow
    _=assert(first.revision==1L && !first.replayed)
    _<-exact(storage,retrieval,wide,"p:wide")
    read<-service.get("p:wide",None).rethrow
    _=assertEquals(read.documentCanonical,op(key="p:wide",document=document(wide)).documentCanonical)
    replay<-service.put("p:wide",document(wide),0L,request,Alice).rethrow
    _=assert(replay.replayed && replay.revision==1L)
  }yield() } }

  test("startup rebuilds a previous identity policy without changing authoritative revision history or replay ["+adapter.label+"]") { ready { (store,storage,retrieval,_)=>
    val operation=op(key="p:upgrade",document=document("public/~literal"))
    val repo=storage.items
    val oldPolicy=RetrievalChecks.hash(Json.arr(Json.fromString("haystack-projection-v1"),Json.fromString(policy.name),Json.fromBoolean(policy.includeMetadata),Json.arr(policy.approvedFieldPrefixes.map(Json.fromString)*),Json.fromInt(policy.maxChunkBytes)).noSpaces)
    for{
      // What an earlier server left: the item, and its source under the identity of the earlier policy.
      (plain,unbound)<-store.unbound(None)
      first<-plain.commit(operation,Alice,Now)
      item<-plain.current(operation.key).map(_.get)
      history<-plain.history(operation.key)
      legacy=policy.project(item).copy(version=s"1/$oldPolicy",chunks=policy.project(item).chunks.map(ch=>ch.copy(id=s"${ch.provenance.field}:${ch.provenance.pointer.get}:${ch.provenance.start.get}")))
      _<-unbound.unit(_.put(legacy))
      _<-storage.initializeProjection
      _<-exact(storage,retrieval,"public/~literal","p:upgrade")
      page<-retrieval.search("pointerdomainneedle",RetrievalMode.Lexical,Some("p"),false,0,20)
      _=assertEquals(page.hits.head.version,s"1/${policy.id}")
      _=assertNotEquals(page.hits.head.version,legacy.version)
      after<-repo.current(operation.key)
      _=assertEquals(after.map(v=>(v.key,v.revision,v.documentCanonical,v.metadata)),Some((item.key,item.revision,item.documentCanonical,item.metadata)))
      afterHistory<-repo.history(operation.key)
      _=assertEquals(afterHistory,history)
      replay<-repo.commit(operation,Alice,Later)
      _=assertEquals(replay,first.copy(replayed=true))
    }yield()
  } }
}
class MemoryPointerDomainTest extends PointerDomainContract(MemoryStorageAdapter)
class PostgresPointerDomainTest extends PointerDomainContract(PostgresStorageAdapter)
class ClickHousePointerDomainTest extends PointerDomainContract(ClickHouseStorageAdapter)

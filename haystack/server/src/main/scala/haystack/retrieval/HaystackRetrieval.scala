package haystack.retrieval

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.*
import ponygirls.losslessjson.LosslessJson
import ponygirls.retrieval.*
import java.time.Instant
import scala.concurrent.duration.*

/** Operator-approved corpus. Pointer prefixes are decoded RFC6901 components,
  * not string prefix guesses. Empty prefix explicitly approves all string leaves.
  * Numbers/booleans/null/credentials are never inferred as searchable text. */
final case class ProjectionPolicy(name:String,includeMetadata:Boolean,approvedFieldPrefixes:Vector[String],maxChunkBytes:Int) {
  private def decode(raw:String):Vector[String]={
    if(raw=="") Vector.empty
    else if(!raw.startsWith("/") || "~(?![01])".r.findFirstIn(raw).nonEmpty) throw Fault("config","invalid approved field pointer")
    else raw.drop(1).split("/",-1).toVector.map(_.replace("~1","/").replace("~0","~"))
  }
  val prefixes:Vector[Vector[String]]=approvedFieldPrefixes.map(decode)
  if(name.isEmpty || maxChunkBytes<4 || maxChunkBytes>ProjectionPolicy.MaxChunkBytes || approvedFieldPrefixes.distinct.size!=approvedFieldPrefixes.size) throw Fault("config","invalid projection policy")
  val id:String=RetrievalChecks.hash(io.circe.Json.arr(io.circe.Json.fromString("haystack-projection-v2"),io.circe.Json.fromString(name),io.circe.Json.fromBoolean(includeMetadata),io.circe.Json.arr(approvedFieldPrefixes.map(io.circe.Json.fromString)*),io.circe.Json.fromInt(maxChunkBytes)).noSpaces)
  def approved(path:Vector[String]):Boolean=prefixes.exists(prefix=>path.startsWith(prefix))
  private def pointer(parts:Vector[String]):String=parts.map(_.replace("~","~0").replace("/","~1")).mkString("/","/","")
  private def chunkId(field:String,ptr:String,start:Int):String=RetrievalChecks.hash(io.circe.Json.arr(io.circe.Json.fromString("haystack-chunk-id-v1"),io.circe.Json.fromString(field),io.circe.Json.fromString(ptr),io.circe.Json.fromInt(start)).noSpaces)
  private def chunks(field:String,ptr:String,text:String):List[InputChunk]={
    val out=List.newBuilder[InputChunk];var start=0;var at=0;var bytes=0
    while(at<text.length){
      val cp=text.codePointAt(at);val length=Character.charCount(cp);val width=if(cp<128)1 else if(cp<2048)2 else if(cp<65536)3 else 4
      if(bytes+width>maxChunkBytes && at>start){out+=InputChunk(chunkId(field,ptr,start),text.substring(start,at),ChunkProvenance(field,Some(ptr),Some(start),Some(at)));start=at;bytes=0}
      at+=length;bytes+=width
    }
    if(at>start)out+=InputChunk(chunkId(field,ptr,start),text.substring(start,at),ChunkProvenance(field,Some(ptr),Some(start),Some(at)))
    out.result()
  }
  /** What the index holds of the item under this policy: its approved text in chunks, its exact attributes, the one
    * audience of authenticated callers, the archive flag, and as owners its creator and the author of this revision.
    * The version names the revision and the policy, and an index holds one content under a version: it refuses the
    * version again with other chunks, and with the same chunks in another order.
    *
    * Computed from the item's key, revision, metadata and canonical text, the text read as every store reads it
    * (`DocumentCodec.decodeStored`), and from nothing else: never from `item.document`. A commit holds the document of
    * its request, whose objects have their members in the order they were sent in; a store keeps the canonical text,
    * which has them in the order of their keys, and start-up projects what it reads back. Projecting the text makes
    * the two the same function of the same input: the chunks of `fields` are in the order of the stored text at a
    * commit as at every later start, whatever the canonical encoding decides (the order of members at every depth,
    * the spelling of a string, white space). It costs each projection one more reading of the text.
    *
    * Pure: every storage projects an item with it in the unit of work that writes the item. */
  def project(item:StoredItem):SourceProjection={
    val d=DocumentCodec.decodeStored(item.documentCanonical);val out=List.newBuilder[InputChunk]
    if(includeMetadata){
      out++=chunks("title","/title",d.title);out++=chunks("description","/description",d.description)
      d.tags.zipWithIndex.foreach((tag,i)=>out++=chunks("tags",s"/tags/$i",tag))
    }
    def leaves(value:LosslessJson.Value,path:Vector[String]):Unit=value match{
      case s:LosslessJson.Str if approved(path)=>out++=chunks("fields",if(path.isEmpty)"" else pointer(path),s.value)
      case a:LosslessJson.Arr=>a.values.zipWithIndex.foreach((v,i)=>leaves(v,path:+i.toString))
      case o:LosslessJson.Obj=>o.fields.foreach((key,v)=>leaves(v,path:+key))
      case _=>()
    }
    leaves(d.fields,Vector.empty)
    val attrs=Vector("project"->item.key.project,"type"->d.docType,"status"->d.status,"importance"->d.importance,"human-attention"->d.humanAttention).map((k,v)=>ProjectionAttribute(AttributeKey.parse(k),AttributeValue(v)))
    SourceProjection(item.key.qualified,s"${item.revision}/$id",out.result(),attrs,Set("authenticated"),true,d.status=="archived",None,
      owners=Set(item.metadata.createdBy,item.metadata.modifiedBy))
  }
}

object ProjectionPolicy {
  /** The most bytes a policy may give a chunk. */
  val MaxChunkBytes: Int = 256*1024
}

object HaystackRetrieval {
  private val Version = "([1-9][0-9]{0,18})/[0-9a-f]{64}".r

  /** A retained generation can use an earlier projection policy. Only the canonical item revision is needed. */
  private[haystack] def originatingRevision(version: String): Option[Long] = version match {
    case Version(revision) => revision.toLongOption
    case _ => None
  }

  /** Start-up, for one current item, inside the unit of work `index` belongs to and that read the item: its head as a
    * commit projects it under `policy`, then the owners of a publication that has none. `authorOf` answers the author
    * of a revision of this item from the same unit of work; none for a revision the store no longer holds. */
  private[haystack] def reproject(index: RetrievalUnit, policy: ProjectionPolicy, item: StoredItem, authorOf: Long => Option[String]): Unit = {
    index.put(policy.project(item))
    attribute(index, item, authorOf)
  }
  /** The second half of [[reproject]], for a store that asks the index first which publications have no owners. */
  private[haystack] def attribute(index: RetrievalUnit, item: StoredItem, authorOf: Long => Option[String]): Unit =
    // The publication can lag the head, including across projection policy changes.
    // Use only its exact revision's author; missing history leaves the publication hidden.
    index.backfillPublishedOwners(item.key.qualified) { version =>
      originatingRevision(version).flatMap(authorOf).fold(Set.empty[String])(author => Set(item.metadata.createdBy, author))
    }
}

/** Ranked retrieval over the index of Haystack's storage, whatever keeps it: the queries of `/api/v1/retrieve` and of
  * the MCP tool, and the worker that embeds what item writes projected. `policy` and `profile` are the corpus policy and
  * the embedding profile the storage projects under (no profile: a lexical-only index). `index` runs the units of work
  * of queries, which only read; `background` those of the worker, on the capacity `HaystackStorage.background` states. */
final class HaystackRetrieval(val policy:ProjectionPolicy,val profile:Option[RetrievalProfile],index:RetrievalStore,background:RetrievalStore,val embedding:Option[EmbeddingClient],val batchSize:Int) {
  /** Modes this server can serve: semantic/hybrid need both the query embedding client and the registered profile. */
  val modes:List[RetrievalMode]=
    if(embedding.nonEmpty && profile.nonEmpty) List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid) else List(RetrievalMode.Lexical)
  def search(text:String,mode:RetrievalMode,project:Option[String],includeArchived:Boolean,offset:Int,limit:Int):IO[RetrievalPage]=for{
    now<-IO.realTimeInstant
    query=RetrievalQuery(Principals.one("authenticated"),text,mode,project.toVector.map(p=>AttributeFilter.Equal(AttributeKey.parse("project"),AttributeValue(p))),includeArchived,offset,limit,EpochSeconds.fromInstant(now))
    vector<-QueryVector(embedding,mode,text)
    page<-index.read(_.search(query,vector))
    // Fresh delivery-time eligibility/ACL check, preserving immutable hit version.
    visible<-index.read(view=>page.hits.filter(hit=>view.visible(query,hit)))
  }yield page.copy(hits=visible)
  /** The indexing worker over `background` (restart-robustness spec §5): what requests and the fail-closed auth reload
    * can wait for behind it is `HaystackStorage.background`'s to state. */
  def worker(events:IndexingEvent=>IO[Unit]):Option[IndexingWorker]=embedding.map(client=>new IndexingWorker(background,client,batchSize,120,500.millis,IO.realTimeInstant,events))
  def run(events:IndexingEvent=>IO[Unit]):IO[Nothing]=worker(events).fold(IO.never)(_.run)
}

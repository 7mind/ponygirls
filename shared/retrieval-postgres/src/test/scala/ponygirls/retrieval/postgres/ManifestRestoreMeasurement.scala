package ponygirls.retrieval.postgres

import java.sql.DriverManager
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Using

/** Synthetic production-sized restore on the disposable cluster started by measure-restore.sh. */
object ManifestRestoreMeasurement {
  import Jdbc.*

  def main(args: Array[String]): Unit = {
    val count=80096
    val dimensions=768
    val pageSize=400
    val profile=RetrievalProfile(EmbeddingSpace("restore-shape","offline",dimensions,false,"","","cosine"),"synthetic")
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
    val index=PostgresRetrieval.manifest("restore-shape",None,CandidatePolicy.candidatesPerLeg,None)
    val authority=ManifestAuthority("offline-measurement",None)
    val owner="owner"
    val owners=Set(owner)
    val header=ManifestDescription(Vector.empty,Set("reader"),true,false,None)
    val provenance=ChunkProvenance("body",None,None,None)
    val segments=Vector(1300,220,80).map(n => ("alpha "*((n+5)/6)).take(n))
    val variants=Vector.tabulate(257)(i => List.tabulate(dimensions)(j => ((j+i)%257-128)/256d))
    val data=Vector.tabulate(count)(i => RestorePiece(InputChunk.withSegments(f"piece-$i%058d","",provenance,segments),
      HeldOrdinal.Legacy(Option.when(i%19!=0)(i)),Some(variants(i%variants.size))))
    val declared=data.foldLeft(StageProgress.Empty)(HeldProgress.append)
    val held=HeldPublication("legacy","session",Incarnation(1,true),ManifestPin("legacy","legacy-pin"),owners,Some(owner),
      LexicalRule.id,mode,count,declared.digest)
    val proof: HeldProof = {
      case HeldAccess.Import(s) => s.held==held && s.checkpoint=="offline-export"
      case HeldAccess.Export(h) => h.contentDigest==declared.digest && h.owners==owners && h.vectors==mode
    }
    Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
      c.setAutoCommit(false)
      index.initialize(c); c.commit()
      require(one(c,"SELECT current_setting('fsync')='on' AND current_setting('synchronous_commit')='on'")(_.getBoolean(1)).contains(true))
      def unit[A](run: RetrievalUnit => A): A = {
        val result=PostgresRetrieval.joint(c,List(index))(j => run(j.view(index)))
        c.commit(); result
      }
      def measure[A](phase: String,units: => Int)(run: => A): A = {
        val before=one(c,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get; c.commit()
        val start=System.nanoTime(); val result=run; val elapsed=System.nanoTime()-start
        val delta=one(c,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)::bigint",before)(_.getLong(1)).get
        c.commit()
        println(f"$phase units=$units wal_bytes=$delta ms=${elapsed/1e6}%.1f")
        result
      }
      val id="session"
      val version="restored"
      val pages=(0 until count by pageSize).toVector
      val token=measure("prepare",3+pages.size) {
        val life=unit(_.createIncarnation(id,Incarnation.Initial)(true))
        val root=unit(_.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,None,owners),version,header,0)))
        val s=RestoreSpec(StageSpec(id,life,version,None,authority,LexicalRule.id,mode,count,root,owners,Some(owner),None,declared.digest,None),held,"offline-export")
        val t=unit(_.beginRestore(s)(Some(authority),proof))
        val progress=pages.foldLeft(StageProgress.Empty)((_,i) =>
          unit(_.restorePart(t,RestorePart.Chunks(i,data.slice(i,i+pageSize)))(Some(authority),proof)))
        require(progress==declared)
        t
      }
      measure("seal",pages.size) {
        val finalPage=pages.foldLeft(SealProgress(0,false))((seal,_) => unit(_.sealRestore(token,declared,seal.checked)(Some(authority),proof)))
        require(finalPage.sealedVersion)
      }
      val pin=measure("switch",1)(unit(_.restore(token)(Some(authority),proof)))
      val (stored,vectorBytes)=one(c,"SELECT coalesce(sum(pg_column_size(p)),0),coalesce(sum(octet_length(vector_send(embedding))),0) FROM pony_retrieval_mf_pieces p")(
        r => (r.getLong(1),r.getLong(2))).get
      c.commit()
      println(s"pieces=$count dimensions=$dimensions piece_tuple_bytes=$stored vector_send_bytes=$vectorBytes")
      var wireBytes=0L
      measure("readback",pages.size) {
        pages.foreach { i =>
          val expected=data.slice(i,i+pageSize)
          val page=unit(_.publishedVectors(id,pin,i,expected.size,ReadDeadline.StoreDefault)(proof))
          require(page.pieces.size==expected.size)
          page.pieces.iterator.zip(expected).zipWithIndex.foreach { case ((row,p),offset) =>
            require(row.slot==i+offset && row.chunkId==p.chunk.id && row.ordinal==p.ordinal &&
              row.components.lazyZip(p.components.get).forall((a,b) => java.lang.Double.doubleToRawLongBits(a)==java.lang.Double.doubleToRawLongBits(b)))
            wireBytes+=ManifestEncoding.VectorFramingBytes+row.components.size.toLong*java.lang.Float.BYTES
          }
        }
      }
      require(wireBytes==vectorBytes)
      println(s"read_vector_bytes=$wireBytes")
    }
  }
}

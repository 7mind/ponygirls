package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.DriverManager
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Using

/** Offline measurement on the disposable cluster started by measure-carry.sh. */
object ManifestCarryMeasurement {
  import Jdbc.*
  import StagePart.*

  def main(args: Array[String]): Unit = {
    val carried=79760
    val appended=336
    val leafRows=400
    val dimensions=768
    val profile=RetrievalProfile(EmbeddingSpace("carry-shape","offline",dimensions,false,"","","cosine"),"synthetic")
    val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
    val index=PostgresRetrieval.manifest("carry-shape-"+UUID.randomUUID(),Some(profile),CandidatePolicy.candidatesPerLeg,None)
    val id="synthetic-session"
    val authority=ManifestAuthority("offline-measurement",None)
    val owners=Set("owner")
    val header=ManifestDescription(Vector.empty,Set("reader"),true,false,None)
    val provenance=ChunkProvenance("body",None,None,None)
    val vector=Some(List.fill(dimensions)(0.125))
    val segments=Vector(1300,220,80).map(n => ("alpha "*((n+5)/6)).take(n))
    val pieces=Vector.tabulate(carried+appended)(i => InputChunk.withSegments(f"piece-$i%058d","",provenance,segments))
    val digests=pieces.iterator.map(StageProgress.pieceDigest(_,vector)).toVector
    def digest(n: Int): String = digests.iterator.take(n).foldLeft(StageProgress.Empty)(StageProgress.combine).digest
    def whole(from: Int,end: Int): Vector[StagePart] =
      (from until end by leafRows).iterator.map { i =>
        val chunk=pieces.slice(i,math.min(i+leafRows,end)); Chunks(i,chunk,Vector.fill(chunk.size)(vector))
      }.toVector

    val passwordFile=sys.env.getOrElse("MANIFEST_CARRY_PASSWORD_FILE",throw new IllegalStateException("Use scripts/measure-carry.sh to run the measurement"))
    val password=Files.readString(Path.of(passwordFile)).stripLineEnd
    Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres",password)) { c =>
      c.setAutoCommit(false)
      index.initialize(c); c.commit()
      val ns=key(index.namespace)
      require(one(c,"SELECT current_setting('fsync')='on' AND current_setting('synchronous_commit')='on'")(_.getBoolean(1)).contains(true))
      def unit[A](run: RetrievalUnit => A): A = {
        val result=PostgresRetrieval.joint(c,List(index))(j => run(j.view(index)))
        c.commit(); result
      }
      def lsn(): String = one(c,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get
      def measure[A](version: String,phase: String,units: => Int)(run: => A): A = {
        val before=lsn(); c.commit()
        val start=System.nanoTime(); val result=run; val elapsed=System.nanoTime()-start
        val delta=one(c,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)::bigint",before)(_.getLong(1)).get
        c.commit()
        println(f"$version $phase units=$units wal_bytes=$delta ms=${elapsed/1e6}%.1f")
        result
      }
      val life=unit(u => u.createIncarnation(id,u.incarnation(id))(true))
      def version(name: String,n: Int,parent: Option[ManifestPin],parts: Vector[StagePart]): ManifestPin = {
        val expected=unit(_.manifestHead(id)); val declared=digest(n)
        val (t,progress)=measure(name,"stage",2+parts.size) {
          val d=unit(_.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(name,expected,owners),name,header,0)))
          val t=unit(_.beginStage(StageSpec(id,life,name,expected,authority,LexicalRule.id,mode,n,d,owners,None,parent,declared,None))(Some(authority)))
          val progress=parts.foldLeft(StageProgress.Empty)((_,p) => unit(_.stagePart(t,p)(Some(authority))))
          require(progress==StageProgress(n,declared))
          (t,progress)
        }
        var seals=0
        measure(name,"seal",seals) {
          var page=SealProgress(0,false)
          while(!page.sealedVersion && seals<n) {
            page=unit(_.sealStage(t,progress,page.checked)(Some(authority))); seals+=1
          }
          require(page.sealedVersion)
        }
        val pin=measure(name,"install",1)(unit(_.installStage(t)(Some(authority))))
        val (payload,addresses)=one(c,"""SELECT coalesce(sum(p.count),0),count(*) FROM pony_retrieval_mf_ranges r
          LEFT JOIN pony_retrieval_mf_parts p ON p.namespace=r.namespace AND p.part=r.part AND r.carry_digest IS NULL
          WHERE r.namespace=? AND r.token=?""",ns,t.id)(r => (r.getLong(1),r.getLong(2))).get
        c.commit()
        println(s"$name new_payload_rows=$payload ranges=$addresses")
        pin
      }
      val parent=version("parent",carried,None,whole(0,carried))
      val grouped=(0 until carried by ManifestEncoding.CarryRows).iterator.map { i =>
        Carried(i,math.min(carried-i,ManifestEncoding.CarryRows),i)
      }.toVector
      version("carried",pieces.size,Some(parent),grouped++whole(carried,pieces.size))
      version("whole",pieces.size,None,whole(0,pieces.size))
    }
  }
}

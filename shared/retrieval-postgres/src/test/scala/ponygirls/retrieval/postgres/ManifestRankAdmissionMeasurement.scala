package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.Connection
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,provenance}

/** Run against a fresh owned cluster, once to load and then on each revision to measure the same rows. */
object ManifestRankAdmissionMeasurement {
  import Jdbc.*
  import ManifestRankAdmissionFixture.*

  private val Sources=512
  private val Pieces=48
  private val Dimensions=768
  private val Runs=7
  private val Warmups=2
  private val profile=RetrievalProfile(EmbeddingSpace("rank-shape","offline",Dimensions,false,"","","cosine"),"synthetic")
  private val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val adapter=index("manifest-rank-admission-measurement",profile,CandidatePolicy.candidatesPerLeg)
  private val broadReader="broad-reader"
  private val narrowReader="narrow-reader"
  private val broadGroup="broad-group"
  private val narrowGroup="narrow-group"
  private val vector=List.tabulate(Dimensions)(d => if(d%2==0) 0.125 else -0.25)
  private def owner(i: Int): String = s"owner-$i"
  private def session(i: Int): String = f"session-$i%04d"
  private def row(i: Int): (InputChunk,Option[List[Double]]) = {
    val chunk=InputChunk(s"piece-$i",if(i%2==0) "alpha copper" else "beta quartz",provenance)
    val offAxis=vector.updated(i%Dimensions,0.5)
    (chunk,Some(offAxis))
  }
  private def load(): Unit = {
    PostgresBackend.tx { c =>
      require(one(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).contains(true),
        "use a fresh owned PostgreSQL cluster")
      adapter.initialize(c)
      unit(c,adapter) { u =>
        u.setAdmissionEnabled(broadReader,true)
        u.setAdmissionMembership(broadReader,broadGroup,true)
        u.setAdmissionEnabled(narrowReader,true)
        u.setAdmissionMembership(narrowReader,narrowGroup,true)
      }
    }
    val initial=Vector.tabulate(Pieces)(row)
    val whole=Vector(pieces(0,initial.take(Pieces/2)),pieces(Pieces/2,initial.drop(Pieces/2)))
    val fresh=Vector.tabulate(2)(i => row(Pieces+i))
    for(i <- 0 until Sources) {
      val id=session(i)
      val desc=header.copy(attributes=attributes(if(i==0) "needle" else "hay"))
      val parent=PostgresBackend.tx(c => unit(c,adapter) { u =>
        u.setAdmissionEnabled(owner(i),true)
        u.setAdmissionMembership(owner(i),broadGroup,true)
        if(i==0) u.setAdmissionMembership(owner(i),narrowGroup,true)
        install(u,id,"whole",owner(i),desc,mode,initial,whole,None)
      })
      if(i%2==0) {
        val clipped=initial.slice(1,Pieces-1)++fresh
        val parts=Vector(StagePart.Carried(0,Pieces-2,1),pieces(Pieces-2,fresh))
        PostgresBackend.tx(c => unit(c,adapter)(install(_,id,"carried",owner(i),desc,mode,clipped,parts,Some(parent))))
      }
    }
    PostgresBackend.tx { c =>
      exec(c,"ANALYZE")
      val pg=one(c,"SHOW server_version")(_.getString(1)).get
      val pgvector=one(c,"SELECT extversion FROM pg_extension WHERE extname='vector'")(_.getString(1)).get
      val counts=one(c,"""SELECT (SELECT count(*) FROM pony_retrieval_mf_heads),
        (SELECT sum(chunk_count) FROM pony_retrieval_mf_heads),(SELECT count(*) FROM pony_retrieval_mf_pieces),
        (SELECT count(*) FROM pony_retrieval_mf_ranges)""")(r => (r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4))).get
      println(s"PostgreSQL $pg, pgvector $pgvector, ${Dimensions}d, (heads,logical pieces,physical pieces,ranges)=$counts")
    }
  }

  private def measure(dir: Path): Unit = {
    val narrow=request(narrowReader)
    val hay=AttributeFilter.Equal(field,AttributeValue("hay"))
    val filtered=narrow.copy(scope=narrow.scope.copy(filters=Vector(AttributeFilter.Not(hay))))
    val requests=List("broad" -> request(broadReader),"narrow" -> filtered).map { (name,r) =>
      name -> r.copy(page=RankPage.Page(0,10))
    }
    def timed(c: Connection,r: RankRequest): (Long,Ranked) = {
      val start=System.nanoTime()
      val ranked=adapter.rank(c,r,Some(vector))
      (System.nanoTime()-start,ranked)
    }
    PostgresBackend.tx { c =>
      val initial=requests.map { (name,r) =>
        val p=plan(adapter,r,vector)
        val explain=rows(c,"EXPLAIN (ANALYZE, BUFFERS) "+p.sql,p.args*)(_.getString(1))
        Files.writeString(dir.resolve(s"$name.plan"),explain.mkString("\n")+"\n")
        val expected=(0 until Warmups).map(_ => timed(c,r)._2).last
        require(expected.legRows.contains(if(name=="broad") adapter.candidatesPerLeg.toLong else Pieces.toLong))
        Files.writeString(dir.resolve(s"$name.ranked"),expected.toString+"\n")
        expected
      }
      val samples=Vector.fill(Runs)(requests.zip(initial).map { case ((_,r),expected) =>
        val (elapsed,result)=timed(c,r)
        require(result==expected)
        elapsed/1e6
      }).transpose
      requests.map(_._1).zip(samples).foreach { (name,times) =>
        println(s"$name samples_ms=${times.map(t => f"$t%.2f").mkString(",")} median_ms=${f"${times.sorted.apply(Runs/2)}%.2f"}")
      }
    }
  }

  def main(args: Array[String]): Unit = args.toList match {
    case "load" :: Nil => load()
    case "measure" :: dir :: Nil => measure(Path.of(dir))
    case _ => throw new IllegalArgumentException("expected load or measure <run directory>, using the owned PostgreSQL fixture")
  }
}

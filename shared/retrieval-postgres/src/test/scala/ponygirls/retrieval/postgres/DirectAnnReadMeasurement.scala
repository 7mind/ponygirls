package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.Connection
import io.circe.Json
import ponygirls.retrieval.{Vectors as _,*}
import ponygirls.retrieval.contract.ControlledFixtures

/** Owned-schema measurements, not recall assertions. Supply the output directory and experiment name.
  * Creation of linked rows here is a synthetic bulk plant, not a publisher or a conversion. */
private[postgres] object DirectAnnReadMeasurement {
  import Jdbc.*
  import DirectAnnReadFixture.*
  private def binding(x: Value): String = x match {
    case b: Array[Byte] => "bytea:"+java.util.HexFormat.of().formatHex(b)
    case BytesArray(xs) => "bytea[]:"+Json.fromValues(xs.map(b => Json.fromString(java.util.HexFormat.of().formatHex(b)))).noSpaces
    case v: VectorText => v.text
    case other => other.toString
  }
  private def observe(c: Connection,index: PostgresRetrieval,q: RetrievalQuery,wanted: List[Double],path: Path): Either[ManifestAnnIndex.NotReady,RetrievalPage] = {
    val plan=index.plan(c,q,Some(wanted))
    Files.writeString(Path.of(path.toString+".sql"),plan.sql+"\n-- bindings:\n"+plan.args.map(binding).mkString("\n"))
    def page()=try Right(index.search(c,q,Some(wanted))) catch {
      case e: RetrievalError if e.code=="config" && e.getCause.isInstanceOf[ManifestAnnIndex.NotReady] =>
        Left(e.getCause.asInstanceOf[ManifestAnnIndex.NotReady])
    }
    val before=System.nanoTime(); val cold=page(); val middle=System.nanoTime(); val warm=page(); val after=System.nanoTime()
    val raw=explain(c,plan)
    Files.writeString(Path.of(path.toString+".json"),raw)
    val graph=nodes(raw).filter(_.get[String]("Index Name").contains(ManifestAnnIndex.name(index.profile.get.space.dimensions)))
    val walks=graph.map(n => (n.get[Double]("Actual Rows").toOption.get,n.get[Int]("Actual Loops").toOption.get,
      n.get[Int]("Shared Hit Blocks").toOption.get,n.get[Int]("Shared Read Blocks").toOption.get))
    val settings=List("hnsw.ef_search","hnsw.iterative_scan","hnsw.max_scan_tuples","hnsw.scan_mem_multiplier").flatMap(k =>
      one(c,"SELECT current_setting(?, true)",k)(r => Option(r.getString(1)).map(v => s"$k=$v")).flatten)
    val hits=warm.fold(e => s"config/${e.state}",p => s"total=${p.total} pending=${p.pending} hits=${p.hits.map(h => h.id+":"+h.chunk.id).mkString(",")}")
    println(s"page ${path.getFileName} walk(rows,loops,hit,read)=$walks ${settings.mkString(" ")} $hits ms=${(middle-before)/1e6},${(after-middle)/1e6} stable=${warm==cold}")
    warm
  }
  private def compare(c: Connection,p: RetrievalProfile,q: RetrievalQuery,wanted: List[Double],budget: Int,path: Path): Unit = {
    val exact=new PostgresRetrieval(namespace,Some(p),budget,SemanticScan.Exact)
    val adaptive=new PostgresRetrieval(namespace,Some(p),budget,SemanticScan.Adaptive(0))
    observe(c,exact,q,wanted,Path.of(path.toString+"-exact"))
    observe(c,adaptive,q,wanted,Path.of(path.toString+"-adaptive"))
  }

  private def randomExperiment(out: Path): Unit = {
    val p=profile(DirectAnnFixture.Window.dimensions)
    for(g <- List(0,40,400,4000); order <- orders) {
      val (chunks,asks)=corpus(p,g,order)
      val label=s"random-$g-$order"
      DirectAnnFixture.withPredecessor { store =>
        plant(store,p,chunks)
        asks.foreach { a => store.tx { c =>
          val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",limit=a.limit)
          compare(c,p,q,a.v,window,out.resolve(s"$label-${a.id}"))
        } }
      }
    }
  }
  private def fixed(out: Path,group: Int): Unit = {
    val p=profile(DirectAnnFixture.Window.dimensions); val (centre,targets,rest)=randomVectors(p.space.dimensions)
    val shifted=centre.updated(1,centre(1)+0.05d)
    val equal=Vector.tabulate(group)(i => Chunk(s"duplicate-${i%4}",i/4,shifted))
    DirectAnnFixture.withPredecessor { store =>
      plant(store,p,Vector(Chunk("prior",0,centre))++equal++rest++targets)
      for(label <- List("broad","selective")) store.tx { c =>
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",principals=Principals.one(if(label=="broad") "reader" else "duplicate-3"),limit=1)
        compare(c,p,q,centre,1,out.resolve(s"fixed-$group-$label"))
      }
    }
  }

  /** Distinct entries share one crossing distance. In the eight-entry cell the first two source keys
    * have two references each, so all three winning sources fit in the twelve kept chunks. Entries at
    * greater distances also fit the entry FETCH but must not be expanded. */
  private def sharedCut(out: Path,entries: Int,perEntry: Int,budget: Int): Unit = {
    val d=DirectAnnFixture.Window.dimensions; val p=profile(d); val (_,targets,rest)=randomVectors(d)
    val wanted=1d :: List.fill(d-1)(0d); val ordinals=Array.fill(4)(0)
    val tied=Vector.tabulate(entries*perEntry) { i =>
      val source=if(entries==2) i%4 else if(i<4) i/2 else 2+i%2
      val entry=(i%entries + i/entries.max(4))%entries
      val ordinal=ordinals(source); ordinals(source)+=1
      Chunk(s"duplicate-$source",ordinal,wanted.updated(1+entry/2,if(entry%2==0) 0.125d else -0.125d))
    }
    DirectAnnFixture.withPredecessor { store =>
      plant(store,p,tied++rest++targets)
      store.tx { c =>
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",limit=budget)
        compare(c,p,q,wanted,budget,out.resolve(s"shared-cut-$entries-$perEntry"))
        val ns=key(namespace); val w=vector(wanted); val g=DirectAnnScan.gate(d,"true")
        val l=DirectAnnScan.leg(ns,p,w,ScopeSql.sources(ns,q.scope,false),_ => "true",budget.toLong*PostgresCandidatePolicy.annChunksPerCandidate)
        val cuts=RetrievalPlan(s"""WITH wanted AS MATERIALIZED(SELECT ?::vector AS v),${g.sql},picked AS MATERIALIZED(${l.sql})
          SELECT ann_gate.state AS ann_state,x.source_id,x.ordinal,ch.ann_entry_id FROM ann_gate JOIN picked x ON true
          JOIN pony_retrieval_chunks ch ON ch.namespace=? AND ch.id=x.id ORDER BY x.source_id,x.ordinal""",List[Value](w)++g.args++l.args:+ns)
        val keys=DirectAnnScan.read(c,d,cuts)(r => (unkey(r.getString(2)),r.getInt(3),r.getLong(4)))
        println(s"shared cut retained (source,ordinal,entry) $keys")
      }
    }
  }

  /** Two nearer singletons, four equal sources, a farther singleton, and a distinct winning chunk for
    * each of a hundred padding sources. Every winner precedes all remaining
    * padding by its cosine with the first axis; independent directions avoid a dense distractor ring. */
  private def scale(out: Path,dimensions: Int,chunkCount: Int,group: Int): Unit = {
    val p=profile(dimensions); val label=s"scale-$dimensions-$chunkCount-$group"
    val wanted=1d :: List.fill(dimensions-1)(0d)
    def draw(cosine: Double,i: Int): List[Double] = {
      val rng=new scala.util.Random(31781L+i*7517L); val tail=List.fill(dimensions-1)(rng.nextGaussian())
      val scale=math.sqrt((1-cosine*cosine)/tail.iterator.map(x => x*x).sum); cosine :: tail.map(_*scale)
    }
    val equal=draw(0.95d,2); val nearer=Vector(Chunk("near-1",0,draw(0.99d,0)),Chunk("near-2",0,draw(0.97d,1)))
    val dups=Vector.tabulate(group)(i => Chunk(s"duplicate-${i%4}",i/4,equal))
    val padding=Vector.tabulate(100)(i => Chunk(s"pad-$i",0,draw(0.92d-0.007d*i,i+4)))
    val main=nearer++dups++Vector(Chunk("farther",0,draw(0.93d,3)))++padding
    // Regenerate the wide padding in batches rather than retaining a matrix of boxed components in the VM.
    val chunks=new IndexedSeq[Chunk] {
      def length: Int=chunkCount
      def apply(index: Int): Chunk = if(index<main.size) main(index) else {
        val i=index-main.size; Chunk(s"pad-${i%100}",i/100+1,draw(0.18d-0.6d*i/(chunkCount-main.size),104+i))
      }
    }
    DirectAnnFixture.withPredecessor { store =>
      plant(store,p,chunks)
      store.tx { c =>
        val inventory=one(c,"SELECT count(*),count(DISTINCT source_id),count(DISTINCT ann_entry_id) FROM pony_retrieval_chunks WHERE namespace=?",key(namespace))(r => (r.getLong(1),r.getLong(2),r.getLong(3))).get
        println(s"inventory $label chunks,sources,entries=$inventory")
      }
      val index=store.reader(namespace,p,SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks))
      val exact=store.reader(namespace,p,SemanticScan.Exact)
      val base=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",limit=window)
      for(scope <- List("broad","selective")) store.tx { c =>
        val q=base.copy(principals=Principals.one(if(scope=="broad") "reader" else "pad-0"))
        val oracle=observe(c,exact,q,wanted,out.resolve(s"$label-$scope-exact"))
        val adaptive=observe(c,index,q,wanted,out.resolve(s"$label-$scope-adaptive"))
        if(chunkCount<=PostgresCandidatePolicy.exactScanChunks) require(adaptive==oracle,"inclusive count changed the exact page")
      }
      // Independent exact controls, with the entry index absent.
      store.tx { c =>
        exec(c,s"DROP INDEX ${ManifestAnnIndex.name(dimensions)}")
        val name="one-owner"; index.setAdmissionEnabled(c,name,true)
        exec(c,"INSERT INTO pony_retrieval_source_admission(namespace,source_id,account) VALUES(?,?,?)",key(namespace),key("pad-0"),ScopeSql.account(name))
        def record(route: String,handle: PostgresRetrieval,q: RetrievalQuery) =
          observe(c,handle,q,wanted,out.resolve(s"$label-absent-$route"))
        val oracle=record("broad-exact",exact,base)
        val broad=record("broad-adaptive",index,base)
        if(chunkCount<=PostgresCandidatePolicy.exactScanChunks) require(broad==oracle,"inclusive count required an index")
        else require(broad==Left(ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent)),"broad page did not refuse")
        for((scope,q) <- List("small-reader" -> base.withReader(name),
          "among-empty" -> base.copy(among=Some(SourceIds.of(Set.empty))),
          "among-one" -> base.copy(among=Some(SourceIds.of(Set("near-1")))))) {
          val control=record(s"$scope-exact",exact,q)
          require(record(scope,index,q)==control,s"$scope required an index or changed its exact page")
        }
      }
    }
  }

  def main(args: Array[String]): Unit = {
    val out=Path.of(args(0)); Files.createDirectories(out)
    args(1) match {
      case "random" => randomExperiment(out)
      case "shared-pair" => sharedCut(out,2,400,1)
      case "shared-cut" => sharedCut(out,8,50,3)
      case "fixed" => args.drop(2).map(_.toInt).foreach(fixed(out,_))
      case "scale" => scale(out,args(2).toInt,args(3).toInt,args(4).toInt)
    }
  }
}

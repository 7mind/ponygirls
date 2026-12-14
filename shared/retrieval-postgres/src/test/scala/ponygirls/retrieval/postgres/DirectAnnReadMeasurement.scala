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
  private def nodes(node: Json): List[Json]=node :: node.hcursor.get[List[Json]]("Plans").getOrElse(Nil).flatMap(nodes)
  private def binding(x: Value): String = x match {
    case b: Array[Byte] => "bytea:"+java.util.HexFormat.of().formatHex(b)
    case BytesArray(xs) => "bytea[]:"+Json.fromValues(xs.map(b => Json.fromString(java.util.HexFormat.of().formatHex(b)))).noSpaces
    case other => other.toString
  }
  private def observe(c: Connection,p: RetrievalProfile,route: String,sql: RetrievalPlan,path: Path): Unit = {
    Files.writeString(Path.of(path.toString+".sql"),sql.sql+"\n-- bindings:\n"+sql.args.map(binding).mkString("\n"))
    def decode(r: java.sql.ResultSet) = (Option(r.getString("source_id")).map(unkey),r.getInt("ordinal"),r.getLong("total"),r.getLong("pending"))
    def page()=if(route=="entry") DirectAnnScan.read(c,p.space.dimensions,sql)(decode) else rows(c,sql.sql,sql.args*)(decode)
    val before=System.nanoTime(); val cold=page(); val middle=System.nanoTime(); val warm=page(); val after=System.nanoTime()
    val raw=one(c,"EXPLAIN (ANALYZE, BUFFERS, SETTINGS, FORMAT JSON) "+sql.sql,sql.args*)(_.getString(1)).get
    Files.writeString(Path.of(path.toString+".json"),raw)
    val walks=nodes(io.circe.parser.parse(raw).toOption.get.hcursor.downArray.get[Json]("Plan").toOption.get).map(_.hcursor)
      .filter(_.get[String]("Index Name").toOption.exists(_.contains("hnsw_"))).map(n => n.get[Double]("Actual Rows").toOption.get -> n.get[Int]("Actual Loops").toOption.get)
    println(s"page ${path.getFileName} $route walk=$walks total=${warm.head._3} pending=${warm.head._4} hits=${warm.flatMap(x => x._1.map(_+":"+x._2)).mkString(",")} ms=${(middle-before)/1e6},${(after-middle)/1e6} stable=${warm==cold}")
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
          plans(c,p,q,a.v,window).foreach { (route,plan) => observe(c,p,route,plan,out.resolve(s"$label-${a.id}-$route")) }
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
        plans(c,p,q,centre,1).foreach { (route,plan) => observe(c,p,route,plan,out.resolve(s"fixed-$group-$label-$route")) }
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
        plans(c,p,q,wanted,budget).foreach { (route,plan) => observe(c,p,route,plan,out.resolve(s"shared-cut-$entries-$perEntry-$route")) }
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
      for(scope <- List("broad","selective")) store.tx { c =>
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",principals=Principals.one(if(scope=="broad") "reader" else "pad-0"),limit=window)
        // Observe the actual guarded routing count too, with its parameters, in the owned server's log.
        exec(c,"LOAD 'auto_explain'"); exec(c,"SET LOCAL auto_explain.log_analyze=on"); exec(c,"SET LOCAL auto_explain.log_buffers=on")
        exec(c,"SET LOCAL auto_explain.log_settings=on"); exec(c,"SET LOCAL auto_explain.log_format=json")
        exec(c,"SET LOCAL auto_explain.log_parameter_max_length=-1"); exec(c,"SET LOCAL auto_explain.log_min_duration=0")
        val ordinary=store.reader(namespace,p,SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks)).plan(c,q,Some(wanted))
        exec(c,"SET LOCAL auto_explain.log_min_duration=-1")
        observe(c,p,"production",ordinary,out.resolve(s"$label-$scope-production"))
        plans(c,p,q,wanted,window).foreach { (route,plan) => observe(c,p,route,plan,out.resolve(s"$label-$scope-$route")) }
      }
      // Independent exact controls, with the entry index absent.
      store.tx { c =>
        exec(c,s"DROP INDEX ${ManifestAnnIndex.name(dimensions)}")
        val index=store.reader(namespace,p,SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks))
        val name="one-owner"; index.setAdmissionEnabled(c,name,true)
        exec(c,"INSERT INTO pony_retrieval_source_admission(namespace,source_id,account) VALUES(?,?,?)",key(namespace),key("pad-0"),ScopeSql.account(name))
        val base=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",limit=window)
        val exact=store.reader(namespace,p,SemanticScan.Exact)
        def record(route: String,handle: PostgresRetrieval,q: RetrievalQuery): Unit =
          observe(c,p,route,handle.plan(c,q,Some(wanted)),out.resolve(s"$label-absent-$route"))
        record("exact",exact,base)
        if(chunkCount<=PostgresCandidatePolicy.exactScanChunks) record("inclusive",index,base)
        for((scope,q) <- List("small-reader" -> base.withReader(name),
          "among-empty" -> base.copy(among=Some(SourceIds.of(Set.empty))),
          "among-one" -> base.copy(among=Some(SourceIds.of(Set("near-1")))))) {
          record(s"$scope-exact",exact,q); record(scope,index,q)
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

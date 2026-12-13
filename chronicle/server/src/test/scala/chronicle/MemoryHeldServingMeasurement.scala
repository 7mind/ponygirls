package chronicle

import chronicle.storage.memory.*
import java.util.UUID
import ponygirls.retrieval.RetrievalUnit

object MemoryHeldServingMeasurement {
  def main(args: Array[String]): Unit = {
    import HeldServingMeasurement.*
    val count=size(args); val a=config; val b=next(a); val clock=new StoreClock(MemoryStore.start)
    val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
    for(restore <- List(false,true)) {
      val state=new storage.memory.ServingMeterArchive(a,clock)
      def start(c: Config): Unit=state.start(ArchiveDeclaration.of(c,IndexProfileCatalog.current(c)),_=>())
      start(a); val id=state.ingest(PiecesPreparationContract.Owner,PublicationFixtures.request(PublicationFixtures.dense(count))).sessionId
      val c=state.claim(Set(a.profile),ClaimScope.Owner(PiecesPreparationContract.Owner),300).get
      state.unfilled=restore
      val original=new PiecesCarryFixture.Rows(c,None,count,Vector.empty,Vector(0 until count),direction,PiecesCarryFixture.Horizon,true)
      // Record only the sizes of the two measured locators when their actual rows pass through the writer.
      val sizes=scala.collection.mutable.Map.empty[UUID,Long]
      require(state.publishProblems(c,new ProblemRows {
        export original.{parent,passages}
        def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece])=>Unit): Unit=original.pieces(from,stored) { (at,page) =>
          for(p<-page if p.ordinal==0 || p.ordinal==count-1) sizes(p.chunk.id)=JsonUtf8Size(Wire.encode(api.Chunk.codecJson,p.chunk))
          write(at,page)
        }
      }))
      state.unfilled=false
      val installed=Option.when(restore) { start(b); val l=new MemoryHeldRestoreSwitch(state); val p=install(l,id,count); start(a); (l,p) }
      val store=new MemoryStorage(state,a,IndexProfileCatalog.current(a),clock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
      var body=0L
      val joined=new ManifestArchiveJoined(state.publicationSearchUnits,clock,()=>System.nanoTime(),ManifestArchiveRanks.rank) {
        override protected def fetchedPiece(id: UUID): Unit={ body+=sizes(id) }
      }
      state.bodyRead=id=>body+=sizes(id)
      val mcp=new MemoryManifestSearch(store,settings.within,clock)
      for(corrupt <- if(restore) List(false,true) else List(false)) {
        if(corrupt) installed.foreach((l,p)=>damage(l,p))
        read(joined,mcp,count,"dense finding",corrupt) { (label,run) =>
          state.clear(); body=0L; state.metering=true
          val (places,admitted)=try run() finally state.metering=false
          println(s"SERVE memory $label count=$count restored=$restore corrupt=$corrupt results=$places admitted=$admitted bodyJsonUtf8=$body waitMs=${state.waited/1e6} holdMs=${state.held/1e6} sourceProbes=${state.sourcesRead} postings=${state.postings} index=${state.calls}")
        }
      }
    }
  }
}

package storage.memory {
  /** Time the real read while owning precisely its normal archive lock. The inner committed check re-enters it. */
  private[chronicle] final class ServingMeterArchive(config: Config,clock: StoreClock)
      extends MemoryArchive(config,IndexProfileCatalog.current(config),clock,MemoryVectorForm.Piece) {
    var unfilled=false; var metering=false; var waited,held=0L; var postings,sourcesRead=0
    val calls=scala.collection.mutable.Map.empty[String,Int]
    def clear(): Unit={ waited=0L; held=0L; postings=0; sourcesRead=0; calls.clear() }
    override protected def installPreparedPieces(work: => Unit): Unit=if(!unfilled) super.installPreparedPieces(work)
    override protected def piecesPreparationLane(l: PiecesPreparation.CandidateLane)=if(unfilled) PiecesFillFixture.noPreparation(l) else l
    override private[memory] def committed[A](work: => A): A = if(!metering) super.committed(work) else {
      val before=System.nanoTime(); locked {
        val at=System.nanoTime(); waited+=at-before
        try super.committed(work) finally held+=System.nanoTime()-at
      }
    }
    var bodyRead: UUID => Unit = _ => ()
    override private[memory] def manifestFetch(reader: String,ref: ManifestSearch.Ref)={
      val hit=super.manifestFetch(reader,ref); if(metering) hit.chunks.foreach(c=>bodyRead(c.id)); hit
    }
    override private[memory] def archiveDoorSource(reader: String,id: UUID)={ if(metering) sourcesRead+=1; super.archiveDoorSource(reader,id) }
    override private[memory] def heldPosting(id: UUID)={ if(metering) postings+=1; super.heldPosting(id) }
    override protected def piecesView(unit: RetrievalUnit): RetrievalUnit = if(!metering) unit else {
      import java.lang.reflect.{InvocationTargetException,Proxy}
      classOf[RetrievalUnit].cast(Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[RetrievalUnit]),(_,method,args)=>{
        calls.updateWith(method.getName)(v=>Some(v.getOrElse(0)+1))
        try method.invoke(unit,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
      }))
    }
  }
}

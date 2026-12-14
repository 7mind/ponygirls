package chronicle

import chronicle.storage.memory.{MemoryHeldOmissionReconcile,MemoryHeldRestoreSwitch,OmissionMeterArchive}
import PiecesPreparationContract.Owner
import chronicle.api.{Chunk,Span}

object MemoryHeldOmissionMeasurement {
  def main(args: Array[String]): Unit = {
    import HeldOmissionPlant.*
    val count=size(args); val a=config; val b=successor(a)
    val archive=new OmissionMeterArchive(a,count); archive.start(ArchiveDeclaration.of(a,IndexProfileCatalog.current(a)),_ => ())
    // Memory validates the chunks against the claimed source. Use the same one-passage texts,
    // tied to contiguous byte spans of one real message, rather than the SQL plant's dummy span.
    val texts=Vector.tabulate(count)(i => s"piece $i")
    val offsets=texts.scanLeft(0)((n,text) => n+text.length) // ASCII, hence also the UTF-8 byte offsets
    val msg=PublicationFixtures.message("shape",0,texts.mkString)
    def rows(c: Claim): ProblemRows = new ProblemRows {
      val parent=None
      val whole=ProblemPassages.SourceSpan(msg.id,0,0,offsets.last)
      val p=ProblemPassages.Passage(c.runId,0,"shape",s"revision ${c.revision}",List(s"r${c.revision}"),whole.startPoint,whole.endPoint,offsets.last,1,count)
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
        if(from==0) write(0,ProblemRows.Passages(Vector.empty,Vector(p),Vector(ProblemPassages.SpanUpdate(p.id,0,whole)),Vector.empty))
        ProblemRows.Replayed(ProblemRows.Counts(1,1,count),None)
      }
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit=if(from==0) {
        texts.indices.grouped(PiecesPreparation.WorkingRows).foreach { slots => write(0,slots.iterator.map { i =>
          val span=whole.copy(start=offsets(i),end=offsets(i+1))
          val chunk=Chunk(ProblemPassages.pieceId(c.runId,i),c.sessionId,texts(i),p.summary,p.tags,List(Span(msg.id,span.start,span.end)),0d)
          ProblemRows.Piece(0,i,chunk,ProblemRows.Embedded.Accepted(components),span)
        }.toVector) }
      }
    }
    def claim(settings: Config)=archive.claim(Set(settings.profile),ClaimScope.Owner(Owner),300).get
    if(count==productionSize) require(load>=0 && load<80)
    println(s"memory $count x $dimensions Float32, v0 roots, durability=none load=$load")
    val id=archive.ingest(Owner,PublicationFixtures.request(List(msg))).sessionId; val older=claim(a)
    require(archive.publishProblems(older,rows(older))); archive.planting=false
    archive.start(ArchiveDeclaration.of(b,IndexProfileCatalog.current(b)),_ => ())
    val lane=new MemoryHeldRestoreSwitch(archive); val h=prepare(lane,id,count)
    archive.measure("install")(new HeldRestoreSwitch(lane).install(h))
    val newer=claim(b); require(archive.measure("omission")(archive.publishProblems(newer,rows(newer))))
    val key=PiecesPreparationJournal.Key(id,archive.session(Owner,id).view.generationId.get)
    require(archive.measure("reconcile")(new MemoryHeldOmissionReconcile(archive).settle(key)).isInstanceOf[HeldOmissionReconcile.Outcome.Settled])
  }
}

package storage.memory {
  /** Bracket the real admission and its callback, not just the retrieval operation (or the whole
    * publishProblems call, which also stages the legacy publication outside the final switch). */
  private[chronicle] final class OmissionMeterArchive(a: Config,count: Int)
    extends MemoryArchive(a,IndexProfileCatalog.current(a),new StoreClock(MemoryStore.start),MemoryVectorForm.Piece) {
    var planting=true
    private var phase=""; private var changes=0; private var samples=Vector.empty[(Double,Double)]
    override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane)=if(planting) PiecesFillFixture.noPreparation(lane) else lane
    override protected def piecesCountLimit=count-1
    override protected def installPreparedPieces(work: => Unit): Unit=if(!planting) { work; changes+=1 }
    override protected def afterSearchMutation(ns: String,op: String): Unit=if(op=="restore") changes+=1
    override private[memory] def committed[A](work: => A): A = if(phase!="omission") super.committed(work) else {
      val old=changes; val request=System.nanoTime(); var acquired=0L
      val result=super.committed { acquired=System.nanoTime(); work }
      if(changes!=old) sample(request,acquired); result
    }
    override private[memory] def admitHeldProof[A](work: => A): A = if(phase!="install" && phase!="reconcile") super.admitHeldProof(work) else {
      val old=changes; val request=System.nanoTime(); var acquired=0L
      val result=super.admitHeldProof { acquired=System.nanoTime(); work }
      if(changes!=old || phase=="reconcile") sample(request,acquired); result
    }
    private def sample(request: Long,acquired: Long): Unit = {
      val end=System.nanoTime(); samples=samples:+((acquired-request)/1e6,(end-acquired)/1e6)
    }
    def measure[A](name: String)(run: => A): A = {
      phase=name; samples=Vector.empty; val before=HeldOmissionPlant.load
      val result=try run finally phase=""; require(samples.size==1,s"$name did not identify one joined unit: $samples")
      val (waitMs,holdMs)=samples.head
      println(s"$name admissionMs=$waitMs maxHoldMs=$holdMs load=$before/${HeldOmissionPlant.load}"); result
    }
  }
}

package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldRestoreSwitch,MemorySearchVerify}
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.retrieval.*
import scala.collection.mutable
import HeldSearchVerify.*

/** No wire bytes in memory: count the logical bytes read, excluding object and collection overhead. */
object MemoryHeldSearchVerifyMeasurement {
  private def bytes(text: String): Long = text.getBytes(UTF_8).length.toLong
  private def pair(p: ProjectionAttribute): Long = bytes(p.key.value)+bytes(p.value.value)
  private def instrument[A](cls: Class[A],real: A)(after: (String,AnyRef) => Unit): A =
    cls.cast(Proxy.newProxyInstance(cls.getClassLoader,Array(cls),(_,method,args) => {
      val answer=try method.invoke(real,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
      after(method.getName,answer); answer
    }))
  private final class Tally {
    var units,calls,waitNanos,holdNanos,maxHold,bytes,maxBytes=0L
    def record(c: Long,b: Long,w: Long,h: Long): Unit = {
      units+=1; calls+=c; bytes+=b; waitNanos+=w; holdNanos+=h; maxHold=maxHold.max(h); maxBytes=maxBytes.max(b)
    }
    override def toString: String = s"units=$units calls=$calls logicalBytes=$bytes peakPageLogicalBytes=$maxBytes waitMs=${waitNanos/1e6} " +
      s"holdMs=${holdNanos/1e6} maxHoldMs=${maxHold/1e6}"
  }
  def main(args: Array[String]): Unit = {
    require(args.isEmpty || args.toList==List("scale"))
    val count=HeldSearchVerifyMeasure.Scale; val (a,b)=HeldSearchVerifyMeasure.configs
    MemoryPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      HeldSearchVerifyMeasure.admit()
      val id=HeldSearchVerifyMeasure.plant(f,a,count,0)
      try {
        val archive=f.startTransitionProfile(b)._1.asInstanceOf[MemoryArchive]
        HeldSearchVerifyMeasure.install(new MemoryHeldRestoreSwitch(archive),id,count)
        val real=new MemorySearchVerify(archive).heldLane
        val tallies=mutable.LinkedHashMap.empty[Step,Tally]
        val lane=new Lane {
          def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
            var acquired=0L; var calls=0L; var logicalBytes=0L; val requested=System.nanoTime()
            val result=archive.locked {
              acquired=System.nanoTime()
              real.read(step) { at =>
                val indexReads=instrument(classOf[RetrievalReads],at.index) { (name,value) =>
                  calls+=1
                  logicalBytes+= (name match {
                    case "manifestRecords" => value.asInstanceOf[List[ManifestRecord]].iterator.map(r =>
                      bytes(r.source)+r.description.attributes.iterator.map(pair).sum).sum
                    case "publishedVectors" => value.asInstanceOf[PublishedVectors].pieces.iterator.map(p => bytes(p.chunkId)+p.components.size*8L).sum
                    case "manifestPieces" => value.asInstanceOf[Vector[ManifestPiece]].iterator.map(p => bytes(p.chunkId)+bytes(p.digest)).sum
                    case _ => 0L
                  })
                }
                work(new HeldSearchVerify.Reading {
                  def index: RetrievalReads = indexReads
                  def sources(after: Option[UUID]): List[SearchFill.Source] = { calls+=1; at.sources(after) }
                  def source(id: UUID): Option[SearchFill.Source] = { calls+=1; at.source(id) }
                  def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = { calls+=1; at.publicationOf(row) }
                  def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = { calls+=1; at.ordinary(key) }
                  def borrow[T](id: UUID)(use: (HeldPiecesWork.View,HeldRestoreJournal.Reader) => T): T = at.borrow(id) { (legacy,journal) =>
                    use(instrument(classOf[HeldPiecesWork.View],legacy) { (name,value) =>
                      calls+=1
                      logicalBytes+= (name match {
                        case "pieces" => value.asInstanceOf[Vector[RestorePiece]].iterator.map(p => bytes(p.chunk.id)+bytes(p.chunk.text)+
                          p.chunk.segments.iterator.map(bytes).sum+p.components.iterator.map(_.size*8L).sum).sum
                        case "afterTag" => value.asInstanceOf[Vector[ProjectionAttribute]].iterator.map(pair).sum
                        case _ => 0L
                      })
                    },instrument(classOf[HeldRestoreJournal.Reader],journal)((_,_) => calls+=1))
                  }
                })
              }
            }
            val released=System.nanoTime()
            tallies.getOrElseUpdate(step,new Tally).record(calls,logicalBytes,acquired-requested,released-acquired)
            result
          }
        }
        val elapsed=HeldSearchVerifyMeasure.verify(lane,id,count)
        tallies.foreach((step,tally) => println(s"$step $tally"))
        println(s"outsideUnitMs=${(elapsed-tallies.valuesIterator.map(t => t.holdNanos+t.waitNanos).sum)/1e6}")
      } finally f.purgeFilled(id)
    }
  }
}

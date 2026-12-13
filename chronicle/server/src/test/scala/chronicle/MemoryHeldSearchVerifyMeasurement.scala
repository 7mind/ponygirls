package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldRestoreSwitch,MemorySearchVerify}
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import io.circe.Json
import ponygirls.retrieval.*
import scala.collection.mutable
import HeldSearchVerify.*

/** Logical returned bytes, not heap/wire size. Count each read reply, including header and checkpoint
  * rebinds: UTF-8 strings and compact JSON, binary primitives/UUIDs, one-byte option flags, four-byte
  * sequence lengths and enum tags, and recursively the fields of a record. No object overhead. */
object MemoryHeldSearchVerifyMeasurement {
  private def bytes(text: String): Long = text.getBytes(UTF_8).length.toLong
  private def returned(value: Any): Long = value match {
    case s: String => bytes(s)
    case j: Json => bytes(j.noSpaces)
    case d: BigDecimal => bytes(d.toString)
    case _: UUID => 16L
    case _: Boolean => 1L
    case _: Int | _: Float => 4L
    case _: Long | _: Double => 8L
    case None => 1L
    case Some(v) => 1L+returned(v)
    case rows: Iterable[?] => 4L+rows.iterator.map(returned).sum
    case p: Product => (if(p.isInstanceOf[scala.reflect.Enum]) 4L else 0L)+p.productIterator.map(returned).sum
    case _ => throw new IllegalArgumentException("unaccounted memory read reply type")
  }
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
    val smoke=args.toList==List("smoke")
    require(smoke || args.isEmpty || args.toList==List("scale"))
    val count=if(smoke) 3 else HeldSearchVerifyMeasure.Scale
    val (a,b)=HeldSearchVerifyMeasure.configs
    MemoryPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val id=if(smoke) {
        import PiecesPreparationContract.{Owner,claim,request,rows}
        val id=f.archive.ingest(Owner,request(count,None,0)).sessionId
        val c=claim(f,a)
        require(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,List.fill(a.embedding.dimensions)(1d)))))
        id
      } else {
        HeldSearchVerifyMeasure.admit()
        HeldSearchVerifyMeasure.plant(f,a,count,0)
      }
      try {
        val archive=f.startTransitionProfile(b)._1.asInstanceOf[MemoryArchive]
        HeldSearchVerifyMeasure.install(new MemoryHeldRestoreSwitch(archive),id,count)
        val real=new MemorySearchVerify(archive).heldLane
        val tallies=mutable.LinkedHashMap.empty[Step,Tally]
        val lane=new Lane {
          def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
            var acquired=0L; val requested=System.nanoTime()
            val replies=mutable.ArrayBuffer.empty[Any]
            def seen[T](value: T): T = { replies+=value; value }
            val result=archive.locked {
              acquired=System.nanoTime()
              real.read(step) { at =>
                val indexReads=instrument(classOf[RetrievalReads],at.index)((_,value) => { seen(value); () })
                work(new HeldSearchVerify.Reading {
                  def index: RetrievalReads = indexReads
                  def sources(after: Option[UUID]): List[SearchFill.Source] = seen(at.sources(after))
                  def source(id: UUID): Option[SearchFill.Source] = seen(at.source(id))
                  def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = seen(at.publicationOf(row))
                  def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = seen(at.ordinary(key))
                  def borrow[T](id: UUID)(use: (HeldPiecesWork.View,HeldRestoreJournal.Reader) => T): T = at.borrow(id) { (legacy,journal) =>
                    use(instrument(classOf[HeldPiecesWork.View],legacy)((_,value) => { seen(value); () }),
                      instrument(classOf[HeldRestoreJournal.Reader],journal)((_,value) => { seen(value); () }))
                  }
                })
              }
            }
            val released=System.nanoTime()
            tallies.getOrElseUpdate(step,new Tally).record(replies.size.toLong,replies.iterator.map(returned).sum,acquired-requested,released-acquired)
            result
          }
        }
        val elapsed=HeldSearchVerifyMeasure.verify(lane,id,count)
        tallies.foreach((step,tally) => println(s"$step $tally"))
        if(smoke) require(tallies(Step.SourceSeek).maxBytes>4L && tallies(Step.Header).maxBytes>4L)
        println(s"outsideUnitMs=${(elapsed-tallies.valuesIterator.map(t => t.holdNanos+t.waitNanos).sum)/1e6}")
      } finally f.purgeFilled(id)
    }
  }
}

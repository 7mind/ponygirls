package chronicle.storage.memory

import chronicle.MemoryPiecesPreparationBackend
import java.lang.reflect.{InvocationTargetException,Proxy}
import ponygirls.retrieval.*

/** The same pages and transactions as the memory adapter, but a different continuation namespace. */
private[chronicle] object OpaqueSealCursor {
  private val stride=2
  private def encode(p: SealProgress): SealProgress = p.copy(checked=Math.multiplyExact(stride,p.checked))
  def apply(unit: RetrievalUnit): RetrievalUnit = classOf[RetrievalUnit].cast(Proxy.newProxyInstance(
    classOf[RetrievalUnit].getClassLoader,Array(classOf[RetrievalUnit]),(_,method,args) => {
      val in=Option(args).getOrElse(Array.empty[AnyRef])
      def forward(): AnyRef = try method.invoke(unit,in*) catch { case e: InvocationTargetException => throw e.getCause }
      method.getName match {
        case "sealStage" | "sealRestore" =>
          val cursor=in(2).asInstanceOf[Int]
          if(cursor<0 || cursor%stride!=0) throw RetrievalError("conflict","unknown seal continuation")
          in(2)=Integer.valueOf(cursor/stride)
          encode(forward().asInstanceOf[SealProgress])
        case "stageStatus" =>
          val status=forward().asInstanceOf[StageStatus]
          status.copy(verification=status.verification.map(encode))
        case _ => forward()
      }
    }))
}

private[chronicle] object OpaqueSealCursorFixture extends MemoryPiecesPreparationBackend(OpaqueSealCursor.apply,false)

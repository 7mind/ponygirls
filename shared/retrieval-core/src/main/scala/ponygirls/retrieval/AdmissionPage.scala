package ponygirls.retrieval

/** A stored group membership, independent of whether the account is enabled. */
final case class AdmissionEdge(account: String,group: String)
/** `next` is the last delivered row if another row follows, otherwise None. */
final case class AdmissionPage[A](rows: Vector[A],next: Option[A])
object AdmissionPage {
  val MaxLimit = 1024
  private[retrieval] val MaxKeyBytesPerPage = 1024*1024

  private[retrieval] def checkLimit(limit: Int): Unit =
    RetrievalChecks(limit>=1 && limit<=MaxLimit,"invalid","invalid admission readback limit")

  /** The input is an ordered prefix of at most limit + 1 candidates, with their raw key sizes. */
  private[retrieval] def bounded[A](candidates: Iterator[(A,Int)],limit: Int): AdmissionPage[A] = {
    val out=Vector.newBuilder[A]
    val pending=candidates.buffered
    var count=0
    var bytes=0
    while(count<limit && pending.hasNext && bytes+pending.head._2<=MaxKeyBytesPerPage) {
      val (row,size)=pending.next()
      out+=row
      count+=1
      bytes+=size
    }
    val rows=out.result()
    AdmissionPage(rows,Option.when(pending.hasNext)(rows.last))
  }
}

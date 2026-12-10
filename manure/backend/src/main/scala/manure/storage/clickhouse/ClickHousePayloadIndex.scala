package manure.storage.clickhouse

import ponygirls.clickhouse.{Columns,ReadView,Row,WriteView}

/** Exact-key inventory for cleanup. Neither a version scan nor a range over older tombstones can tell a
  * cleanup step how much work it will have to do. Each version instead lists its data keys in numbered pages,
  * and the active roots and pending retirements have dense, numbered directories. */
private[clickhouse] object ClickHousePayloadIndex:
  val Kind = "manure.payload.inventory"
  val Page = 64
  val Roots = "roots"
  val Retirements = "retired"
  private val Scan = "orphan-scan"
  final case class Checkpoint(directory: String,position: Long,pinEpoch: String)
  def checkpoint(view: ReadView): Option[Checkpoint] =
    view.get(Kind,Scan).map(row => Checkpoint(row.body,row.columns.n1,row.columns.s1))
  def checkpoint(view: WriteView,scan: Checkpoint): Unit =
    view.put(Row(Kind,Scan,scan.directory,Columns.empty.copy(n1=scan.position,s1=scan.pinEpoch)))
  def clearCheckpoint(view: WriteView): Unit = view.delete(Kind,Scan)
  def retirementsOf(artifact: String): String = Retirements + "/" + artifact

  private def count(directory: String): String = directory + "/count"
  private def slot(directory: String,n: Long): String = directory + "/" + n.toString
  private def data(version: String): String = "data/" + version
  private def size(view: ReadView,directory: String): Long = view.get(Kind,count(directory)).fold(0L)(_.columns.n1)
  private def setSize(view: WriteView,directory: String,size: Long): Unit =
    if size == 0 then view.delete(Kind,count(directory))
    else view.put(Row(Kind,count(directory),"",Columns.empty.copy(n1=size)))
  private def at(view: ReadView,directory: String,n: Long): Row =
    view.get(Kind,slot(directory,n)).getOrElse(throw new IllegalStateException("missing payload inventory slot"))

  /** A dense directory can swap its last item into a removed item's slot; the caller records the moved slot
    * on that item, atomically. Enumeration resumes at the vacated slot, not after it. */
  def append(view: WriteView,directory: String,key: String): Long =
    val n = size(view,directory)
    view.put(Row(Kind,slot(directory,n),key,Columns.empty))
    setSize(view,directory,Math.addExact(n,1L))
    n
  def remove(view: WriteView,directory: String,n: Long,key: String)(moved: (String,Long) => Unit): Unit =
    val last = size(view,directory) - 1
    require(n >= 0 && n <= last && at(view,directory,n).body == key,"invalid payload inventory slot")
    if n != last then
      val other = at(view,directory,last).body
      view.put(Row(Kind,slot(directory,n),other,Columns.empty))
      moved(other,n)
      // The dense directory may have changed between orphan passes. Revisit any moved slot before the cursor.
      if directory == Roots || directory == Retirements then
        checkpoint(view).filter(scan => scan.directory == directory && n < scan.position)
          .foreach(scan => checkpoint(view,scan.copy(position=n)))
    view.delete(Kind,slot(directory,last))
    setSize(view,directory,last)
  def next(view: ReadView,directory: String,n: Long): Option[String] =
    Option.when(n < size(view,directory))(at(view,directory,n).body)
  def page(view: ReadView,directory: String,from: Long): Vector[String] =
    val length = (size(view,directory) - from).max(0L).min(Page.toLong).toInt
    val keys = Vector.tabulate(length)(n => Kind -> slot(directory,from + n))
    view.getAll(keys,Nil).rows.map(_.getOrElse(throw new IllegalStateException("missing payload inventory slot")).body)

  def dataSize(view: ReadView,version: String): Long = size(view,data(version))
  def dataPage(view: ReadView,version: String,n: Long): Vector[String] = at(view,data(version),n).columns.a1
  def deletePage(view: WriteView,version: String,n: Long): Unit = view.delete(Kind,slot(data(version),n))
  def deleteSize(view: WriteView,version: String): Unit = view.delete(Kind,count(data(version)))

  /** Collects only newly created keys. A rewrite or a cut at an existing marker never allocates another slot.
    * Keep at most one page in memory; stage creation can fill many pages in its manifest-bounded unit. */
  final class NewData(view: WriteView,version: String):
    private val directory = data(version)
    private var next = Option.empty[Long]
    private var keys = Vector.empty[String]
    def add(key: String): Unit =
      val n = next.getOrElse {
        val existing = size(view,directory)
        if existing % Page != 0 then
          keys = dataPage(view,version,existing / Page)
          require(keys.size == existing % Page,"mis-sized payload inventory page")
        existing
      }
      keys :+= key
      next = Some(Math.addExact(n,1L))
      if keys.size == Page then writePage(n / Page)
    private def writePage(n: Long): Unit =
      view.put(Row(Kind,slot(directory,n),"",Columns.empty.copy(a1=keys)))
      keys = Vector.empty
    def seal(): Unit = next.foreach { n =>
      if keys.nonEmpty then writePage(n / Page)
      setSize(view,directory,n)
    }

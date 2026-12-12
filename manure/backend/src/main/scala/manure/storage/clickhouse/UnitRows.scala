package manure.storage.clickhouse

import ponygirls.clickhouse.{AnswerTooLarge,Found,KeyRange,ReadLimits,ReadView,Record,Row,SnapshotQuery,WriteView}
import scala.collection.mutable

/** What one unit of work has read and written of the store's own rows, the kinds of [[ManureKinds]] (the design's
  * N6). Every read of a unit is of one state, the unit's, with its own writes: so a row is read once, a second read
  * of it is answered from the first without a statement, and a write of the unit replaces what the unit read. The
  * rows are the unit's own: they are held by this object, which is made for one unit and not used after it.
  *
  * A point read is one statement; several keys and ranges are one (`ReadView.getAll`), and where their rows measure
  * more than one such call may be answered, the same ranges and keys are read one by one, the ranges first and then
  * the keys whose rows no range returned. The rows that a range
  * returned are the unit's as the rows of keys are, whether the range was read with keys or by itself: none of them
  * is asked of the store again by its key. A range itself is never answered from what the unit holds: asked again,
  * it is a statement again. So what a unit holds grows with what it reads, and a unit that pages through a kind
  * holds every page until it ends. Only rows of the store's own kinds are asked for here: the rows of the accounts
  * and of the index are their adapters', which read and write them through the unit's view, and a row that another
  * writes is never held here.
  *
  * '''The fence''' ([[RootFence]]). Every unit that may write is judged: the two rows of `manure.root` are read at
  * the unit's head and compared with what the start accepted. The unit's first use is judged: the two rows ride with
  * the unit's first read of the store's own rows, in its one statement, and are judged before anything of it is
  * answered; where the first use is another (a range or a statement by itself, a write, the accounts, the unit's
  * view for an adapter), they are read by a statement of their own before it. Where the rows of that first read
  * measure more than one call may be answered, the two rows of the fence are read first, by themselves, and judged
  * before any other row is read. A unit whose work has returned without a use that judged it (it used nothing of
  * the unit, or only the unit's head and clock, which cost no statement) is judged then, by one statement, before
  * its block and before its answer ([[verify]]). A refused unit is refused for good: every later call of it fails
  * the same way, and [[verify]] raises the refusal when the work has returned, so a work that kept it to itself
  * commits nothing and is answered the refusal. A unit that only reads is not fenced.
  *
  * '''A refusal that is the unit's''' ([[kept]]). What a call made for the unit beside the store's rows throws, the
  * bring-up of the accounts, is kept as the fence's refusal is: every later use of the unit raises it again, and so
  * does [[verify]].
  *
  * Used by the one thread that runs the unit's work.
  */
private[clickhouse] final class UnitRows private (reads: ReadView,writes: Option[WriteView],fence: Option[(RootFence,RootAccepted)]):
  private val known = mutable.HashMap.empty[(String,String),Option[Row]]
  /** In a unit that may write: whether the fence is still to be judged, which the unit's first use does. */
  private var unjudged = fence.nonEmpty
  /** The failure that ends this unit whatever its work makes of it: the fence's refusal, or what [[kept]] caught. */
  private var refused = Option.empty[Throwable]
  private def invariant(what: String): Nothing = throw new IllegalStateException("store invariant: " + what)
  private def own(kind: String): Unit = if !kind.startsWith(ManureKinds.Prefix) then invariant("a row of another adapter's kind asked of the store's own rows")

  /** What a statement found is the unit's from now on: the row of each key, or that it has none, and the rows of
    * each range. */
  private def keep(asked: Vector[(String,String)],found: Found): Vector[Vector[Row]] =
    asked.zip(found.rows).foreach((key,row) => known(key) = row)
    found.ranges.foreach(_.foreach(row => known((row.kind,row.key)) = Some(row)))
    found.ranges
  /** The ranges and the keys one by one, a statement each: where their rows measure more than one call is answered.
    * The ranges first, and then the keys that the unit does not hold: none whose row a range has returned. */
  private def single(asked: Vector[(String,String)],ranged: Vector[KeyRange]): Vector[Vector[Row]] =
    val ranges = keep(Vector.empty,Found(Vector.empty,ranged.map(reads.range)))
    val rest = asked.filterNot(known.contains)
    keep(rest,Found(rest.map((kind,key) => reads.get(kind,key)),Vector.empty))
    ranges
  /** One statement: the keys and the ranges as the engine reads them, kept. */
  private def one(asked: Vector[(String,String)],ranged: Vector[KeyRange]): Vector[Vector[Row]] =
    if asked.size == 1 && ranged.isEmpty then single(asked,ranged)
    else try keep(asked,reads.getAll(asked,ranged)) catch case _: AnswerTooLarge => single(asked,ranged)
  /** The fence's two rows by a statement of their own, judged. */
  private def alone(): Unit = { one(RootFence.Keys,Vector.empty); judge() }
  /** The two rows of the fence, which the unit holds, against what the start accepted. */
  private def judge(): Unit = fence.foreach { (fence,accepted) =>
    unjudged = false
    if !accepted.holds(known(RootFence.Binding),known(RootFence.Receipt)) then
      val refusal = StoreRefusal(StoreRefusal.Reason.RootBindingChanged)
      refused = Some(refusal)
      fence.raise()
      throw refusal
  }

  /** The keys the unit does not hold yet and the ranges, in one statement where one may hold them; the rows of each
    * range. A range is never answered from what the unit holds, and its rows are kept as the keys' are.
    * @throws StoreRefusal `root-binding-changed` where this is the first use of a unit that may write and the fence
    *   refuses it, and from then on */
  def read(keys: Vector[(String,String)],ranges: Vector[KeyRange]): Vector[Vector[Row]] =
    refused.foreach(throw _)
    keys.foreach((kind,_) => own(kind))
    ranges.foreach(range => own(range.kind))
    val unknown = keys.distinct.filterNot(known.contains)
    if unjudged then
      // The fence's two rows ride with the unit's first read and are judged before a further statement is made.
      val (first,later) = unknown.filterNot(RootFence.Keys.contains).splitAt(ReadLimits.MaxKeys - RootFence.Keys.size)
      val found =
        try
          val found = keep(RootFence.Keys ++ first,reads.getAll(RootFence.Keys ++ first,ranges))
          judge()
          found
        catch case _: AnswerTooLarge =>
          // The rows measure more than one call is answered. The fence's two first, and judged: no other row is
          // read for a unit that the fence refuses, whatever becomes of the reads after it.
          alone()
          single(first,ranges)
      further(later)
      found
    else if unknown.isEmpty && ranges.isEmpty then Vector.empty
    else
      val (first,later) = unknown.splitAt(ReadLimits.MaxKeys)
      val found = one(first,ranges)
      further(later)
      found
  /** The keys beyond a read's first call, in calls of their own: those that the unit does not hold now that the
    * first call's ranges were answered. */
  private def further(later: Vector[(String,String)]): Unit = later.filterNot(known.contains).grouped(ReadLimits.MaxKeys).foreach(one(_,Vector.empty))
  /** A use of the unit that is no read of the store's own rows by [[read]]: where it is the first use of a unit that
    * may write, the fence's two rows are read by a statement of their own and judged.
    * @throws StoreRefusal `root-binding-changed` where the fence refuses the unit, and from then on */
  def use(): Unit =
    refused.foreach(throw _)
    if unjudged then alone()
  /** The end of the work of a unit that may write, before its block and before its answer. It raises the fence's
    * refusal of this unit, and what [[kept]] caught, where its work kept it to itself: such a unit does not commit,
    * and its caller is answered that failure and not what the work returned. And a unit that no use has judged is
    * judged now, by one statement for the fence's two rows: every unit that may write is judged, also one whose
    * work used nothing of it.
    * @throws StoreRefusal `root-binding-changed` where the fence refuses the unit, or has refused it */
  def verify(): Unit = use()
  /** A call that is made for the unit beside the store's own rows, by an adapter that shares the unit: what it
    * throws is the unit's failure from then on. It is passed on to the work, every later use of the unit raises it
    * again, and [[verify]] raises it when the work has returned: a work that kept it to itself commits nothing. */
  def kept[A](call: => A): A =
    try call
    catch case failure: Throwable =>
      if refused.isEmpty then refused = Some(failure)
      throw failure

  def get(kind: String,key: String): Option[Row] = { read(Vector(kind -> key),Vector.empty); known((kind,key)) }
  /** The rows of `keys`, each at the place of its key. */
  def all(keys: Vector[(String,String)]): Vector[Option[Row]] = { read(keys,Vector.empty); keys.map(known) }
  /** One range by the engine's range statement, which reads what it returns; inside [[read]] a range costs a read of
    * every version under its prefix, whatever its limit. Its rows are kept as a read's are. */
  def range(range: KeyRange): Vector[Row] = { own(range.kind); use(); keep(Vector.empty,Found(Vector.empty,Vector(reads.range(range)))).head }
  /** A statement of the storage's own at the unit's snapshot (`ReadView.select`). */
  def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = { use(); reads.select(query)(decode) }
  private def writer: WriteView = writes.getOrElse(invariant("a write in a unit of work that only reads"))
  def put(row: Row): Unit = { own(row.kind); use(); writer.put(row); known((row.kind,row.key)) = Some(row) }
  def delete(kind: String,key: String): Unit = { own(kind); use(); writer.delete(kind,key); known((kind,key)) = None }
  /** The slot of the newest header when the unit opened, and the server's clock at its opening read. */
  def head: Long = reads.head
  def stamp: Long = reads.stamp
  /** The unit's view of the engine, for an adapter that reads its own rows through it (the accounts, the index). */
  def view: ReadView = { use(); reads }
  /** The same view where the unit may write, for an adapter that writes its own rows through it. */
  def writing: WriteView = { use(); writer }
private[clickhouse] object UnitRows:
  /** The rows of a unit that only reads: no fence. */
  def reading(view: ReadView): UnitRows = new UnitRows(view,None,None)
  /** The rows of a unit that may write, which is judged by what the start accepted.
    * @throws IllegalStateException in a storage whose start has not ended its unit of the binding */
  def writing(view: WriteView,fence: RootFence): UnitRows = new UnitRows(view,Some(view),Some(fence -> fence.started))
  def importing(view: WriteView): UnitRows = new UnitRows(view,Some(view),None)

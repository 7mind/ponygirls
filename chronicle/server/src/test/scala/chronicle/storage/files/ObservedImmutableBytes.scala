package chronicle.storage.files

/** Test-only instrumentation for archive placement integrations. Hooks may fail or stop at barriers. */
private[chronicle] final class ObservedImmutableBytes(
    underlying: ImmutableBytes,
    putSelected: (WriterToken, BoundedBlocks, ObjectId) => Prepared,
    reserved: (RootBinding, WriterToken, BoundedBlocks, Option[ObjectId], ObjectId => Unit) => Prepared
) extends ReservedObjectBytes {
  import ObservedImmutableBytes.Operation
  private val history = scala.collection.mutable.ArrayBuffer.empty[Operation]
  def operations: Vector[Operation] = synchronized { history.toVector }
  @volatile var chooseId: Shard => Option[ObjectId] = _ => None
  @volatile var before: Operation => Unit = _ => ()
  @volatile var afterPrepare: Prepared => Unit = _ => ()
  @volatile var beforeUnnamedMaintenance: () => Unit = () => ()

  private def record(operation: Operation): Unit = {
    synchronized { history += operation }
    before(operation)
  }
  def withStaging[A](token: WriterToken)(body: => A): A = underlying.withStaging(token)(body)
  def tryReclaim[A](shard: Shard)(body: => A): Option[A] = underlying.tryReclaim(shard)(body)
  def unnamedReclaimBytes: Option[UnnamedReclaimBytes] = underlying match {
    case disk: UnnamedReclaimBytes => Some(new UnnamedReclaimBytes {
      def tryReclaim[A](shard: Shard)(work: => A): Option[A] = disk.tryReclaim(shard)(work)
      def withUnnamedMaintenance[A](root: RootBinding)(work: (() => Boolean) => A): A = {
        beforeUnnamedMaintenance()
        disk.withUnnamedMaintenance(root)(work)
      }
      def probeUnnamed(root: RootBinding, id: ObjectId): Unit = {
        record(Operation.UnnamedProbe(id))
        disk.probeUnnamed(root, id)
      }
      def eraseUnnamed(root: RootBinding, id: ObjectId): Unit = {
        record(Operation.UnnamedErase(id))
        disk.eraseUnnamed(root, id)
      }
    })
    case _ => None
  }
  def put(token: WriterToken, input: BoundedBlocks): Prepared = {
    record(Operation.Put(token, input.length))
    val prepared = chooseId(token.shard) match {
      case Some(id) => putSelected(token, input, id)
      case None => underlying.put(token, input)
    }
    afterPrepare(prepared)
    prepared
  }
  def putReserved(root: RootBinding, token: WriterToken, input: BoundedBlocks)(authorize: ObjectId => Unit): Prepared = {
    record(Operation.Put(token, input.length))
    val made = reserved(root, token, input, chooseId(token.shard), authorize)
    afterPrepare(made)
    made
  }
  def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = {
    record(Operation.Read(id, offset, count))
    underlying.read(id, offset, count)
  }
  def erase(id: ObjectId): Unit = {
    record(Operation.Erase(id))
    underlying.erase(id)
  }
  def candidates(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage = {
    record(Operation.List(shard, limit))
    underlying.candidates(shard, after, limit)
  }
}
private[chronicle] object ObservedImmutableBytes {
  enum Operation {
    case Put(token: WriterToken, length: Long)
    case Read(id: ObjectId, offset: Long, count: Int)
    case Erase(id: ObjectId)
    case List(shard: Shard, limit: Int)
    case UnnamedProbe(id: ObjectId)
    case UnnamedErase(id: ObjectId)
  }
  def memory(): ObservedImmutableBytes = {
    val memory = new MemoryImmutableBytes
    val random = new java.security.SecureRandom()
    new ObservedImmutableBytes(memory, memory.putWithId, (_,token,input,selected,authorize) => {
      val id = selected.getOrElse(ObjectId.generate(token.shard,random))
      try { memory.read(id,0,0); throw ByteFailure.Collision(id) }
      catch { case _: ByteFailure.Missing => () }
      authorize(id)
      memory.putWithId(token,input,id)
    })
  }
}

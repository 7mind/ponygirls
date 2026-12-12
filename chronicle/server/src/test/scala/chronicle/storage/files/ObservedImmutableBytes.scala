package chronicle.storage.files

/** Test-only instrumentation for archive placement integrations. Hooks may fail or stop at barriers. */
private[chronicle] final class ObservedImmutableBytes(
    underlying: ImmutableBytes,
    putSelected: (WriterToken, BoundedBlocks, ObjectId) => Prepared
) extends ImmutableBytes {
  import ObservedImmutableBytes.Operation
  private val history = scala.collection.mutable.ArrayBuffer.empty[Operation]
  def operations: Vector[Operation] = synchronized { history.toVector }
  @volatile var chooseId: Shard => Option[ObjectId] = _ => None
  @volatile var before: Operation => Unit = _ => ()
  @volatile var afterPrepare: Prepared => Unit = _ => ()

  private def record(operation: Operation): Unit = {
    synchronized { history += operation }
    before(operation)
  }
  def withStaging[A](token: WriterToken)(body: => A): A = underlying.withStaging(token)(body)
  def tryReclaim[A](shard: Shard)(body: => A): Option[A] = underlying.tryReclaim(shard)(body)
  def put(token: WriterToken, input: BoundedBlocks): Prepared = {
    record(Operation.Put(token, input.length))
    val prepared = chooseId(token.shard) match {
      case Some(id) => putSelected(token, input, id)
      case None => underlying.put(token, input)
    }
    afterPrepare(prepared)
    prepared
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
  }
  def memory(): ObservedImmutableBytes = {
    val memory = new MemoryImmutableBytes
    new ObservedImmutableBytes(memory, memory.putWithId)
  }
}

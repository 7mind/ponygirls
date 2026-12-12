package chronicle.storage.mongodb

import chronicle.storage.files.{Candidate as _, Prepared as BytePreparation, *}
import java.security.MessageDigest
import java.util.{Arrays, UUID}
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import MongoExtentRows.*

private[mongodb] object MongoExtentPlacement {
  /** The archive judges these in its own unit (permission, receipt/ordinal, head, phase and store clock). The
    * placement's fences are in addition to those decisions; a tail or a logical view is not archive authority. */
  enum Decision {
    case Reserve(owner: ExtentOwner, token: WriterToken, prefix: LogicalView)
    case TakeOver(owner: ExtentOwner, token: WriterToken)
    case Name(owner: ExtentOwner, token: WriterToken, offset: Long)
    case Publish(owner: ExtentOwner, token: WriterToken, result: LogicalView)
    case Retire(owner: ExtentOwner)
  }
  enum View {
    /** Caller already rejoined the revision and its pin/visibility in this read unit. */
    case Committed(value: LogicalView)
    /** Caller already rejoined the private attempt in this read unit. Includes the selected prefix. */
    case Private(owner: ExtentOwner, token: WriterToken, tail: UUID, end: Long)
  }
  final case class Candidate(id: ObjectId, generation: WriterGeneration)
  enum ReclaimResult { case Busy, Skipped, Erased }
  enum EraseUnit { case Claim, Acknowledge }
  trait EraseUnits {
    def read[A](work: ReadUnit => A): A
    /** Executes on the calling thread, returning only after a confirmed commit. */
    def write[A](step: EraseUnit)(work: WriteUnit => A): A
  }
  private object UnknownReply {
    def unapply(error: Throwable): Boolean = error match {
      case e: ponygirls.storage.StorageFailure => e.failureClass == ponygirls.storage.StorageFailureClass.OutcomeUnknown
      case e: chronicle.StorageFailure => e.failureClass == chronicle.StorageFailureClass.OutcomeUnknown
      case _ => false
    }
  }
}

/** An epoch/file is append-only after publication. A private tail has a base at the then-committed frontier; only
  * one tail at that frontier can extend the epoch. An old view is a cut of that same immutable sequence, not a
  * link to another view. Retiring a published tail requires retiring the whole epoch/file with the archive's
  * proof that all revision and private views of it are irrevocably hidden. Absence of a revision is not proof. */
private[mongodb] final class MongoExtentPlacement(binding: RootBinding, bytes: ImmutableBytes, budget: Budget,
    pageSize: Int, windowBytes: Int, bound: ReadUnit => RootBinding, authorize: (ReadUnit, MongoExtentPlacement.Decision) => Unit)
    extends ExtentPlacement[ReadUnit, WriteUnit] with EraseClaims[WriteUnit] {
  import MongoExtentPlacement.*
  require(pageSize > 0 && pageSize <= ImmutableBytes.MaxPageSize)
  require(windowBytes > 0 && windowBytes <= ImmutableBytes.MaxReadBytes)

  type Extent = View
  final class Prepared private[MongoExtentPlacement] (private[MongoExtentPlacement] val scope: Staging,
      private[MongoExtentPlacement] val value: BytePreparation, private[MongoExtentPlacement] val proof: Array[Byte])
  private sealed trait Scope
  private final class Staging(val token: WriterToken) extends Scope
  private final class Reclaim(val id: ObjectId) extends Scope { var erased = Option.empty[EraseClaim.Ticket] }
  private val scope = new ThreadLocal[Scope]
  private val plan = new ThreadLocal[(WriteUnit, Changes)]

  private def checkRoot(r: ReadUnit): Unit =
    if (bound(r) != binding) throw ByteFailure.Binding("extent placement does not match the archive byte root")
  private def inScope[A](held: Scope)(work: => A): A = {
    if (scope.get() != null || plan.get() != null) throw ByteFailure.Busy("nested extent scope or scope inside extent writes")
    scope.set(held)
    try work finally scope.remove()
  }
  /** Take the physical scope outside the Mongo writer and keep it through the transaction outcome. */
  def staging[A](token: WriterToken)(work: => A): A = inScope(new Staging(token)) { bytes.withStaging(token)(work) }
  def prepare(token: WriterToken, blocks: BoundedBlocks): Prepared = {
    if (plan.get() != null) throw ByteFailure.Busy("byte preparation inside extent writes")
    scope.get() match {
      case staging: Staging if staging.token == token =>
        val proof = new ObjectProof(blocks.length)
        val made = bytes.put(token, blocks.copy(blocks = blocks.blocks.map(proof.block)))
        if (made.id.shard != token.shard || made.length != blocks.length || blocks.expectedSha256.exists(_ != made.sha256))
          invalid("byte preparation does not match its declaration")
        new Prepared(staging, made, proof.result())
      case _ => throw ByteFailure.Busy("no matching extent staging scope")
    }
  }

  /** Reserve all other writes (including revision/receipt/job writes) up front and send them only after this plan
    * has passed admission. The whole switch still runs in the caller's single WriteUnit. The caller budgets its
    * own documents against the BSON document limit, and must let a failure abort the unit. */
  def joined[A](w: WriteUnit, otherWrites: Cost)(work: => A): A = {
    if (plan.get() != null || w.wrote) invalid("extent plan must precede the joined writes")
    checkRoot(w)
    val changes = new Changes(w, budget, otherWrites)
    plan.set(w -> changes)
    try {
      val answer = work
      changes.write()
      answer
    } finally plan.remove()
  }
  private def changes(w: WriteUnit): Changes = Option(plan.get()).filter(_._1 eq w).map(_._2)
    .getOrElse(invalid("extent writes require a joined plan"))
  private def get(r: ReadUnit, collection: Collection, id: String) = Option(plan.get()).filter(_._1 eq r)
    .fold(collection.in(r).get(id))(_._2.get(collection, id))
  private def readTail(r: ReadUnit, id: UUID): Tail = get(r, Tails, id.toString).map(tail(binding, _))
    .filter(_.id == id).getOrElse(invalid("missing extent tail"))
  private def selected(r: ReadUnit, owner: ExtentOwner): Option[Tail] = get(r, Slots, slot(owner)).map { raw =>
    val value = readTail(r, pointer(binding, owner, raw))
    if (value.owner != owner) invalid("extent tail is not owned by its slot")
    value
  }
  private def readEpoch(r: ReadUnit, key: FileKey): Option[Epoch] = get(r, Epochs, key.key).map { raw =>
    val value = epoch(binding, raw)
    if (value.file != key) invalid("wrong extent epoch")
    value
  }
  private def epochOf(r: ReadUnit, key: FileKey): Epoch = readEpoch(r, key).getOrElse(invalid("missing extent epoch"))
  private def active(r: ReadUnit, owner: ExtentOwner, token: WriterToken): Tail = {
    val held = selected(r, owner).getOrElse(invalid("missing extent writer"))
    if (held.state != TailState.Private || token.owner != owner.identity || held.generation != token.generation || held.shard != token.shard)
      throw ByteFailure.Busy("extent writer has been fenced")
    val fence = get(r, Generations, generation(owner, token.generation)).getOrElse(invalid("missing extent writer fence"))
    used(binding, fence)
    held
  }
  private def fresh(w: WriteUnit, owner: ExtentOwner, token: WriterToken): Unit = {
    if (token.owner != owner.identity) invalid("extent writer has the wrong owner")
    if (get(w, Generations, generation(owner, token.generation)).exists { raw => used(binding, raw); true })
      throw ByteFailure.Busy("extent writer generation was already used")
    changes(w).put(Generations, used(binding, owner, token.generation))
  }
  private def availablePrefix(r: ReadUnit, held: Tail): Epoch = {
    val value = epochOf(r, held.file)
    if (value.retired || value.end < held.base) throw ByteFailure.Busy("extent prefix is unavailable")
    value
  }

  /** Reserve an empty private tail against an archive-selected prefix. Replacing a tail fences the old writer and
    * records its cleanup without touching any extent rows. `expected` is the prior slot selection, if any. */
  def reserve(w: WriteUnit, owner: ExtentOwner, token: WriterToken, prefix: LogicalView, expected: Option[UUID]): UUID = {
    val edit = changes(w)
    val fileKey = file(prefix)
    if (fileKey.source != owner.identity.source || fileKey.file != owner.fileIndex || prefix.committedEnd < 0)
      invalid("invalid extent prefix identity")
    authorize(w, Decision.Reserve(owner, token, prefix))
    val previous = selected(w, owner)
    if (previous.map(_.id) != expected) throw ByteFailure.Busy("extent tail selection changed")
    val current = readEpoch(w, fileKey)
    if (current.exists(e => e.retired || e.end < prefix.committedEnd) || (current.isEmpty && prefix.committedEnd != 0L))
      throw ByteFailure.Busy("extent prefix is unavailable")
    fresh(w, owner, token)
    if (current.isEmpty) edit.put(Epochs, epoch(binding, Epoch(fileKey, 0L, published = false, retired = false)))
    previous.filter(_.state == TailState.Private).foreach(old => edit.put(Tails, tail(binding, old.copy(state = TailState.Retired))))
    val id = UUID.randomUUID()
    if (get(w, Tails, id.toString).nonEmpty) invalid("extent tail ID collision")
    val base = prefix.committedEnd
    edit.put(Tails, tail(binding, Tail(id, owner, prefix.epoch, base, base, base, token.generation, token.shard, TailState.Private)))
    edit.put(Slots, pointer(binding, owner, id))
    id
  }

  /** Transfer the same private tail to a fresh writer without losing its already accepted extents. */
  def takeOver(w: WriteUnit, owner: ExtentOwner, previous: WriterToken, next: WriterToken): Unit = {
    val edit = changes(w)
    val held = active(w, owner, previous)
    availablePrefix(w, held)
    authorize(w, Decision.TakeOver(owner, next))
    fresh(w, owner, next)
    edit.put(Tails, tail(binding, held.copy(generation = next.generation, shard = next.shard)))
  }

  def name(w: WriteUnit, owner: ExtentOwner, logicalOffset: Long, prepared: Prepared): Unit = {
    val edit = changes(w)
    if (scope.get() ne prepared.scope) throw ByteFailure.Busy("extent preparation escaped its staging scope")
    val token = prepared.scope.token
    val held = active(w, owner, token)
    availablePrefix(w, held)
    authorize(w, Decision.Name(owner, token, logicalOffset))
    if (logicalOffset != held.end) invalid("extent is not contiguous with the private tail")
    val made = prepared.value
    val end = checkedEnd(logicalOffset, made.length)
    get(w, Objects, made.id.hex).foreach { raw =>
      obj(binding, raw)
      throw ByteFailure.Collision(made.id)
    }
    edit.put(Objects, obj(binding, Held(made.id, held.file.source, held.id, logicalOffset, made.length, made.sha256,
      prepared.proof, token.generation, ObjectState.Named, None)))
    edit.put(Tails, tail(binding, held.copy(end = end)))
  }

  def publish(w: WriteUnit, owner: ExtentOwner, token: WriterToken, expectedEnd: Long): LogicalView = {
    val edit = changes(w)
    val held = active(w, owner, token)
    val prefix = availablePrefix(w, held)
    if (prefix.end != held.base) throw ByteFailure.Busy("extent prefix is no longer current")
    if (held.end != expectedEnd) invalid("extent tail does not end at the publication frontier")
    val view = held.file.view(expectedEnd)
    authorize(w, Decision.Publish(owner, token, view))
    if (held.end > held.base) {
      if (get(w, Segments, segmentKey(held.file, held.base)).nonEmpty) invalid("extent segment already published")
      edit.put(Segments, segment(binding, Segment(held.file, held.base, held.end, held.id)))
    }
    edit.put(Tails, tail(binding, held.copy(state = TailState.Published)))
    edit.put(Epochs, epoch(binding, prefix.copy(end = held.end, published = true)))
    view
  }

  def retire(w: WriteUnit, owner: ExtentOwner): Unit = {
    val edit = changes(w)
    authorize(w, Decision.Retire(owner))
    if (owner.identity.scope == OwnerScope.Epoch) {
      val key = FileKey(owner.identity.source, owner.identity.scopeId, owner.fileIndex)
      val held = epochOf(w, key)
      if (!held.retired) edit.put(Epochs, epoch(binding, held.copy(retired = true)))
    } else selected(w, owner).foreach { held =>
      if (held.state == TailState.Private) edit.put(Tails, tail(binding, held.copy(state = TailState.Retired)))
    }
  }

  private def published(r: ReadUnit, value: Epoch, found: Segment): Tail = {
    val held = readTail(r, found.tail)
    if (!value.published || found.file != value.file || held.file != found.file || held.state != TailState.Published ||
      held.base != found.start || held.end != found.end || held.end > value.end) invalid("invalid published extent segment")
    held
  }
  private def contains(held: Tail, value: Held): Unit = {
    if (value.tail != held.id || value.source != held.file.source || value.start < held.base || value.end > held.end)
      invalid("object outside its extent tail")
  }
  def window(r: ReadUnit, extent: View, from: Long, until: Long): Array[Byte] = {
    checkRoot(r)
    if (from < 0 || until < from || until - from > windowBytes) invalid("invalid extent window range")
    val (committed, privateTail, end) = extent match {
      case View.Committed(view) =>
        val known = epochOf(r, file(view))
        if (known.retired || !known.published || view.committedEnd > known.end) invalid("extent view is not published")
        (known, None, view.committedEnd)
      case View.Private(owner, token, id, end) =>
        val held = active(r, owner, token)
        if (id != held.id || end < held.base || end > held.end) invalid("invalid private extent view")
        (availablePrefix(r, held), Some(held), end)
    }
    if (until > end) invalid("extent window exceeds the view")
    val result = new Array[Byte]((until - from).toInt)
    lazy val digest = MessageDigest.getInstance("SHA-256")
    var at = from
    def fill(tail: Tail, stop: Long): Unit = {
      def named(value: Held): Unit = {
        contains(tail, value)
        if (value.state != ObjectState.Named) invalid("extent object is not named")
      }
      val anchors = objectAt(r, binding, tail, at)
      val first = anchors.headOption.getOrElse(invalid("missing extent at window start"))
      val predecessorEnd = anchors.lift(1).fold(tail.base) { previous => named(previous); previous.end }
      if (predecessorEnd != first.start) invalid("overlap or gap at extent seek")
      def read(value: Held): Unit = {
        named(value)
        val e = value.extent
        if (e.offset > at || value.end <= at) invalid("extent objects do not cover the requested range")
        val next = math.min(value.end, stop)
        while (at < next) {
          val offset = checkedEnd(e.objectOffset, at - e.offset)
          val block = offset / ProofBlockBytes
          val base = block * ProofBlockBytes
          val size = math.min(ProofBlockBytes.toLong, value.length - base).toInt
          val part = bytes.read(e.objectId, base, size)
          if (part.length != size) throw ByteFailure.Short(e.objectId)
          val hash = digest.digest(part)
          val proofOffset = (block * Sha256.Size).toInt
          if (!Arrays.equals(hash, 0, Sha256.Size, value.proof, proofOffset, proofOffset + Sha256.Size))
            invalid("physical extent bytes do not match the named object proof")
          val inside = (offset - base).toInt
          val count = math.min(next - at, (size - inside).toLong).toInt
          System.arraycopy(part, inside, result, (at - from).toInt, count)
          at = checkedEnd(at, count.toLong)
        }
      }
      read(first)
      // Page by consecutive starts, not by the bytes already read. An extent starting inside those bytes
      // would be silently skipped by a lower bound of `at`, even if the request fits within the first extent.
      var lower = checkedEnd(first.start, 1)
      while (lower < stop) {
        val page = objectPage(r, binding, tail, lower, stop, pageSize)
        page.foreach { value =>
          if (value.start != at) invalid("overlap or gap between extents")
          read(value)
        }
        lower = if (page.size < pageSize) stop else checkedEnd(page.last.start, 1)
      }
      if (at != stop) invalid("gap at end of extent window")
    }
    val prefix = privateTail.fold(end)(_.base)
    while (at < until && at < prefix) {
      val found = segmentAt(r, binding, committed.file, at).getOrElse(invalid("missing published extent segment"))
      if (found.start > at || found.end <= at) invalid("gap between published extent segments")
      fill(published(r, committed, found), math.min(math.min(until, prefix), found.end))
    }
    if (at < until) fill(privateTail.getOrElse(invalid("extent window has no private tail")), until)
    result
  }

  /** Source-keyed discovery is independent of revision deletion. The continuation is an exclusive row key;
    * the per-tail durable cursor below advances only with acknowledgement. */
  def tails(r: ReadUnit, source: UUID, after: Option[UUID]): Vector[UUID] = {
    checkRoot(r)
    sourcePage(r, Tails, source, after.map(_.toString), pageSize).map { raw =>
      val value = tail(binding, raw)
      if (value.file.source != source) invalid("foreign extent work in source inventory")
      value.id
    }
  }
  def epochs(r: ReadUnit, source: UUID, after: Option[LogicalView]): Vector[LogicalView] = {
    checkRoot(r)
    if (after.exists(_.source != source)) invalid("foreign source extent cursor")
    sourcePage(r, Epochs, source, after.map(v => file(v).key), pageSize).map { raw =>
      val value = epoch(binding, raw)
      if (value.file.source != source) invalid("foreign extent epoch in source inventory")
      value.file.view(value.end)
    }
  }
  private def collectible(r: ReadUnit, held: Tail): Boolean = {
    val known = epochOf(r, held.file)
    if (held.state == TailState.Published && held.end > held.base) {
      val found = get(r, Segments, segmentKey(held.file, held.base)).map(segment(binding, held.file, _))
        .getOrElse(invalid("published tail has no extent segment"))
      if (published(r, known, found).id != held.id) invalid("published tail is not selected by its segment")
    }
    if (held.state != TailState.Published && get(r, Segments, segmentKey(held.file, held.base))
      .exists(raw => segment(binding, held.file, raw).tail == held.id)) invalid("private extent tail is published")
    known.retired || held.state == TailState.Retired
  }
  def next(r: ReadUnit, id: UUID): Option[Candidate] = {
    checkRoot(r)
    val held = readTail(r, id)
    Option.when(collectible(r, held) && held.clean < held.end) {
      val value = objectPage(r, binding, held, held.clean, held.end, 1).headOption.getOrElse(invalid("missing object at cleanup cursor"))
      contains(held, value)
      if (value.start != held.clean || value.state == ObjectState.Erased) invalid("invalid extent cleanup cursor")
      Candidate(value.id, value.generation)
    }
  }
  private def reclaimScope(id: ObjectId): Reclaim = scope.get() match {
    case held: Reclaim if held.id == id => held
    case _ => throw ByteFailure.Busy("no matching extent reclaim scope")
  }
  private def readObject(r: ReadUnit, id: ObjectId): Option[Held] = get(r, Objects, id.hex).map { raw =>
    val value = obj(binding, raw)
    if (value.id != id) invalid("wrong object at extent lookup")
    value
  }
  private def ticket(value: Held): EraseClaim.Ticket =
    EraseClaim.Ticket(binding, value.id, value.claim.getOrElse(invalid("missing extent claim ID")))
  private def atCursor(r: ReadUnit, value: Held): Boolean = {
    val held = readTail(r, value.tail)
    contains(held, value)
    val owner = get(r, Generations, generation(held.owner, value.generation)).getOrElse(invalid("missing object writer fence"))
    used(binding, owner)
    collectible(r, held) && held.clean == value.start
  }
  def claimForErase(w: WriteUnit, id: ObjectId, generation: Option[WriterGeneration]): EraseClaim = {
    reclaimScope(id)
    val edit = changes(w)
    readObject(w, id).filter(value => generation.contains(value.generation) && value.state != ObjectState.Erased && atCursor(w, value)) match {
      case None => EraseClaim.Skip
      case Some(value) =>
        val claimed = if (value.state == ObjectState.Claimed) value else {
          val next = value.copy(state = ObjectState.Claimed, claim = Some(UUID.randomUUID()))
          edit.put(Objects, obj(binding, next))
          next
        }
        ticket(claimed)
    }
  }
  def ackErased(w: WriteUnit, done: EraseClaim.Ticket): Unit = {
    val edit = changes(w)
    if (done.root != binding) throw ByteFailure.Binding("wrong extent erase binding")
    if (!reclaimScope(done.id).erased.contains(done)) invalid("extent erase has not completed")
    val value = readObject(w, done.id).getOrElse(invalid("missing extent erase claim"))
    if (ticket(value) != done) invalid("wrong extent erase claim")
    if (value.state != ObjectState.Erased) {
      if (value.state != ObjectState.Claimed || !atCursor(w, value)) invalid("extent claim cannot be acknowledged")
      val held = readTail(w, value.tail)
      edit.put(Objects, obj(binding, value.copy(state = ObjectState.Erased, proof = Array.emptyByteArray)))
      edit.put(Tails, tail(binding, held.copy(clean = value.end)))
    }
  }

  /** The ticket remains replayable until durable erase and acknowledgement. Unknown or absent inventory is never
    * permission. An uncertain claim is usable only if a fresh confirmed snapshot holds that very ticket. */
  def reclaim(units: EraseUnits, id: ObjectId, generation: Option[WriterGeneration]): ReclaimResult = {
    val guard = new Reclaim(id)
    inScope(guard) {
      bytes.tryReclaim(id.shard) {
        var issued = Option.empty[EraseClaim.Ticket]
        val claim = try units.write(EraseUnit.Claim) { w =>
          joined(w, Cost.empty) { claimForErase(w, id, generation) } match {
            case found: EraseClaim.Ticket => issued = Some(found); found
            case EraseClaim.Skip => EraseClaim.Skip
          }
        } catch { case error @ UnknownReply() =>
          issued.filter { expected => units.read { r =>
            checkRoot(r)
            readObject(r, id).exists(value => value.state == ObjectState.Claimed && atCursor(r, value) && ticket(value) == expected)
          }}.getOrElse(throw error)
        }
        claim match {
          case EraseClaim.Skip => ReclaimResult.Skipped
          case found: EraseClaim.Ticket =>
            bytes.erase(id)
            guard.erased = Some(found)
            units.write(EraseUnit.Acknowledge)(w => joined(w, Cost.empty) { ackErased(w, found) })
            ReclaimResult.Erased
        }
      }.getOrElse(ReclaimResult.Busy)
    }
  }
}

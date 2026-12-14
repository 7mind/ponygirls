package chronicle

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferArchiveFiles.{Reads, RootBytes}
import PostgresFrozenTransferRead.{ReadPage, requireRead}
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.{CombinedDirectory, Factory, Frontier, HeapFile, Index, Partition}
import java.nio.file.Path
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import scala.collection.mutable

/** Private lifetime for the two indexes and the bounded reads they support. No seal or export port.
  * Streamed attribute window selection after reopen is covered by the durable reader legs only,
  * not by the combined assembly's tests.
  */
private[chronicle] final class PostgresTransferPreparation private (
  fence: PostgresTransferFence, readers: PostgresTransferPreparation.Readers, volume: CombinedDirectory,
  checkRoot: IO[Unit]
) {
  import PostgresTransferPreparation.*
  val frozen: Frozen = volume.frozen
  private val snapshot = ExportWitness.Source(frozen).snapshot
  private val ordered = readers.orders.keys.toVector.sortBy(_.id)
  private val blocked = readers.blockKinds.toVector.sortBy(_.id)
  // Only an admitted operation accesses the volume. Cache kind names, never a borrowed partition,
  // callback or heap observation. Order steps that can change dependencies reset the cache.
  private val busy = new AtomicBoolean(false)
  private var hasParentPrefix = false
  private var physical = Option.empty[Vector[Kind]]

  private def admitted[A](use: IO[A]): IO[A] = Resource.make(IO {
    if (!busy.compareAndSet(false,true)) throw TransferFailure(Refusal.SourceBusy)
  })(_ => IO(busy.set(false))).use(_ => use)

  private def readUnit[A](use: ReadSession => A): IO[A] = checkRoot *> fence.readFrozen(frozen)(use)
  private def checked[A](use: ReadSession => A): IO[A] = admitted(readUnit(use))

  private def recover: IO[Unit] = checked { _ =>
    val ready = volume.prepareStep() != DirectoryState.Checking
    if (ready) hasParentPrefix = blocked.exists(k => volume.recorded(k) != Coverage.Start)
    ready
  }.flatMap {
    case false => recover
    case true => IO.unit
  }

  // A read-only session borrows the current physical identities, including for a block seek that
  // never invokes an owning reader. Cache only the observations in this unit, under its relation locks.
  private def checkOrders(s: ReadSession, kinds: Vector[Kind], code: Refusal)(consume: (Kind,Partition) => Unit): Unit = {
    val observed = mutable.Map.empty[Long, Option[HeapFile]]
    kinds.foreach { k =>
      val p = volume.order.partition(frozen,k,oid => observed.getOrElseUpdate(oid,lockedHeap(s,oid)))
      requireRead(p.compared == Frontier.End,code,k)
      consume(k,p)
    }
  }
  private def requireCompared(s: ReadSession, kinds: Vector[Kind], code: Refusal): Unit = checkOrders(s,kinds,code)((_,_) => ())

  private def checkPhysicalOrder(s: ReadSession, parent: Option[Kind]): Unit = physical match {
    case None =>
      val dependencies = Vector.newBuilder[Kind]
      checkOrders(s,ordered,Refusal.NotReady) { (k,p) => if (p.dependencies.nonEmpty) dependencies += k }
      physical = Some(dependencies.result())
    case Some(kinds) =>
      val extra = parent.filter(k => readers.orders.contains(k) && !kinds.contains(k))
      requireCompared(s,kinds ++ extra,Refusal.NotReady)
  }

  def orderStep(kind: Kind, comparison: Boolean): IO[Boolean] = checked { s =>
    val steps = readers.orders.getOrElse(kind,throw TransferFailure(Refusal.SourceLayout,Some(kind)))
    if (hasParentPrefix) {
      // A block prefix is only derived from compared order. Invalidation removes order's completion,
      // not the old block prefix. Never rebuild order against that prefix, even after reopening.
      requireCompared(s,ordered,Refusal.SourceChanged)
      true
    } else {
      physical = None
      if (comparison) steps.compare(s,kind) else steps.prepare(s,kind)
    }
  }

  def prepareOrder: IO[Unit] = {
    def walk(k: Kind, comparison: Boolean): IO[Unit] = orderStep(k,comparison).flatMap {
      case true => IO.unit
      case false => walk(k,comparison)
    }
    checked { s =>
      if (hasParentPrefix) requireCompared(s,ordered,Refusal.SourceChanged)
      hasParentPrefix
    }.flatMap {
      case true => IO.unit
      case false => ordered.traverse_(walk(_,false)) *> ordered.traverse_(walk(_,true))
    }
  }

  private def keyFrontier(kind: Kind, through: Option[Key]): ConsumedFrontier = through.fold(ConsumedFrontier.Unmoved)(k =>
    ConsumedFrontier.Through(Cursor(kind,snapshot,CursorPosition.Keyset(k))))

  private def evidence(kind: Kind, read: ReadPage): PageRead = {
    val page = read.page
    val prefix = read.prefix
    val through = if (kind.accountKind.nonEmpty)
      page.next.fold(ConsumedFrontier.Unsupported)(ConsumedFrontier.Through.apply)
    else keyFrontier(kind,prefix.fold(page.records.lastOption.map(key))(_.through))
    PageRead(page,PageEvidence(read.candidates,prefix.fold(page.records.size)(_.consumed),through,page.next,
      prefix.fold(page.next.isEmpty)(_.exhausted),Some(read.nativeBytes),read.frameBytes,
      prefix.flatMap(_.backendBytes),prefix.flatMap(_.scratchBytes),None))
  }

  private def walkParent(kind: Kind, bounds: Bounds, comparison: Boolean): IO[Option[PageRead]] = checked { s =>
    val reader = readers.blockReader(kind)
    // Check all of order before this walk (also after reopening) and again before publication.
    // Parent readers borrow their own prepared partitions under the same checked session as the commit.
    if (physical.isEmpty) checkPhysicalOrder(s,Some(kind))
    val frontier = if (comparison) volume.compared(kind) else volume.recorded(kind)
    def walk(after: Option[Cursor]): PageRead = {
      val p = reader.parents(s,frozen,kind,after,bounds)
      if (comparison) volume.compare(kind,after,bounds,p.read.page)
      else {
        volume.record(kind,after,bounds,p)
        hasParentPrefix = true
      }
      evidence(kind,p.read)
    }
    frontier match {
      case Coverage.Start => Some(walk(None))
      case Coverage.After(cursor) => Some(walk(Some(cursor)))
      case Coverage.End =>
        if (physical.exists(_.contains(kind))) requireCompared(s,Vector(kind),Refusal.NotReady)
        None
    }
  }

  /** A returned page's exact consumed frontier is already durable. None means this walk was finished. */
  def recordParentsStep(kind: Kind, bounds: Bounds): IO[Option[Page]] = recordParentsStepWithEvidence(kind,bounds).map(_.map(_.page))
  def compareParentsStep(kind: Kind, bounds: Bounds): IO[Option[Page]] = compareParentsStepWithEvidence(kind,bounds).map(_.map(_.page))

  /** None means no read took place: this pass was already finished. */
  def recordParentsStepWithEvidence(kind: Kind, bounds: Bounds): IO[Option[PageRead]] = walkParent(kind,bounds,false)
  def compareParentsStepWithEvidence(kind: Kind, bounds: Bounds): IO[Option[PageRead]] = walkParent(kind,bounds,true)

  def publishBlocks: IO[Unit] = checked { s =>
    requireCompared(s,ordered,Refusal.NotReady)
    volume.publish()
  }

  def prepareForSeal(recordBounds: Bounds, compareBounds: Bounds): IO[Unit] = {
    def walk(step: (Kind,Bounds) => IO[Option[Page]], kind: Kind, bounds: Bounds): IO[Unit] = step(kind,bounds).flatMap {
      case Some(p) if p.next.nonEmpty => walk(step,kind,bounds)
      case _ => IO.unit
    }
    prepareOrder *> blocked.traverse_(walk(recordParentsStep,_,recordBounds)) *>
      blocked.traverse_(walk(compareParentsStep,_,compareBounds)) *> publishBlocks
  }

  private def requirePublished(s: ReadSession, parent: Option[Kind]): Unit = {
    if (volume.prepareStep() != DirectoryState.Published) throw TransferFailure(Refusal.NotReady)
    checkPhysicalOrder(s,parent)
  }

  def page(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page] = pageWithEvidence(kind,after,bounds).map(_.page)

  /** The same checked page entrance on new and reopened handles. */
  def pageWithEvidence(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[PageRead] = IO.defer {
    after.foreach(_.check(kind,snapshot))
    readers.route(kind) match {
      case Route.Registry => admitted {
        // The registry opens its own checked unit, including its native account cursors. No JDBC
        // connection spans that call; recheck the published dependencies before releasing its result.
        readUnit(s => requirePublished(s,None)) *> (checkRoot *> readers.registry.page(kind,after,bounds))
          .flatMap(p => readUnit { s => requirePublished(s,None); evidence(kind,p) })
      }
      case Route.Parent(reader, mayBlock) => checked { s =>
        requirePublished(s,Some(kind))
        val p = reader.parents(s,frozen,kind,after,bounds)
        requireRead(mayBlock || p.fields.isEmpty && !p.read.page.records.exists(r => values(r).exists(_._2 match {
          case Value.Blocked(_,_) => true
          case _ => false
        })),Refusal.SourceLayout,kind)
        evidence(kind,p.read)
      }
      case Route.Block => checked { s =>
        checkPhysicalOrder(s,None)
        val selection = volume.seek(after)
        val (p, window) = selection.fold[(Page,Option[BlockWindow])](Page(Vector.empty,None) -> None) { selected =>
          val entry = selected.entry
          val offset = selected.window match {
            case Window.Datum(at) => at
            case Window.Raw(at) => at
            case Window.Element(at,_) => at
          }
          requireRead(offset >= 0 && offset % BlockBytes == 0 && offset < entry.ref.length,Refusal.InvalidBytes,kind)
          val expected = math.min(BlockBytes.toLong,entry.ref.length-offset).toInt
          val overhead = encode(Record.ValueBlock(entry.parent,entry.field,offset,Vector(0.toByte))).size.toLong - 1L
          requireRead(expected <= bounds.bytes-overhead,Refusal.Limit,kind)
          val bytes = readers.blockReader(entry.parent.kind).block(s,entry,selected.window)
          requireRead(bytes.size == expected,Refusal.InvalidBytes,kind)
          val row = Record.ValueBlock(entry.parent,entry.field,offset,bytes)
          Page(Vector(row),Option.when(selected.more)(Cursor(kind,snapshot,CursorPosition.Keyset(key(row))))) ->
            Some(BlockWindow(selected.window,bytes.size.toLong))
        }
        p.check(kind,after,snapshot,bounds)
        val count = selection.fold(0)(_ => 1)
        PageRead(p,PageEvidence(count,count,keyFrontier(kind,p.records.lastOption.map(key)),p.next,p.next.isEmpty,
          None,p.records.headOption.fold(0L)(encode(_).size.toLong),None,None,window))
      }
    }
  }

  def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = admitted {
    readUnit(s => requirePublished(s,Some(Kind.File))) *> readers.archive.fileWindow(fence,frozen,file,offset,length,checkRoot)
      .flatMap(bytes => readUnit(s => requirePublished(s,Some(Kind.File))).as(bytes))
  }

  def requireUnchanged: IO[Unit] = checked(s => requirePublished(s,None))
}

private[chronicle] object PostgresTransferPreparation {
  enum ConsumedFrontier {
    case Unmoved, Unsupported
    case Through(cursor: Cursor)
  }

  /** Checked window coordinates and returned payload length, not renderer allocation or I/O cost. */
  final case class BlockWindow(window: Window, payloadBytes: Long)

  /** Evidence for this invocation only. `examined` is the owning reader's candidate count (including
    * its lookahead where counted); `through` is the last position this call consumed, not its input
    * or necessarily its emitted continuation. A checked exhaustion can still emit a continuation
    * for a conservative probe. An absent charge is unsupported, not zero. */
  final case class PageEvidence(examined: Int, consumed: Int, through: ConsumedFrontier, emitted: Option[Cursor],
    exhausted: Boolean, nativeBytes: Option[Long], frameBytes: Long, backendBytes: Option[Long],
    scratchBytes: Option[Long], blockWindow: Option[BlockWindow])

  final case class PageRead(page: Page, evidence: PageEvidence) {
    override def toString: String = "PageRead(<redacted>)"
  }

  /** Borrow only. The caller has already acquired exclusive authority and holds it through this resource. */
  final case class RootBorrow(root: RootBytes, requireUnchanged: IO[Unit])

  def open(fence: PostgresTransferFence, frozen: Frozen, base: Path, catalog: IndexProfileCatalog,
    defaultIndexing: Boolean, root: Option[RootBorrow]): Resource[IO,PostgresTransferPreparation] =
    openWith(fence,frozen,base,catalog,defaultIndexing,root,PostgresTransferOrderDirectory)

  /** Acquisition inside the fence's read exclusion (rulings B and C).
    *
    * The directory's acquisition (its lock and, for a fresh directory, the initial coverage write) runs INSIDE the
    * same `readFrozen` transaction that checked the freeze is still Frozen, so while that transaction lives the
    * exclusive decisions wait for it and no terminal decision can commit. The Readers' construction, the recovery
    * steps and every later long step stay outside.
    *
    * Bounds. The transaction keeps the fence's existing read bound (`transaction_timeout`, ReadWaitMillis) and its lock
    * wait (LockWaitMillis). A directory step that fails ends the transaction with its own failure and closes the
    * handle. A step that outlives the transaction (a stalled process, a lost backend) cannot be noticed by the step
    * itself: the commit that follows fails (SourceBusy for the deadline codes, the connection's StorageFailure when
    * the backend is lost), and before that failure leaves, the handle, which still holds the directory's lock, removes
    * the coverage it created itself (`abandonCreated`) and is closed. So a runner that honours the lock file named
    * leaves no coverage of its own creation behind whenever its transaction did not commit; coverage it found is
    * kept. The coverage is created in place (a new file: stamp, then data and seal, then forced); a torn creation
    * fails its seal or size check and an empty leftover is removed, so a later open never accepts a half-made one.
    *
    * Outside the claim, stated once: a process that dies between creating the coverage and the removal, or one that
    * holds a REPLACED lock's old inode, can leave authenticated scratch of a terminal freeze; it can make no step of
    * this freeze's SOURCE succeed (the fence refuses them), though a native unit of a target that was already issued
    * may still commit on its own side. Every replay of a terminal transfer cleans again (`finish`, `finishLost`).
    *
    * Lock discipline: a waiting graph, not an acquisition order.
    *  1. This acquisition holds the SHARED fence read and takes the directory's lock only non-blocking: a held lock is
    *     the existing typed refusal SourceBusy at once (`hold`: `tryLock`, and the process-wide `claimed` set).
    *  2. A holder of the directory's lock makes only SHARED, bounded fence reads (`readFrozen`; its `LockWaitMillis`
    *     and `ReadWaitMillis`); it never waits for an exclusive fence lock. The exclusive entrances are `transact`
    *     (PostgresTransferFence), none of which is called from a directory step.
    *  3. The fence's decisions (the exclusive side) hold no directory lock and wait at most `LockWaitMillis`
    *     (typed SourceBusy on expiry); terminal cleanup runs after them, outside any fence transaction.
    *  4. Terminal cleanup (`finish`) takes the directory's lock only after its evidence-read transaction (the runner's
    *     `terminalEvidence`) has ended, and holds no fence lock while it holds the directory's. */
  private[chronicle] def openWith(fence: PostgresTransferFence, frozen: Frozen, base: Path, catalog: IndexProfileCatalog,
    defaultIndexing: Boolean, root: Option[RootBorrow], factory: Factory): Resource[IO,PostgresTransferPreparation] = {
    val rootCheck = (frozen.header.placement,root) match {
      case (Placement.Store,None) => IO.unit
      case (Placement.Files(binding),Some(held)) if held.root.binding == binding => held.requireUnchanged
      case _ => IO.raiseError(TransferFailure(Refusal.RootAuthority))
    }
    val volume = Resource.make(rootCheck *> IO.defer {
      val (readers,acquire) = assemble(fence,frozen,base,catalog,defaultIndexing,root.map(_.root),factory)
      val held = new AtomicReference[Option[CombinedDirectory]](None)
      fence.readFrozen(frozen) { _ =>
        val d = acquire(); held.set(Some(d)); d
      }.map(readers -> _).handleErrorWith { e =>
        IO.blocking(held.get.foreach(d => try d.abandonCreated() finally d.close())) *> IO.raiseError(e)
      }
    }) { case (_,d) => IO.blocking(d.close()) }
    volume.map { (readers,d) =>
      new PostgresTransferPreparation(fence,readers,d,rootCheck)
    }.evalTap(_.recover)
  }

  /** Terminal cleanup entrance of a recovered decision; see `PostgresTransferBlockDirectory.finish`. It reads no fence
    * state, rebuilds no index and opens no archive bytes. */
  private[chronicle] def finish(fence: PostgresTransferFence, decision: TransferTerminal, base: Path,
    catalog: IndexProfileCatalog, defaultIndexing: Boolean): IO[Unit] = IO.blocking {
    PostgresTransferBlockDirectory.finish(base,decision,terminalKinds(fence,decision.frozen,catalog,defaultIndexing))
  }

  /** The same, for a freeze the operator declared lost (`LostTargetCancellation`): the caller certified the Active
    * source and its tagged receipt from PostgreSQL; no target is read, and the scratch is authenticated by this
    * freeze's own coverage alone. */
  private[chronicle] def finishLost(fence: PostgresTransferFence, decision: LostTargetCancellation.Decision, base: Path,
    catalog: IndexProfileCatalog, defaultIndexing: Boolean): IO[Unit] = IO.blocking {
    PostgresTransferBlockDirectory.finishLost(base,decision,terminalKinds(fence,decision.frozen,catalog,defaultIndexing))
  }

  private def terminalKinds(fence: PostgresTransferFence, frozen: Frozen, catalog: IndexProfileCatalog, defaultIndexing: Boolean): Set[Kind] =
    new Readers(fence,frozen,new Index {
      def partition(observed: Frozen, kind: Kind, locked: Long => Option[HeapFile]): PostgresTransferOrderSeam.Partition =
        throw TransferFailure(Refusal.NotReady)
    },catalog,defaultIndexing,None).blockKinds

  private def assemble(fence: PostgresTransferFence, frozen: Frozen, base: Path, catalog: IndexProfileCatalog,
    defaultIndexing: Boolean, root: Option[RootBytes], factory: Factory): (Readers,() => CombinedDirectory) = {
    // Reader declarations register the indexes before any reader can borrow a partition.
    lazy val d: CombinedDirectory = factory.open(base,frozen,readers.blockKinds,readers.orders.keySet)
    lazy val readers: Readers = new Readers(fence,frozen,new Index {
      def partition(observed: Frozen, kind: Kind, locked: Long => Option[HeapFile]): PostgresTransferOrderSeam.Partition =
        d.order.partition(observed,kind,locked)
    },catalog,defaultIndexing,root)
    readers -> (() => d)
  }

  private enum Route {
    case Registry, Block
    case Parent(reader: KindReader, mayBlock: Boolean)
  }
  private final case class Steps(prepare: (ReadSession,Kind) => Boolean, compare: (ReadSession,Kind) => Boolean)
  private final class Readers(fence: PostgresTransferFence, frozen: Frozen, index: Index, catalog: IndexProfileCatalog,
    defaultIndexing: Boolean, root: Option[RootBytes]) {
    val registry = new PostgresFrozenTransferRegistry(fence,frozen)
    private val renderer = PostgresTransferDatumRenderer
    private val overrides = new PostgresFrozenTransferRegistryBlocks(registry,renderer)
    val archive = new PostgresFrozenTransferArchive(frozen,renderer,index,new Reads(root))
    private val work = new PostgresFrozenTransferWork(fence,renderer)
    private val publication = new PostgresFrozenTransferPublication(renderer,index)
    private val search = new PostgresFrozenTransferSearch(frozen,renderer,index,catalog,defaultIndexing)

    private val inline = Set(Kind.User,Kind.Group,Kind.Member,Kind.Invite,Kind.Epochs,Kind.Fingerprint,Kind.BrowserSession,
      Kind.Token,Kind.ImperativeUser,Kind.Enrollment,Kind.Preference,Kind.Adoption,Kind.OwnerTarget,Kind.SpaceChange)
    private val parents = Vector(
      overrides -> Set(Kind.Mutation,Kind.Space,Kind.Profile),
      archive -> Set(Kind.Revision,Kind.Message,Kind.IngestReceipt,Kind.TerminalUpload),
      work -> Set(Kind.Collector,Kind.CohortRequest,Kind.Checkpoint,Kind.Partial),
      publication -> Set(Kind.StagedGeneration,Kind.Generation,Kind.Passage,Kind.Piece),
      search -> Set(Kind.IndexExpectation,Kind.IndexInstallation,Kind.IndexPiece))
    val blockKinds: Set[Kind] = parents.iterator.flatMap { (r, ks) =>
      if (!ks.subsetOf(r.kinds)) throw TransferFailure(Refusal.SourceLayout)
      ks
    }.toSet
    private val dispatch = unique(inline.toVector.map(_ -> Route.Registry) ++ parents.flatMap { (r,ks) =>
      r.kinds.toVector.map(k => k -> Route.Parent(r,ks(k)))
    } :+ (Kind.ValueBlock -> Route.Block))
    if (dispatch.keySet != Kind.values.toSet) throw TransferFailure(Refusal.SourceLayout)

    val orders: Map[Kind,Steps] = unique(Vector(
      (archive,archive.orderKinds,Steps(archive.prepareStep(_,frozen,_),archive.compareStep(_,frozen,_))),
      (publication,publication.kinds,Steps(publication.prepareOrder(_,frozen,_),publication.compareOrder(_,frozen,_))),
      (search,search.orderKinds,Steps(search.prepare,search.compare))).flatMap { (reader,ks,steps) =>
      if (!ks.subsetOf(reader.kinds) || ks.exists(_.accountKind.nonEmpty)) throw TransferFailure(Refusal.SourceLayout)
      ks.toVector.map(_ -> steps)
    })
    def route(kind: Kind): Route = dispatch.getOrElse(kind,throw TransferFailure(Refusal.SourceLayout,Some(kind)))
    def blockReader(kind: Kind): KindReader = route(kind) match {
      case Route.Parent(reader,true) => reader
      case _ => throw TransferFailure(Refusal.SourceLayout,Some(kind))
    }
  }

  private def unique[A](rows: Vector[(Kind,A)]): Map[Kind,A] = {
    val all = rows.toMap
    if (all.size != rows.size) throw TransferFailure(Refusal.SourceLayout)
    all
  }

  private def lockedHeap(s: ReadSession, oid: Long): Option[HeapFile] = {
    val name = Sql.one(s.connection,"""SELECT t.relname FROM pg_catalog.pg_class t
      JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.oid=?::bigint::oid""",s.schema,oid)(_.getString(1))
    name.flatMap { relation =>
      val table = s.table(relation)
      Sql.exec(s.connection,s"LOCK TABLE ONLY $table IN ACCESS SHARE MODE")
      Sql.one(s.connection,"""SELECT t.oid::bigint, CASE WHEN t.reltablespace=0 THEN d.dattablespace ELSE t.reltablespace END::bigint,
        pg_catalog.pg_relation_filenode(t.oid)::bigint FROM pg_catalog.pg_class t
        JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
        JOIN pg_catalog.pg_database d ON d.datname=pg_catalog.current_database()
        JOIN pg_catalog.pg_am am ON am.oid=t.relam
        WHERE n.nspname=? AND t.relname=? AND t.oid=?::bigint::oid AND t.relkind='r' AND t.relpersistence='p'
        AND am.amname='heap' AND NOT t.relrowsecurity AND NOT t.relispartition
        AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits i WHERE i.inhrelid=t.oid OR i.inhparent=t.oid)
        AND pg_catalog.pg_relation_filenode(t.oid) IS NOT NULL""",s.schema,relation,oid)(r => HeapFile(r.getLong(1),r.getLong(2),r.getLong(3)))
    }
  }
}

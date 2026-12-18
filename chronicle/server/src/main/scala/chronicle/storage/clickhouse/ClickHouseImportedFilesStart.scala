package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Config, EmbeddingResolution, IndexProfileCatalog, TransferCommandBindings, TransferCommandConfig}
import chronicle.storage.files.{BoundedBlocks, ByteFailure, CandidatePage, Cursor, EraseClaim, ImmutableBytes, ObjectId, Prepared, ReservedObjectBytes,
  RootBinding, Shard, UnnamedReclaimBytes, WriterToken}
import chronicle.storage.files.DiskImmutableBytes.Location
import chronicle.storage.transfer.{Backend, CommitEvidence, Phase, Refusal, RootAuthority, TargetStanding, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Placement, utf8}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, ClickHouseEngine, ClickHouseFailure, EngineConfig, HttpWire, ReadView, Wire, RuntimeInventory as Physical}
import ponygirls.retrieval.{AdoptedManifest, Adoption, ManifestSource}
import scala.util.control.NonFatal

/** The checked start of a completed import whose upload bytes lie in a DIRECTORY that the target inherited (dark: nothing
  * calls it yet, and no launcher selects it). `ClickHouseImportedStoreStart` and the launcher built on it start a Store
  * import and refuse a Files one (`store-import-placement`); this is the separate entrance of the Files import, and the one
  * place where a handle over an inherited directory is made.
  *
  * '''Two steps, as the Store entrance.'''
  *  - [[probe]] reads what the database itself holds, and nothing else: no directory, no pin, no configuration. It answers
  *    the last adoption as persisted (the launcher resolves its embedding identity on it, `EmbeddingResolution.declared(config,
  *    Some(probe.adoption))`) and an opaque [[Occurrence]] of the completion.
  *  - [[start]] proves THAT completion against what the operator supplies, and only then lends one writable native handle.
  *
  * '''What the operator supplies (every argument is the caller's; there is no default and nothing is derived from the rows):'''
  * the endpoint (`settings`), the independently resolved `config`, the `resolution` made on the probe's adoption (only a `Kept`
  * decision passes), the bounds the import's run was made under, the complete root binding `selected` that the operator chose
  * for the directory independently of every row, and the `location` of that directory.
  *
  * '''Order''' (nothing is written before the last step; the first four read the database alone and touch no directory):
  *  1. the trusted bindings, derived from `config`, the probe's adoption and `Files(selected)`;
  *  2. the whole database proof, in one engine that is closed when it ends: the probe's reading again; the reservation's header
  *     against the bindings; the source archive of the header and the ready root row against `selected`; on one snapshot, where
  *     both Manifest bindings are present and exact, the collection inventory (Files placement), and where one is absent a
  *     bounded proof that the namespace is empty; the registered widths against the tables that exist (a retained width is
  *     refused, `store-import-widths`, as the Store route refuses it); the importer's standing, which holds the Files run
  *     identity (indexing default, bounds) and compares the hand-off derived from `selected` and the retirement with the
  *     stored one; the journal's last receipt with the read-back head; the reading once more;
  *  3. the directory's successor lease (`ClickHouseSuccessorRoot.resource`): the exclusive service lock, the exact hand-off
  *     stamp as a hard link of the marker (device and inode), the physical completion and the ready root row, observed before
  *     and after the opening;
  *  4. INSIDE that lease, on the engine that will serve, the occurrence again, before any port exists;
  *  5. the one handle, whose file placement is the successor's open directory behind [[sealedBytes]], and the serving writer of
  *     the launcher's Store route (`ClickHouseImportedQueue.serving`): the first binding of a namespace that the import left
  *     unbound and empty, and the repair of the job queue as an ordinary start makes it (a job that a newer revision superseded
  *     ends, an unfinished head gets its waiting time and class), in one unit that writes only where there is something to do.
  *
  * '''The directory is not scanned or listed from here, and what it names is cleaned only by ticket.''' The recovery SCAN of
  * `ClickHouseFileRecovery` (the claim on files that no ownership row names, its observation and seven-day clock, the replay
  * of an outstanding orphan ticket, candidate listing, unnamed reclaim) begins by entering `ImmutableBytes.tryReclaim`: on the
  * handle's bytes ([[sealedBytes]]) that scope is never entered, so no claim is written, no name is observed and nothing is
  * unlinked, whatever calls it and however often; `erase`, `candidates` and the unnamed reclaim are refused or absent. The two
  * continuations of the store's own service work that a DATABASE TICKET authorizes, the purge of a source's named object and
  * the sweep of an ended attempt's private part, enter [[named]] instead: the exclusive scope of ONE object's shard, whose body
  * can unlink exactly the object that its ticket names. Reads and new writes (fresh object IDs, created exclusively) work.
  *
  * '''Refusals''' are `DomainError` with the launcher's codes (`ClickHouseSelectedFailures`): one code for each standing, and
  * `store-import-root` for the directory. A failure that is no verdict (an unavailable store, an unknown outcome of a read,
  * another process holding the directory: `ByteFailure.Busy`) is not mapped.
  *
  * '''Stated limit.''' As the Store entrance: a consistent rewrite of all the evidence before the first observation cannot
  * be detected. */
private[chronicle] object ClickHouseImportedFilesStart {
  /** The completion as the probe read it: opaque; compared as a whole with what the start reads again. */
  final class Occurrence private[clickhouse] (private[clickhouse] val facts: ClickHouseImportedStoreEvidence.FilesFacts) {
    override def equals(other: Any): Boolean = other match {
      case that: Occurrence => that.facts == facts
      case _ => false
    }
    override def hashCode: Int = facts.hashCode
    override def toString: String = "Occurrence(<opaque>)"
  }
  /** What the probe saw: the adoption as persisted, and the occurrence. */
  final class Probe private[clickhouse] (val adoption: AdoptedManifest, val occurrence: Occurrence)

  private final class Reader(val engine: ClickHouseEngine, wire: Wire, val settings: EngineConfig) {
    val database: String = settings.endpoint.database
    val client = new ClickHouseClient(wire, database, settings.statements, () => UUID.randomUUID().toString)
    val native = new Physical(client, database, settings.units)
    def identity: IO[UUID] = IO.blocking {
      native.requireUnfilteredControl()
      native.identity()
    }
    /** The completion, on a fresh unit, with the unfiltered control and the Atomic database's identity observed before and
      * after it. */
    def facts: IO[ClickHouseImportedStoreEvidence.FilesFacts] = (for {
      first <- identity
      laid <- engine.laidOut
      _ <- IO.raiseUnless(laid.control && laid.incarnation)(ClickHouseImportedStoreStart.Refused(ClickHouseImportedStoreStart.Reason.NotImported, "no log"))
      found <- engine.read(view => ClickHouseImportedStoreEvidence.filesFacts(view, native, client, database, first))
      second <- IO.blocking(native.identity())
      _ <- IO.raiseUnless(second == first)(ClickHouseImportedStoreStart.Refused(ClickHouseImportedStoreStart.Reason.Moved, "the database was replaced"))
    } yield found).adaptError(refine)
  }
  private def readers(settings: EngineConfig): Resource[IO, Reader] = for {
    engine <- ClickHouseEngine.resource(settings)
    wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
  } yield new Reader(engine, wire, settings)

  /** What was read, typed: the Store entrance's translation, except that the directory's authority is its own standing and
    * is not folded into a placement. */
  private val refine: PartialFunction[Throwable, Throwable] =
    ({ case failure: TransferFailure if failure.code == Refusal.RootAuthority => failure }: PartialFunction[Throwable, Throwable])
      .orElse(ClickHouseImportedStoreStart.translate)
  private def answer(error: Throwable): Throwable = ClickHouseSelectedFailures.filesImporting(refine.applyOrElse(error, identity[Throwable]))
  private def refused(reason: ClickHouseImportedStoreStart.Reason, detail: String): Nothing = throw ClickHouseImportedStoreStart.Refused(reason, detail)
  private val Why = ClickHouseImportedStoreStart.Reason

  /** The completed Files import that this database holds, and the adoption it persisted: read-only, with no directory and
    * nothing of a deployment to compare against. Refused, typed, for an empty or an ordinary store, a transfer that is not
    * complete, a Store import and evidence that is not whole. */
  def probe(settings: EngineConfig): IO[Probe] =
    readers(settings).use(_.facts.map(found => new Probe(found.facts.adoption, new Occurrence(found)))).adaptError { case NonFatal(error) => answer(error) }

  /** Proves the import of `probed` against the operator's inputs, takes the directory's successor lease, and lends ONE
    * writable native handle. The resource owns the engine, the directory and the lease and releases them, the handle first.
    *
    * @param resolution `EmbeddingResolution.declared(config, Some(probed.adoption))`, made by the caller
    * @param bounds the bounds the import's run was made under (the transfer command's: production's)
    * @param selected the complete root binding the operator chose for the directory, from no row
    * @param location the directory of `selected` */
  def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, selected: RootBinding,
      location: Location): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    Resource.eval(IO.blocking(trusted(config, resolution, probed, selected))).flatMap { authority =>
      val expected = authority.bindings
      for {
        seen <- Resource.eval(observe(settings, config, authority, probed, bounds, selected))
        // The lease: before it opens a port, `observe` of the successor root reads the completion, the ready root and the stamp.
        held <- ClickHouseSuccessorRoot.resource(settings, authority.declaration, expected.accountKeyIdentity, expected.adoption, expected.policy,
          bounds, authority.defaultIndexing.enabled, location, selected)
        engine <- ClickHouseEngine.resource(settings)
        wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
        reader = new Reader(engine, wire, settings)
        selection <- Resource.fromAutoCloseable(IO.blocking(sealedSelection(held, selected)))
        submit <- ClickHouseStorage.dispatcher
        ready <- Resource.eval(lend(reader, config, seen, selection, submit))
      } yield ready
    }.adaptError { case NonFatal(error) => answer(error) }

  private def trusted(config: Config, resolution: EmbeddingResolution, probed: Probe, selected: RootBinding): TransferCommandBindings.Authority = {
    // Only the kept adoption passes: a changed declared embedding is refused here, and nothing is adopted.
    resolution.decision match {
      case Adoption.Kept(_) => ()
      case _ => refused(Why.Declaration, "the declared embedding is not the adopted one")
    }
    if (resolution.source != ManifestSource.Declared || !resolution.saved.contains(probed.adoption))
      refused(Why.Declaration, "the resolution was not made on the probed adoption")
    try TransferCommandBindings.authority(config, probed.adoption, Placement.Files(selected)) catch {
      case _: TransferCommandConfig.Invalid => refused(Why.Declaration, "the configuration cannot be resolved")
    }
  }

  /** The whole database proof, in one engine that is closed when it ends. Every disagreement between two readings is
    * [[Why.Moved]]. It reads no directory and writes nothing. */
  private def observe(settings: EngineConfig, config: Config, authority: TransferCommandBindings.Authority, probed: Probe, bounds: Bounds,
      selected: RootBinding): IO[ClickHouseImportedStoreEvidence.FilesFacts] =
    readers(settings).use { reader =>
      val catalog = IndexProfileCatalog.current(config)
      val expected = authority.bindings
      def moved(found: ClickHouseImportedStoreEvidence.FilesFacts, other: ClickHouseImportedStoreEvidence.FilesFacts): IO[Unit] =
        IO.raiseUnless(found == other)(ClickHouseImportedStoreStart.Refused(Why.Moved, "the completed import changed while it was observed"))
      (for {
        first <- reader.facts
        _ <- moved(first, probed.occurrence.facts)
        _ <- IO {
          ClickHouseImportedStoreEvidence.bound(first.facts.reservation, expected, ClickHouseImportedStoreStart.ReleasedLayout, ClickHouseImportedStoreStart.CurrentLayout)
          // The pin and the source archive that the operator selected are the ones the header and the root row name.
          if (first.root != selected || first.facts.reservation.frozen.header.archive != selected.archive)
            refused(Why.Declaration, "the selected root is not the import's")
        }
        identity <- reader.identity
        // Per namespace: a present rule row is exact, an absent one is proved empty (`ClickHouseImportedStoreEvidence.bindings`).
        // Both bound: the collection inventory runs as designed (Files placement). Otherwise its precondition (a laid-out
        // binding) does not hold and the checks that the proof needs are made on one snapshot (`unbound`).
        read <- reader.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalog) -> ClickHouseSelectedImported.spaces(view))
        counted <- if (read._1) new ClickHouseCollectionInventory(reader.engine, settings, catalog, Placement.Files(selected))
              .observing(_ => (), (view, snapshot) => inspected(view, snapshot, reader, catalog, identity, selected)).map(_._2)
            else reader.engine.read(view => unbound(view, reader, catalog, identity))
        _ <- moved(counted, first)
        // A registered width whose Manifest tables do not exist would be served once and refused at every later start.
        tables <- ClickHouseSelectedImported.tables(settings)
        _ <- IO {
          if (tables._1 != first.facts.identity) throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Moved)
          if (!ClickHouseSelectedImported.covered(catalog, read._2, tables._2)) throw ClickHouseSelectedFailures.widths
        }
        importer <- ClickHouseTransfer.over(reader.engine, reader.native, settings, authority.declaration, Placement.Files(selected),
          expected.accountKeyIdentity, expected.adoption, expected.policy, bounds, authority.defaultIndexing.enabled)
        standing <- importer.standing(None)
        _ <- IO(agree(standing, first, selected))
        journal <- importer.historical(first.facts.reservation)
        _ <- IO.raiseUnless(journal._1.phase == Phase.Ready && journal._1.sequence.value > 0L)(
          ClickHouseImportedStoreStart.Refused(Why.Evidence, "the journal does not end ready"))
        _ <- IO.raiseUnless(journal._2.exists(_.evidence match {
          case CommitEvidence.ClickHouse(committed, _, _) => committed == first.facts.readHead
          case _ => false
        }))(ClickHouseImportedStoreStart.Refused(Why.Evidence, "the read-back head is not the last journal receipt's commit"))
        after <- reader.facts
        _ <- moved(after, first)
      } yield first).adaptError(refine)
    }

  private def inspected(view: ReadView, snapshot: ClickHouseCollectionInventory.Snapshot, reader: Reader, catalog: IndexProfileCatalog,
      identity: UUID, selected: RootBinding): ClickHouseImportedStoreEvidence.FilesFacts = {
    val found = ClickHouseImportedStoreEvidence.filesFacts(view, reader.native, reader.client, reader.database, identity)
    ClickHouseImportedStoreEvidence.registry(view, catalog)
    if (!ClickHouseImportedStoreEvidence.bindings(view, catalog)) refused(Why.Moved, "a binding changed while it was observed")
    if (!snapshot.imported.contains(found.facts.reservation.id) || snapshot.target.instance != identity || snapshot.target.backend != Backend.ClickHouse ||
        snapshot.placement != Placement.Files(selected)) refused(Why.Evidence, "the census does not name this import")
    found
  }

  /** The checks of a store with an unbound, proved empty namespace, on one snapshot, as the Store entrance makes them: the
    * unfiltered control and the database's identity (the reader's own), the layout row, the counters, the configured profiles
    * with their spaces; the ready root row is in the facts. */
  private def unbound(view: ReadView, reader: Reader, catalog: IndexProfileCatalog, identity: UUID): ClickHouseImportedStoreEvidence.FilesFacts = {
    val found = ClickHouseImportedStoreEvidence.filesFacts(view, reader.native, reader.client, reader.database, identity)
    ClickHouseImportedStoreEvidence.registry(view, catalog)
    ClickHouseImportedStoreEvidence.prepared(view)
    if (ClickHouseImportedStoreEvidence.bindings(view, catalog)) refused(Why.Moved, "a binding changed while it was observed")
    found
  }

  /** The importer's standing (the Files run's identity, the verified and complete decisions) is this completion: its heads
    * are the physical commits read, its retirement is the completion's, and its hand-off is the one that `selected` and that
    * retirement derive (`RootAuthority.handoff`), which is also the transition the completion event recorded. */
  private def agree(standing: TargetStanding, found: ClickHouseImportedStoreEvidence.FilesFacts, selected: RootBinding): Unit = standing match {
    case TargetStanding.Complete(done) =>
      val facts = found.facts
      val same = done.verified.reservation == facts.reservation && done.retirement.reservation == facts.reservation &&
        done.retirement.verified == done.verified && done.retirement.transition == facts.retirement &&
        done.verified.readHead == facts.readHead &&
        done.verified.verifiedHead.generation == facts.verified.sequence && done.verified.verifiedHead.token == utf8(facts.verified.id) &&
        done.head.generation == facts.complete.sequence && done.head.token == utf8(facts.complete.id) &&
        done.head.target == facts.reservation.target
      if (!same) refused(Why.Evidence, "the importer's completion is not the physical one")
      if (!done.handoff.exists(h => h == RootAuthority.handoff(selected, done.retirement) && h.transition == found.handoff))
        throw TransferFailure(Refusal.RootAuthority)
    case TargetStanding.Empty(_) => refused(Why.NotImported, "the importer finds an empty target")
    case _ => refused(Why.Standing, "the importer finds a standing that is not complete")
  }

  /** What a ticketed continuation may do while it holds ONE object's shard: unlink the object that its ticket names. It is made by
    * [[named]] only; it takes no bare id and offers neither a claim nor a listing. */
  final class Unlink private[ClickHouseImportedFilesStart] (id: ObjectId, erase: ObjectId => Unit) {
    def apply(ticket: EraseClaim.Ticket): Unit = {
      if (ticket.id != id) throw ByteFailure.Invalid("the ticket names another object than the scope's")
      erase(id)
    }
  }
  /** The one entry of the store's own service work whose authority is a ticket that its database issued for ONE object (the purge
    * of a source's named object, the sweep of an ended attempt's private part): the exclusive scope of that object's shard, and
    * in it the means to unlink exactly that object. Nothing else reaches it: the recovery scan stays on `tryReclaim`. */
  private[clickhouse] def named[A](bytes: ImmutableBytes, id: ObjectId)(body: Unlink => A): Option[A] = bytes match {
    case closed: Sealed => closed.within(id)(erase => body(new Unlink(id, erase)))
    case open => open.tryReclaim(id.shard)(body(new Unlink(id, open.erase)))
  }

  /** The directory's bytes, as the storage may use them: everything the archive reads and writes, and nothing that reclaims
    * by scanning. `tryReclaim` never enters its scope, so the scan of the placement claims nothing and unlinks nothing;
    * `erase`, `candidates` and the unnamed reclaim of the disk are not offered at all. Only [[named]] opens a scope. */
  private final class Sealed(inner: ReservedObjectBytes) extends ReservedObjectBytes {
    def withStaging[A](token: WriterToken)(body: => A): A = inner.withStaging(token)(body)
    def tryReclaim[A](shard: Shard)(body: => A): Option[A] = None
    def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared = inner.put(writerToken, boundedBlocks)
    def putReserved(expected: RootBinding, token: WriterToken, input: BoundedBlocks)(authorize: ObjectId => Unit): Prepared =
      inner.putReserved(expected, token, input)(authorize)
    def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = inner.read(id, offset, count)
    def erase(id: ObjectId): Unit = throw ByteFailure.Invalid("an inherited directory is not reclaimed from this handle")
    def candidates(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage =
      throw ByteFailure.Invalid("an inherited directory is not listed for reclaim from this handle")
    def unnamedReclaimBytes: Option[UnnamedReclaimBytes] = None
    def within[A](id: ObjectId)(body: (ObjectId => Unit) => A): Option[A] = inner.tryReclaim(id.shard)(body(inner.erase))
  }
  /** `inner` behind the guard of an inherited directory (tests show it over any byte store). */
  private[clickhouse] def sealedBytes(inner: ReservedObjectBytes): ReservedObjectBytes = new Sealed(inner)

  /** The selection of the successor's open directory: the placement is that directory behind [[sealedBytes]] and the root
    * row that the import installed (a selection that reserves, adopts or opens nothing: `ClickHouseFilePlacement.withBytes`). */
  private def sealedSelection(held: ClickHouseFilePlacement, selected: RootBinding): ClickHouseFilePlacement.Selection = {
    if (held.binding != selected) throw ByteFailure.Binding("the opened directory is not the selected one")
    held.bytes match {
      case disk: ReservedObjectBytes => ClickHouseFilePlacement.withBytes(selected, sealedBytes(disk))
      case _ => throw ByteFailure.Binding("the opened directory offers no reserved puts")
    }
  }

  /** On the engine that will serve, INSIDE the lease: the completion again, before any writable port exists; then the one
    * handle (its placement activates the root row, which is ready and writes nothing), and the first serving binding. */
  private def lend(reader: Reader, config: Config, seen: ClickHouseImportedStoreEvidence.FilesFacts,
      selection: ClickHouseFilePlacement.Selection, submit: ClickHouseStorage.Submit): IO[ClickHouseDeclaredBootstrap.Ready] =
    reader.facts.flatMap { again =>
      if (again != seen) IO.raiseError(ClickHouseImportedStoreStart.Refused(Why.Moved, "the completed import changed before its acquisition"))
      else IO.blocking {
        val catalog = IndexProfileCatalog.current(config)
        val native = ClickHouseStorage.serving(reader.engine, config, catalog, submit, StorageLimits.of(reader.settings), Some(selection))
        selection.activate(native)
        val ready = new ClickHouseDeclaredBootstrap.Ready(native, config, catalog, Nil,
          reader.engine.faulted *> IO.raiseError[Nothing](ClickHouseFailure(ClickHouseFailure.Kind.Fault)))
        bind(ready, reader, seen)
        ready
      }
    }

  /** The serving writer of the checked start, the one the launcher makes for a Store import ([[ClickHouseImportedQueue.serving]]), with
    * this entrance's own confirmation: in one snapshot the completion is read again, the namespaces are asked for and the job queue is
    * read. Both bound and nothing superseded or unfilled: nothing is written. Otherwise one writing unit repeats the readings on its
    * own state, lays out the lexical binding only of a namespace that is still unbound, and repairs the queue as an ordinary start
    * does. It runs here, after the lease, the occurrence again and the sealed handle, and nowhere else: not in the probe, not in the
    * proof, not in the placement's activation. It repairs the queue and nothing of the directory. A failure of the unit is no
    * success and no handle: the next start reads what is there. */
  private def bind(ready: ClickHouseDeclaredBootstrap.Ready, reader: Reader, seen: ClickHouseImportedStoreEvidence.FilesFacts): Unit = {
    def confirm(view: ReadView): Unit =
      if (ClickHouseImportedStoreEvidence.filesFacts(view, reader.native, reader.client, reader.database, seen.facts.identity) != seen)
        refused(Why.Moved, "the completed import changed")
    ClickHouseImportedQueue.serving(ready.native, ready.catalog, confirm)
    ()
  }
}

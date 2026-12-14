package chronicle.storage.transfer

import cats.effect.{IO, IOLocal, Outcome, Resource}
import cats.effect.std.{Mutex, Supervisor}
import cats.syntax.all.*
import chronicle.{Database, PostgresFrozenTransferArchiveFiles, PostgresTransferFence, Sql}
import chronicle.storage.files.*
import chronicle.storage.files.DiskImmutableBytes.{Location, Offline}
import chronicle.storage.transfer.Manifest.Placement
import java.util.HexFormat
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import chronicle.PostgresTransferPreparation.RootBorrow

/** Offline authority, not a way to select Files or to adopt a root. Both exporters borrow from
  * this invocation; neither opens another channel for the service lock. */
private[chronicle] final class PostgresTransferRoot private (location: Location, selected: RootBinding, db: Database,
  bindings: PostgresTransferFence.Bindings, target: PostgresTransferRoot.Target, local: IOLocal[Option[PostgresTransferRoot.Lender]])
    extends StoreRootTransfer {
  import PostgresTransferRoot.*
  private val fence = new PostgresTransferFence(db,bindings)

  /** The command supplies this borrow to the checked source and target export views. */
  def borrowing[A](use: RootBorrow => IO[A]): IO[A] = local.get.flatMap {
    case Some(lender) => lender.lend(use)
    case None => denied
  }

  /** The point reads of `borrowing` and, beside them, a read-only paged inventory of the SAME held directory
    * (ruling E). Both belong to this one callback: neither is valid once it returns or is cancelled. */
  def borrowingInventory[A](use: (RootBorrow,RootInventory) => IO[A]): IO[A] = local.get.flatMap {
    case Some(lender) => lender.lendInventory(use)
    case None => denied
  }

  def exclusively[A](request: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] = {
    def observed: IO[(SourceStanding,Option[Sha256])] = fence.rootStanding.flatMap { (s,receipt) =>
      target.standing(request.id).map { t =>
        def frozen(f: Frozen): Boolean = f.request == request && f.header.archive == selected.archive && bindings.matches(f.header)
        def attached(f: Frozen,cancelling: Boolean): Boolean = t match {
          case TargetStanding.Empty(i) => i.requireEmpty(); i.head.target == request.successor
          case TargetStanding.Reserved(r,_) => r.frozen == f
          case TargetStanding.Verified(v) => v.reservation.frozen == f && valid(v)
          case TargetStanding.Disabled(d) => cancelling && d.id == request.id && d.target == request.successor
          case _ => false
        }
        val stamp = (s,receipt) match {
          case (SourceStanding.Active(archive),None) if archive == selected.archive =>
            t match {
              case TargetStanding.Empty(i) if i.head.target == request.successor => i.requireEmpty()
              case _ => reject()
            }; None
          case (SourceStanding.Frozen(f),None) if frozen(f) && attached(f,false) => None
          case (SourceStanding.Cancelling(c),q) if frozen(c.frozen) && attached(c.frozen,true) && q.forall {
            case RootReceipt.Reclaim(p) => p.root == selected && p.cancelling == c && t == TargetStanding.Disabled(p.disabled)
            case _ => false
          } => None
          case (SourceStanding.Retired(r),h) if frozen(r.reservation.frozen) && t == TargetStanding.Verified(r.verified) =>
            val intent = RootAuthority.handoff(selected,r)
            requireAuthority(h.forall(_ == RootReceipt.Handoff(intent)))
            h.map(_ => digest(selected,r))
          case _ => reject()
        }
        (s,stamp)
      }
    }
    def use(disk: Offline): IO[A] = (Supervisor[IO],Resource.eval(Mutex[IO])).tupled.use { (supervisor,mutex) =>
      val live = new AtomicBoolean(true)
      var forced = Option.empty[Sha256] // only the mutex owner records a completed force
      val expected = new AtomicReference[Option[Sha256]](None)
      // Every operation that can retain the decision mutex belongs to the lease supervisor.
      // Shutdown revokes admission, then cancels and joins its work before closing the disk;
      // taking the mutex to revoke admission would wait on the very read we must cancel.
      def supervised[B](act: IO[B]): IO[B] = {
        val start = supervisor.supervise(act).handleErrorWith(e => if (live.get()) IO.raiseError(e) else denied)
        ensure(live.get()) *> Resource.make(start)(_.cancel).use(_.join.flatMap {
          case Outcome.Succeeded(result) => result
          case Outcome.Errored(e) => IO.raiseError(e)
          case Outcome.Canceled() => denied
        })
      }
      def held[B](act: => IO[B]): IO[B] = supervised(mutex.lock.surround(IO.defer(if (live.get()) act else denied)))
      def now = observed.flatTap { (_,stamp) => physical {
        val present = disk.check(stamp)
        requireAuthority(forced.forall(d => stamp.contains(d) && present))
        expected.set(stamp)
      }}
      val view = new RootTransferView {
        val root = selected
        def requireUnchanged: IO[Unit] = held(now.void)
        def handoff(r: Retirement): IO[RootHandoff] = held {
          val retired = SourceStanding.Retired(r)
          for {
            pair <- now
            _ <- ensure(pair._1 == retired)
            h <- fence.recordHandoff(root,r)
            _ <- ensure(h == RootAuthority.handoff(root,r))
            committed <- now
            d = digest(root,r)
            _ <- ensure(committed == ((retired,Some(d))))
            _ <- physical(disk.publish(d))
            checked <- now
            present <- physical(disk.check(Some(d)))
            _ <- ensure(checked == committed && present) *> IO { forced = Some(d) }
          } yield h
        }
        def reclaim(c: Cancelling,d: Disabled): IO[RootReclaim] = held {
          def bound = now.flatMap(pair => ensure(pair == ((SourceStanding.Cancelling(c),None)))) *>
            target.standing(request.id).flatMap(t => ensure(t == TargetStanding.Disabled(d)))
          for {
            _ <- bound
            winner <- target.disable(c)
            _ <- ensure(winner == d)
            _ <- bound
            q <- fence.recordReclaim(root,c,d)
            saved <- fence.rootStanding
            _ <- ensure(saved == ((SourceStanding.Cancelling(c),Some(RootReceipt.Reclaim(q)))))
          } yield q
        }
      }
      val lender = new Lender {
        def lend[B](consume: RootBorrow => IO[B]): IO[B] = lendInventory((borrow,_) => consume(borrow))
        def lendInventory[B](consume: (RootBorrow,RootInventory) => IO[B]): IO[B] = {
          val scoped = Resource.make(IO(new AtomicBoolean(true)))(lent => IO(lent.set(false))).use { lent =>
            val checked = ensure(lent.get()) *> view.requireUnchanged
            val authority = () => { requireAuthority(lent.get() && live.get()); disk.check(expected.get()); () }
            val bytes = readOnly(disk,authority)
            checked *> IO.defer(consume(RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(selected,bytes),checked),
              inventory(disk,authority))) <* checked
          }
          // A borrower may run on another fiber. Cancel and join it before closing the root,
          // including a checked EOF unit which never calls ImmutableBytes.read.
          supervised(scoped)
        }
      }
      val admitted = for {
        first <- now
        _ <- first._1 match {
          case _: SourceStanding.Active => audit(db,disk,selected)
          case _ => IO.unit
        }
        again <- now
        _ <- ensure(first == again)
      } yield ()
      admitted *> Resource.make(local.get.flatTap(_ => local.set(Some(lender))))(prior =>
        IO(live.set(false)) *> local.set(prior)).use(_ => IO.defer(work(view)))
    }
    ensure(request.placement == Placement.Files(selected)) *> observed.flatMap { (_,stamp) =>
      Resource.fromAutoCloseable(physical(location.offline(new OfflineOpening(selected,stamp)))).use(use)
    }
  }
}

private[chronicle] object PostgresTransferRoot {
  private trait Lender {
    def lend[B](use: RootBorrow => IO[B]): IO[B]
    def lendInventory[B](use: (RootBorrow,RootInventory) => IO[B]): IO[B]
  }

  /** Physical listing of the held directory: shaped as `Offline.shards/page` (and as the importers' own
    * `Inventory` and `DirectoryInventory`). Every call checks, before and after the directory is touched, that
    * the borrow is live and that the root, its stamp and its entries are unchanged (as the point reads do),
    * also for an empty directory and an end-of-shard page. It does NOT re-read the PostgreSQL standing: that
    * is read at the borrow's entry and exit and by `RootBorrow.requireUnchanged`, which a consumer calls
    * before each page it relies on. A cursor belongs to the facet that issued it. An incomplete walk is the
    * caller's: only a page with no `next` ends a shard. */
  trait RootInventory {
    def shards(): Vector[Shard]
    def page(shard: Shard,after: Option[Cursor],limit: Int): CandidatePage
  }
  private final class Issued(val owner: RootInventory,val inner: Cursor) extends Cursor

  // Only the role checker can construct either opening. In particular a caller with a path,
  // binding and digest cannot use Location to open an unchecked writable stamped root.
  final class OfflineOpening private[PostgresTransferRoot](val binding: RootBinding,val allowed: Option[Sha256])
  final class ServingOpening private[PostgresTransferRoot](val binding: RootBinding,val required: Option[Sha256],
    val shared: Boolean,val admit: IO[Unit])

  trait Target {
    /** A local committed read, ordered after earlier pending decisions; Verified attests the
      * still-fenced post-Verified head. No bootstrap, export borrow or root acquisition here. */
    def standing(id: FreezeId): IO[TargetStanding]
    def disable(c: Cancelling): IO[Disabled]
  }
  def offline(location: Location, selected: RootBinding, db: Database, bindings: PostgresTransferFence.Bindings,
    target: Target): IO[PostgresTransferRoot] = ensure(bindings.placement == Placement.Files(selected)) *>
    IOLocal(Option.empty[Lender]).map(new PostgresTransferRoot(location,selected,db,bindings,target,_))

  /** The lease of an UNSTAMPED upload directory under which a caller decides, for a declaration that the target is
    * lost: no target, no `Offline`, no bytes and no inventory leave it, and nothing in the directory is created,
    * removed or rewritten. Under it, in this order, `checkCandidates`, one more look that the root is still
    * unstamped and unreplaced, then `decide`, which runs once; the lease ends after `decide` has ended, its commit
    * included, whether by success, failure or cancellation. What PostgreSQL stands at is `decide`'s to re-read.
    *
    * Refusals: a directory that is not exactly the one `selected` names (another inode, a copied marker, a missing
    * or aliased marker, lock or objects directory, an unexplained name, any hand-off stamp), at the acquisition or
    * at the look before `decide`, is `TransferFailure(RootAuthority)`. A directory another opener holds, serving
    * or offline, is the root's own typed `ByteFailure.Busy`, unmapped. Any other failure, an I/O failure of the
    * disk included, is no verdict about the binding and stays itself, as do the failures of the caller's own
    * `checkCandidates` and `decide`. */
  private[chronicle] def underLostRoot[A](location: Location, selected: RootBinding, checkCandidates: IO[Unit])(decide: IO[A]): IO[A] =
    // The private opening allows no stamp; opening it creates nothing, takes the service lock exclusively and
    // checks the root before and after taking it. Closing it only gives the lock back.
    Resource.fromAutoCloseable(physical(location.offline(new OfflineOpening(selected,None)))).use { lease =>
      val unstamped = physical(lease.check(None)).flatMap(stamped => ensure(!stamped))
      unstamped *> checkCandidates *> unstamped *> decide
    }

  private def reject(): Nothing = throw TransferFailure(Refusal.RootAuthority)
  private def requireAuthority(ok: Boolean): Unit = if (!ok) reject()
  private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.RootAuthority))
  private def ensure(ok: => Boolean): IO[Unit] = IO(requireAuthority(ok))
  private def physical[A](use: => A): IO[A] = IO.blocking(use).adaptError { case _: ByteFailure.Binding => TransferFailure(Refusal.RootAuthority) }
  private def digest(b: RootBinding,r: Retirement): Sha256 = Sha256(RootAuthority.handoffDigest(b,r).hex)
  private def valid(v: Verified): Boolean = v.readHead != v.verifiedHead && List(v.readHead,v.verifiedHead).forall(_.target == v.reservation.target)

  def source(location: Location, selected: RootBinding, db: Database, bindings: PostgresTransferFence.Bindings): Resource[IO,DiskImmutableBytes] = {
    val fence = new PostgresTransferFence(db,bindings)
    val admit = fence.rootStanding.flatMap(s => ensure(s == ((SourceStanding.Active(selected.archive),None))))
    Resource.eval(ensure(bindings.placement == Placement.Files(selected))) *> serving(location,new ServingOpening(selected,None,shared = true,admit))
  }

  private def serving(location: Location,role: ServingOpening): Resource[IO,DiskImmutableBytes] =
    location.serving(role).handleErrorWith {
      case _: ByteFailure.Binding => Resource.eval(denied)
      case e => Resource.eval(IO.raiseError(e))
    }

  /** All fields come from the successor locally: identity of the actual endpoint, independently
    * imported placement, current transfer row, native commit of the completion event (NOT today's head). */
  final case class Successor(actual: TargetId, imported: RootBinding, standing: TargetStanding, completionEvent: NativeHead)
  def successor(location: Location, selected: RootBinding, observe: IO[Successor]): Resource[IO,DiskImmutableBytes] = {
    def read = observe.map { obs =>
      val c = obs.standing match { case TargetStanding.Complete(done) => done; case _ => reject() }
      val v = c.verified; val r = c.retirement
      requireAuthority(obs.imported == selected && obs.actual == r.reservation.target && r.verified == v && valid(v) &&
        c.head == obs.completionEvent && c.head.target == obs.actual && c.head != v.readHead && c.head != v.verifiedHead &&
        c.handoff.contains(RootAuthority.handoff(selected,r)))
      obs -> digest(selected,r)
    }
    Resource.eval(read).flatMap { before =>
      // ClickHouse file placement owns the service inode exclusively, including after hand-off.
      val shared = before._1.actual.backend match {
        case Backend.ClickHouse => false
        case Backend.MongoDB => true
      }
      serving(location,new ServingOpening(selected,Some(before._2),shared,read.flatMap(after => ensure(before == after))))
    }
  }

  private def readOnly(disk: Offline,check: () => Unit): ImmutableBytes = new ImmutableBytes {
    def read(id: ObjectId,offset: Long,count: Int): Array[Byte] = try { check(); disk.read(id,offset,count) } catch { case _: ByteFailure.Binding => reject() }
    def withStaging[A](token: WriterToken)(body: => A): A = reject()
    def tryReclaim[A](shard: Shard)(body: => A): Option[A] = reject()
    def put(token: WriterToken,blocks: BoundedBlocks): Prepared = reject()
    def erase(id: ObjectId): Unit = reject()
    def candidates(shard: Shard,after: Option[Cursor],limit: Int): CandidatePage = reject()
  }

  private def inventory(disk: Offline,check: () => Unit): RootInventory = new RootInventory {
    private def held[A](act: => A): A = try { check(); val done = act; check(); done } catch { case _: ByteFailure.Binding => reject() }
    def shards(): Vector[Shard] = held(disk.shards())
    def page(shard: Shard,after: Option[Cursor],limit: Int): CandidatePage = held {
      val inner = after.map {
        case i: Issued if i.owner eq this => i.inner
        case _ => throw ByteFailure.Invalid("foreign candidate continuation")
      }
      val found = disk.page(shard,inner,limit)
      CandidatePage(found.entries,found.next.map(new Issued(this,_)))
    }
  }

  private val PageSize = 128
  private def audit(db: Database,disk: Offline,b: RootBinding): IO[Unit] = {
    val binding = HexFormat.of().formatHex(b.encode)
    def explained(entries: Vector[Candidate]): IO[Unit] = if (entries.isEmpty) IO.unit else IO.blocking(db.transaction { c =>
      Sql.exec(c,"SET TRANSACTION READ ONLY")
      Sql.exec(c,"SET LOCAL row_security TO off")
      val schema = Sql.one(c,"SELECT pg_catalog.current_schema()")(_.getString(1)).get
      def table(name: String) = "\"" + schema.replace("\"","\"\"") + "\"." + name
      val ids = entries.map(_.id.hex).distinct
      val args = ids.map(_ => "pg_catalog.decode(?,'hex')").mkString(",")
      // A takeover changes the tail's writer, not the generation which named an accepted
      // object. Consult the permanent generation entry for that object, not today's tail token.
      val rows = Sql.rows(c,s"""SELECT pg_catalog.encode(o.object_id,'hex'),o.tail IS NULL FROM ONLY ${table("ch_file_objects")} o
        LEFT JOIN ONLY ${table("ch_file_tails")} t ON o.tail=t.tail
        LEFT JOIN ONLY ${table("ch_file_sources")} s ON t.source=s.source
        LEFT JOIN ONLY ${table("ch_file_generations")} g ON g.source=t.source AND g.scope=t.scope AND g.owner_id=t.owner_id
          AND g.file_index=t.file_index AND g.generation=o.generation
        WHERE o.object_id IN ($args) AND NOT o.erased AND (o.tail IS NULL OR g.shard=pg_catalog.get_byte(o.object_id,0)) AND
        (CASE WHEN o.tail IS NULL THEN o.reservation_binding ELSE s.binding END)=pg_catalog.decode(?,'hex')""",(ids :+ binding)*) { row =>
        row.getString(1) -> row.getBoolean(2)
      }
      val explained = rows.toMap
      requireAuthority(explained.size == rows.size && entries.forall {
        case Candidate.Temporary(id) => explained.get(id.hex).contains(true)
        case Candidate.Final(id) => explained.contains(id.hex)
      })
    })
    def scan(shard: Shard,at: Option[Cursor]): IO[Unit] = physical(disk.page(shard,at,PageSize)).flatMap(p =>
      explained(p.entries) *> p.next.traverse_(next => scan(shard,Some(next))))
    physical(disk.shards()).flatMap(_.traverse_(scan(_,None)))
  }
}

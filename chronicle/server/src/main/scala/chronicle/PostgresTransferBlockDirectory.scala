package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresTransferBlockSeam.*
import PostgresTransferOrderDirectory.{RangeRoot, RangeArena, RangeFile}
import PostgresFrozenTransferBatch as Batch
import java.io.{ByteArrayInputStream, ByteArrayOutputStream, DataInputStream, DataOutputStream, IOException}
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, OverlappingFileLockException}
import java.nio.charset.StandardCharsets.UTF_8
import chronicle.posix.{PosixCreated, PosixDirectory, PosixExisting, PosixExists, PosixFilePin, PosixIdentity, PosixListOverflow, PosixListing, PosixStat, PosixUnavailable}
import java.nio.file.{Files, LinkOption, NoSuchFileException, OpenOption, Path, StandardOpenOption}
import java.security.MessageDigest
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

private[chronicle] object PostgresTransferBlockDirectory extends DirectoryFactory {
  /** Lookup, checked datum materialization and even an empty EOF response share one fresh read unit. */
  def page(fence: PostgresTransferFence, directory: Directory, readers: Vector[KindReader],
    after: Option[Cursor], bounds: Bounds): cats.effect.IO[Page] = fence.readFrozen(directory.frozen) { session =>
    val snapshot = ExportWitness.Source(directory.frozen).snapshot
    val got = directory.seek(after).fold(Page(Vector.empty,None)) { selected =>
      val entry = selected.entry
      val at = selected.window match {
        case Window.Datum(o) => o
        case Window.Raw(o) => o
        case Window.Element(o,_) => o
      }
      val n = math.min(BlockBytes.toLong,entry.ref.length-at)
      val overhead = encode(Record.ValueBlock(entry.parent,entry.field,at,Vector(0.toByte))).size.toLong - 1L
      check(n > 0 && n <= bounds.bytes-overhead,Refusal.Limit)
      val responsible = readers.filter(_.kinds(entry.parent.kind))
      check(responsible.size == 1,Refusal.SourceLayout)
      val bytes = responsible.head.block(session,entry,selected.window)
      check(bytes.size.toLong == n,Refusal.InvalidBytes)
      val row = Record.ValueBlock(entry.parent,entry.field,at,bytes)
      Page(Vector(row),Option.when(selected.more)(Cursor(Kind.ValueBlock,snapshot,CursorPosition.Keyset(key(row)))))
    }
    got.check(Kind.ValueBlock,after,snapshot,bounds)
    got
  }

  private val Tag = "chronicle-postgres-block-directory"
  private val StateFile = "coverage"
  private val LockFile = "lock"
  private val OrderSpace = "prepared-order"
  private val DigestBytes = 32
  private val SlotBytes = java.lang.Long.BYTES + java.lang.Integer.BYTES + DigestBytes
  private val MaxFrame = Bounds.Production.bytes.toInt
  private val MaxState = 8 * MaxFrame
  private val CheckBytes = MaxFrame.toLong
  private val CheckFrames = Bounds.Production.records
  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private val Read = StandardOpenOption.READ
  private val Write = StandardOpenOption.WRITE
  /* Names and directories go through the held directory of the POSIX bridge (chronicle.posix), relative and never
   * followed; bytes and the lock stay on the JDK's FileChannel, opened on the descriptor the bridge pinned (its own
   * descriptor is closed before the channel is returned, so before any tryLock). Files are created mode 0600 and
   * directories 0700 before the umask, as the JDK's private attributes created them. */
  private type Dir = PosixDirectory
  /** One batch of the terminal scan of the order namespace (bytes of kernel records, at least one legal record). */
  private val ScanBudget = 16 * 1024
  private val FileMode = Integer.parseInt("600",8)
  private val DirMode = Integer.parseInt("700",8)
  private val ModeBits = Integer.parseInt("7777",8)
  private val Proc = Path.of("/proc")
  private val RemoteMounts = Set("nfs","nfs4","cifs","smb","smb2","smb3","9p","ceph","lustre","glusterfs","virtiofs")
  private type Physical = (Long,Long)
  // ByteFileRoot's claim is private to storage.files. Closing any descriptor of a POSIX lock inode can
  // release this process's existing lock, including the fd opened by a refused same-JVM contender.
  private val claimed = scala.collection.mutable.Set.empty[Physical]
  private def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
  private def disk[A](use: => A): A = try use catch {
    case e: TransferFailure => throw e
    case _: OverlappingFileLockException => throw TransferFailure(Refusal.SourceBusy)
    case _: IOException | _: SecurityException | _: UnsupportedOperationException => throw TransferFailure(Refusal.SourceLayout)
    case _: ArithmeticException => throw TransferFailure(Refusal.Limit)
  }
  private def present[A](body: => A): Option[A] = try Some(body) catch { case _: NoSuchFileException => None }
  private def attrs(path: Path) = Files.readAttributes(path,"unix:uid,mode,nlink,dev,ino,isDirectory,isRegularFile",NoFollow)
  private def number(m: java.util.Map[String,Object], name: String): Long = m.get(name).asInstanceOf[java.lang.Number].longValue()
  private def baseIdentity(base: Path, uid: Long): Physical = {
    val a = attrs(base)
    check(a.get("isDirectory") == java.lang.Boolean.TRUE && number(a,"uid") == uid && (number(a,"mode") & ModeBits) == DirMode,Refusal.SourceLayout)
    number(a,"dev") -> number(a,"ino")
  }
  private def asIdentity(p: Physical): PosixIdentity = PosixIdentity(p._1,p._2)
  /** The named no-follow facts of a private regular file (exact owner, 0600 under 07777, one link) and its named key. */
  private def regular(path: Path, uid: Long): PosixIdentity = {
    val a = attrs(path)
    check(a.get("isRegularFile") == java.lang.Boolean.TRUE && number(a,"nlink") == 1 &&
      number(a,"uid") == uid && (number(a,"mode") & ModeBits) == FileMode,Refusal.SourceLayout)
    PosixIdentity(number(a,"dev"),number(a,"ino"))
  }
  /** `/` and every component of `base` opened readable and not followed, as the JDK's directory streams did; no
    * ownership policy for ancestors. The bridge is acquired here, at the first use of a transfer's scratch: its
    * prerequisite refusal is the layout refusal of this base. */
  private def secure(base: Path): Dir = {
    var dir = try PosixDirectory.openRootSearch(base.getRoot) catch {
      case _: PosixUnavailable => throw TransferFailure(Refusal.SourceLayout)
    }
    try {
      base.iterator().asScala.foreach { segment =>
        val next = dir.child(segment.toString)
        val prior = dir; dir = next; prior.close()
      }
      dir
    } catch { case e: Throwable => closeAfter(dir,e); throw e }
  }
  private def closeAfter(resource: AutoCloseable, primary: Throwable): Unit =
    try resource.close() catch { case NonFatal(e) if e ne primary => primary.addSuppressed(e) }
  /** The pinned file's own facts must be the private regular file `expected` names (owner, 0600 under 07777, one
    * link, the same inode); only then does the JDK's channel open on the pin, whose descriptor is then closed. */
  private def pinned(pin: PosixFilePin, expected: PosixIdentity, owner: Long): FileChannel = {
    try {
      val held = pin.stat()
      check(held.isRegular && held.links == 1 && held.owner == owner && held.permissions == FileMode && held.identity == expected,Refusal.SourceLayout)
    } catch { case e: Throwable => closeAfter(pin,e); throw e }
    pin.channel()
  }
  private def access(flags: Seq[OpenOption]): PosixExisting = flags.toSet match {
    case s if s == Set[OpenOption](Read) => PosixExisting.Read
    case s if s == Set[OpenOption](Read,Write) => PosixExisting.ReadWrite
    case _ => throw new IllegalArgumentException("a scratch file is opened for reading, or for reading and writing")
  }
  private def sync(dir: Dir): Unit = dir.withForceChannel(_.force(true))
  private def sha(a: Array[Byte]): Digest = Digest(MessageDigest.getInstance("SHA-256").digest(a).toVector)
  private def chain(a: Digest,b: Digest): Digest = sha((a.bytes ++ b.bytes).toArray)
  private def put(c: FileChannel, at: Long, a: Array[Byte]): Unit = {
    val data = ByteBuffer.wrap(a)
    while (data.hasRemaining) check(c.write(data,Math.addExact(at,data.position.toLong)) > 0,Refusal.SourceLayout)
  }
  private def get(c: FileChannel, at: Long, n: Int, cap: Int): Array[Byte] = {
    check(at >= 0 && n >= 0 && n <= cap && n <= c.size() - at,Refusal.JournalGap)
    val dest = ByteBuffer.allocate(n)
    while (dest.hasRemaining) check(c.read(dest,Math.addExact(at,dest.position.toLong)) > 0,Refusal.JournalGap)
    dest.array()
  }
  private def write(cap: Int)(body: DataOutputStream => Unit): Array[Byte] = {
    val bytes = new ByteArrayOutputStream() {
      override def write(b: Int): Unit = {
        check(size() < cap,Refusal.Limit); super.write(b)
      }
      override def write(b: Array[Byte], offset: Int, n: Int): Unit = {
        check(n <= cap - size(),Refusal.Limit); super.write(b,offset,n)
      }
    }
    Using.resource(new DataOutputStream(bytes))(body)
    bytes.toByteArray
  }
  private def parse[A](a: Array[Byte])(body: DataInputStream => A): A = try {
    Using.resource(new DataInputStream(new ByteArrayInputStream(a))) { in =>
      val result = body(in)
      check(in.available == 0,Refusal.JournalDivergence)
      result
    }
  } catch {
    case _: TransferFailure | _: IOException | _: IllegalArgumentException => throw TransferFailure(Refusal.JournalDivergence)
  }
  private val TextChunk=8192
  private def utf8Length(s: String,limit: Int): Int = {
    check(s.length<=limit,Refusal.Limit); var bytes=0L; var i=0
    while(i<s.length) {
      val cp=s.codePointAt(i); check(cp<0xd800 || cp>0xdfff,Refusal.InvalidRecord)
      bytes+= (if(cp<=0x7f) 1 else if(cp<=0x7ff) 2 else if(cp<=0xffff) 3 else 4)
      check(bytes<=limit,Refusal.Limit); i+=Character.charCount(cp)
    }; bytes.toInt
  }
  /** Same length-prefixed UTF-8 bytes for replay, including when a surrogate pair straddles a chunk. */
  def writeUtf8(out: DataOutputStream,s: String,limit: Int): Unit = {
    val n=utf8Length(s,limit); out.writeInt(n)
    if(n>0) {
      val src=java.nio.CharBuffer.wrap(s); val encoder=UTF_8.newEncoder(); val buf=ByteBuffer.allocate(math.min(TextChunk,n))
      while(src.hasRemaining) {
        val status=encoder.encode(src,buf,true); check(!status.isError && buf.position()>0,Refusal.InvalidRecord)
        out.write(buf.array(),0,buf.position()); buf.clear()
      }
    }
  }
  private def text(out: DataOutputStream, s: String): Unit = {
    check(s.length <= MaxFrame,Refusal.Limit)
    val b = s.getBytes(UTF_8)
    check(b.length <= MaxFrame,Refusal.Limit)
    out.writeInt(b.length); out.write(b)
  }
  private def text(in: DataInputStream): String = {
    val n = in.readInt()
    check(n >= 0 && n <= MaxFrame && n <= in.available(),Refusal.JournalDivergence)
    UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readNBytes(n))).toString
  }
  private def digest(in: DataInputStream): Digest = Digest(in.readNBytes(DigestBytes).toVector)
  private def digest(out: DataOutputStream, d: Digest): Unit = out.write(d.bytes.toArray)
  private def uuid(in: DataInputStream): UUID = new UUID(in.readLong(),in.readLong())
  private def uuid(out: DataOutputStream, id: UUID): Unit = { out.writeLong(id.getMostSignificantBits); out.writeLong(id.getLeastSignificantBits) }
  private def cursor(out: DataOutputStream,c: Option[Cursor]): Unit = { out.writeBoolean(c.nonEmpty); c.foreach(x => text(out,encodeCursor(x))) }
  private def cursor(in: DataInputStream): Option[Cursor] = Option.when(in.readBoolean())(decodeCursor(text(in)))
  private def keyAt(c: Cursor): Key = c.position match {
    case CursorPosition.Keyset(last) => last
    case _ => throw TransferFailure(Refusal.InvalidCursor,Some(c.kind))
  }
  private def kindState(in: DataInputStream): Coverage = in.readByte() match {
    case 0 => Coverage.Start
    case 1 => Coverage.After(decodeCursor(text(in)))
    case 2 => Coverage.End
    case _ => throw TransferFailure(Refusal.JournalDivergence)
  }
  private def kindState(out: DataOutputStream, c: Coverage): Unit = c match {
    case Coverage.Start => out.writeByte(0)
    case Coverage.After(last) => out.writeByte(1); text(out,encodeCursor(last))
    case Coverage.End => out.writeByte(2)
  }
  private def expected(c: Coverage): Option[Cursor] = c match {
    case Coverage.Start => None
    case Coverage.After(last) => Some(last)
    case Coverage.End => throw TransferFailure(Refusal.JournalGap)
  }
  private def frontier(next: Option[Cursor]): Coverage = next.fold(Coverage.End)(Coverage.After.apply)
  private def before(a: Option[Cursor], b: Option[Cursor]): Int = (a,b) match {
    case (None,None) => 0
    case (None,_) => -1
    case (_,None) => 1
    case (Some(x),Some(y)) => keyOrder.compare(keyAt(x),keyAt(y))
  }

  private case class Tail(count: Long, size: Long, root: Digest)
  private val EmptyTail = Tail(0,0,sha(Tag.getBytes(UTF_8)))
  private case class Span(recorded: Coverage, compared: Coverage, matched: Long, fields: Tail, pages: Tail)
  private val Start = Span(Coverage.Start,Coverage.Start,0,EmptyTail,EmptyTail)
  private case class State(spans: Map[Kind,Span], published: Boolean, terminal: Boolean, pending: UUID,
    identity: UUID, order: Option[Physical], ranges: Option[RangeRoot])
  private def fresh(kinds: Vector[Kind]): State =
    State(kinds.map(_ -> Start).toMap,false,false,UUID.randomUUID(),UUID.randomUUID(),None,None)
  private def tail(out: DataOutputStream,t: Tail): Unit = { out.writeLong(t.count); out.writeLong(t.size); digest(out,t.root) }
  private def tail(in: DataInputStream): Tail = {
    val got = Tail(in.readLong(),in.readLong(),digest(in))
    check(got.count >= 0 && got.size >= got.count && got.count <= Long.MaxValue / SlotBytes &&
      (got.count > 0 || got == EmptyTail),Refusal.JournalDivergence)
    got
  }
  private def pendingName(nonce: UUID): String = "pending-" + nonce.toString

  def open(base: Path, frozen: Frozen, kinds: Set[Kind]): Directory = acquire(base,frozen,kinds)

  /** Finish removing this transfer's preparation scratch after its terminal decision was recovered from committed
    * evidence of both sides (the caller's job: nothing here proves a decision).
    *
    * Why no proof of the original lock inode is needed. A terminal decision is final for the SOURCE: after it, this
    * freeze's retirement cannot be obtained and the source never serves from it again, whichever lock inode a runner
    * of this transfer holds. A native unit of a target that was already issued may still commit on its own side (a
    * Disabled target refuses it, a lost one cannot be told); it cannot make this freeze's source or any serving
    * standing. Removing derived scratch under such a runner can make its next step fail, never succeed wrongly. What
    * is removed is decided by the coverage's authentication alone (its stamp, the snapshot of THIS frozen witness and
    * the registered kinds); never an unauthenticated file, never another freeze's, never the lock. The flock on the
    * lock file currently named serializes cleaners as far as it can; two cleaners that both run are harmless because
    * every removal is idempotent (an absent file is not an error and widens nothing). A runner that still holds a
    * REPLACED lock's old inode honours no lock and can leave derived scratch behind; the source refuses every
    * further step of this freeze, and every replay of a terminal transfer cleans again.
    *
    * Terminal-only: a lock-only (or empty) directory is already clean and is not populated; the lock is never
    * unlinked. The caller holds no fence lock: the fence is not read here at all. */
  def finish(base: Path, decision: TransferTerminal, kinds: Set[Kind], cut: String => Unit = _ => ()): Unit = {
    val standing = decision match {
      case TransferTerminal.Completed(c) => SourceStanding.Retired(c.retirement) -> TargetStanding.Complete(c)
      case TransferTerminal.Cancelled(c) =>
        SourceStanding.Active(c.negative.cancelling.frozen.header.archive) -> TargetStanding.Disabled(c.negative.disabled)
    }
    hold(base,decision.frozen,kinds,terminalOnly=true).foreach { handle =>
      handle.terminalCut = cut
      try handle.cleanup(standing._1,standing._2) finally handle.close()
    }
  }

  /** The same terminal-only cleanup for a freeze the operator declared lost: its PostgreSQL decision (Active, with the
    * tagged receipt under this freeze's ID) was certified by the caller; no target is asked, and none is named here.
    * The arm is authenticated by this freeze's own coverage alone, exactly as `finish` is: another freeze's coverage
    * is refused (`SourceChanged`) and kept byte for byte, an unauthenticated file is never removed, the lock is never
    * created or unlinked, a directory without coverage is already clean, and every removal is idempotent. */
  def finishLost(base: Path, decision: LostTargetCancellation.Decision, kinds: Set[Kind], cut: String => Unit = _ => ()): Unit =
    hold(base,decision.frozen,kinds,terminalOnly=true).foreach { handle =>
      handle.terminalCut = cut
      try handle.cleanupLost(SourceStanding.Active(decision.frozen.header.archive)) finally handle.close()
    }

  /** Composition uses a single handle. The namespace accessor takes no second lock and must not outlive it. */
  def openTogether(base: Path, frozen: Frozen, kinds: Set[Kind], cut: String => Unit = _ => ()): (Directory,() => Storage) =
    together(base,frozen,kinds,cut)((d,storage) => (d,storage))

  def openCombined(base: Path, frozen: Frozen, blockKinds: Set[Kind], orderKinds: Set[Kind], budget: Long, cut: String=>Unit): Batch.Handle =
    together(base,frozen,blockKinds,cut)((d,storage)=>PostgresTransferOrderDirectory.combined(d,storage,orderKinds,budget,cut))

  private def together[A](base: Path, frozen: Frozen, kinds: Set[Kind], cut: String=>Unit)(attach: (Owned,()=>Storage)=>A): A = {
    val handle = acquire(base,frozen,kinds)
    handle.terminalCut = cut
    try attach(handle,() => handle.orderStorage()) catch { case e: Throwable => handle.close(); throw e }
  }

  private def acquire(base: Path, frozen: Frozen, kinds: Set[Kind]): Owned =
    hold(base,frozen,kinds,terminalOnly=false).getOrElse(throw TransferFailure(Refusal.SourceLayout))

  /** The directory lock is only ever tried (a held lock is SourceBusy at once). `terminalOnly` never creates the
    * lock or the coverage: a directory without coverage holds nothing to clean (None). */
  private def hold(base: Path, frozen: Frozen, kinds: Set[Kind], terminalOnly: Boolean): Option[Owned] = disk {
    val at = base.toAbsolutePath
    check(at.normalize() == at && at != at.getRoot && kinds.nonEmpty && kinds.forall(k => k != Kind.ValueBlock && k.accountKind.isEmpty),Refusal.SourceLayout)
    // Walk by directory descriptors without following links and without testing ownership of ancestors.
    check(Files.getFileStore(Proc).`type`() == "proc",Refusal.SourceLayout)
    val uid = Files.getAttribute(Proc.resolve("self"),"unix:uid").asInstanceOf[java.lang.Number].longValue()
    val identity = baseIdentity(at,uid)
    val mount = Files.getFileStore(at).`type`().toLowerCase(java.util.Locale.ROOT)
    check(!RemoteMounts(mount) && !mount.startsWith("fuse"),Refusal.SourceLayout)
    claimed.synchronized { check(claimed.add(identity),Refusal.SourceBusy) }
    var file: FileChannel = null
    var anchor: Dir = null
    var handedOff = false
    var primary: Throwable = null
    try {
      anchor = secure(at)
      val stamped = anchor.stat()
      val named = baseIdentity(at,uid)
      check(stamped.isDirectory && stamped.permissions == DirMode && stamped.identity == asIdentity(named) && named == identity,Refusal.SourceLayout)
      /* The lock's facts: by its name (no-follow, exact owner, 0600, one link), relative to the held base (not
       * followed, same owner as the base) and of the inode actually pinned, all one inode. The pin's own stat is the
       * key this handle keeps; the lock file is never opened again while its lock may be held. */
      def facts(): PosixIdentity = {
        val byName = regular(at.resolve(LockFile),uid)
        val relative = anchor.statAt(LockFile)
        check(relative.isRegular && relative.permissions == FileMode && relative.owner == stamped.owner && relative.identity == byName,Refusal.SourceLayout)
        byName
      }
      def existing(): (FileChannel,PosixIdentity) = {
        val expected = facts()
        pinned(anchor.openFile(LockFile,PosixExisting.ReadWrite),expected,stamped.owner) -> expected
      }
      def created(): (FileChannel,PosixIdentity) = {
        val pin = anchor.createFile(LockFile,PosixCreated.ReadWrite)
        val expected = try facts() catch { case e: Throwable => closeAfter(pin,e); throw e }
        pinned(pin,expected,stamped.owner) -> expected
      }
      val opened = try Some(existing()) catch { case _: NoSuchFileException =>
        val empty = anchor.listing(0) == PosixListing.Complete(Vector.empty)
        if (!empty) Some(existing())
        else if (terminalOnly) None
        else Some(try created() catch { case _: PosixExists => existing() })
      }
      opened.flatMap { (channel,lockKey) =>
        file = channel
        check(file.tryLock() != null,Refusal.SourceBusy)
        // Without opening it: the name still shows the pinned inode, by its name and relative to the held base.
        check(baseIdentity(at,uid) == identity && regular(at.resolve(LockFile),uid) == lockKey &&
          anchor.statAt(LockFile).identity == lockKey && file.size() == 0,Refusal.SourceLayout)
        sync(anchor)
        // A prefix question (more than one entry is not lock-only), not an inventory.
        val lockOnly = anchor.listing(1) == PosixListing.Complete(Vector(LockFile))
        if (terminalOnly && lockOnly) None
        else {
          val result = new Owned(at,anchor,uid,identity,file,lockKey,frozen,kinds.toVector.sortBy(_.id),terminalOnly)
          handedOff = true
          Some(result)
        }
      }
    } catch { case e: Throwable => primary = e; throw e }
    finally if (!handedOff) release(primary)(
      () => if (file != null) file.close(),
      () => if (anchor != null) anchor.close(),
      () => claimed.synchronized { claimed.remove(identity); () })
  }

  /** Runs every step once, in order; with a primary failure in flight each step's failure is suppressed into it,
    * otherwise the first step failure is thrown after all steps ran. */
  private def release(primary: Throwable)(steps: (() => Unit)*): Unit = {
    var first = primary
    steps.foreach { step =>
      try step() catch { case NonFatal(e) => if (first == null) first = e else if (e ne first) first.addSuppressed(e) }
    }
    if (primary == null && first != null) throw first
  }

  private def stamp(identity: UUID,space: String,name: String): Array[Byte] =
    sha((identity.toString+":"+space+":"+name).getBytes(UTF_8)).bytes.toArray

  /** Lends a held directory for one unit of point work: the base's anchor itself (never closed by the borrower), or a
    * fresh checked open of the order namespace, closed when the work returns. */
  private[chronicle] trait Scope { def apply[A](work: Dir => A): A }

  /** Shared stamped-file and atomic frontier primitives. A stamp binds the namespace incarnation and
    * final leaf. Order replacements also bind the pending leaf for terminal cleanup. */
  final class Storage private[PostgresTransferBlockDirectory] (
    base: Path, uid: Long, scope: Scope, identity: () => UUID, space: String, guard: () => Unit, monitor: Owned
  ) {
    private val isOrder = space == OrderSpace
    private val stampDomain = if (isOrder) s"$space/file" else space
    val headerBytes: Int = if (isOrder) 2*DigestBytes else DigestBytes
    private def leaf(name: String): String = {
      val p = Path.of(name)
      check(!p.isAbsolute && p.getNameCount == 1 && p.toString == name && name.nonEmpty && name != "." && name != "..",Refusal.SourceLayout)
      name
    }
    private def in[A](work: Dir => A): A = monitor.synchronized { disk { guard(); scope(work) } }
    /** A private regular file of this namespace: relative to the held directory (not followed, the directory's owner,
      * 0600) and by its name (no-follow, exact owner, 0600 under 07777, one link), one inode. Absence is a
      * NoSuchFileException. */
    private def checked(dir: Dir,name: String): PosixStat = {
      val attrs = dir.statAt(leaf(name))
      val owner = dir.stat().owner
      check(attrs.isRegular && attrs.owner == owner && attrs.permissions == FileMode,Refusal.SourceLayout)
      check(attrs.identity == regular(base.resolve(name),uid),Refusal.SourceLayout)
      attrs
    }
    /** The JDK's channel on the checked file, opened on the bridge's pin of that same inode. */
    private def channel(dir: Dir,name: String,checkedAs: PosixStat,access: PosixExisting): FileChannel =
      pinned(dir.openFile(leaf(name),access),checkedAs.identity,checkedAs.owner)
    private def pendingStamp(leaf: String,targetStamp: Array[Byte]): Array[Byte] =
      sha(stamp(identity(),s"$space/pending",leaf) ++ targetStamp).bytes.toArray
    private def requireStamp(file: FileChannel,name: String,allowPending: Boolean): Unit = {
      check(file.size() >= headerBytes,Refusal.SourceLayout)
      val target = get(file,0,DigestBytes,DigestBytes)
      val direct = java.util.Arrays.equals(target,stamp(identity(),stampDomain,name))
      check(direct || (isOrder && allowPending &&
        java.util.Arrays.equals(get(file,DigestBytes,DigestBytes,DigestBytes),pendingStamp(name,target))),Refusal.SourceLayout)
    }
    private[PostgresTransferBlockDirectory] def checkedFile[A](name: String, flags: OpenOption*)(use: FileChannel => A): A = in { dir =>
      Using.resource(channel(dir,name,checked(dir,name),access(flags)))(use)
    }
    def exists(name: String): Boolean = in { dir => present(checked(dir,name)).isDefined }
    /** Whether `name` is present as a checked private file that is the inode `held`; it is stat'ed, never opened. */
    private[PostgresTransferBlockDirectory] def existsAs(name: String,held: PosixIdentity): Boolean =
      in { dir => present(checked(dir,name)).exists(_.identity == held) }
    private def unlink(dir: Dir,name: String): Unit = {
      // A file already gone (an interrupted or concurrent cleaner) is the state this removal wants.
      val _ = present(dir.unlinkFile(leaf(name))); monitor.terminalCut("unlinked:" + name); sync(dir); monitor.terminalCut("unlink-synced:" + name)
    }
    /** Only callers that recognize this leaf as a reserved unfinished creation may use this. */
    def removeEmpty(name: String): Boolean = removeEmptyAfter(name)(())
    private[PostgresTransferBlockDirectory] def removeEmptyAfter(name: String)(authorize: => Unit): Boolean = in { dir =>
      val empty = present { Using.resource(channel(dir,name,checked(dir,name),PosixExisting.Read))(_.size() == 0) }.contains(true)
      if (empty) { authorize; unlink(dir,name) }
      empty
    }
    /** Every name is allowed: more names than `allowed` holds, or a name that does not decode, is a layout refusal. */
    def requireNames(allowed: Set[String]): Unit = in { dir =>
      check(dir.listing(allowed.size) match {
        case PosixListing.Complete(names) => names.forall(allowed)
        case PosixListing.Exceeds(_) => false
      },Refusal.SourceLayout)
    }
    def syncNames(): Unit = in(sync)
    def removePending(name: String,target: String): Unit = in { dir =>
      Using.resource(channel(dir,name,checked(dir,name),PosixExisting.Read)) { c =>
        requireStamp(c,target,false)
        check(isOrder && java.util.Arrays.equals(get(c,DigestBytes,DigestBytes,DigestBytes),
          pendingStamp(name,stamp(identity(),stampDomain,target))),Refusal.SourceLayout)
      }
      unlink(dir,name)
    }
    def openStamped[A](name: String, expected: String, flags: OpenOption*)(use: FileChannel => A): A =
      checkedFile(name,flags*) { file => requireStamp(file,expected,false); use(file) }
    def createStamped[A](name: String, expected: String)(use: FileChannel => A): A =
      createFile(name,expected,replacement=false)(use)
    def createObserved[A](name: String,cut: String => Unit)(use: FileChannel => A): A = createFile(name,name,false,cut)(use)
    private def createFile[A](name: String,expected: String,replacement: Boolean,cut: String => Unit = _ => ())(use: FileChannel => A): A = in { dir =>
      Using.resource(dir.createFile(leaf(name),PosixCreated.ReadWrite).channel()) { file =>
        cut("created:" + name)
        val target = stamp(identity(),stampDomain,expected)
        put(file,0,if (!isOrder) target else target ++ (if (replacement) pendingStamp(name,target) else new Array[Byte](DigestBytes)))
        cut("stamped:" + name)
        file.position(headerBytes.toLong)
        use(file)
      }
    }
    def removeStamped(name: String,expected: String): Unit = removeFile(name,expected,false)
    /** Terminal cleanup only: an authenticated file is removed, an absent one is not an error. */
    def removeIfPresent(name: String,expected: String): Unit = in { dir =>
      present(checked(dir,name)).foreach { held =>
        Using.resource(channel(dir,name,held,PosixExisting.Read))(requireStamp(_,expected,false))
        unlink(dir,name)
      }
    }
    private[PostgresTransferBlockDirectory] def removeOrderArtifact(name: String): Unit =
      if (!PostgresTransferOrderDirectory.reserved(name) || !removeEmpty(name)) removeFile(name,name,true)
    private def removeFile(name: String,expected: String,allowPending: Boolean): Unit = in { dir =>
      Using.resource(channel(dir,name,checked(dir,name),PosixExisting.Read))(requireStamp(_,expected,allowPending))
      unlink(dir,name)
    }
    def replace(name: String,pending: String)(forceEntries: => Unit)(writeFrontier: FileChannel => Unit): Unit =
      replaceObserved(name,pending,_ => ())(forceEntries)(writeFrontier)
    def replaceObserved(name: String,pending: String,cut: String => Unit)(forceEntries: => Unit)(writeFrontier: FileChannel => Unit): Unit = in { dir =>
      check(leaf(name) != leaf(pending),Refusal.SourceLayout)
      present(checked(dir,name)).foreach { held =>
        Using.resource(channel(dir,name,held,PosixExisting.Read))(requireStamp(_,name,false))
      }
      forceEntries
      if (!isOrder) removeEmpty(pending)
      createFile(pending,name,true,cut) { c => writeFrontier(c); cut("replacement-written"); c.force(true); cut("replacement-forced") }
      dir.rename(leaf(pending),leaf(name)); cut("renamed"); sync(dir); cut("committed")
    }
  }

  /** At most one bounded prefix check; no progress is committed by this helper. */
  def recoverPrefix[A](start: A, end: Long)(position: A => (Long,Long))(next: A => A): A = {
    var result = start; var frames = 0
    val (_,bytes) = position(start)
    while (position(result)._1 < end && frames < CheckFrames && (frames == 0 || position(result)._2-bytes < CheckBytes)) {
      result = next(result); frames += 1
    }
    result
  }

  /** `lockKey` is the stat of the pin the held lock's channel was opened on, captured before that pin was closed. */
  final class Owned private[PostgresTransferBlockDirectory] (base: Path, anchor: Dir, uid: Long, physical: Physical, lock: FileChannel,
    lockKey: PosixIdentity, val frozen: Frozen, kinds: Vector[Kind], terminalOnly: Boolean) extends Directory {
    private val snapshot = ExportWitness.Source(frozen).snapshot
    private var closed = false
    private var failed = false
    var terminalCut: String => Unit = _ => ()
    private val files: Storage = new Storage(base,uid,new Scope { def apply[A](work: Dir => A): A = work(anchor) },() => state.identity,"blocks",() => (),this)
    private def exists(name: String): Boolean = files.exists(name)
    private def opened[A](name: String, flags: OpenOption*)(use: FileChannel => A): A = files.checkedFile(name,flags*)(use)
    private def create(name: String)(use: FileChannel => Unit): Unit = Using.resource(anchor.createFile(name,PosixCreated.ReadWrite).channel())(use)
    /** The base's complete inventory, bounded: more than `4*kinds.size+5` entries, or a name that does not decode, is a
      * layout refusal. */
    private def names(): Set[String] = {
      val items = try anchor.entries(4*kinds.size+5) catch { case _: PosixListOverflow => throw TransferFailure(Refusal.SourceLayout) }
      items.toSet
    }
    /** The current base and the currently named lock (checked by stat, never opened) are the ones this handle holds. */
    private def active(): Unit = {
      check(!closed && !failed && baseIdentity(base,uid) == physical,Refusal.SourceLayout)
      check(files.existsAs(LockFile,lockKey),Refusal.SourceLayout)
    }
    private def stateBytes(held: State): Array[Byte] = write(MaxState) { out =>
      text(out,Tag); digest(out,snapshot); out.writeBoolean(held.published); out.writeBoolean(held.terminal); uuid(out,held.pending)
      out.writeInt(kinds.size)
      kinds.foreach { k =>
        val s = held.spans(k)
        out.writeInt(k.id); kindState(out,s.recorded); kindState(out,s.compared); out.writeLong(s.matched); tail(out,s.fields); tail(out,s.pages)
      }
      uuid(out,held.identity)
      out.writeBoolean(held.order.nonEmpty); held.order.foreach { (dev,ino) => out.writeLong(dev); out.writeLong(ino) }
      held.ranges.foreach(_.write(out))
    }
    private def stateContent(file: FileChannel,offset: Long): (Array[Byte],Digest) = {
      val size = file.size()-offset
      check(size >= DigestBytes && size - DigestBytes <= MaxState,Refusal.JournalDivergence)
      val data = get(file,offset,(size-DigestBytes).toInt,MaxState)
      val seal = sha(data)
      check(seal == Digest(get(file,offset+size-DigestBytes,DigestBytes,DigestBytes).toVector),Refusal.JournalDivergence)
      (data,seal)
    }
    private def stateRead(): (State,Digest) = opened(StateFile,Read) { file =>
      check(file.size() >= DigestBytes,Refusal.SourceLayout)
      val (data,seal) = stateContent(file,DigestBytes)
      val (binding,out) = parse(data) { in =>
        check(text(in) == Tag,Refusal.SourceLayout)
        val id = digest(in)
        val complete = in.readBoolean(); val terminal = in.readBoolean(); val nonce = uuid(in)
        // Decode the stored registration, not the new caller's. A valid stale witness must
        // be distinguishable from journal damage even if it registered different kinds.
        val count = in.readInt(); check(count > 0 && count <= Kind.values.length,Refusal.JournalDivergence)
        var previousId = Int.MinValue
        val spans = Vector.fill(count) {
          val storedId = in.readInt(); check(storedId > previousId,Refusal.JournalDivergence); previousId = storedId
          val k = Kind.values.find(_.id == storedId).getOrElse(throw TransferFailure(Refusal.JournalDivergence))
          val got = Span(kindState(in),kindState(in),in.readLong(),tail(in),tail(in))
          check(got.matched >= 0,Refusal.JournalDivergence)
          k -> got
        }.toMap
        val identity = uuid(in)
        val order = Option.when(in.readBoolean())(in.readLong() -> in.readLong())
        val ranges = Option.when(in.available() != 0)(PostgresTransferOrderDirectory.readRanges(in,spans.keySet))
        id -> State(spans,complete,terminal,nonce,identity,order,ranges)
      }
      check(binding == snapshot,Refusal.SourceChanged)
      check(java.util.Arrays.equals(get(file,0,DigestBytes,DigestBytes),stamp(out.identity,"blocks",StateFile)),Refusal.JournalDivergence)
      check(out.spans.keySet == kinds.toSet,Refusal.JournalDivergence)
      out.spans.foreach { (k,s) =>
        Seq(s.recorded,s.compared).foreach {
          case Coverage.After(c) => c.check(k,snapshot)
          case _ => ()
        }
        check(s.matched <= out.ranges.filter(_.recording(k)).fold(s.fields.count)(_.fields(k)) && (s.pages.count == 0) == (s.recorded == Coverage.Start) && (!out.published || complete(k,s,out.ranges)),Refusal.JournalDivergence)
      }
      (out,seal)
    }
    private var created: Option[Digest] = None
    private def initial(): (State,Digest) = {
      // Before the first valid coverage stamp there is no ownership witness for this base.
      files.removeEmptyAfter(StateFile) { check(names() == Set(LockFile,StateFile),Refusal.SourceLayout) }
      if (exists(StateFile)) stateRead()
      else {
        check(names() == Set(LockFile),Refusal.SourceLayout)
        val got = fresh(kinds)
        val bytes = stateBytes(got); val seal = sha(bytes)
        create(StateFile) { c => put(c,0,stamp(got.identity,"blocks",StateFile)); writeState(c,bytes,seal,force=true) }
        sync(anchor)
        created = Some(seal)
        (got,seal)
      }
    }
    private def writeState(c: FileChannel,bytes: Array[Byte],seal: Digest,force: Boolean): Unit = {
      put(c,DigestBytes,bytes); terminalCut("coverage-data"); put(c,DigestBytes+bytes.length.toLong,seal.bytes.toArray); terminalCut("coverage-seal"); if(force) c.force(true)
    }
    // A terminal-only handle never creates coverage: an empty leftover is removed, then the directory is refused once
    // and found clean by the next replay.
    private val boot = if (terminalOnly) {
      files.removeEmptyAfter(StateFile) { check(names() == Set(LockFile,StateFile),Refusal.SourceLayout) }
      check(exists(StateFile),Refusal.SourceLayout)
      stateRead()
    } else initial()
    private var state = boot._1
    private var committed = boot._2
    private def checkCoverage(): Unit = {
      check(exists(StateFile),Refusal.NotReady)
      opened(StateFile,Read) { c =>
        check(stateContent(c,DigestBytes)._2 == committed &&
          java.util.Arrays.equals(get(c,0,DigestBytes,DigestBytes),stamp(state.identity,"blocks",StateFile)),Refusal.JournalDivergence)
      }
    }
    private def pendingStamp: String = pendingName(state.pending)
    private def checkPending(): Unit = if (exists(pendingStamp) && !files.removeEmpty(pendingStamp)) files.openStamped(pendingStamp,StateFile,Read)(_ => ())
    private def tidyPending(): Unit = if (exists(pendingStamp)) files.removeIfPresent(pendingStamp,StateFile)
    private def commit(next: State)(payload: => Unit): Unit = {
      try {
        checkCoverage()
        val data = stateBytes(next); val seal = sha(data)
        files.replaceObserved(StateFile,pendingStamp,terminalCut)(payload)(c => writeState(c,data,seal,force=next.ranges.isEmpty))
        state = next; committed = seal
      } catch { case NonFatal(e) => failed = true; throw e }
    }
    private def change(spans: Map[Kind,Span], published: Boolean, terminal: Boolean): State =
      state.copy(spans=spans,published=published,terminal=terminal,pending=UUID.randomUUID())
    private def complete(k: Kind,s: Span,root: Option[RangeRoot]): Boolean = {
      val rec = root.exists(_.recorded(k)); val cmp = root.exists(_.compared(k))
      (rec || s.recorded == Coverage.End) && (cmp || s.compared == Coverage.End) &&
        (cmp || s.matched == (if (rec) root.get.fields(k) else s.fields.count))
    }
    @volatile private var nativeOwner: Thread = null
    private def guardRanges(): Unit = check(state.ranges.isEmpty || nativeOwner == Thread.currentThread(),Refusal.NotReady)
    def checkedRanges[A](use: => A): A = {
      synchronized { check(nativeOwner == null,Refusal.SourceBusy); nativeOwner=Thread.currentThread() }
      try { authenticateRanges(); use } finally synchronized { nativeOwner=null }
    }
    private def writable(): Unit = { needReady(); check(!state.published,Refusal.JournalGap) }
    def authenticateRanges(): Unit = { active(); guardRanges(); checkCoverage() }
    def rangeRoot: Option[RangeRoot] = { guardRanges(); state.ranges }
    def identityOf(k: Kind): UUID = { needReady(); span(k); state.identity }
    def registered: Vector[Kind] = kinds
    def recordedDense(k: Kind): Coverage = { needReady(); check(!state.ranges.exists(_.recording(k)),Refusal.JournalGap); span(k).recorded }
    def comparedDense(k: Kind): Coverage = { needReady(); check(!state.ranges.exists(_.comparing(k)),Refusal.JournalGap); span(k).compared }
    def recordedCount(k: Kind): Long = span(k).fields.count
    def requireDenseReference(k: Kind,r: Batch.Reference): Unit = {
      val t=span(k).fields
      val i=firstAt(t.count) { i => val f=loadField(k,t,i).entry; val c=keyOrder.compare(f.parent,r.parent)
        c<0 || (c==0 && f.field.ordinal<r.field.ordinal) }
      check(i<t.count && refOf(loadField(k,t,i).entry)==((r.parent,r.field,r.form,r.ref)),Refusal.ManifestMismatch)
    }
    /** Losing the backend after validation can leave the forced replacement durably renamed without acknowledgement.
      * No such prefix is served until a fresh checked transaction authenticates its frozen binding and dependencies.
      * A new pending file starts with one 32-byte stamp write (looped only for short FileChannel writes).
      * A nonempty leaf without the complete expected stamp refuses SourceLayout: remove it by hand or discard
      * and prepare the directory again. Recovery cannot distinguish a torn ownership stamp from foreign bytes. */
    def replaceRange(next: RangeRoot)(data: => Unit): Unit = {
      writable(); commit(change(state.spans,false,false).copy(ranges=Some(next)))(data)
    }
    lazy val ranges = new RangeArena(this,files,()=>terminalCut)
    def checkedField(f: PreparedField): Array[Byte] = { validateGrid(f); write(MaxFrame)(fieldBody(f,_)) }
    // No UTF-8 or canonical-key copies before the existing size checks. Every valid v1 parent
    // must fit in a production page; the field-body limit likewise already bounds each locator.
    def fingerprintKey(k: Key,out: DataOutputStream): Unit = {
      var remaining=MaxFrame
      k.parts.foreach {
        case Part.Text(t)=>remaining-=utf8Length(t,remaining)
        case _: Part.Parent=>throw TransferFailure(Refusal.InvalidRecord)
        case _=>()
      }
      // chargedRuns admitted the canonical encoder's scratch. Don't materialize another full key copy.
      val key=encodeKey(k); out.writeInt(key.size)
      val bytes=key.iterator; val chunk=new Array[Byte](math.min(key.size,TextChunk))
      while(bytes.hasNext) { val n=bytes.copyToArray(chunk); out.write(chunk,0,n) }
    }
    def fingerprintField(f: PreparedField,out: DataOutputStream): Unit = {
      fingerprintKey(f.entry.parent,out); fieldBody(f,out,(o,s)=>writeUtf8(o,s,MaxFrame))
    }
    def decodeField(parent: Key, b: Array[Byte]): PreparedField = parse(b)(readField(parent,_))

    private final class Log(k: Kind, label: String) {
      val data = s"${k.id}-$label"
      val slots = s"$data-index"
      def names: Set[String] = Set(data,slots)
      private def openedLog[A](name: String,flags: OpenOption*)(use: FileChannel => A): A = files.openStamped(name,name,flags*)(use)
      private def logicalSize(file: FileChannel): Long = file.size()-files.headerBytes
      private def checkFiles(t: Tail, published: Boolean, terminal: Boolean): Unit = {
        def size(name: String,expected: Long): Unit = if (exists(name)) openedLog(name,Read) { file =>
          check(!published || t.count != 0,Refusal.SourceLayout)
          check(logicalSize(file) >= expected,Refusal.JournalGap)
          if (published) check(logicalSize(file) == expected,Refusal.JournalDivergence)
        } else check(terminal || expected == 0,Refusal.JournalGap)
        size(data,t.size); size(slots,t.count*SlotBytes)
      }
      def verifySize(t: Tail): Unit = {
        names.foreach(files.removeEmpty)
        checkFiles(t,state.published,state.terminal)
      }
      def removeFiles(t: Tail): Unit = names.foreach { name =>
        if (exists(name)) {
          check(!state.published || t.count != 0,Refusal.SourceLayout)
          files.removeIfPresent(name,name)
        }
      }
      def tidy(t: Tail): Unit = {
        if (t.count == 0) removeFiles(t)
        else if (!state.published) {
          def cut(name: String, size: Long): Unit = openedLog(name,Write,Read) { file =>
            if (logicalSize(file) != size) { file.truncate(size+files.headerBytes); file.force(true) }
          }
          cut(data,t.size); cut(slots,t.count*SlotBytes)
        }
      }
      private def withAppend[A](name: String)(use: FileChannel => A): A =
        if (exists(name)) openedLog(name,Read,Write)(use) else files.createObserved(name,terminalCut)(use)
      def read(t: Tail, index: Long): (Long,Array[Byte],Digest) = {
        check(index >= 0 && index < t.count,Refusal.JournalGap)
        val slot = openedLog(slots,Read)(c => ByteBuffer.wrap(get(c,Math.addExact(files.headerBytes.toLong,index*SlotBytes),SlotBytes,SlotBytes)))
        val at = slot.getLong(); val length = slot.getInt(); val hash = new Array[Byte](DigestBytes); slot.get(hash)
        check(at >= 0 && length > 0 && length <= t.size-at,Refusal.JournalGap)
        val bytes = openedLog(data,Read)(c => get(c,Math.addExact(files.headerBytes.toLong,at),length,MaxFrame))
        val held = Digest(hash.toVector)
        check(sha(bytes) == held,Refusal.JournalDivergence)
        (at,bytes,held)
      }
      def next(t: Tail, frames: Vector[Array[Byte]]): Tail = frames.foldLeft(t) { (head,b) =>
        val count = Math.addExact(head.count,1L)
        check(count <= Long.MaxValue / SlotBytes,Refusal.Limit)
        Tail(count,Math.addExact(head.size,b.length.toLong),chain(head.root,sha(b)))
      }
      def append(t: Tail, frames: Vector[Array[Byte]]): Unit = if (frames.nonEmpty) withAppend(data) { values =>
        withAppend(slots) { index =>
          check(logicalSize(values) == t.size && logicalSize(index) == t.count*SlotBytes,Refusal.JournalGap)
          var at = t.size; var row = t.count
          frames.foreach { b =>
            val slot = ByteBuffer.allocate(SlotBytes).putLong(at).putInt(b.length).put(sha(b).bytes.toArray)
            put(values,Math.addExact(files.headerBytes.toLong,at),b); put(index,Math.addExact(files.headerBytes.toLong,row*SlotBytes),slot.array()); at += b.length; row += 1
          }
          values.force(true); index.force(true); sync(anchor)
        }
      }
    }
    private def fields(k: Kind): Log = new Log(k,"fields")
    private def pages(k: Kind): Log = new Log(k,"pages")
    private val logs = kinds.flatMap(k => Vector(fields(k) -> state.spans(k).fields,pages(k) -> state.spans(k).pages))
    private val dataNames = logs.iterator.flatMap(_._1.names).toSet
    private val orderPath = base.resolve(OrderSpace)
    /** The held order directory `dir` is the private `prepared-order` its name shows now, and the one the coverage
      * recorded (before the first commit of its identity: only an empty one). Returns its physical pair. */
    private def orderAccepted(dir: Dir): Physical = {
      val a = dir.stat()
      val identity = baseIdentity(orderPath,uid)
      check(a.isDirectory && a.permissions == DirMode && a.identity == asIdentity(identity),Refusal.SourceLayout)
      // A crash before committing the new identity can leave only an empty private directory.
      val accepted = state.order.fold(dir.listing(0) == PosixListing.Complete(Vector.empty))(_ == identity)
      check(accepted,Refusal.SourceLayout)
      identity
    }
    private def orderDirectory(): (Dir,Physical) = {
      val dir = anchor.child(OrderSpace)
      try (dir,orderAccepted(dir)) catch { case e: Throwable => closeAfter(dir,e); throw e }
    }
    private def orderDir(): Dir = orderDirectory()._1
    private def orderFiles(guard: () => Unit): Storage =
      new Storage(orderPath,uid,new Scope { def apply[A](work: Dir => A): A = Using.resource(orderDir())(work) },() => state.identity,OrderSpace,guard,this)
    def orderStorage(): Storage = synchronized { disk {
      needReady()
      if (state.order.isEmpty) {
        try anchor.mkdir(OrderSpace) catch { case _: PosixExists => () }
        val (dir,identity) = orderDirectory()
        Using.resource(dir)(_ => sync(anchor))
        commit(change(state.spans,state.published,false).copy(order=Some(identity)))(())
      }
      orderFiles(() => { active(); guardRanges(); check(!state.terminal,Refusal.NotReady); if(nativeOwner==null) checkCoverage() })
    }}
    private def validateNames(): Set[String] = {
      val found = names()
      val allowed = dataNames ++ Set(StateFile,LockFile,pendingStamp,OrderSpace,RangeFile)
      check(found.subsetOf(allowed),Refusal.SourceLayout)
      found.filterNot(_ == OrderSpace).foreach(exists)
      if (found(OrderSpace)) Using.resource(orderDir())(_ => ())
      else check(state.order.isEmpty || state.terminal,Refusal.JournalGap)
      checkPending()
      found
    }
    private val heldNames = validateNames().filterNot(n => dataNames(n) && files.removeEmpty(n))
    private var todo = 0
    private var validated = EmptyTail
    private var ready = logs.forall(_._2.count == 0) && !heldNames(pendingStamp) && heldNames.intersect(dataNames).isEmpty && !heldNames(RangeFile) && state.ranges.isEmpty
    def prepareStep(): DirectoryState = synchronized { disk {
      active(); guardRanges(); check(!state.terminal,Refusal.NotReady); checkCoverage()
      if (!ready && todo < logs.size) {
        val (log,t) = logs(todo)
        log.verifySize(t)
        validated = recoverPrefix(validated,t.count)(x => (x.count,x.size)) { at =>
          val (offset,b,h) = log.read(t,at.count)
          check(offset == at.size,Refusal.JournalGap)
          Tail(at.count+1,at.size+b.length,chain(at.root,h))
        }
        if (validated.count == t.count) {
          check(validated == t,Refusal.JournalDivergence)
          log.tidy(t)
          todo += 1; validated = EmptyTail
        }
      }
      if (!ready && todo == logs.size && ranges.recover(state.ranges)) { tidyPending(); ready = true }
      if (!ready) DirectoryState.Checking else if (state.published) DirectoryState.Published else DirectoryState.Building
    }}
    private def needReady(): Unit = {
      if(nativeOwner!=Thread.currentThread()) active() else check(!closed && !failed,Refusal.SourceLayout)
      guardRanges(); check(ready && !state.terminal,Refusal.NotReady); if(nativeOwner!=Thread.currentThread()) checkCoverage()
    }
    private def span(k: Kind): Span = state.spans.getOrElse(k,throw TransferFailure(Refusal.InvalidRecord,Some(k)))
    def recorded(k: Kind): Coverage = synchronized { disk { needReady(); check(!state.ranges.exists(_.recording(k)),Refusal.JournalGap); span(k).recorded } }
    def compared(k: Kind): Coverage = synchronized { disk { needReady(); check(!state.ranges.exists(_.comparing(k)),Refusal.JournalGap); span(k).compared } }

    private def saveField(f: PreparedField): Array[Byte] = write(MaxFrame)(writeField(f,_))
    private def writeField(f: PreparedField,out: DataOutputStream): Unit = {
      val e = f.entry
      text(out,encodeCursor(Cursor(e.parent.kind,snapshot,CursorPosition.Keyset(e.parent))))
      fieldBody(f,out)
    }
    private def fieldBody(f: PreparedField,out: DataOutputStream,writeText: (DataOutputStream,String)=>Unit = text): Unit = {
      val e=f.entry
      out.writeInt(e.field.ordinal); out.writeInt(e.form.ordinal); out.writeLong(e.ref.length); digest(out,e.ref.sha256)
      out.writeInt(e.locator.parts.size)
      e.locator.parts.foreach {
        case Coordinate.Id(v) => out.writeByte(0); uuid(out,v)
        case Coordinate.Number(v) => out.writeByte(1); out.writeLong(v)
        case Coordinate.Text(v) => out.writeByte(2); writeText(out,v)
        case Coordinate.Hash(v) => out.writeByte(3); digest(out,v)
      }
      f.grid match {
        case Grid.Datum => out.writeByte(0)
        case Grid.Raw => out.writeByte(1)
        case Grid.Elements(positions) =>
          out.writeByte(2); out.writeInt(positions.size); positions.foreach { p => out.writeLong(p.ordinal); out.writeLong(p.intraElement) }
      }
    }
    private def loadField(k: Kind, t: Tail, n: Long): PreparedField = fieldBytes(k,fields(k).read(t,n)._2)
    private def fieldBytes(k: Kind, b: Array[Byte]): PreparedField = parse(b) { in =>
      val parent = decodeCursor(text(in)); parent.check(k,snapshot); readField(keyAt(parent),in)
    }
    private def readField(parent: Key,in: DataInputStream): PreparedField = {
      val field = ValueField.fromOrdinal(in.readInt()); val form = ValueForm.fromOrdinal(in.readInt())
      val ref = ValueRef(in.readLong(),digest(in))
      val count = in.readInt()
      check(count >= 0 && count <= in.available(),Refusal.JournalDivergence)
      val loc = Vector.fill(count) { in.readByte() match {
        case 0 => Coordinate.Id(uuid(in))
        case 1 => Coordinate.Number(in.readLong())
        case 2 => Coordinate.Text(text(in))
        case 3 => Coordinate.Hash(digest(in))
        case _ => throw TransferFailure(Refusal.JournalDivergence)
      }}
      val grid = in.readByte() match {
        case 0 => Grid.Datum
        case 1 => Grid.Raw
        case 2 =>
          val positions = in.readInt()
          check(positions >= 0 && positions <= in.available()/(2*java.lang.Long.BYTES),Refusal.JournalDivergence)
          Grid.Elements(Vector.fill(positions)(ElementPosition(in.readLong(),in.readLong())))
        case _ => throw TransferFailure(Refusal.JournalDivergence)
      }
      PreparedField(Entry(parent,field,form,ref,Locator(loc)),grid)
    }
    private def refOf(e: Entry): (Key,ValueField,ValueForm,ValueRef) = (e.parent,e.field,e.form,e.ref)
    private def references(p: Page): Vector[(Key,ValueField,ValueForm,ValueRef)] = p.records.flatMap { r =>
      values(r).collect { case (f,Value.Blocked(form,ref)) => (key(r),f,form,ref) }.sortBy(_._2.ordinal)
    }
    private def validateGrid(f: PreparedField): Unit = {
      val e = f.entry
      check(e.ref.length > BlockBytes && valueForm(e.parent.kind,e.field) == e.form,Refusal.InvalidRecord)
      f.grid match {
        case Grid.Datum => check(e.form == ValueForm.SemanticJson,Refusal.InvalidRecord)
        case Grid.Raw => check(e.form == ValueForm.Opaque,Refusal.InvalidRecord)
        case Grid.Elements(pos) =>
          check(e.form == ValueForm.SemanticJson && pos.size.toLong == 1+(e.ref.length-1)/BlockBytes &&
            pos.forall(p => p.ordinal >= 0 && p.intraElement >= 0) && pos.iterator.sliding(2).withPartial(false).forall { pair =>
              val a = pair(0); val b = pair(1)
              a.ordinal < b.ordinal || (a.ordinal == b.ordinal && a.intraElement < b.intraElement)
            },Refusal.InvalidRecord)
      }
    }
    private def storedPage(t: Tail,k: Kind,index: Long): (Option[Cursor],Digest) = parse(pages(k).read(t,index)._2)(i => cursor(i) -> digest(i))
    private def firstAt(count: Long)(less: Long => Boolean): Long = {
      var l = 0L; var h = count
      while (l < h) { val m = l+(h-l)/2; if (less(m)) l = m+1 else h = m }
      l
    }
    def record(k: Kind, after: Option[Cursor], bounds: Bounds, page: ParentPage): Unit = synchronized { disk {
      needReady()
      check(!state.ranges.exists(_.recording(k)),Refusal.JournalGap)
      val s = span(k); val p = page.read.page
      p.check(k,after,snapshot,bounds)
      check(references(p) == page.fields.map(f => refOf(f.entry)),Refusal.ManifestMismatch)
      var charge = 0L
      val all = page.fields.map { f =>
        validateGrid(f); val bytes = saveField(f)
        charge += bytes.length; check(charge <= MaxFrame,Refusal.Limit); bytes
      }
      val proof = write(MaxFrame) { out =>
        cursor(out,p.next); out.writeInt(p.records.size); p.records.foreach { r =>
          val b = encodeKey(key(r)); out.writeInt(b.size); out.write(b.toArray)
        }
        out.writeInt(all.size); all.foreach(b => digest(out,sha(b)))
      }
      val mark = sha(proof)
      val advancing = !state.published && s.recorded != Coverage.End && expected(s.recorded) == after
      val old = if (advancing) None else {
        val n = firstAt(s.pages.count)(i => before(storedPage(s.pages,k,i)._1,after) < 0)
        Option.when(n < s.pages.count)(storedPage(s.pages,k,n))
      }
      old match {
        case Some((at,d)) if at == after => check(mark == d,Refusal.JournalDivergence)
        case _ =>
          check(advancing,Refusal.JournalGap)
          val pageLog = pages(k); val fieldLog = fields(k)
          val journal = Vector(write(MaxFrame) { out => cursor(out,after); digest(out,mark) })
          val updated = s.copy(recorded=frontier(p.next),fields=fieldLog.next(s.fields,all),pages=pageLog.next(s.pages,journal))
          commit(change(state.spans.updated(k,updated),false,false)) {
            fieldLog.append(s.fields,all); pageLog.append(s.pages,journal)
          }
      }
    }}
    def compare(k: Kind, after: Option[Cursor], bounds: Bounds, p: Page): Unit = synchronized { disk {
      needReady(); val s = span(k)
      check(!state.ranges.exists(_.comparing(k)),Refusal.JournalGap)
      val native=state.ranges.filter(_.recording(k)); val total=native.fold(s.fields.count)(_.fields(k))
      check(!state.published && (native.exists(_.recorded(k)) || s.recorded == Coverage.End) && expected(s.compared) == after,Refusal.JournalGap)
      p.check(k,after,snapshot,bounds)
      val refs=references(p); val n=Math.addExact(s.matched,refs.size.toLong)
      native match {
        case Some(root) => ranges.compareInterval(root,k,after.map(keyAt),p.next.map(keyAt),refs)
        case None =>
          var at=s.matched
          refs.foreach { ref=>check(at<total && refOf(loadField(k,s.fields,at).entry)==ref,Refusal.ManifestMismatch); at+=1 }
          if(p.next.nonEmpty && n<total) check(keyOrder.gt(loadField(k,s.fields,n).entry.parent,key(p.records.last)),Refusal.ManifestMismatch)
      }
      if(p.next.isEmpty) check(n==total,Refusal.ManifestMismatch)
      val updated = s.copy(compared=frontier(p.next),matched=n)
      commit(change(state.spans.updated(k,updated),false,false))(())
    }}
    def publish(): Unit = synchronized { disk {
      needReady()
      check(state.spans.forall((k,s)=>complete(k,s,state.ranges)),Refusal.NotReady)
      if (!state.published) commit(change(state.spans,true,false))(())
    }}
    def seek(after: Option[Cursor]): Option[Selection] = synchronized { disk {
      needReady(); check(state.published,Refusal.NotReady)
      val root=state.ranges
      def count(k: Kind) = root.filter(_.recording(k)).fold(span(k).fields.count)(_.fields(k))
      val cut=after.map { c =>
        try c.check(Kind.ValueBlock,snapshot) catch { case _: TransferFailure => throw TransferFailure(Refusal.InvalidCursor,Some(Kind.ValueBlock)) }
        keyAt(c).parts match {
          case Vector(Part.Parent(parent),Part.Num(field),Part.Num(offset)) =>
            check(kinds.contains(parent.kind) && offset >= 0 && offset % BlockBytes == 0,Refusal.InvalidCursor)
            (parent,field,offset)
          case _ => throw TransferFailure(Refusal.InvalidCursor)
        }
      }
      def inKind(k: Kind): Option[(Kind,Boolean,Long,PreparedField)] = root.filter(_.recording(k)) match {
        case Some(r) => ranges.select(r,k,cut.filter(_._1.kind==k)).map((f,offset,more)=>(k,more,offset,f))
        case None =>
          val t=span(k).fields
          def at(i: Long) = Option.when(i < t.count)((k,i+1<t.count,0L,loadField(k,t,i)))
          cut.filter(_._1.kind==k).fold(at(0)) { (parent,field,offset) =>
            def order(p: PreparedField): Int = { val cmp=keyOrder.compare(p.entry.parent,parent)
              if(cmp!=0) cmp else java.lang.Long.compare(p.entry.field.ordinal.toLong,field) }
            val i=firstAt(t.count)(n=>order(loadField(k,t,n))<0); check(i<t.count,Refusal.InvalidCursor)
            val f=loadField(k,t,i); check(order(f)==0 && offset<f.entry.ref.length,Refusal.InvalidCursor)
            if(f.entry.ref.length-offset>BlockBytes) Some((k,i+1<t.count,offset+BlockBytes,f)) else at(i+1)
          }
      }
      val selected=kinds.iterator.filter(k=>cut.forall(_._1.kind.id<=k.id)).flatMap(inKind).nextOption()
      if (selected.isEmpty) kinds.foreach { k => fields(k).verifySize(span(k).fields); pages(k).verifySize(span(k).pages) }
      selected.map { (k,moreInKind,offset,f) =>
        val window = f.grid match {
          case Grid.Datum => Window.Datum(offset)
          case Grid.Raw => Window.Raw(offset)
          case Grid.Elements(positions) => Window.Element(offset,positions((offset/BlockBytes).toInt))
        }
        val more = f.entry.ref.length-offset > BlockBytes || moreInKind || kinds.exists(q => q.id > k.id && count(q) > 0)
        Selection(f.entry,window,more)
      }
    }}
    def cleanup(source: SourceStanding, target: TargetStanding): Unit = synchronized { disk {
      active()
      val terminal = (source,target) match {
        case (SourceStanding.Active(archive),TargetStanding.Disabled(d)) =>
          archive == frozen.header.archive && d.id == frozen.request.id && d.target == frozen.request.successor
        case (SourceStanding.Retired(r),TargetStanding.Complete(c)) =>
          val v = r.verified
          val target = r.reservation.target
          val root = frozen.header.placement match {
            case Placement.Store => c.handoff.isEmpty
            case Placement.Files(binding) => c.handoff.exists(h => h.root == binding && h.retirement == r)
          }
          r.reservation.frozen == frozen && r.reservation == v.reservation && c.retirement == r && c.verified == v && root &&
            v.readHead.target == target && v.verifiedHead.target == target && c.head.target == target &&
            v.readHead != v.verifiedHead && c.head != v.readHead && c.head != v.verifiedHead
        case _ => false
      }
      check(terminal,Refusal.WrongRetirement)
      clean()
    }}
    /** The declared-lost arm: the source is Active again and nothing of a target is consulted. */
    def cleanupLost(source: SourceStanding): Unit = synchronized { disk {
      active()
      check(source == SourceStanding.Active(frozen.header.archive),Refusal.WrongRetirement)
      clean()
    }}
    private def clean(): Unit = {
      if (!state.terminal) {
        // Terminal authority permits authentication and deletion, not serving or dereferencing a heap.
        if (!ready && (terminalOnly || state.ranges.nonEmpty || exists(RangeFile))) checkedRanges { while(prepareStep()==DirectoryState.Checking) () }
        active(); check(ready,Refusal.NotReady); checkCoverage()
        commit(change(state.spans,state.published,true))(())
      }
      if (exists(StateFile)) {
        checkCoverage()
        val outstanding = validateNames()
        kinds.foreach { k => fields(k).verifySize(span(k).fields); pages(k).verifySize(span(k).pages) }
        if (outstanding(RangeFile)) ranges.remove(state.ranges)
        if (outstanding(OrderSpace)) {
          val fs = orderFiles(() => ())
          // A fresh open owns the continuing scan; a name that does not decode abandons it before any lookup.
          Using.resource(anchor.scan(OrderSpace,ScanBudget)) { scan =>
            orderAccepted(scan.directory)
            scan.foreach(fs.removeOrderArtifact)
          }
          anchor.unlinkDirectory(OrderSpace); terminalCut("order-unlinked"); sync(anchor); terminalCut("order-unlink-synced")
        }
        kinds.foreach { k => fields(k).removeFiles(span(k).fields); pages(k).removeFiles(span(k).pages) }
        tidyPending()
        files.removeIfPresent(StateFile,StateFile)
      }
      check(names() == Set(LockFile),Refusal.SourceLayout)
    }
    def abandonCreated(): Unit = synchronized { disk {
      // Only the coverage this handle wrote and nothing since: still its first seal, no log, range or order artifact.
      if (created.contains(committed) && !closed && !failed) {
        active(); checkCoverage()
        check(names() == Set(LockFile,StateFile),Refusal.SourceLayout)
        files.removeIfPresent(StateFile,StateFile)
        check(names() == Set(LockFile),Refusal.SourceLayout)
        created = None
      }
    }}
    def close(): Unit = synchronized {
      if (!closed) {
        closed = true
        disk { release(null)(() => lock.close(),() => anchor.close(),() => claimed.synchronized { claimed.remove(physical); () }) }
      }
    }
  }
}

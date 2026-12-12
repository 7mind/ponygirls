package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresTransferBlockSeam.*
import java.io.{ByteArrayInputStream, ByteArrayOutputStream, DataInputStream, DataOutputStream, IOException}
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, OverlappingFileLockException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{FileAlreadyExistsException, Files, LinkOption, NoSuchFileException, OpenOption, Path, SecureDirectoryStream, StandardOpenOption}
import java.nio.file.attribute.{PosixFileAttributeView, PosixFilePermissions}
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
  private val DigestBytes = 32
  private val SlotBytes = java.lang.Long.BYTES + java.lang.Integer.BYTES + DigestBytes
  private val MaxFrame = Bounds.Production.bytes.toInt
  private val MaxState = 8 * MaxFrame
  private val CheckBytes = MaxFrame.toLong
  private val CheckFrames = Bounds.Production.records
  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private val Read = StandardOpenOption.READ
  private val Write = StandardOpenOption.WRITE
  private val New = StandardOpenOption.CREATE_NEW
  private val FilePermissions = PosixFilePermissions.fromString("rw-------")
  private val DirPermissions = PosixFilePermissions.fromString("rwx------")
  private val PrivateFile = PosixFilePermissions.asFileAttribute(FilePermissions)
  private val Self = Path.of(".")
  private type Dir = SecureDirectoryStream[Path]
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
  private def regular(path: Path, uid: Long): Unit = {
    val a = attrs(path)
    check(a.get("isRegularFile") == java.lang.Boolean.TRUE && number(a,"nlink") == 1 &&
      number(a,"uid") == uid && (number(a,"mode") & ModeBits) == FileMode,Refusal.SourceLayout)
  }
  private def secure(base: Path): Dir = {
    var dir = Files.newDirectoryStream(base.getRoot) match {
      case s: SecureDirectoryStream[Path] => s
      case other => other.close(); throw TransferFailure(Refusal.SourceLayout)
    }
    try {
      base.iterator().asScala.foreach { segment =>
        val next = dir.newDirectoryStream(segment,NoFollow)
        val prior = dir; dir = next; prior.close()
      }
      dir
    } catch { case e: Throwable => dir.close(); throw e }
  }
  private def channel(dir: Dir, leaf: Path, flags: OpenOption*): FileChannel =
    dir.newByteChannel(leaf,(flags.toSet + NoFollow).asJava,PrivateFile) match {
      case c: FileChannel => c
      case other => other.close(); throw TransferFailure(Refusal.SourceLayout)
    }
  private def sync(dir: Dir): Unit = Using.resource(channel(dir,Self,Read))(_.force(true))
  private def fileKey(base: Path): AnyRef = Files.readAttributes(base,classOf[java.nio.file.attribute.BasicFileAttributes],NoFollow).fileKey()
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
  private case class State(spans: Map[Kind,Span], published: Boolean, terminal: Boolean, pending: UUID)
  private def fresh(kinds: Vector[Kind]): State = State(kinds.map(_ -> Start).toMap,false,false,UUID.randomUUID())
  private def tail(out: DataOutputStream,t: Tail): Unit = { out.writeLong(t.count); out.writeLong(t.size); digest(out,t.root) }
  private def tail(in: DataInputStream): Tail = {
    val got = Tail(in.readLong(),in.readLong(),digest(in))
    check(got.count >= 0 && got.size >= got.count && got.count <= Long.MaxValue / SlotBytes &&
      (got.count > 0 || got == EmptyTail),Refusal.JournalDivergence)
    got
  }
  private def pendingName(nonce: UUID): String = "pending-" + nonce.toString

  def open(base: Path, frozen: Frozen, kinds: Set[Kind]): Directory = disk {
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
    try {
      anchor = secure(at)
      val stamped = anchor.getFileAttributeView(classOf[PosixFileAttributeView]).readAttributes()
      check(stamped.permissions() == DirPermissions && stamped.fileKey() == fileKey(at) && baseIdentity(at,uid) == identity,Refusal.SourceLayout)
      val leaf = Path.of(LockFile)
      def existing(): FileChannel = {
        regular(at.resolve(LockFile),uid)
        val a = anchor.getFileAttributeView(leaf,classOf[PosixFileAttributeView],NoFollow).readAttributes()
        check(a.isRegularFile && a.permissions() == FilePermissions && a.owner() == stamped.owner() && a.fileKey() == fileKey(at.resolve(LockFile)),Refusal.SourceLayout)
        channel(anchor,leaf,Read,Write)
      }
      file = try existing() catch { case _: NoSuchFileException =>
        val empty = Using.resource(anchor.newDirectoryStream(Self,NoFollow))(d => !d.iterator().hasNext)
        if (!empty) existing()
        else try channel(anchor,leaf,New,Read,Write) catch { case _: FileAlreadyExistsException => existing() }
      }
      check(file.tryLock() != null,Refusal.SourceBusy)
      check(baseIdentity(at,uid) == identity && file.size() == 0,Refusal.SourceLayout)
      sync(anchor)
      new Owned(at,anchor,uid,identity,file,frozen,kinds.toVector.sortBy(_.id))
    } catch { case e: Throwable =>
      try if (file != null) file.close() finally {
        try if (anchor != null) anchor.close() finally claimed.synchronized { claimed.remove(identity) }
      }
      throw e
    }
  }

  private final class Owned(base: Path, anchor: Dir, uid: Long, physical: Physical, lock: FileChannel, val frozen: Frozen,
    kinds: Vector[Kind]) extends Directory {
    private val snapshot = ExportWitness.Source(frozen).snapshot
    private var closed = false
    private var failed = false
    private val directoryOwner = anchor.getFileAttributeView(classOf[PosixFileAttributeView]).readAttributes().owner()
    private val lockIdentity = fileKey(base.resolve(LockFile))
    private def ownedFile(name: String): Unit = {
      val view = anchor.getFileAttributeView(Path.of(name),classOf[PosixFileAttributeView],NoFollow)
      val attrs = view.readAttributes()
      check(attrs.isRegularFile && attrs.owner() == directoryOwner && attrs.permissions() == FilePermissions,Refusal.SourceLayout)
      regular(base.resolve(name),uid)
      check(attrs.fileKey() == fileKey(base.resolve(name)),Refusal.SourceLayout)
    }
    private def exists(name: String): Boolean = present(ownedFile(name)).isDefined
    private def opened[A](name: String, flags: OpenOption*)(use: FileChannel => A): A = {
      ownedFile(name)
      Using.resource(channel(anchor,Path.of(name),flags*))(use)
    }
    private def create(name: String)(use: FileChannel => Unit): Unit = Using.resource(channel(anchor,Path.of(name),Read,Write,New))(use)
    private def remove(name: String): Unit = { ownedFile(name); anchor.deleteFile(Path.of(name)) }
    private def names(): Set[String] = Using.resource(anchor.newDirectoryStream(Self,NoFollow)) { stream =>
      val items = stream.iterator().asScala.take(4*kinds.size+4).map(_.getFileName.toString).toSet
      check(items.size <= 4*kinds.size+3,Refusal.SourceLayout)
      items
    }
    private def active(): Unit = {
      check(!closed && !failed && baseIdentity(base,uid) == physical,Refusal.SourceLayout)
      ownedFile(LockFile)
      check(fileKey(base.resolve(LockFile)) == lockIdentity,Refusal.SourceLayout)
    }
    private def stateBytes(held: State): Array[Byte] = write(MaxState) { out =>
      text(out,Tag); digest(out,snapshot); out.writeBoolean(held.published); out.writeBoolean(held.terminal); uuid(out,held.pending)
      out.writeInt(kinds.size)
      kinds.foreach { k =>
        val s = held.spans(k)
        out.writeInt(k.id); kindState(out,s.recorded); kindState(out,s.compared); out.writeLong(s.matched); tail(out,s.fields); tail(out,s.pages)
      }
    }
    private def stateRead(): State = opened(StateFile,Read) { file =>
      val size = file.size()
      check(size >= DigestBytes && size - DigestBytes <= MaxState,Refusal.JournalDivergence)
      val data = get(file,0,(size-DigestBytes).toInt,MaxState)
      check(sha(data) == Digest(get(file,size-DigestBytes,DigestBytes,DigestBytes).toVector),Refusal.JournalDivergence)
      val (binding,out) = parse(data) { in =>
        check(text(in) == Tag,Refusal.SourceLayout)
        val id = digest(in)
        val complete = in.readBoolean(); val terminal = in.readBoolean(); val nonce = uuid(in)
        check(in.readInt() == kinds.size,Refusal.SourceLayout)
        val spans = kinds.map { k =>
          check(in.readInt() == k.id,Refusal.SourceLayout)
          val got = Span(kindState(in),kindState(in),in.readLong(),tail(in),tail(in))
          check(got.matched >= 0 && got.matched <= got.fields.count,Refusal.JournalDivergence)
          k -> got
        }.toMap
        id -> State(spans,complete,terminal,nonce)
      }
      check(binding == snapshot,Refusal.SourceChanged)
      out.spans.foreach { (k,s) =>
        Seq(s.recorded,s.compared).foreach {
          case Coverage.After(c) => c.check(k,snapshot)
          case _ => ()
        }
        check((s.pages.count == 0) == (s.recorded == Coverage.Start) && (!out.published || complete(s)),Refusal.JournalDivergence)
      }
      out
    }
    private def initial(): State = {
      if (exists(StateFile)) stateRead()
      else {
        check(names() == Set(LockFile),Refusal.SourceLayout)
        val got = fresh(kinds)
        create(StateFile)(writeState(_,got))
        sync(anchor)
        got
      }
    }
    private def writeState(c: FileChannel,s: State): Unit = {
      val bytes = stateBytes(s)
      put(c,0,bytes); put(c,bytes.length.toLong,sha(bytes).bytes.toArray); c.force(true)
    }
    private var state = initial()
    private def commit(next: State)(payload: => Unit): Unit = {
      val pending = pendingName(state.pending)
      try {
        payload
        create(pending)(writeState(_,next))
        anchor.move(Path.of(pending),anchor,Path.of(StateFile))
        sync(anchor)
        state = next
      } catch { case NonFatal(e) => failed = true; throw e }
    }
    private def change(spans: Map[Kind,Span], published: Boolean, terminal: Boolean): State = State(spans,published,terminal,UUID.randomUUID())
    private def complete(span: Span): Boolean = span.recorded == Coverage.End && span.compared == Coverage.End && span.matched == span.fields.count

    private final class Log(k: Kind, label: String) {
      val data = s"${k.id}-$label"
      val slots = s"$data-index"
      def names: Set[String] = Set(data,slots)
      def verifySize(t: Tail): Unit = {
        def size(name: String): Long = if (exists(name)) opened(name,Read)(_.size()) else 0L
        check(size(data) >= t.size && size(slots) >= t.count*SlotBytes,Refusal.JournalGap)
      }
      def tidy(t: Tail): Unit = {
        def cut(name: String, size: Long): Unit = if (exists(name)) opened(name,Write) { file =>
          if (file.size() != size) { file.truncate(size); file.force(true) }
        }
        cut(data,t.size); cut(slots,t.count*SlotBytes)
      }
      private def withAppend[A](name: String)(use: FileChannel => A): A =
        if (exists(name)) opened(name,Read,Write)(use) else Using.resource(channel(anchor,Path.of(name),Read,Write,New))(use)
      def read(t: Tail, index: Long): (Long,Array[Byte],Digest) = {
        check(index >= 0 && index < t.count,Refusal.JournalGap)
        val slot = opened(slots,Read)(c => ByteBuffer.wrap(get(c,index*SlotBytes,SlotBytes,SlotBytes)))
        val at = slot.getLong(); val length = slot.getInt(); val hash = new Array[Byte](DigestBytes); slot.get(hash)
        check(at >= 0 && length > 0 && length <= t.size-at,Refusal.JournalGap)
        val bytes = opened(data,Read)(c => get(c,at,length,MaxFrame))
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
          check(values.size() == t.size && index.size() == t.count*SlotBytes,Refusal.JournalGap)
          var at = t.size; var row = t.count
          frames.foreach { b =>
            val slot = ByteBuffer.allocate(SlotBytes).putLong(at).putInt(b.length).put(sha(b).bytes.toArray)
            put(values,at,b); put(index,row*SlotBytes,slot.array()); at += b.length; row += 1
          }
          values.force(true); index.force(true); sync(anchor)
        }
      }
    }
    private def fields(k: Kind): Log = new Log(k,"fields")
    private def pages(k: Kind): Log = new Log(k,"pages")
    private val logs = kinds.flatMap(k => Vector(fields(k) -> state.spans(k).fields,pages(k) -> state.spans(k).pages))
    private val dataNames = logs.iterator.flatMap(_._1.names).toSet
    private val allowed = dataNames ++ Set(StateFile,LockFile,pendingName(state.pending))
    check(names().subsetOf(allowed),Refusal.SourceLayout)
    names().foreach(exists)
    private var todo = 0
    private var validated = EmptyTail
    private var ready = logs.forall(_._2.count == 0) && !exists(pendingName(state.pending)) && names().intersect(dataNames).isEmpty
    def prepareStep(): DirectoryState = synchronized { disk {
      active()
      if (!ready && !state.terminal && todo < logs.size) {
        val (log,t) = logs(todo)
        log.verifySize(t)
        var count = 0
        val start = validated.size
        while (validated.count < t.count && count < CheckFrames && (count == 0 || validated.size-start < CheckBytes)) {
          val (at,b,h) = log.read(t,validated.count)
          check(at == validated.size,Refusal.JournalGap)
          validated = Tail(validated.count+1,validated.size+b.length,chain(validated.root,h))
          count += 1
        }
        if (validated.count == t.count) {
          check(validated == t,Refusal.JournalDivergence)
          log.tidy(t)
          todo += 1; validated = EmptyTail
        }
      }
      if (!ready && !state.terminal && todo == logs.size) {
        val pending = pendingName(state.pending)
        if (exists(pending)) { remove(pending); sync(anchor) }
        ready = true
      }
      if (state.terminal || !ready) DirectoryState.Checking else if (state.published) DirectoryState.Published else DirectoryState.Building
    }}
    private def needReady(): Unit = { active(); check(ready && !state.terminal && exists(StateFile),Refusal.NotReady) }
    private def span(k: Kind): Span = state.spans.getOrElse(k,throw TransferFailure(Refusal.InvalidRecord,Some(k)))
    def recorded(k: Kind): Coverage = synchronized { disk { needReady(); span(k).recorded } }
    def compared(k: Kind): Coverage = synchronized { disk { needReady(); span(k).compared } }

    private def saveField(f: PreparedField): Array[Byte] = write(MaxFrame) { out =>
      val e = f.entry
      text(out,encodeCursor(Cursor(e.parent.kind,snapshot,CursorPosition.Keyset(e.parent))))
      out.writeInt(e.field.ordinal); out.writeInt(e.form.ordinal); out.writeLong(e.ref.length); digest(out,e.ref.sha256)
      out.writeInt(e.locator.parts.size)
      e.locator.parts.foreach {
        case Coordinate.Id(v) => out.writeByte(0); uuid(out,v)
        case Coordinate.Number(v) => out.writeByte(1); out.writeLong(v)
        case Coordinate.Text(v) => out.writeByte(2); text(out,v)
        case Coordinate.Hash(v) => out.writeByte(3); digest(out,v)
      }
      f.grid match {
        case Grid.Datum => out.writeByte(0)
        case Grid.Raw => out.writeByte(1)
        case Grid.Elements(positions) =>
          out.writeByte(2); out.writeInt(positions.size); positions.foreach { p => out.writeLong(p.ordinal); out.writeLong(p.intraElement) }
      }
    }
    private def loadField(k: Kind, t: Tail, n: Long): PreparedField = parse(fields(k).read(t,n)._2) { in =>
      val parent = decodeCursor(text(in)); parent.check(k,snapshot)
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
      PreparedField(Entry(keyAt(parent),field,form,ref,Locator(loc)),grid)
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
      check(!state.published && s.recorded == Coverage.End && expected(s.compared) == after,Refusal.JournalGap)
      p.check(k,after,snapshot,bounds)
      var n = s.matched
      references(p).foreach { r =>
        check(n < s.fields.count && refOf(loadField(k,s.fields,n).entry) == r,Refusal.ManifestMismatch)
        n += 1
      }
      if (p.next.isEmpty) check(n == s.fields.count,Refusal.ManifestMismatch)
      else if (n < s.fields.count) check(keyOrder.gt(loadField(k,s.fields,n).entry.parent,key(p.records.last)),Refusal.ManifestMismatch)
      val updated = s.copy(compared=frontier(p.next),matched=n)
      commit(change(state.spans.updated(k,updated),false,false))(())
    }}
    def publish(): Unit = synchronized { disk {
      needReady()
      check(state.spans.values.forall(complete),Refusal.NotReady)
      if (!state.published) commit(change(state.spans,true,false))(())
    }}
    def seek(after: Option[Cursor]): Option[Selection] = synchronized { disk {
      needReady(); check(state.published,Refusal.NotReady)
      def later(k: Option[Kind]): Option[(Kind,Long,Long,PreparedField)] = kinds.iterator.filter(q => k.forall(_.id < q.id)).find(span(_).fields.count > 0).map { found =>
        (found,0L,0L,loadField(found,span(found).fields,0))
      }
      val selected = after match {
        case None => later(None)
        case Some(c) =>
          try c.check(Kind.ValueBlock,snapshot) catch { case _: TransferFailure => throw TransferFailure(Refusal.InvalidCursor,Some(Kind.ValueBlock)) }
          keyAt(c).parts match {
            case Vector(Part.Parent(parent),Part.Num(field),Part.Num(offset)) =>
              check(kinds.contains(parent.kind) && offset >= 0 && offset % BlockBytes == 0,Refusal.InvalidCursor)
              val t = span(parent.kind).fields
              def order(p: PreparedField): Int = {
                val cmp = keyOrder.compare(p.entry.parent,parent)
                if (cmp != 0) cmp else java.lang.Long.compare(p.entry.field.ordinal.toLong,field)
              }
              val i = firstAt(t.count)(n => order(loadField(parent.kind,t,n)) < 0)
              check(i < t.count,Refusal.InvalidCursor)
              val f = loadField(parent.kind,t,i)
              check(order(f) == 0 && offset < f.entry.ref.length,Refusal.InvalidCursor)
              if (f.entry.ref.length-offset > BlockBytes) Some((parent.kind,i,offset+BlockBytes,f))
              else if (i+1 < t.count) Some((parent.kind,i+1,0L,loadField(parent.kind,t,i+1)))
              else later(Some(parent.kind))
            case _ => throw TransferFailure(Refusal.InvalidCursor,Some(Kind.ValueBlock))
          }
      }
      if (selected.isEmpty) kinds.foreach { k => fields(k).verifySize(span(k).fields); pages(k).verifySize(span(k).pages) }
      selected.map { (k,i,offset,f) =>
        val window = f.grid match {
          case Grid.Datum => Window.Datum(offset)
          case Grid.Raw => Window.Raw(offset)
          case Grid.Elements(positions) => Window.Element(offset,positions((offset/BlockBytes).toInt))
        }
        val more = f.entry.ref.length-offset > BlockBytes || i+1 < span(k).fields.count || kinds.exists(q => q.id > k.id && span(q).fields.count > 0)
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
      if (!state.terminal) {
        needReady()
        commit(change(state.spans,state.published,true))(())
      }
      val outstanding = names()
      check(outstanding.subsetOf(dataNames ++ Set(StateFile,LockFile,pendingName(state.pending))),Refusal.SourceLayout)
      outstanding.foreach(exists)
      outstanding.diff(Set(StateFile,LockFile)).foreach(remove)
      sync(anchor)
      if (exists(StateFile)) { remove(StateFile); sync(anchor) }
    }}
    def close(): Unit = synchronized {
      if (!closed) {
        closed = true
        disk { try lock.close() finally { try anchor.close() finally claimed.synchronized { claimed.remove(physical) } } }
      }
    }
  }
}

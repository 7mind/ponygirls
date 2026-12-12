package chronicle

import chronicle.api.*
import chronicle.PostgresFilePlacement.{ManifestFile,View}
import chronicle.RevisionContent.RawRevision
import chronicle.storage.files.{ImmutableBytes,Sha256}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.Connection
import java.util.UUID
import scala.util.Using

/** [[RawStore]] on PostgreSQL. A call is one short repeatable-read transaction of `db`, whose snapshot is the call's
  * state. In it the visibility is `archive`'s statement ([[PostgresArchive.authorized]]) and the revision is resolved
  * to where its content is stored ([[RevisionContent]]): an epoch revision is the prefix of its epoch's raw segments
  * below its size and has one file; a legacy revision has ordered files. Native bytes stay in SQL; a bound
  * revision instead resolves its immutable manifest and verified extents under the same authorization snapshot.
  *
  * How the port's guarantees are kept here. ''One state'': the snapshot, which PostgreSQL takes at the transaction's
  * first statement; the bytes are read before leaving it, so nothing is read in steps after it. ''The session'': the
  * judgement runs first, on a view of the call's transaction that only reads and has no call that writes
  * ([[PostgresAccountUnits.reading]]), so that its statements open the snapshot the source is then read in. ''A window'': the pinned revision must resolve again to
  * what the pin holds (the same layout, epoch and counts); an epoch revision's window is cut from the segments in the
  * statement and a legacy file's from the snapshot's text, and a window that comes out shorter or with a gap fails.
  * ''The size of a window'' is `policy`'s for the revision's layout (RawStream.Policy: its two sizes are costs of this
  * store) and is stated in each pin; a window larger than its pin's size is answered as any other, up to 2^31-1
  * bytes. ''The raw read bound'' is judged of the revision's size as the store keeps it (an epoch revision's column,
  * the sum of the sizes of a legacy snapshot's files), before a file is built. Nothing is kept between calls: no
  * cursor, no lock, and no transaction spans two windows. A pin is bound to the adapter that answered it: `window`
  * refuses any other pin before it opens its transaction, a pin of another adapter over the same database among them.
  *
  * Native windows keep their SQL slicing statements. An external window assembles bounded, verified seeks and
  * returns no prefix if a later extent fails. */
private[chronicle] final class PostgresRawStore(db: Database,archive: PostgresArchive,config: Config,policy: RawStream.Policy,files: Option[PostgresFileWrites.External] = None) extends RawStore {
  import PostgresRawStore.*
  // The port's sentence of a pin's size: a window holds at least one byte.
  require(policy.epochWindowBytes>=1 && policy.legacyWindowBytes>=1,"the size of a raw window is at least one byte")
  private val accounts=new PostgresAccountUnits(db)

  /** One short repeatable-read transaction: the state of a call. */
  private def state[A](read: Connection => A): A = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    read(c)
  }
  /** The state of a call of a browser session: the session judged first, then the visibility. */
  private def authorized[A](reader: String,judged: AccountReading => Unit,id: UUID)(read: Connection => A): A = state { c =>
    judged(accounts.reading(c))
    archive.authorized(c,reader,id)
    read(c)
  }
  private def content(c: Connection,id: UUID,revision: Int): RawRevision = {
    val stored=RevisionContent.resolveRaw(c,id,revision).getOrElse(throw DomainError("not-found","content view not found"))
    PostgresFileRows.requireBinding(stored.binding,PostgresFileWrites.binding(files))
    stored
  }
  private def checkLegacyFrontier(c: Connection,stored: RawRevision,file: ManifestFile): Unit = stored.content match {
    case _: RevisionContent.Legacy =>
      // Unlike an epoch, every legacy file belongs exclusively to this revision's binding id.
      PostgresFileRows.requireMeta(file.view.epoch==stored.id && PostgresFileRows.epoch(c,PostgresFileRows.key(file.view))
        .exists(e => e.published && e.frontier==file.view.committedEnd),"legacy raw manifest differs from its revision")
    case _: RevisionContent.Epoch => () // The placement also checks the authoritative epoch and frontier.
  }
  private def externalFiles(c: Connection,stored: RawRevision): Option[Vector[ManifestFile]] = files.map { chosen =>
    val manifest=chosen.placement.manifest(c,stored.content.id,stored.id)
    manifest.foreach(checkLegacyFrontier(c,stored,_))
    manifest
  }
  private def locate(c: Connection,stored: RawRevision,file: Int): (RawFileInfo,Option[ManifestFile]) = {
    def absent: Nothing = throw DomainError("not-found","raw file not found")
    externalFiles(c,stored) match {
      case Some(remote) =>
        val selected=remote.lift(file).getOrElse(absent)
        (info(selected),Some(selected))
      case None => (rawFiles(c,stored.content).find(_.index==file).getOrElse(absent),None)
    }
  }
  def raw(reader: String,id: UUID,revision: Option[Int]): RawResult = state { c =>
    archive.authorized(c,reader,id)
    val selected=revision.getOrElse(Sql.one(c,"SELECT revision FROM ch_sources WHERE id=?",id)(_.getInt(1)).get)
    Check(selected>0,"invalid","content revision must be positive")
    val stored=content(c,id,selected)
    val remote=externalFiles(c,stored)
    val size=remote.fold(rawBytes(c,stored.content))(_.foldLeft(0L)((n,f) => PostgresFileRows.end(n,f.view.committedEnd)))
    Check(size<=config.maxRawReadBytes,"too-large",s"raw revision of $size bytes exceeds the raw read bound of ${config.maxRawReadBytes} bytes")
    val result=remote.fold(RevisionContent.files(c,stored))(_.iterator.map { f =>
      val answer=externalWindow(c,files.get,f,0L,f.view.committedEnd,allowEmpty=true)
      PostgresFileRows.requireMeta(Sha256.fromBytes(PostgresFileRows.hash().digest(answer))==f.digest,"raw file digest does not match the manifest")
      RawFile(f.path,f.digest.hex,new String(answer,UTF_8))
    }.toList)
    RawResult(result,selected)
  }
  def manifest(reader: String,judged: AccountReading => Unit,id: UUID,revision: Option[Int]): RawManifest = authorized(reader,judged,id) { c =>
    val selected=revision.getOrElse(Sql.one(c,"SELECT revision FROM ch_sources WHERE id=?",id)(_.getInt(1)).get)
    val stored=content(c,id,selected)
    RawManifest(id,selected,externalFiles(c,stored).fold(rawFiles(c,stored.content))(_.map(info).toList))
  }
  def pin(reader: String,judged: AccountReading => Unit,id: UUID,revision: Int,file: Int): RawStore.Pin = authorized(reader,judged,id) { c =>
    val stored=content(c,id,revision)
    val (found,remote)=locate(c,stored,file)
    Pinned(this,stored,found,remote,stored.content match { case _: RevisionContent.Epoch => policy.epochWindowBytes; case _: RevisionContent.Legacy => policy.legacyWindowBytes })
  }
  /** Each window holds exactly its bytes or fails. PostgreSQL MVCC preserves the authorized metadata, not
    * the external objects of an old snapshot: a concurrent erase can cause a typed failure, never a partial window. */
  def window(reader: String,judged: AccountReading => Unit,pin: RawStore.Pin,from: Long,until: Long): Array[Byte] = {
    val pinned=pin match {
      case own: Pinned if own.store eq this => own
      case _ => throw new IllegalArgumentException("a raw window of a pin that this store did not answer")
    }
    authorized(reader,judged,pinned.id) { c =>
      val stored=content(c,pinned.id,pinned.revision)
      Check(stored==pinned.stored,"not-found","content view not found")
      pinned.remote match {
        case Some(f) =>
          val selected=files.get
          val now=selected.placement.manifestFile(c,stored.content.id,stored.id,pinned.file.index)
          now.foreach(checkLegacyFrontier(c,stored,_))
          Check(now.contains(f),"not-found","raw file view not found")
          externalWindow(c,selected,f,from,until,allowEmpty=false)
        case None => stored.content match {
          case epoch: RevisionContent.Epoch => epochWindow(c,epoch,from,until)
          case legacy: RevisionContent.Legacy => legacyWindow(c,legacy,pinned.file.index,from,until)
        }
      }
    }
  }

}

private[chronicle] object PostgresRawStore {
  /** PostgreSQL's pin: where the pinned revision's content is stored, as the pin's call resolved it, and the adapter
    * that answered it, whose windows alone it is good for (another adapter over the same database states other sizes). */
  private final case class Pinned(store: PostgresRawStore,stored: RawRevision,file: RawFileInfo,
      remote: Option[ManifestFile],windowBytes: Int) extends RawStore.Pin {
    def id: UUID = stored.content.id
    def revision: Int = stored.content.revision
  }
  private def info(f: ManifestFile): RawFileInfo = RawFileInfo(f.view.fileIndex,f.path,f.digest.hex,f.view.committedEnd)
  private def externalWindow(c: Connection,files: PostgresFileWrites.External,f: ManifestFile,from: Long,until: Long,
      allowEmpty: Boolean): Array[Byte] = {
    Check(0<=from && (if(allowEmpty) from<=until else from<until) && until<=f.view.committedEnd && until-from<=Int.MaxValue,
      "internal","raw window out of range")
    val view=View.Committed(f.view)
    if(until-from<=ImmutableBytes.MaxReadBytes) files.placement.window(c,view,from,until)
    else {
      val answer=new Array[Byte]((until-from).toInt)
      var at=from
      while(at<until) {
        val end=at+math.min(until-at,ImmutableBytes.MaxReadBytes.toLong)
        val chunk=files.placement.window(c,view,at,end)
        System.arraycopy(chunk,0,answer,(at-from).toInt,chunk.length)
        at=end
      }
      answer
    }
  }
  /** The UTF-8 bytes of the revision's raw files, known before any of them is built. */
  private def rawBytes(c: Connection,content: RevisionContent): Long = content match {
    case epoch: RevisionContent.Epoch => epoch.rawBytes
    case legacy: RevisionContent.Legacy =>
      Sql.one(c,"SELECT coalesce(sum(octet_length(f->>'content')),0) FROM ch_revisions r CROSS JOIN LATERAL jsonb_array_elements(r.snapshot->'files') f WHERE r.session_id=? AND r.revision=?",legacy.id,legacy.revision)(_.getLong(1)).get
  }
  /** Path, SHA-256 and UTF-8 size of each raw file, without building any of them: an epoch revision's one file from its
    * columns, a legacy revision's files from its snapshot (each `sha256` was checked equal to its content at ingest). */
  private def rawFiles(c: Connection,content: RevisionContent): List[RawFileInfo] = content match {
    case epoch: RevisionContent.Epoch =>
      Sql.rows(c,"SELECT e.raw_path,r.envelope->>'digest' FROM ch_revisions r JOIN ch_epochs e ON e.id=r.epoch WHERE r.session_id=? AND r.revision=?",epoch.id,epoch.revision)(r => RawFileInfo(0,r.getString(1),r.getString(2),epoch.rawBytes))
    case legacy: RevisionContent.Legacy =>
      Sql.rows(c,"SELECT f.n-1,f.value->>'path',f.value->>'sha256',octet_length(f.value->>'content') FROM ch_revisions r CROSS JOIN LATERAL jsonb_array_elements(r.snapshot->'files') WITH ORDINALITY f(value,n) WHERE r.session_id=? AND r.revision=? ORDER BY f.n",legacy.id,legacy.revision) { r =>
        RawFileInfo(r.getInt(1),r.getString(2),r.getString(3),r.getLong(4))
      }
  }
  /** Bytes `[from,until)` of the epoch revision's raw (`until` at most its `raw_bytes`), cut from the segments in SQL so that
    * no segment is fetched whole: the segment holding `from` and the later ones below `until`, through the key's range
    * (`keyOrdered`; otherwise the slices are sorted, on disk for a window above `work_mem`). The segments of a revision
    * are contiguous whole lines, so the slices concatenate to the window; any gap fails. */
  private def epochWindow(c: Connection,content: RevisionContent.Epoch,from: Long,until: Long): Array[Byte] = {
    Check(0<=from && from<until && until<=content.rawBytes && until-from<=Int.MaxValue,"internal","raw window out of range")
    RevisionContent.keyOrdered(c)
    val window=new Array[Byte]((until-from).toInt)
    var next=from
    Using.resource(c.prepareStatement("""SELECT byte_offset,substring(convert_to(content,'UTF8') FROM (greatest(?-byte_offset,0)+1)::int FOR (least(?,byte_offset+octet_length(content))-greatest(?,byte_offset))::int)
      FROM ch_epoch_raw WHERE epoch=? AND byte_offset<? AND byte_offset>=(SELECT byte_offset FROM ch_epoch_raw WHERE epoch=? AND byte_offset<=? ORDER BY byte_offset DESC LIMIT 1) ORDER BY byte_offset""")) { statement =>
      Sql.bind(statement,List(from,until,from,content.epoch,until,content.epoch,from))
      Using.resource(statement.executeQuery()) { rows => while(rows.next()) {
        val slice=rows.getBytes(2)
        Check(math.max(rows.getLong(1),from)==next && slice.length<=until-next,"internal","raw segments are not contiguous")
        System.arraycopy(slice,0,window,(next-from).toInt,slice.length)
        next+=slice.length
      }}
    }
    Check(next==until,"internal","raw segments end before the window")
    window
  }
  /** Bytes `[from,until)` of file `file` of the legacy revision: every read detoasts the snapshot, so windows are larger.
    * The cut takes its positions as PostgreSQL integers: a window that ends beyond 2^31-1 is refused before the
    * statement, as a window that is not within its file (a snapshot, one value of at most 1 GiB, holds no such file). */
  private def legacyWindow(c: Connection,content: RevisionContent.Legacy,file: Int,from: Long,until: Long): Array[Byte] = {
    Check(0<=from && from<until && until<=Int.MaxValue,"internal","raw window out of range")
    val window=Sql.one(c,"SELECT substring(convert_to(snapshot->'files'->(?)->>'content','UTF8') FROM (?+1)::int FOR ?::int) FROM ch_revisions WHERE session_id=? AND revision=?",file,from,until-from,content.id,content.revision)(r => Option(r.getBytes(1))).flatten
    Check(window.exists(_.length==until-from),"internal","raw file ends before the window")
    window.get
  }
}

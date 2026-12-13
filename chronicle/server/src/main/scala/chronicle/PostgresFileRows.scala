package chronicle

import chronicle.storage.files.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.sql.{Connection,ResultSet}
import java.util.{HexFormat,UUID}

private[chronicle] object PostgresFileRows {
  def invalid(detail: String): Nothing = throw DomainError("internal",detail)
  def requireMeta(ok: Boolean,detail: => String): Unit = if(!ok) invalid(detail)
  def end(start: Long,length: Long): Long = {
    requireMeta(start>=0 && length>=0 && length<=Long.MaxValue-start,"invalid raw extent arithmetic")
    start+length
  }
  def hex(bytes: Array[Byte]): String = HexFormat.of().formatHex(bytes)
  def hash(): MessageDigest = MessageDigest.getInstance("SHA-256")
  def uuid(r: ResultSet,col: String): UUID = r.getObject(col,classOf[UUID])
  // NULL is the native tag on revisions/uploads, not a missing external row. Neither selection adopts the other.
  def requireBinding(stored: Option[RootBinding],selected: Option[RootBinding]): Unit =
    requireMeta(stored==selected,"raw byte placement does not match the stored binding")
  def decodeBinding(value: Array[Byte]): Option[RootBinding] = Option(value).map { raw =>
    try RootBinding.decode(raw) catch { case _: ByteFailure.Binding => invalid("invalid stored raw byte binding") }
  }

  final case class Key(source: UUID,epoch: UUID,file: Int) {
    def params: Seq[Sql.Param] = Seq(source,epoch,file)
    def view(length: Long): LogicalView = LogicalView(source,epoch,file,length)
  }
  def key(view: LogicalView): Key = Key(view.source,view.epoch,view.fileIndex)
  def key(r: ResultSet): Key = Key(uuid(r,"source"),uuid(r,"epoch"),r.getInt("file_index"))
  final case class Epoch(frontier: Long,published: Boolean)
  final case class Tail(id: UUID,key: Key,owner: ExtentOwner,token: WriterToken,base: Long,end: Long,clean: Long,state: String)
  final case class Segment(start: Long,end: Long,tail: UUID)
  final case class Obj(extent: FileExtent,generation: WriterGeneration,sha: Sha256,proof: Array[Byte],
      seal: Array[Byte],ticket: Option[UUID],erased: Boolean) {
    def id: ObjectId = extent.objectId
    def start: Long = extent.offset
    def length: Long = extent.length
    def end: Long = PostgresFileRows.end(start,length)
  }
  def ownerParams(owner: ExtentOwner): Seq[Sql.Param] =
    Seq(owner.identity.source,owner.identity.scope.toString,owner.identity.scopeId,owner.fileIndex)
  def source(c: Connection,id: UUID,lock: Boolean): Option[(Option[RootBinding],Boolean)] =
    Sql.one(c,"SELECT binding,retired FROM ch_file_sources WHERE source=?"+(if(lock) " FOR UPDATE" else ""),id)(r =>
      (decodeBinding(r.getBytes("binding")),r.getBoolean("retired")))
  def epoch(c: Connection,key: Key): Option[Epoch] =
    Sql.one(c,"SELECT frontier,published FROM ch_file_epochs WHERE source=? AND epoch=? AND file_index=?",key.params*)(r =>
      Epoch(r.getLong("frontier"),r.getBoolean("published")))

  private val tailQuery="""SELECT t.*,g.shard FROM ch_file_tails t JOIN ch_file_generations g
    USING(source,scope,owner_id,file_index,generation)"""
  private def readTail(r: ResultSet): Tail = {
    val file=key(r)
    val owner=OwnerIdentity(file.source,OwnerScope.valueOf(r.getString("scope")),uuid(r,"owner_id"))
    val token=WriterToken(owner,WriterGeneration(uuid(r,"generation")),Shard(r.getInt("shard")))
    Tail(uuid(r,"tail"),file,ExtentOwner(owner,file.file),token,r.getLong("base"),r.getLong("frontier"),r.getLong("clean"),r.getString("state"))
  }
  def tail(c: Connection,id: UUID): Option[Tail] = Sql.one(c,s"$tailQuery WHERE t.tail=?",id)(readTail)
  def privateTail(c: Connection,owner: ExtentOwner): Option[Tail] =
    Sql.one(c,s"$tailQuery WHERE t.source=? AND t.scope=? AND t.owner_id=? AND t.file_index=? AND t.state='private'",ownerParams(owner)*)(readTail)
  def segmentAt(c: Connection,key: Key,at: Long): Option[Segment] =
    Sql.one(c,"""SELECT start_offset,end_offset,tail FROM ch_file_segments
      WHERE source=? AND epoch=? AND file_index=? AND start_offset<=? ORDER BY start_offset DESC LIMIT 1""",
      (key.params :+ at)*)(r => Segment(r.getLong(1),r.getLong(2),r.getObject(3,classOf[UUID])))

  /** A seal is a corruption check, not authority. Include the immutable address and its logical coordinates,
    * generation, whole digest and block proofs; a moved row must not justify an otherwise plausible seek. */
  def seal(root: RootBinding,tail: Tail,id: ObjectId,generation: WriterGeneration,start: Long,length: Long,
      sha: Sha256,proof: Array[Byte]): Array[Byte] = {
    val digest=hash()
    digest.update("chronicle/postgres-file-object/1".getBytes(UTF_8))
    digest.update(root.encode)
    val fields=ByteBuffer.allocate(4*16+4+2*8)
    def put(uuid: UUID): Unit = { fields.putLong(uuid.getMostSignificantBits).putLong(uuid.getLeastSignificantBits); () }
    put(tail.key.source); put(tail.key.epoch); put(tail.id); put(generation.value)
    fields.putInt(tail.key.file).putLong(start).putLong(length)
    digest.update(fields.array()); digest.update(id.bytes); digest.update(HexFormat.of().parseHex(sha.hex)); digest.update(proof)
    digest.digest()
  }
  private def readObject(r: ResultSet): Obj = {
    val id=ObjectId.fromBytes(r.getBytes("object_id"))
    val extent=FileExtent(r.getLong("start_offset"),r.getLong("length"),id,0L)
    Obj(extent,WriterGeneration(uuid(r,"generation")),Sha256.fromBytes(r.getBytes("sha256")),r.getBytes("proof"),
      r.getBytes("seal"),Option(uuid(r,"ticket")),r.getBoolean("erased"))
  }
  def objectById(c: Connection,id: ObjectId): Option[(UUID,Obj)] =
    Sql.one(c,"SELECT * FROM ch_file_objects WHERE object_id=decode(?,'hex') AND tail IS NOT NULL",id.hex)(r => (uuid(r,"tail"),readObject(r)))
  // The WHERE snapshot excludes even an ID locked by this caller's *other* connection (e.g. two files
  // in one ingest). A concurrently inserted ID is still fenced by the global PK. The gate session's
  // existing JDBC/SQL bounds cover uncommitted-key waits, which are not a server-side deadlock cycle.
  def reserveObject(c: Connection,root: RootBinding,owner: ExtentOwner,token: WriterToken,id: ObjectId): Int =
    Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,generation,reservation_binding,reservation_source,
      reservation_scope,reservation_owner,reservation_file)
      SELECT decode(?,'hex'),?::uuid,decode(?,'hex'),?::uuid,?::text,?::uuid,?::integer
      WHERE NOT EXISTS(SELECT 1 FROM ch_file_objects WHERE object_id=decode(?,'hex'))
      ON CONFLICT(object_id) DO NOTHING""",
      (Seq(id.hex,token.generation.value,hex(root.encode)) ++ ownerParams(owner) :+ id.hex)*)

  private val nameable="""object_id=decode(?,'hex') AND generation=? AND reservation_binding=decode(?,'hex') AND
    reservation_source=? AND reservation_scope=? AND reservation_owner=? AND reservation_file=? AND
    tail IS NULL AND first_observed_at IS NULL AND ticket IS NULL AND NOT erased"""
  private def reservationParams(root: RootBinding,owner: ExtentOwner,token: WriterToken,id: ObjectId): Seq[Sql.Param] =
    Seq(id.hex,token.generation.value,hex(root.encode)) ++ ownerParams(owner)

  def lockReservation(c: Connection,root: RootBinding,owner: ExtentOwner,token: WriterToken,id: ObjectId): Boolean =
    Sql.one(c,s"SELECT 1 FROM ch_file_objects WHERE $nameable FOR UPDATE",reservationParams(root,owner,token,id)*)(_ => true).nonEmpty

  def nameReservation(c: Connection,root: RootBinding,owner: ExtentOwner,tail: Tail,made: Prepared,offset: Long,
      proof: Array[Byte],stamp: Array[Byte]): Int =
    Sql.exec(c,s"""UPDATE ch_file_objects SET tail=?,start_offset=?,length=?,sha256=decode(?,'hex'),proof=decode(?,'hex'),
      seal=decode(?,'hex'),reservation_binding=NULL,reservation_source=NULL,reservation_scope=NULL,reservation_owner=NULL,
      reservation_file=NULL WHERE $nameable""",
      (Seq(tail.id,offset,made.length,made.sha256.hex,hex(proof),hex(stamp)) ++ reservationParams(root,owner,tail.token,made.id))*)

  val anchorQuery="""SELECT * FROM ch_file_objects WHERE tail=? AND start_offset<=?
    ORDER BY start_offset DESC LIMIT 2"""
  def anchors(c: Connection,tail: Tail,at: Long): List[Obj] = Sql.rows(c,anchorQuery,tail.id,at)(readObject)
  def page(c: Connection,tail: Tail,after: Long,until: Long,limit: Int): List[Obj] =
    Sql.rows(c,"""SELECT * FROM ch_file_objects WHERE tail=? AND start_offset>? AND start_offset<?
      ORDER BY start_offset LIMIT ?""",tail.id,after,until,limit)(readObject)

  val ProofBlockBytes=1024*1024
  /** Compute object and chunk digests as the byte store consumes admitted input. No bytes are kept here. */
  final class ObjectProof(length: Long) {
    requireMeta(length>0 && length<=ImmutableBytes.MaxObjectBytes,"invalid raw object length")
    private val whole=hash()
    private val block=hash()
    private val proof=new java.io.ByteArrayOutputStream()
    private var seen=0L
    def accept(bytes: Array[Byte]): Array[Byte] = {
      requireMeta(bytes.nonEmpty && bytes.length<=ImmutableBytes.MaxBlockBytes && bytes.length<=length-seen,"invalid raw object block")
      whole.update(bytes)
      var offset=0
      while(offset<bytes.length) {
        val step=math.min(bytes.length-offset,ProofBlockBytes-(seen%ProofBlockBytes).toInt)
        block.update(bytes,offset,step)
        seen+=step; offset+=step
        if(seen==length || seen%ProofBlockBytes==0) proof.writeBytes(block.digest())
      }
      bytes
    }
    def finish(): (Sha256,Array[Byte]) = {
      requireMeta(seen==length,"raw byte store did not consume the declared object")
      (Sha256.fromBytes(whole.digest()),proof.toByteArray)
    }
  }
}

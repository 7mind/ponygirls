package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** The lease and owner bound of part uploads (append-only ingest spec §4.4); `production` is the deployment's. */
final case class UploadPolicy(ttl: FiniteDuration,liveAttemptsPerOwner: Int)
object UploadPolicy {
  val production: UploadPolicy = UploadPolicy(3600.seconds,8)
  /** The body of an open: the declaration. */
  val maxOpenBytes: Int = 64*1024
  /** An ordinary part, never admitted through the large-snapshot permit. */
  val maxPartBytes: Int = SnapshotAdmission.largeBodyBytes
  /** Each metadata string and the raw path of a declaration, in UTF-8 bytes. */
  val maxDeclarationFieldBytes: Int = 4096
  private val mebibyte = 1024L*1024
  /** The raw size an upload may declare: the per-file bound of `/api/ingest`. */
  def maxRawBytes(c: Config): Long = c.maxFileBytes.toLong
  /** A part of one record: its line JSON-escaped (at most twice its bytes) and its messages, whose text derives from the
    * line (at most twice more), and 1 MiB of envelope. */
  def maxLargePartBytes(c: Config): Long = 4*c.maxRecordBytes+mebibyte
  /** Bounds the rows of tiny parts; collectors pack parts of about `maxPartBytes`. Part ordinals and counts are 32-bit. */
  def maxParts(c: Config): Long = math.min((maxRawBytes(c)-1)/mebibyte+1+1024,Int.MaxValue)
  /** The records of a revision, its base included: record counts and indexes are 32-bit (`recordIndex`, `record_count`).
    * Unreachable below 4 GiB of raw: a record takes at least two bytes. */
  val maxRecords: Long = Int.MaxValue
  def limits(c: Config): UploadLimits = UploadLimits(maxPartBytes.toLong,maxLargePartBytes(c),c.maxRecordBytes,maxRawBytes(c),c.maxMessages)
}

/** An upload attempt as its store keeps it, as far as the protocol's rules read it: every store hands its own record of
  * an attempt to the rules of [[Uploads]] through this. */
trait UploadAttempt {
  def id: UUID
  def requestId: UUID
  def declaration: UploadOpen
  def phase: UploadPhase
  /** The parts the attempt has accepted, and the messages and raw bytes they brought. */
  def parts: Int
  def messages: Int
  def rawBytes: Long
  /** Where the revision ends so far, its base included: its messages, raw bytes and records. */
  def messageEnd: Int
  def rawEnd: Long
  def recordEnd: Long
  /** The digest state of the revision so far: the resumable SHA-256 state after `rawEnd` raw bytes ([[ResumableSha256]])
    * and the message chain after `messageEnd` messages ([[MessageChain]]). */
  def rawState: Array[Byte]
  def chain: Array[Byte]
  /** The largest `recordIndex` of an accepted message, -1 before any. */
  def maxRecordIndex: Int
  /** The digest of the last accepted part. */
  def lastPart: Option[String]
  /** What is left of the lease by the store's clock, in whole seconds rounded up; 0 once it has ended. */
  def expiresIn: Int
  def receipt: Option[IngestReceipt]
  def failure: Option[String]
}

/** The rules of part uploads (append-only ingest spec §4) that need nothing a store keeps beyond the facts handed to
  * them: the checks of a declaration and of a part on its own, the arithmetic of the limits, what an attempt's digest
  * state must be at its commit, and what an attempt answers. Every [[UploadStore]] decides by these, so that the
  * protocol is stated once; what a store adds is the state, its atomic units and the checks against that state. */
object Uploads {
  /** Terminal attempts that never committed are deleted this long after they ended; committed ones stay, like receipts. */
  val retention: FiniteDuration = 7.days
  /** The failure of an attempt that purge aborted. */
  val purged = "purged"
  private val contentMismatch = "content-mismatch"
  private val purgedSource = "source purged; use a new collector namespace to restore"
  private val leaseEnded = "the upload attempt expired; open it again"
  def sourceKey(source: SourceIdentity): String = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson,source)))
  /** The declaration as a store keeps it, and as an intent is bound to it: its display strings (title, producer,
    * project, the git fields, model, tags) in the form a direct ingest stores them, by the one projection of both
    * (SnapshotProjection, through `envelope`: a U+0000 as six characters, a backslash and `u0000`), and everything
    * else as it was declared. The check of a declaration holds those strings to scalar Unicode and no more (`declared`), and a
    * U+0000 is the one thing it passes that a store may be unable to keep as it is (PostgreSQL's `jsonb`). Applied
    * twice it changes nothing more, and a declaration without a U+0000 is its own stored form. */
  def stored(open: UploadOpen): UploadOpen = open.copy(metadata=envelope(open).metadata)
  /** What an intent is bound to: the digest of its whole declaration, which a store hands over as it keeps it
    * (`stored`). So two declarations that differ only where one has a U+0000 and the other the six characters stored
    * for it are one declaration. */
  def declarationDigest(open: UploadOpen): String = Wire.hash(Wire.canonical(Wire.encode(UploadOpen.codecJson,open)))

  /** A declaration on its own, before any store is asked: its fields, bounds and digests, and the declared sizes
    * against the limits of `config`. */
  def declared(open: UploadOpen,config: Config): Unit = {
    def bounded(value: String): Unit = Check(value.getBytes(UTF_8).length<=UploadPolicy.maxDeclarationFieldBytes,"invalid",s"declaration strings have at most ${UploadPolicy.maxDeclarationFieldBytes} bytes")
    def sha256(value: String): Unit = Check(value.length==64 && value.forall(c => (c>='0' && c<='9') || (c>='a' && c<='f')),"invalid","digests and chains are lowercase hex SHA-256")
    Check(open.expectedRevision>=0 && open.rawBytes>=0 && open.messageCount>=0,"invalid","invalid declaration")
    UploadValidation.source(open.source)
    UploadValidation.path(open.rawPath); bounded(open.rawPath)
    UploadValidation.metadata(open.metadata)
    val m=open.metadata
    (List(m.title,m.producer)++m.project++m.workdir++m.gitRemote++m.gitBranch++m.gitCommit++m.model++m.startedAt++m.endedAt).foreach(bounded)
    sha256(open.digest); sha256(open.messageChain)
    open.base.foreach { base =>
      sha256(base.digest); sha256(base.messageChain)
      Check(open.expectedRevision>0 && base.rawBytes>=0 && base.messageCount>=0 && base.rawBytes<=open.rawBytes && base.messageCount<=open.messageCount,"invalid","the base is not a prefix of the declaration")
    }
    Check(open.rawBytes<=UploadPolicy.maxRawBytes(config),"too-large",s"declared raw bytes ${open.rawBytes} above the limit of ${UploadPolicy.maxRawBytes(config)} bytes")
    Check(open.messageCount<=config.maxMessages,"too-large",s"declared ${open.messageCount} messages above the limit of ${config.maxMessages}")
  }
  /** An open under a request id that has a receipt: the receipt must be this declaration's. */
  def committedAs(committed: String,digest: String): Unit = Check(committed==digest,"conflict","request ID bound to a different payload")
  /** A receipt of this declaration without its attempt: the store holds no upload that committed it. */
  def committedElsewhere: DomainError = DomainError("conflict","request ID committed without an upload attempt")
  /** An open of an intent that has an attempt: the attempt must be of this declaration. */
  def boundTo(bound: String,digest: String): Unit = Check(bound==digest,"conflict","request ID bound to a different declaration")
  /** The source has a live attempt of another intent. */
  def sourceBusy: DomainError = DomainError("upload-busy","another upload of this source is in progress")
  /** `/api/ingest` on a source that has a live attempt. */
  def ingestBusy: DomainError = DomainError("upload-busy","an upload of this source is in progress")
  /** A purged source takes no attempt, no part and no commit. */
  def unpurged(tombstone: Boolean): Unit = Check(!tombstone,"gone",purgedSource)
  /** A new attempt's source: `expectedRevision` is its head (0 without one), and the head is not the largest revision. */
  def startable(revision: Int,open: UploadOpen): Unit = {
    Check(revision==open.expectedRevision,"conflict",s"expected revision mismatch; current=$revision")
    Check(revision<PostgresArchive.maxRevision,"too-large",PostgresArchive.revisionLimit)
  }
  /** Whether the head, a revision of one raw file at `rawPath` with these digests and counts, is the declared base. */
  def continues(open: UploadOpen,base: UploadBase,rawPath: String,digest: String,rawBytes: Long,messages: Int,chain: Array[Byte]): Boolean =
    rawPath==open.rawPath && digest==base.digest && rawBytes==base.rawBytes && messages==base.messageCount && hex(chain)==base.messageChain
  def baseMismatch: DomainError = DomainError("base-mismatch","the declared base is not the head revision")
  /** An owner's live attempts, counted before a new one is added, stay below the policy's bound. */
  def withinOwnerBound(live: Int,policy: UploadPolicy): Unit =
    Check(live<policy.liveAttemptsPerOwner,"upload-busy",s"at most ${policy.liveAttemptsPerOwner} uploads of an owner are in progress")

  /** A validated part: its stored messages, raw bytes and records, the SHA-256 keys (hex) of the ids it introduces, its
    * parentIds that are not its own (with their keys), its largest recordIndex and latest message time. */
  final case class Received(messages: List[Message],rawBytes: Long,records: Int,keys: List[String],parents: List[(String,String)],maxRecordIndex: Option[Int],messageTime: Option[Instant])
  /** A part on its own (before its attempt is read): the record cap first, then its digest, whole lines of JSON records,
    * scalar Unicode and every message's own fields; ids are checked against the revision when it is written.
    * `bodyBytes`: the size of the part's encoded body. */
  def received(part: UploadPart,bodyBytes: Long,config: Config): Received = {
    Check(part.ordinal>=0,"invalid","invalid part ordinal")
    UploadValidation.scalar(part.raw)
    Check(part.raw.isEmpty || part.raw.endsWith("\n"),"invalid","a part carries whole lines")
    var lines=0
    UploadValidation.recordLines(part.raw).foreach { record =>
      val bytes=utf8Length(record)
      if(bytes>config.maxRecordBytes) throw DomainError("record-too-large",s"record $lines of part ${part.ordinal} is $bytes bytes, above the record limit of ${config.maxRecordBytes} bytes (maxRecordBytes)")
      lines+=1
    }
    Check(bodyBytes<=UploadPolicy.maxPartBytes || lines==1,"too-large",s"a part above ${UploadPolicy.maxPartBytes} bytes carries exactly one record")
    val raw=part.raw.getBytes(UTF_8)
    Check(UploadValidation.partDigest(raw,part.messages)==part.sha256,"invalid","part sha256 mismatch")
    val recordIds=List.newBuilder[String]
    val records=UploadValidation.records(part.raw)(recordIds ++= _)
    val ids=part.messages.map(_.id)
    Check(ids.distinct.size==ids.size,"invalid","duplicate message IDs")
    part.messages.foreach(UploadValidation.message)
    val introduced=(ids++UploadValidation.parentKeys(recordIds.result())).distinct
    val local=introduced.toSet
    Received(part.messages.map(m => m.copy(text=SnapshotProjection.text(m.text))),raw.length.toLong,records,introduced.map(key),
      part.messages.flatMap(_.parentId).distinct.filterNot(local.contains).map(parent => parent -> key(parent)),
      part.messages.map(_.recordIndex).maxOption,part.messages.iterator.flatMap(m => ArchiveProjection.parsedTime(m.timestamp)).maxOption)
  }
  /** A message id that the revision already holds. */
  def duplicateIds: DomainError = DomainError("invalid","duplicate message IDs")
  /** Why parts and the commit are refused by an attempt that is not Open (Committed is answered by the commit itself). */
  def writable(a: UploadAttempt): Option[DomainError] = a.phase match {
    case UploadPhase.Open => None
    case UploadPhase.Expired => Some(expired)
    case UploadPhase.Aborted if a.failure.contains(purged) => Some(DomainError("gone",purgedSource))
    case phase => Some(DomainError("conflict",s"the upload attempt is $phase"))
  }
  /** The lease ended: for an attempt recorded Expired, and for a part that could not renew its lease. */
  def expired: DomainError = DomainError("upload-expired",leaseEnded)
  /** A part whose ordinal the attempt received before: the same part, by its digest. */
  def replayed(accepted: String,part: UploadPart): Unit = Check(accepted==part.sha256,"conflict",s"part ${part.ordinal} was accepted with another sha256")
  /** A part that is no replay: it is the attempt's next one, and with it the attempt stays within its parts and the
    * revision, its base included, within its raw bytes, messages and records (the arithmetic of the limits). */
  def admitted(config: Config,a: UploadAttempt,part: UploadPart,content: Received): Unit = {
    Check(part.ordinal==a.parts,"conflict",s"part ${part.ordinal} is ahead of the next expected part ${a.parts}")
    Check(a.parts<UploadPolicy.maxParts(config),"too-large",s"an upload has at most ${UploadPolicy.maxParts(config)} parts")
    Check(content.rawBytes<=UploadPolicy.maxRawBytes(config)-a.rawEnd && a.messageEnd.toLong+content.messages.size<=config.maxMessages,
      "too-large",s"an upload stays within ${UploadPolicy.maxRawBytes(config)} raw bytes and ${config.maxMessages} messages")
    Check(a.recordEnd+content.records<=UploadPolicy.maxRecords,"too-large",
      s"a revision has at most ${UploadPolicy.maxRecords} records, its base included; part ${part.ordinal} would take it to ${a.recordEnd+content.records}")
  }
  /** Where the attempt's content differs from its declaration at the commit; `pending`: the parentIds that no part
    * resolved. */
  def mismatches(a: UploadAttempt,pending: Long): List[String] = {
    val open=a.declaration
    List(
      "raw digest"->(hex(ResumableSha256.resume(a.rawState).digest)==open.digest),
      "raw bytes"->(a.rawEnd==open.rawBytes),
      "message count"->(a.messageEnd==open.messageCount),
      "message chain"->(hex(a.chain)==open.messageChain),
      "every parentId resolved"->(pending==0),
      "every recordIndex below the record count"->(a.maxRecordIndex<a.recordEnd),
      // Only an attempt an earlier server staged can hold more.
      s"at most ${UploadPolicy.maxRecords} records"->(a.recordEnd<=UploadPolicy.maxRecords)).collect { case (name,false) => name }
  }
  /** The refusal that ends an Open attempt Failed at its commit, if there is one: its code is the attempt's failure. */
  def failing(a: UploadAttempt,pending: Long): Option[DomainError] = {
    val different=mismatches(a,pending)
    if(different.nonEmpty) Some(DomainError(contentMismatch,s"the uploaded content differs from the declaration: ${different.mkString(", ")}"))
    // An open refuses a source at the largest revision: only an attempt an earlier server opened can declare it.
    else if(a.declaration.expectedRevision>=PostgresArchive.maxRevision) Some(DomainError("too-large",PostgresArchive.revisionLimit))
    else None
  }
  /** The commit's compare-and-set: the source's head is still the declared revision, of the source the attempt was
    * opened for. */
  def unmoved(revision: Int,sameSource: Boolean,open: UploadOpen): Unit =
    Check(revision==open.expectedRevision && sameSource,"conflict",s"expected revision mismatch; current=$revision")
  /** The committed revision's envelope: the declaration as an ingest request without messages and files, after the
    * display projection of a direct ingest (which changes nothing of a declaration that a store kept, `stored`). */
  def envelope(open: UploadOpen): IngestRequest =
    SnapshotProjection(IngestRequest(open.requestId,open.source,open.expectedRevision,open.digest,open.completion,open.redacted,open.metadata,Nil,Nil))
  /** What an attempt answers, under the limits of its store. */
  def state(a: UploadAttempt,limits: UploadLimits): UploadState =
    UploadState(a.id,a.requestId,a.phase,a.declaration.base.isDefined,a.parts,a.rawBytes,a.messages,a.lastPart,if(a.phase==UploadPhase.Open) a.expiresIn else 0,limits,a.receipt,a.failure)

  /** The SHA-256 key (hex) of a message id or a record id: what parentIds are resolved by. */
  private[chronicle] def key(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 255}%02x").mkString
  private def utf8Length(value: String): Long = {
    var bytes=0L; var index=0
    while(index<value.length) {
      val char=value.charAt(index)
      bytes+= (if(char<0x80) 1 else if(char<0x800) 2 else if(Character.isHighSurrogate(char)) { index+=1; 4 } else 3)
      index+=1
    }
    bytes
  }
}

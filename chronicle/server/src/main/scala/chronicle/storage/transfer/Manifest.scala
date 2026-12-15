package chronicle.storage.transfer

import chronicle.storage.files.{ObjectId, RootBinding}
import io.circe.{Json, Printer}
import java.io.{ByteArrayInputStream, ByteArrayOutputStream, DataInputStream, DataOutputStream, OutputStream}
import java.nio.{ByteBuffer, CharBuffer}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.{DigestOutputStream, MessageDigest}
import java.time.Instant
import java.util.{Base64, HexFormat, UUID}
import ponygirls.auth.AccountRecord
import ponygirls.retrieval.lexical.RuleId
import scala.util.control.NonFatal

/** Chronicle's logical transfer format. Numbers assigned here are wire IDs, unrelated to store layout numbers. */
private[chronicle] object Manifest {
  type Bytes = Vector[Byte]
  val CodecVersion = 1
  val BlockBytes = 1024 * 1024

  final case class Digest(bytes: Bytes) {
    demand(bytes.size == 32, Refusal.InvalidRecord)
    def hex: String = HexFormat.of().formatHex(bytes.toArray)
    override def toString: String = "Digest(<redacted>)"
  }
  object Digest {
    def parse(hex: String): Digest = {
      demand(hex.length == 64 && hex.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')), Refusal.InvalidRecord)
      Digest(HexFormat.of().parseHex(hex).toVector)
    }
    def hash(bytes: Bytes): Digest = Digest(sha().digest(bytes.toArray).toVector)
  }

  enum Family { case Authority, Registry, Archive, Work, Publication, Search }
  enum Kind(val id: Int, val family: Family, val accountKind: Option[String] = None) {
    // Chronicle's directory projection is NOT the account library's fingerprints.
    case User extends Kind(1, Family.Authority) // ch_users; credential = stored hash/identity, never a password
    case Group extends Kind(2, Family.Authority)
    case Member extends Kind(3, Family.Authority)
    case Invite extends Kind(4, Family.Authority)
    case Mutation extends Kind(5, Family.Authority) // includes ch_mutations.token; not the historical token view's scope
    case Epochs extends Kind(6, Family.Authority)
    case Fingerprint extends Kind(7, Family.Authority, Some(AccountRecord.Fingerprints)) // ponygirls_account_users
    case BrowserSession extends Kind(8, Family.Authority, Some(AccountRecord.Sessions)) // ponygirls_account_sessions; not ch_sessions (034 view)
    case Token extends Kind(9, Family.Authority, Some(AccountRecord.Tokens)) // ponygirls_account_tokens; not ch_tokens (035 view)
    case ImperativeUser extends Kind(10, Family.Authority, Some(AccountRecord.ImperativeUsers))
    case Enrollment extends Kind(11, Family.Authority, Some(AccountRecord.Enrollments))
    case Preference extends Kind(12, Family.Authority, Some(AccountRecord.Preferences)) // Chronicle only, never inventory by another service's owner key
    case Adoption extends Kind(13, Family.Registry)
    case Space extends Kind(14, Family.Registry) // descriptor/width: vector_form (044) is a physical layout, not model identity
    case Profile extends Kind(15, Family.Registry)
    case OwnerTarget extends Kind(16, Family.Registry)
    case SpaceChange extends Kind(17, Family.Registry)
    case Source extends Kind(18, Family.Archive)
    case Revision extends Kind(19, Family.Archive) // 024's epoch envelope OR legacy snapshot minus messages/files; 006 projections are derived
    case Origin extends Kind(20, Family.Archive)
    case Message extends Kind(21, Family.Archive) // 024 epoch messages OR legacy snapshot (006 messages is its projection)
    case RecordKey extends Kind(22, Family.Archive)
    case RevisionFile extends Kind(23, Family.Archive) // legacy snapshot file list OR epoch revision's prefix (024, envelope digest + epoch path)
    case File extends Kind(24, Family.Archive)
    case FileBlock extends Kind(25, Family.Archive) // byte grid, not 024's line segments
    case FileExtent extends Kind(26, Family.Archive) // ExtentPlacement / ObjectId / RootBinding, never filesystem paths or erase claims
    case IngestReceipt extends Kind(27, Family.Archive)
    case TerminalUpload extends Kind(28, Family.Archive) // 025 receipts; cleaned/tail/parents are scratch, not receipt data
    case UploadPart extends Kind(29, Family.Archive)
    case Job extends Kind(30, Family.Work) // lease_until on Queued is the absolute hold; running leases never cross
    case Collector extends Kind(31, Family.Work)
    case CohortRequest extends Kind(32, Family.Work)
    case CohortMember extends Kind(33, Family.Work)
    case Continuation extends Kind(34, Family.Work)
    case Checkpoint extends Kind(35, Family.Work)
    case CheckpointRef extends Kind(36, Family.Work)
    case Attempt extends Kind(37, Family.Work)
    case Partial extends Kind(38, Family.Work)
    case ActiveChain extends Kind(39, Family.Work)
    case StagedGeneration extends Kind(40, Family.Work)
    case Generation extends Kind(41, Family.Publication) // lineage 028, format/count 008/011/022, not just 001's generation
    case Interval extends Kind(42, Family.Publication)
    case Passage extends Kind(43, Family.Publication)
    case Span extends Kind(44, Family.Publication)
    case Context extends Kind(45, Family.Publication)
    case Piece extends Kind(46, Family.Publication) // ch_chunks (+039), 044/StoredVector dynamic refs and values joined by space/owner/key
    case PieceLink extends Kind(47, Family.Publication)
    case PublicationTag extends Kind(48, Family.Publication)
    case LineageTag extends Kind(49, Family.Publication)
    case TagDelta extends Kind(50, Family.Publication) // exact relation ch_lineage_tag_deltas (028), not ch_tag_deltas
    // Lives/versions/heads/stages/ranges/parts/pieces/descriptions/pairs of shared retrieval and 060–064 receipts.
    // Read through retrieval. Legacy rank/vector evidence comes from 002/028/044; 036/042 words are rebuilt, not copied.
    case IndexExpectation extends Kind(51, Family.Search)
    case IndexInstallation extends Kind(52, Family.Search)
    case IndexPiece extends Kind(53, Family.Search)
    case AdmissionAccount extends Kind(54, Family.Search) // actual pony_retrieval_enabled_accounts in both namespaces
    case AdmissionMember extends Kind(55, Family.Search) // actual pony_retrieval_memberships; source admission is on IndexInstallation/Expectation
    case IndexOmission extends Kind(56, Family.Search) // 060–064: terminal receipt of the current noninstalled candidate only
    case ValueBlock extends Kind(57, Family.Search) // auxiliary payloads after all parents, never a physical TOAST/ch_values row
  }

  enum Placement { case Store; case Files(root: RootBinding) }
  final case class Header(sourceLayout: Int, archive: UUID, freeze: UUID, frozenAt: Instant, placement: Placement,
    deployment: Digest, accountKeyIdentity: Digest, adoption: Digest, policy: Digest) {
    def codecVersion: Int = CodecVersion
  }
  final case class RevisionId(session: UUID, revision: Int)
  enum ArchiveOrigin { case Epoch(id: UUID); case Legacy(revision: RevisionId) }
  final case class FileId(origin: ArchiveOrigin, file: Int)
  final case class Run(job: UUID, run: UUID)
  enum Stage { case Annotation, Embedding }
  final case class CheckpointId(run: Run, stage: Stage, window: Int, part: Int)
  final case class AttemptWindow(run: Run, retry: Long, window: Int)
  final case class GenerationId(session: UUID, id: UUID)
  final case class PieceId(origin: UUID, ordinal: Int, id: UUID)
  enum IndexSubject { case Head(revision: Int); case Publication(generation: UUID) }
  final case class IndexId(namespace: String, session: UUID, subject: IndexSubject, version: String)
  /** Logical vector form required by the shared restore proof, independent of how the archive stores vectors. */
  enum HeldVectorForm { case Float32, Float16 }
  enum SegmentKind { case Piece, Passage, Span, Context }
  final case class Position(major: Int, minor: Long)
  object Position {
    given Ordering[Position] = Ordering.by(p => (p.major, p.minor))
  }
  final case class Prefix(messageCount: Int, recordCount: Int, rawBytes: Long, messageBytes: Long, fragmentCount: Long,
    rawState: Bytes, messageChain: Digest, messageTime: Option[Instant])
  final case class UploadBase(messageCount: Int, rawBytes: Long, recordCount: Int, messageBytes: Long, fragmentCount: Long)
  final case class Lineage(id: UUID, version: Int, parent: Option[UUID], lastWindow: Option[Int], cut: Option[Value], pieces: Long)
  final case class SpanBytes(messageId: String, position: Int, start: Int, end: Int)
  enum Terminal { case Committed, Aborted, Expired, Failed }
  enum JobState { case Queued, Complete, Failed }
  enum PublicationPhase { case Passages, Pieces }
  enum Hold { case EmbeddingSpace, StoredForm, OwnerDisabled, IndexingDisabled }
  enum Omission { case Count, Piece, Vector, Profile }
  enum IndexPolicy { case Absent; case Install; case Held(reason: Hold); case MetadataOnly(reason: Omission) }
  /** Logical evidence, not native pin IDs. A retained historical installation need not still be a live head. */
  enum InstallationState { case Installed, Held, Historical, Resumable }
  final case class Description(eligible: Boolean, archived: Boolean, expiresAt: Option[BigDecimal], audience: Vector[String],
    pairCount: Int, attributes: Value, digest: Digest)
  /** Logical binding of a retained preparation/receipt. `appended` and `checked` are prefix coordinates, not
    * physical stage cursors. Replace native pin tokens in a restore proof with the logical installation key.
    * `previous` is the head a source's switch would replace, its compare-and-swap precondition: an INSTALLED binding
    * is sealed without one (no target holds that head), and both importers refuse a binding that carries one. */
  final case class IndexBinding(revision: RevisionId, revisionBinding: UUID, targetEpoch: Long, indexingEpoch: Long,
    previous: Option[IndexId], resumed: Option[Run], fence: Option[Long], appended: Int, appendedDigest: Option[Digest], checked: Int)
  final case class IndexLife(epoch: Long, live: Boolean)
  /** Version and any independently available logical publication/description identity, never a native pin token.
    * An old detached pin may survive only as a version in the retained receipt. */
  final case class LogicalPin(version: String, publication: Option[UUID], descriptionDigest: Option[Digest])
  final case class OmissionIndex(life: IndexLife, expected: Option[LogicalPin], form: HeldVectorForm, version: String,
    digest: Digest, pairCount: Int, pairDigest: Digest, carryParent: Option[LogicalPin])
  enum PreparationOrigin { case PublishedFill; case Claimed(run: Run, fence: Long) }
  final case class OmissionBinding(origin: PreparationOrigin, owner: String, revision: RevisionId, revisionBinding: UUID,
    profile: String, targetEpoch: Long, indexingEpoch: Long, previousPublication: Option[UUID], pieceCount: Int,
    indexed: Option[OmissionIndex])
  final case class Detached(life: IndexLife, pin: Option[LogicalPin])
  final case class OmissionReceipt(detached: Option[Detached], remaining: IndexLife)
  final case class ValueRef(length: Long, sha256: Digest) {
    demand(length >= 0, Refusal.InvalidRecord)
  }
  enum ValueForm { case Opaque, SemanticJson }
  /** Inline UTF-8/bytes or a reference to their fixed block grid. JSON references hash canonical JSON bytes. Inline is
    * canonical up to and including one block; longer values are always references (no adapter-dependent threshold). */
  enum Value {
    case Opaque(bytes: Bytes)
    case SemanticJson(json: Json)
    case Blocked(form: ValueForm, ref: ValueRef)
    final override def toString: String = "Value(<redacted>)"
  }
  enum ValueField {
    case Result, Descriptor, Document, Envelope, Message, Declaration, Receipt, Report, Resume, Cut, Summary, Payload,
      Kept, Attributes, Body, Provenance, Segments
  }
  enum VectorBits {
    case Absent
    case Present(width: Int, words: Vector[Int])
    final override def toString: String = "VectorBits(<redacted>)"
  }
  final case class CountedWord(word: String, count: Long)
  /** Source computes expected terms from the source rules; target reads actual postings. Order is not part of posting
    * identity, but duplicate keys, missing counts and zero counts are invalid. Ownership is stored, not inferred. */
  final case class PostingEvidence(owner: String, session: UUID, origin: IndexSubject, chunk: String, terms: Long,
    occurrences: Long, digest: Digest) {
    override def toString: String = "PostingEvidence(<redacted>)"
  }
  object PostingEvidence {
    /** In a publication the posting's origin is the generation that wrote the immutable piece, not necessarily
      * the installed publication. A head posting uses the revision and the actual (possibly non-UUID) chunk ID. */
    def fromWords(owner: String, session: UUID, origin: IndexSubject, chunk: String, words: Vector[CountedWord]): PostingEvidence = {
      val ordered = words.sortBy(_.word)(using textOrder)
      demand(ordered.forall(w => w.word.nonEmpty && w.count > 0) && ordered.map(_.word).distinct.size == ordered.size, Refusal.InvalidPosting)
      val digest = Digest.hash(binary { w =>
        w.text("chronicle-transfer-postings-v1"); w.text(owner); w.uuid(session); w.subject(origin); w.text(chunk)
        w.seq(ordered)(x => { w.text(x.word); w.long(x.count) })
      })
      PostingEvidence(owner, session, origin, chunk, ordered.size.toLong, ordered.foldLeft(0L)((n, w) => Math.addExact(n, w.count)), digest)
    }
  }

  /** A legacy search row can exist without any shared installation and its rank can be NULL. Its physical row ID
    * is the chunk ID; vector and postings evidence come independently from the legacy search projection. */
  final case class LegacySearch(rank: Option[Int], vector: VectorBits, postings: PostingEvidence)

  /** A closed logical schema. The field order in each case is its v1 payload order after removing the key fields. */
  @SerialVersionUID(8636741180330694125L) // ObjectStreamClass descriptor before adding transient frame state
  enum Record(val kind: Kind) {
    case User(id: String, login: String, enabled: Boolean, credentialIdentity: String) extends Record(Kind.User)
    case Group(id: UUID, owner: String, name: String) extends Record(Kind.Group)
    case Member(group: UUID, user: String) extends Record(Kind.Member)
    case Invite(id: UUID, group: UUID, target: String, expires: Instant, accepted: Boolean) extends Record(Kind.Invite)
    case Mutation(owner: String, request: UUID, digest: String, result: Value, token: Option[UUID]) extends Record(Kind.Mutation)
    case Epochs(security: Long, indexing: Long) extends Record(Kind.Epochs)
    case Account(account: AccountRecord) extends Record(Kind.values.find(_.accountKind.contains(account.kind)).getOrElse(throw TransferFailure(Refusal.InvalidRecord)))
    case Adoption(namespace: String, position: Long, id: String, document: Value, reported: Boolean, adoptedAt: Instant) extends Record(Kind.Adoption)
    case Space(id: String, width: Int, descriptor: Value) extends Record(Kind.Space)
    case Profile(id: String, space: String, policy: String, descriptor: Value) extends Record(Kind.Profile)
    case OwnerTarget(owner: String, profile: String, epoch: Long) extends Record(Kind.OwnerTarget)
    case SpaceChange(id: Long, changedAt: Instant, profile: String, space: String, earlierProfiles: Int, owners: Int, jobsEnded: Int,
      jobsQueued: Int, failuresCarried: Int, runsContinued: Int, chainsDropped: Int) extends Record(Kind.SpaceChange)
    case Source(session: UUID, owner: String, sourceKey: String, revision: Int, published: Option[UUID], tombstone: Boolean) extends Record(Kind.Source)
    case Revision(id: RevisionId, binding: UUID, origin: ArchiveOrigin, digest: Option[String], envelope: Value,
      prefix: Option[Prefix], messages: Int, files: Int) extends Record(Kind.Revision)
    case Origin(id: ArchiveOrigin, session: UUID, rawPath: Option[String], messageEnd: Int, recordEnd: Int) extends Record(Kind.Origin)
    case Message(origin: ArchiveOrigin, position: Int, id: String, message: Value) extends Record(Kind.Message)
    case RecordKey(origin: ArchiveOrigin, index: Int, digest: Digest) extends Record(Kind.RecordKey)
    case RevisionFile(revision: RevisionId, file: Int, origin: FileId, path: String, prefix: ValueRef) extends Record(Kind.RevisionFile)
    case File(id: FileId, length: ValueRef) extends Record(Kind.File)
    case FileBlock(file: FileId, offset: Long, bytes: Bytes) extends Record(Kind.FileBlock)
    case FileExtent(file: FileId, offset: Long, objectId: ObjectId, objectOffset: Long, length: Long, sha256: Digest,
      root: RootBinding) extends Record(Kind.FileExtent)
    case IngestReceipt(owner: String, sourceKey: String, request: UUID, digest: String, result: Value) extends Record(Kind.IngestReceipt)
    case TerminalUpload(upload: UUID, owner: String, sourceKey: String, request: UUID, attempt: Int, session: UUID, epoch: UUID,
      append: Boolean, declaration: Value, declarationDigest: String, base: UploadBase, end: Prefix, parts: Int, maxRecordIndex: Int,
      terminal: Terminal, receipt: Option[Value], failure: Option[String], expiresAt: Instant, terminalAt: Instant) extends Record(Kind.TerminalUpload)
    case UploadPart(upload: UUID, position: Int, sha256: String, messageEnd: Int, rawEnd: Long, recordEnd: Int) extends Record(Kind.UploadPart)
    case Job(job: UUID, revision: RevisionId, profile: String, run: UUID, state: JobState, attempts: Int, fence: Long,
      holdUntil: Option[Instant], error: Option[String], failureStage: Option[String], completedWindows: Int, totalWindows: Option[Int],
      retryEpoch: Long, transientFailures: Int, transientRange: Option[Int], indexingEpoch: Long, waitingSince: Option[Instant], bulk: Option[Boolean]) extends Record(Kind.Job)
    case Collector(owner: String, collector: String, sequence: Long, report: Value, receivedAt: Instant) extends Record(Kind.Collector)
    case CohortRequest(owner: String, request: UUID, targetProfile: String, selectionHash: String, result: Value, createdAt: Instant) extends Record(Kind.CohortRequest)
    case CohortMember(owner: String, request: UUID, session: UUID, revision: Int, run: Run, targetEpoch: Long, previous: Option[UUID],
      completed: Option[UUID], retirement: Option[UUID]) extends Record(Kind.CohortMember)
    case Continuation(run: Run, ended: Run) extends Record(Kind.Continuation)
    case Checkpoint(id: CheckpointId, inputHash: String, outputHash: String, contentHash: Option[String], payload: Value) extends Record(Kind.Checkpoint)
    case CheckpointRef(id: CheckpointId, source: CheckpointId, inputHash: String, outputHash: String) extends Record(Kind.CheckpointRef)
    case Attempt(window: AttemptWindow, attempt: Int, inputHash: String, fence: Long, rejection: Option[String],
      acceptedContinuations: Option[Int], continuedKeptHash: Option[String], chain: Option[UUID]) extends Record(Kind.Attempt)
    case Partial(window: AttemptWindow, profile: String, contentHash: String, inputHash: String, attempt: Int, windowFragments: Int,
      coveredFragments: Int, continuations: Int, stops: Vector[Int], chain: UUID, format: String, kept: Value, keptHash: String) extends Record(Kind.Partial)
    case ActiveChain(window: AttemptWindow, chain: Option[UUID]) extends Record(Kind.ActiveChain)
    case StagedGeneration(generation: UUID, run: Run, phase: PublicationPhase, resume: Value) extends Record(Kind.StagedGeneration)
    case Generation(id: GenerationId, revision: Int, profile: String, format: Option[String], passageCount: Long, retired: Boolean,
      run: Option[UUID], lineage: Option[Lineage]) extends Record(Kind.Generation)
    case Interval(lineage: UUID, segment: SegmentKind, since: Option[Int], stagedBy: Option[UUID], lo: Position,
      origin: UUID, until: Option[Int], hi: Position) extends Record(Kind.Interval)
    case Passage(origin: UUID, position: Int, id: UUID, initialSummary: Value, payload: Value, spanCount: Long) extends Record(Kind.Passage)
    case Span(origin: UUID, passage: UUID, position: Long, bytes: SpanBytes) extends Record(Kind.Span)
    case Context(origin: UUID, position: Long, bytes: SpanBytes) extends Record(Kind.Context)
    case Piece(id: PieceId, payload: Value, vector: VectorBits, legacySearch: Option[LegacySearch]) extends Record(Kind.Piece)
    case PieceLink(origin: UUID, id: UUID, position: Int, passageOrdinal: Int) extends Record(Kind.PieceLink)
    case PublicationTag(generation: UUID, tag: String) extends Record(Kind.PublicationTag)
    case LineageTag(lineage: UUID, tag: String, pieces: Long) extends Record(Kind.LineageTag)
    case TagDelta(generation: UUID, tag: String, delta: Long) extends Record(Kind.TagDelta)
    case IndexExpectation(namespace: String, session: UUID, incarnation: Long, live: Boolean, owner: Option[String],
      publication: Option[UUID], profile: Option[String], policy: IndexPolicy, installation: Option[IndexId],
      description: Option[Description]) extends Record(Kind.IndexExpectation)
    case IndexInstallation(id: IndexId, incarnation: Long, profile: Option[String], space: Option[String], owners: Vector[String],
      admissionOwner: Option[String], state: InstallationState, pieceCount: Int, projectionDigest: Digest, description: Description,
      binding: Option[IndexBinding], rule: RuleId, vectorForm: Option[HeldVectorForm]) extends Record(Kind.IndexInstallation)
    // Only publication pieces link an archive Piece. Revision head metadata carries a string ID and no such link.
    case IndexPiece(installation: IndexId, slot: Int, id: String, piece: Option[PieceId], rank: Option[Int], legacyTie: Boolean, vector: VectorBits,
      body: Value, provenance: Value, segments: Value, postings: PostingEvidence) extends Record(Kind.IndexPiece)
    case AdmissionAccount(namespace: String, account: String) extends Record(Kind.AdmissionAccount)
    case AdmissionMember(namespace: String, account: String, group: String) extends Record(Kind.AdmissionMember)
    case IndexOmission(namespace: String, session: UUID, candidate: UUID, attempt: Int, binding: OmissionBinding,
      reason: Omission, receipt: OmissionReceipt) extends Record(Kind.IndexOmission)
    case ValueBlock(parent: Key, field: ValueField, offset: Long, bytes: Bytes) extends Record(Kind.ValueBlock)
    // Derived only by validating this exact record. Not a product field or serialized state.
    // Account fingerprints are mutable: their encoding must never use this cache.
    @transient @volatile private var immutableFrame: Bytes = null
    @transient private lazy val frameLock = new AnyRef
    private[Manifest] final def frame(retainUpTo: Long): Bytes = this match {
      case _: Record.Account => validatedFrame(this)
      case _ =>
        val cached = immutableFrame
        if (cached ne null) cached
        else if (retainUpTo <= 0) validatedFrame(this)
        else frameLock.synchronized {
          val found = immutableFrame
          if (found ne null) found
          else {
            val bytes = validatedFrame(this)
            if (bytes.size <= retainUpTo) immutableFrame = bytes
            bytes
          }
        }
    }
    final override def toString: String = s"Record($kind,<redacted>)"
  }

  /** Component values are typed before ordering; length prefixes never participate in key ordering. */
  enum Part {
    case Num(value: Long)
    case Text(value: String)
    case Id(value: UUID)
    case Hash(value: Digest)
    case Archive(value: ArchiveOrigin)
    case OptionalNum(value: Option[Int])
    case OptionalId(value: Option[UUID])
    case Parent(value: Key)
    case Subject(value: IndexSubject)
  }
  final case class Key(kind: Kind, parts: Vector[Part]) {
    override def toString: String = s"Key($kind,<redacted>)"
  }
  private object Keys {
    import Part.*
    def origin(id: ArchiveOrigin): Vector[Part] = Vector(Archive(id))
    def file(id: FileId): Vector[Part] = origin(id.origin) :+ Num(id.file)
    def rev(id: RevisionId): Vector[Part] = Vector(Id(id.session), Num(id.revision))
    def run(id: Run): Vector[Part] = Vector(Id(id.job), Id(id.run))
    def checkpoint(id: CheckpointId): Vector[Part] = run(id.run) ++ Vector(Num(id.stage.ordinal), Num(id.window), Num(id.part))
    def window(id: AttemptWindow): Vector[Part] = run(id.run) ++ Vector(Num(id.retry), Num(id.window))
    def generation(id: GenerationId): Vector[Part] = Vector(Id(id.session), Id(id.id))
    def piece(id: PieceId): Vector[Part] = Vector(Id(id.origin), Num(id.ordinal), Id(id.id))
    def index(id: IndexId): Vector[Part] = Vector(Text(id.namespace), Id(id.session), Subject(id.subject), Text(id.version))
  }
  def key(row: Record): Key = {
    import Part.*
    import Keys.*
    val parts = row match {
      case r: Record.User => Vector(Text(r.id))
      case r: Record.Group => Vector(Id(r.id))
      case r: Record.Member => Vector(Id(r.group), Text(r.user))
      case r: Record.Invite => Vector(Id(r.id))
      case r: Record.Mutation => Vector(Text(r.owner), Id(r.request))
      case _: Record.Epochs => Vector.empty
      case r: Record.Account => Vector(Hash(Digest(r.account.fingerprint.toVector)))
      case r: Record.Adoption => Vector(Text(r.namespace), Num(r.position))
      case r: Record.Space => Vector(Text(r.id))
      case r: Record.Profile => Vector(Text(r.id))
      case r: Record.OwnerTarget => Vector(Text(r.owner))
      case r: Record.SpaceChange => Vector(Num(r.id))
      case r: Record.Source => Vector(Id(r.session))
      case r: Record.Revision => rev(r.id)
      case r: Record.Origin => origin(r.id)
      case r: Record.Message => origin(r.origin) :+ Num(r.position)
      case r: Record.RecordKey => origin(r.origin) ++ Vector(Num(r.index), Hash(r.digest))
      case r: Record.RevisionFile => rev(r.revision) :+ Num(r.file)
      case r: Record.File => file(r.id)
      case r: Record.FileBlock => file(r.file) :+ Num(r.offset)
      case r: Record.FileExtent => file(r.file) :+ Num(r.offset)
      case r: Record.IngestReceipt => Vector(Text(r.owner), Text(r.sourceKey), Id(r.request))
      case r: Record.TerminalUpload => Vector(Id(r.upload))
      case r: Record.UploadPart => Vector(Id(r.upload), Num(r.position))
      case r: Record.Job => Vector(Id(r.job))
      case r: Record.Collector => Vector(Text(r.owner), Text(r.collector))
      case r: Record.CohortRequest => Vector(Text(r.owner), Id(r.request))
      case r: Record.CohortMember => Vector(Text(r.owner), Id(r.request), Id(r.session))
      case r: Record.Continuation => run(r.run)
      case r: Record.Checkpoint => checkpoint(r.id)
      case r: Record.CheckpointRef => checkpoint(r.id)
      case r: Record.Attempt => window(r.window) :+ Num(r.attempt)
      case r: Record.Partial => window(r.window)
      case r: Record.ActiveChain => window(r.window)
      case r: Record.StagedGeneration => Vector(Id(r.generation))
      case r: Record.Generation => generation(r.id)
      case r: Record.Interval => Vector(Id(r.lineage), Num(r.segment.ordinal), OptionalNum(r.since), OptionalId(r.stagedBy), Num(r.lo.major), Num(r.lo.minor))
      case r: Record.Passage => Vector(Id(r.origin), Num(r.position), Id(r.id))
      case r: Record.Span => Vector(Id(r.origin), Id(r.passage), Num(r.position))
      case r: Record.Context => Vector(Id(r.origin), Num(r.position))
      case r: Record.Piece => piece(r.id)
      case r: Record.PieceLink => Vector(Id(r.origin), Id(r.id))
      case r: Record.PublicationTag => Vector(Id(r.generation), Text(r.tag))
      case r: Record.LineageTag => Vector(Id(r.lineage), Text(r.tag))
      case r: Record.TagDelta => Vector(Id(r.generation), Text(r.tag))
      case r: Record.IndexExpectation => Vector(Text(r.namespace), Id(r.session))
      case r: Record.IndexInstallation => index(r.id)
      case r: Record.IndexPiece => index(r.installation) ++ Vector(Num(r.slot), Text(r.id))
      case r: Record.AdmissionAccount => Vector(Text(r.namespace), Text(r.account))
      case r: Record.AdmissionMember => Vector(Text(r.namespace), Text(r.account), Text(r.group))
      case r: Record.IndexOmission => Vector(Text(r.namespace), Id(r.session), Id(r.candidate), Num(r.attempt))
      case r: Record.ValueBlock => Vector(Parent(r.parent), Num(r.field.ordinal), Num(r.offset))
    }
    Key(row.kind, parts)
  }

  def utf8(s: String): Bytes = try {
    val buffer = UTF_8.newEncoder().encode(CharBuffer.wrap(s))
    val bytes = new Array[Byte](buffer.remaining()); buffer.get(bytes); bytes.toVector
  } catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord) }
  private def text(bytes: Bytes): String = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toArray)).toString
  private def unsigned(a: Bytes, b: Bytes): Int = {
    val n = math.min(a.size, b.size)
    var i = 0
    while (i < n) {
      val cmp = Integer.compare(a(i) & 255, b(i) & 255)
      if (cmp != 0) return cmp
      i += 1
    }
    Integer.compare(a.size, b.size)
  }
  val textOrder: Ordering[String] = (a, b) => if (a == b) 0 else unsigned(utf8(a), utf8(b))
  private val idOrder: Ordering[UUID] = (a, b) => {
    val high = java.lang.Long.compareUnsigned(a.getMostSignificantBits, b.getMostSignificantBits)
    if (high != 0) high else java.lang.Long.compareUnsigned(a.getLeastSignificantBits, b.getLeastSignificantBits)
  }
  private def first(a: Int, b: => Int): Int = if (a != 0) a else b
  private def partTag(p: Part): Int = p match {
    case _: Part.Num => 1
    case _: Part.Text => 2
    case _: Part.Id => 3
    case _: Part.Hash => 4
    case _: Part.Archive => 5
    case _: Part.OptionalNum => 6
    case _: Part.OptionalId => 7
    case _: Part.Parent => 8
    case _: Part.Subject => 9
  }
  private val partOrder: Ordering[Part] = (a, b) => (a, b) match {
    case (Part.Num(l), Part.Num(r)) => java.lang.Long.compare(l, r)
    case (Part.Text(l), Part.Text(r)) => textOrder.compare(l, r)
    case (Part.Id(l), Part.Id(r)) => idOrder.compare(l, r)
    case (Part.Hash(l), Part.Hash(r)) => unsigned(l.bytes, r.bytes)
    case (Part.Archive(ArchiveOrigin.Epoch(l)), Part.Archive(ArchiveOrigin.Epoch(r))) => idOrder.compare(l, r)
    case (Part.Archive(ArchiveOrigin.Legacy(l)), Part.Archive(ArchiveOrigin.Legacy(r))) =>
      first(idOrder.compare(l.session, r.session), Integer.compare(l.revision, r.revision))
    case (Part.Archive(_: ArchiveOrigin.Epoch), Part.Archive(_: ArchiveOrigin.Legacy)) => -1
    case (Part.Archive(_: ArchiveOrigin.Legacy), Part.Archive(_: ArchiveOrigin.Epoch)) => 1
    case (Part.OptionalNum(l), Part.OptionalNum(r)) => Ordering.Option[Int].compare(l, r)
    case (Part.OptionalId(l), Part.OptionalId(r)) => Ordering.Option[UUID](using idOrder).compare(l, r)
    case (Part.Parent(l), Part.Parent(r)) => keyOrder.compare(l, r)
    case (Part.Subject(IndexSubject.Head(l)), Part.Subject(IndexSubject.Head(r))) => Integer.compare(l, r)
    case (Part.Subject(IndexSubject.Publication(l)), Part.Subject(IndexSubject.Publication(r))) => idOrder.compare(l, r)
    case (Part.Subject(_: IndexSubject.Head), Part.Subject(_: IndexSubject.Publication)) => -1
    case (Part.Subject(_: IndexSubject.Publication), Part.Subject(_: IndexSubject.Head)) => 1
    case _ => Integer.compare(partTag(a), partTag(b))
  }
  val keyOrder: Ordering[Key] = (a, b) => first(Integer.compare(a.kind.id, b.kind.id), {
    val n = math.min(a.parts.size, b.parts.size)
    var i = 0; var order = 0
    while (i < n && order == 0) { order = partOrder.compare(a.parts(i), b.parts(i)); i += 1 }
    first(order, Integer.compare(a.parts.size, b.parts.size))
  })

  private def shape(kind: Kind): String = kind match {
    case Kind.User | Kind.Space | Kind.Profile | Kind.OwnerTarget => "t"
    case Kind.Group | Kind.Invite | Kind.Source | Kind.TerminalUpload | Kind.Job | Kind.StagedGeneration => "i"
    case Kind.Member | Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta => "it"
    case Kind.Mutation | Kind.CohortRequest | Kind.IndexExpectation => "ti"
    case Kind.Epochs => ""
    case Kind.Fingerprint | Kind.BrowserSession | Kind.Token | Kind.ImperativeUser | Kind.Enrollment | Kind.Preference => "h"
    case Kind.Adoption => "tn"
    case Kind.SpaceChange => "n"
    case Kind.Revision | Kind.UploadPart | Kind.Context => "in"
    case Kind.Origin => "a"
    case Kind.Message | Kind.File => "an"
    case Kind.RecordKey => "anh"
    case Kind.RevisionFile => "inn"
    case Kind.FileBlock | Kind.FileExtent => "ann"
    case Kind.IngestReceipt => "tti"
    case Kind.Collector | Kind.AdmissionAccount => "tt"
    case Kind.CohortMember => "tii"
    case Kind.Continuation | Kind.Generation | Kind.PieceLink => "ii"
    case Kind.Checkpoint | Kind.CheckpointRef | Kind.Attempt => "iinnn"
    case Kind.Partial | Kind.ActiveChain => "iinn"
    case Kind.Interval => "inNInn"
    case Kind.Passage | Kind.Piece => "ini"
    case Kind.Span => "iin"
    case Kind.IndexInstallation => "tist"
    case Kind.IndexPiece => "tistnt"
    case Kind.IndexOmission => "tiin"
    case Kind.AdmissionMember => "ttt"
    case Kind.ValueBlock => "pnn"
  }
  private def checkKey(key: Key): Unit = {
    demand(shape(key.kind) == key.parts.map(p => " ntihaNIps".charAt(partTag(p))).mkString, Refusal.InvalidRecord, Some(key.kind))
    key.parts.foreach {
      case Part.Parent(parent) =>
        demand(parent.kind != Kind.ValueBlock && parent.kind.accountKind.isEmpty, Refusal.InvalidRecord, Some(key.kind))
        checkKey(parent)
      case _ => ()
    }
    if (key.kind == Kind.ValueBlock) {
      val field = key.parts(1).asInstanceOf[Part.Num].value
      demand(field >= 0 && field < ValueField.values.length, Refusal.InvalidRecord, Some(key.kind))
    }
  }

  private def binary(write: Wire => Unit): Bytes = {
    val out = new ByteArrayOutputStream()
    write(new Wire(new DataOutputStream(out)))
    out.toByteArray.toVector
  }
  private def sha(): MessageDigest = MessageDigest.getInstance("SHA-256")
  private def plain(value: BigDecimal): String = if (value.signum == 0) "0" else value.bigDecimal.stripTrailingZeros.toPlainString
  private val printer = Printer.noSpaces.copy(escapeNonAscii = false)
  def canonicalJson(value: Json): Bytes = {
    val out = new java.lang.StringBuilder()
    def string(s: String): Unit = { out.append(printer.print(Json.fromString(s))); () }
    def loop(j: Json): Unit = j.fold(
      { out.append("null"); () },
      b => { out.append(if (b) "true" else "false"); () },
      n => { out.append(plain(n.toBigDecimal.getOrElse(throw TransferFailure(Refusal.InvalidRecord)))); () },
      string,
      as => { out.append('['); as.zipWithIndex.foreach { (v, i) => if (i > 0) out.append(','); loop(v) }; out.append(']'); () },
      obj => { out.append('{'); obj.toVector.sortBy(_._1)(using textOrder).zipWithIndex.foreach { case ((k, v), i) =>
        if (i > 0) out.append(','); string(k); out.append(':'); loop(v)
      }; out.append('}'); () }
    )
    loop(value)
    utf8(out.toString)
  }

  /** All scalar numbers are big endian; option 0/1 is not an empty string or zero. UUIDs and SHA-256 are fixed width.
    * Strings and octets have a 32-bit byte length; sequences have a 32-bit element count. Closed sums have byte tags. */
  private class Wire(out: DataOutputStream) {
    def byte(n: Int): Unit = out.writeByte(n)
    def int(n: Int): Unit = out.writeInt(n)
    def long(n: Long): Unit = out.writeLong(n)
    def flag(b: Boolean): Unit = byte(if (b) 1 else 0)
    def raw(b: Bytes): Unit = out.write(b.toArray)
    def bytes(b: Bytes): Unit = { int(b.size); raw(b) }
    def text(s: String): Unit = bytes(utf8(s))
    def uuid(id: UUID): Unit = { long(id.getMostSignificantBits); long(id.getLeastSignificantBits) }
    def instant(t: Instant): Unit = { long(t.getEpochSecond); int(t.getNano) }
    def digest(d: Digest): Unit = raw(d.bytes)
    def opt[A](v: Option[A])(put: A => Unit): Unit = { flag(v.isDefined); v.foreach(put) }
    def seq[A](v: Vector[A])(put: A => Unit): Unit = { int(v.size); v.foreach(put) }
    def strings(v: Vector[String]): Unit = {
      val ordered = v.sorted(using textOrder)
      demand(ordered.distinct.size == ordered.size, Refusal.Duplicate)
      seq(ordered)(text)
    }
    def root(r: RootBinding): Unit = bytes(r.encode.toVector)
    def placement(p: Placement): Unit = p match {
      case Placement.Store => byte(0)
      case Placement.Files(r) => byte(1); root(r)
    }
    def revision(id: RevisionId): Unit = { uuid(id.session); int(id.revision) }
    def archive(id: ArchiveOrigin): Unit = id match {
      case ArchiveOrigin.Epoch(e) => byte(0); uuid(e)
      case ArchiveOrigin.Legacy(r) => byte(1); revision(r)
    }
    def file(id: FileId): Unit = { archive(id.origin); int(id.file) }
    def run(id: Run): Unit = { uuid(id.job); uuid(id.run) }
    def checkpoint(id: CheckpointId): Unit = { run(id.run); byte(id.stage.ordinal); int(id.window); int(id.part) }
    def piece(id: PieceId): Unit = { uuid(id.origin); int(id.ordinal); uuid(id.id) }
    def subject(s: IndexSubject): Unit = s match {
      case IndexSubject.Head(r) => byte(0); int(r)
      case IndexSubject.Publication(g) => byte(1); uuid(g)
    }
    def index(id: IndexId): Unit = { text(id.namespace); uuid(id.session); subject(id.subject); text(id.version) }
    def life(l: IndexLife): Unit = { long(l.epoch); flag(l.live) }
    def logicalPin(p: LogicalPin): Unit = { text(p.version); opt(p.publication)(uuid); opt(p.descriptionDigest)(digest) }
    def omissionBinding(b: OmissionBinding): Unit = {
      b.origin match {
        case PreparationOrigin.PublishedFill => byte(0)
        case PreparationOrigin.Claimed(r, fence) => byte(1); run(r); long(fence)
      }
      text(b.owner); revision(b.revision); uuid(b.revisionBinding); text(b.profile); long(b.targetEpoch); long(b.indexingEpoch)
      opt(b.previousPublication)(uuid); int(b.pieceCount)
      opt(b.indexed) { i =>
        life(i.life); opt(i.expected)(logicalPin); byte(i.form.ordinal); text(i.version); digest(i.digest)
        int(i.pairCount); digest(i.pairDigest); opt(i.carryParent)(logicalPin)
      }
    }
    def omissionReceipt(r: OmissionReceipt): Unit = {
      opt(r.detached)(d => { life(d.life); opt(d.pin)(logicalPin) }); life(r.remaining)
    }
    def ref(v: ValueRef): Unit = { long(v.length); digest(v.sha256) }
    def value(v: Value): Unit = v match {
      case Value.Opaque(b) =>
        demand(b.size <= BlockBytes, Refusal.Limit); byte(0); bytes(b)
      case Value.SemanticJson(j) =>
        val b = canonicalJson(j); demand(b.size <= BlockBytes, Refusal.Limit); byte(1); bytes(b)
      case Value.Blocked(f, r) =>
        demand(r.length > BlockBytes, Refusal.InvalidRecord); byte(2); byte(f.ordinal); ref(r)
    }
    def vector(v: VectorBits): Unit = v match {
      case VectorBits.Absent => byte(0)
      case VectorBits.Present(width, words) =>
        demand(width > 0 && width == words.size, Refusal.InvalidRecord); byte(1); int(width); words.foreach(int)
    }
    def prefix(p: Prefix): Unit = {
      int(p.messageCount); int(p.recordCount); long(p.rawBytes); long(p.messageBytes); long(p.fragmentCount)
      bytes(p.rawState); digest(p.messageChain); opt(p.messageTime)(instant)
    }
    def lineage(l: Lineage): Unit = {
      uuid(l.id); int(l.version); opt(l.parent)(uuid); opt(l.lastWindow)(int); opt(l.cut)(value); long(l.pieces)
    }
    def position(p: Position): Unit = { int(p.major); long(p.minor) }
    def span(s: SpanBytes): Unit = { text(s.messageId); int(s.position); int(s.start); int(s.end) }
    def description(d: Description): Unit = {
      flag(d.eligible); flag(d.archived); opt(d.expiresAt)(t => text(plain(t))); strings(d.audience)
      int(d.pairCount); value(d.attributes); digest(d.digest)
    }
    def indexBinding(b: IndexBinding): Unit = {
      revision(b.revision); uuid(b.revisionBinding); long(b.targetEpoch); long(b.indexingEpoch); opt(b.previous)(index)
      opt(b.resumed)(run); opt(b.fence)(long); int(b.appended); opt(b.appendedDigest)(digest); int(b.checked)
    }
    def indexPolicy(p: IndexPolicy): Unit = p match {
      case IndexPolicy.Absent => byte(0)
      case IndexPolicy.Install => byte(1)
      case IndexPolicy.Held(why) => byte(2); byte(why.ordinal)
      case IndexPolicy.MetadataOnly(why) => byte(3); byte(why.ordinal)
    }
    def postings(p: PostingEvidence): Unit = {
      text(p.owner); uuid(p.session); subject(p.origin); text(p.chunk); long(p.terms); long(p.occurrences); digest(p.digest)
    }
    def objectId(id: ObjectId): Unit = { long(id.high); long(id.low) }
    def part(p: Part): Unit = {
      byte(partTag(p))
      p match {
        case Part.Num(v) => long(v)
        case Part.Text(v) => text(v)
        case Part.Id(v) => uuid(v)
        case Part.Hash(v) => digest(v)
        case Part.Archive(v) => archive(v)
        case Part.OptionalNum(v) => opt(v)(int)
        case Part.OptionalId(v) => opt(v)(uuid)
        case Part.Parent(v) => bytes(encodeKey(v))
        case Part.Subject(v) => subject(v)
      }
    }
  }

  /** Record frame: bytes(u32 kind ID), bytes(encoded key), bytes(payload). An account row contributes exactly one
    * fingerprint in its key and an empty payload. Its canonical byte count is NOT the account's data/write cost. */
  def encodeKey(key: Key): Bytes = {
    checkKey(key)
    binary { w => w.int(key.kind.id); w.seq(key.parts)(w.part) }
  }

  def encode(row: Record): Bytes = row.frame(Long.MaxValue)

  private def validatedFrame(row: Record): Bytes = binary { w =>
    values(row).foreach { (field, value) =>
      val actual = value match {
        case _: Value.Opaque => ValueForm.Opaque
        case _: Value.SemanticJson => ValueForm.SemanticJson
        case Value.Blocked(form, _) => form
      }
      demand(valueForm(row.kind, field) == actual, Refusal.InvalidRecord, Some(row.kind))
    }
    w.bytes(binary(_.int(row.kind.id)))
    w.bytes(encodeKey(key(row)))
    w.bytes(binary(p => payload(row, p)))
  }

  private def payload(row: Record, w: Wire): Unit = row match {
    case r: Record.User => w.text(r.login); w.flag(r.enabled); w.text(r.credentialIdentity)
    case r: Record.Group => w.text(r.owner); w.text(r.name)
    case _: Record.Member => ()
    case r: Record.Invite => w.uuid(r.group); w.text(r.target); w.instant(r.expires); w.flag(r.accepted)
    case r: Record.Mutation => w.text(r.digest); w.value(r.result); w.opt(r.token)(w.uuid)
    case r: Record.Epochs => w.long(r.security); w.long(r.indexing)
    case _: Record.Account => ()
    case r: Record.Adoption => w.text(r.id); w.value(r.document); w.flag(r.reported); w.instant(r.adoptedAt)
    case r: Record.Space => w.int(r.width); w.value(r.descriptor)
    case r: Record.Profile => w.text(r.space); w.text(r.policy); w.value(r.descriptor)
    case r: Record.OwnerTarget => w.text(r.profile); w.long(r.epoch)
    case r: Record.SpaceChange =>
      w.instant(r.changedAt); w.text(r.profile); w.text(r.space); w.int(r.earlierProfiles); w.int(r.owners); w.int(r.jobsEnded)
      w.int(r.jobsQueued); w.int(r.failuresCarried); w.int(r.runsContinued); w.int(r.chainsDropped)
    case r: Record.Source => w.text(r.owner); w.text(r.sourceKey); w.int(r.revision); w.opt(r.published)(w.uuid); w.flag(r.tombstone)
    case r: Record.Revision =>
      w.uuid(r.binding); w.archive(r.origin); w.opt(r.digest)(w.text); w.value(r.envelope); w.opt(r.prefix)(w.prefix)
      w.int(r.messages); w.int(r.files)
    case r: Record.Origin => w.uuid(r.session); w.opt(r.rawPath)(w.text); w.int(r.messageEnd); w.int(r.recordEnd)
    case r: Record.Message => w.text(r.id); w.value(r.message)
    case _: Record.RecordKey => ()
    case r: Record.RevisionFile => w.file(r.origin); w.text(r.path); w.ref(r.prefix)
    case r: Record.File => w.ref(r.length)
    case r: Record.FileBlock =>
      checkBlock(r.offset, r.bytes, r.kind); w.bytes(r.bytes)
    case r: Record.FileExtent =>
      demand(r.length > 0 && r.offset >= 0 && r.objectOffset >= 0 && r.length <= Long.MaxValue - r.offset &&
        r.length <= Long.MaxValue - r.objectOffset, Refusal.InvalidBytes, Some(r.kind))
      w.objectId(r.objectId); w.long(r.objectOffset); w.long(r.length); w.digest(r.sha256); w.root(r.root)
    case r: Record.IngestReceipt => w.text(r.digest); w.value(r.result)
    case r: Record.TerminalUpload =>
      w.text(r.owner); w.text(r.sourceKey); w.uuid(r.request); w.int(r.attempt); w.uuid(r.session); w.uuid(r.epoch)
      w.flag(r.append); w.value(r.declaration); w.text(r.declarationDigest); w.int(r.base.messageCount); w.long(r.base.rawBytes)
      w.int(r.base.recordCount); w.long(r.base.messageBytes); w.long(r.base.fragmentCount); w.prefix(r.end)
      w.int(r.parts); w.int(r.maxRecordIndex); w.byte(r.terminal.ordinal); w.opt(r.receipt)(w.value); w.opt(r.failure)(w.text)
      w.instant(r.expiresAt); w.instant(r.terminalAt)
    case r: Record.UploadPart => w.text(r.sha256); w.int(r.messageEnd); w.long(r.rawEnd); w.int(r.recordEnd)
    case r: Record.Job =>
      w.revision(r.revision); w.text(r.profile); w.uuid(r.run); w.byte(r.state.ordinal); w.int(r.attempts); w.long(r.fence)
      w.opt(r.holdUntil)(w.instant); w.opt(r.error)(w.text); w.opt(r.failureStage)(w.text); w.int(r.completedWindows)
      w.opt(r.totalWindows)(w.int); w.long(r.retryEpoch); w.int(r.transientFailures); w.opt(r.transientRange)(w.int)
      w.long(r.indexingEpoch); w.opt(r.waitingSince)(w.instant); w.opt(r.bulk)(w.flag)
    case r: Record.Collector => w.long(r.sequence); w.value(r.report); w.instant(r.receivedAt)
    case r: Record.CohortRequest => w.text(r.targetProfile); w.text(r.selectionHash); w.value(r.result); w.instant(r.createdAt)
    case r: Record.CohortMember =>
      w.int(r.revision); w.run(r.run); w.long(r.targetEpoch); w.opt(r.previous)(w.uuid); w.opt(r.completed)(w.uuid); w.opt(r.retirement)(w.uuid)
    case r: Record.Continuation => w.run(r.ended)
    case r: Record.Checkpoint =>
      w.text(r.inputHash); w.text(r.outputHash); w.opt(r.contentHash)(w.text); w.value(r.payload)
    case r: Record.CheckpointRef => w.checkpoint(r.source); w.text(r.inputHash); w.text(r.outputHash)
    case r: Record.Attempt =>
      w.text(r.inputHash); w.long(r.fence); w.opt(r.rejection)(w.text); w.opt(r.acceptedContinuations)(w.int)
      w.opt(r.continuedKeptHash)(w.text); w.opt(r.chain)(w.uuid)
    case r: Record.Partial =>
      w.text(r.profile); w.text(r.contentHash); w.text(r.inputHash); w.int(r.attempt); w.int(r.windowFragments); w.int(r.coveredFragments)
      w.int(r.continuations); w.seq(r.stops)(w.int); w.uuid(r.chain); w.text(r.format); w.value(r.kept); w.text(r.keptHash)
    case r: Record.ActiveChain => w.opt(r.chain)(w.uuid)
    case r: Record.StagedGeneration => w.run(r.run); w.byte(r.phase.ordinal); w.value(r.resume)
    case r: Record.Generation =>
      w.int(r.revision); w.text(r.profile); w.opt(r.format)(w.text); w.long(r.passageCount); w.flag(r.retired); w.opt(r.run)(w.uuid); w.opt(r.lineage)(w.lineage)
    case r: Record.Interval => w.uuid(r.origin); w.opt(r.until)(w.int); w.position(r.hi)
    case r: Record.Passage => w.value(r.initialSummary); w.value(r.payload); w.long(r.spanCount)
    case r: Record.Span => w.span(r.bytes)
    case r: Record.Context => w.span(r.bytes)
    case r: Record.Piece => w.value(r.payload); w.vector(r.vector); w.opt(r.legacySearch)(s => { w.opt(s.rank)(w.int); w.vector(s.vector); w.postings(s.postings) })
    case r: Record.PieceLink => w.int(r.position); w.int(r.passageOrdinal)
    case _: Record.PublicationTag => ()
    case r: Record.LineageTag => w.long(r.pieces)
    case r: Record.TagDelta => w.long(r.delta)
    case r: Record.IndexExpectation =>
      w.long(r.incarnation); w.flag(r.live); w.opt(r.owner)(w.text); w.opt(r.publication)(w.uuid); w.opt(r.profile)(w.text)
      w.indexPolicy(r.policy); w.opt(r.installation)(w.index); w.opt(r.description)(w.description)
    case r: Record.IndexInstallation =>
      val validMode = r.id.subject match {
        case IndexSubject.Head(revision) => r.id.version == revision.toString && r.vectorForm.isEmpty && r.profile.isEmpty &&
          r.space.isEmpty && r.state == InstallationState.Installed
        case _: IndexSubject.Publication => r.vectorForm.nonEmpty && r.profile.nonEmpty && r.space.nonEmpty
      }
      demand(validMode, Refusal.InvalidRecord, Some(r.kind))
      w.long(r.incarnation); w.opt(r.profile)(w.text); w.opt(r.space)(w.text); w.strings(r.owners); w.opt(r.admissionOwner)(w.text)
      w.byte(r.state.ordinal); w.int(r.pieceCount); w.digest(r.projectionDigest); w.description(r.description); w.opt(r.binding)(w.indexBinding)
      w.text(r.rule.name); w.int(r.rule.revision); w.text(r.rule.specSha256); w.opt(r.vectorForm)(f => w.byte(f.ordinal))
    case r: Record.IndexPiece =>
      val validOrigin = r.installation.subject match {
        case IndexSubject.Head(revision) => r.piece.isEmpty && r.rank.isEmpty && !r.legacyTie && r.vector == VectorBits.Absent &&
          r.postings.origin == IndexSubject.Head(revision)
        case _: IndexSubject.Publication => r.piece.exists(p => p.id.toString == r.id && r.postings.origin == IndexSubject.Publication(p.origin))
      }
      demand(validOrigin && r.postings.chunk == r.id && r.postings.session == r.installation.session, Refusal.InvalidPosting, Some(r.kind))
      w.opt(r.piece)(w.piece); w.opt(r.rank)(w.int); w.flag(r.legacyTie); w.vector(r.vector); w.value(r.body); w.value(r.provenance)
      w.value(r.segments); w.postings(r.postings)
    case _: Record.AdmissionAccount | _: Record.AdmissionMember => ()
    case r: Record.IndexOmission =>
      demand(r.attempt > 0 && r.binding.revision.session == r.session && r.receipt.detached.forall { d =>
        d.life.live && !r.receipt.remaining.live && d.life.epoch < Long.MaxValue && r.receipt.remaining.epoch == d.life.epoch + 1
      }, Refusal.InvalidRecord, Some(r.kind))
      w.omissionBinding(r.binding); w.byte(r.reason.ordinal); w.omissionReceipt(r.receipt)
    case r: Record.ValueBlock =>
      checkBlock(r.offset, r.bytes, r.kind); w.bytes(r.bytes)
  }

  /** The native column's representation is irrelevant except where exact bytes are product data. Adoption
    * document text, initial summaries, checkpoint lexemes and retrieval bodies are exact. JSON objects/arrays
    * everywhere else (including retrieval attributes, provenance and ordered segments) are semantic. */
  def valueForm(kind: Kind, field: ValueField): ValueForm = {
    import ValueField.*
    (kind, field) match {
      case (Kind.Adoption, Document) | (Kind.Passage, Summary) | (Kind.Checkpoint, Payload) | (Kind.IndexPiece, Body) => ValueForm.Opaque
      case (Kind.Mutation | Kind.IngestReceipt | Kind.CohortRequest, Result) |
          (Kind.Space | Kind.Profile, Descriptor) | (Kind.Revision, Envelope) | (Kind.Message, Message) |
          (Kind.TerminalUpload, Declaration | Receipt) | (Kind.Collector, Report) | (Kind.StagedGeneration, Resume) |
          (Kind.Generation, Cut) | (Kind.Passage | Kind.Piece, Payload) | (Kind.Partial, Kept) |
          (Kind.IndexExpectation | Kind.IndexInstallation, Attributes) | (Kind.IndexPiece, Provenance | Segments) => ValueForm.SemanticJson
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
  }

  /** Block discovery is typed; bytes are read by (parent key, field, offset), never by a native blob name. */
  def values(row: Record): Vector[(ValueField, Value)] = {
    import ValueField.*
    row match {
      case r: Record.Mutation => Vector(Result -> r.result)
      case r: Record.Adoption => Vector(Document -> r.document)
      case r: Record.Space => Vector(Descriptor -> r.descriptor)
      case r: Record.Profile => Vector(Descriptor -> r.descriptor)
      case r: Record.Revision => Vector(Envelope -> r.envelope)
      case r: Record.Message => Vector(Message -> r.message)
      case r: Record.IngestReceipt => Vector(Result -> r.result)
      case r: Record.TerminalUpload => Vector(Declaration -> r.declaration) ++ r.receipt.map(Receipt -> _)
      case r: Record.Collector => Vector(Report -> r.report)
      case r: Record.CohortRequest => Vector(Result -> r.result)
      case r: Record.Checkpoint => Vector(Payload -> r.payload)
      case r: Record.Partial => Vector(Kept -> r.kept)
      case r: Record.StagedGeneration => Vector(Resume -> r.resume)
      case r: Record.Generation => r.lineage.flatMap(_.cut).map(Cut -> _).toVector
      case r: Record.Passage => Vector(Summary -> r.initialSummary, Payload -> r.payload)
      case r: Record.Piece => Vector(Payload -> r.payload)
      case r: Record.IndexExpectation => r.description.map(d => Attributes -> d.attributes).toVector
      case r: Record.IndexInstallation => Vector(Attributes -> r.description.attributes)
      case r: Record.IndexPiece => Vector(Body -> r.body, Provenance -> r.provenance, Segments -> r.segments)
      case _ => Vector.empty
    }
  }

  /** Strong closure references. Historical identity-only fields (e.g. revoked token attribution, retired/purged
    * receipt identities, continuation to a missing ended job) are not existence assertions. A generation origin is
    * globally unique, but paged within its session; links historically identify a piece by the origin and chunk id. */
  enum Link {
    case Exact(key: Key)
    case Generation(id: UUID)
    case PassageAt(origin: UUID, position: Int)
    case PassageId(origin: UUID, id: UUID)
    case PieceId(origin: UUID, id: UUID)
  }
  def links(row: Record): Vector[Link] = {
    import Part.*
    import Keys.*
    def exact(kind: Kind, parts: Part*): Link = Link.Exact(Key(kind, parts.toVector))
    def user(id: String): Link = exact(Kind.User, Text(id))
    def src(id: UUID): Link = exact(Kind.Source, Id(id))
    def job(id: Run): Link = exact(Kind.Job, Id(id.job))
    def revision(id: RevisionId): Link = Link.Exact(Key(Kind.Revision, rev(id)))
    def arch(id: ArchiveOrigin): Link = Link.Exact(Key(Kind.Origin, origin(id)))
    def installation(id: IndexId): Link = Link.Exact(Key(Kind.IndexInstallation, index(id)))
    row match {
      case r: Record.Group => Vector(user(r.owner))
      case r: Record.Member => Vector(exact(Kind.Group, Id(r.group)), user(r.user))
      case r: Record.Invite => Vector(exact(Kind.Group, Id(r.group)), user(r.target))
      case r: Record.Mutation => Vector(user(r.owner))
      case r: Record.Profile => Vector(exact(Kind.Space, Text(r.space)))
      case r: Record.OwnerTarget => Vector(user(r.owner), exact(Kind.Profile, Text(r.profile)))
      case r: Record.Source => Vector(user(r.owner)) ++ r.published.map(g => Link.Exact(Key(Kind.Generation, generation(GenerationId(r.session, g))))) ++
        Option.when(!r.tombstone && r.revision > 0)(revision(RevisionId(r.session, r.revision)))
      case r: Record.Revision => Vector(src(r.id.session), arch(r.origin))
      case r: Record.Origin => Vector(src(r.session))
      case r: Record.Message => Vector(arch(r.origin))
      case r: Record.RecordKey => Vector(arch(r.origin))
      case r: Record.RevisionFile => Vector(revision(r.revision), Link.Exact(Key(Kind.File, file(r.origin))))
      case r: Record.File => Vector(arch(r.id.origin))
      case r: Record.FileBlock => Vector(Link.Exact(Key(Kind.File, file(r.file))))
      case r: Record.FileExtent => Vector(Link.Exact(Key(Kind.File, file(r.file))))
      case r: Record.IngestReceipt => Vector(user(r.owner))
      case r: Record.TerminalUpload => Vector(user(r.owner))
      case r: Record.UploadPart => Vector(exact(Kind.TerminalUpload, Id(r.upload)))
      case r: Record.Job => Vector(revision(r.revision))
      case r: Record.Collector => Vector(user(r.owner))
      case r: Record.CohortRequest => Vector(user(r.owner))
      case r: Record.CohortMember => Vector(exact(Kind.CohortRequest, Text(r.owner), Id(r.request)))
      case r: Record.Continuation => Vector(job(r.run))
      case r: Record.Checkpoint => Vector(job(r.id.run))
      case r: Record.CheckpointRef => Vector(job(r.id.run), Link.Exact(Key(Kind.Checkpoint, checkpoint(r.source))))
      case r: Record.Attempt => Vector(job(r.window.run))
      case r: Record.Partial => Vector(job(r.window.run))
      case r: Record.ActiveChain => Vector(job(r.window.run))
      case r: Record.StagedGeneration => Vector(Link.Generation(r.generation), job(r.run))
      case r: Record.Generation => Vector(src(r.id.session)) ++ Option.when(!r.retired)(revision(RevisionId(r.id.session, r.revision))) ++
        r.lineage.toVector.flatMap(l => Vector(Link.Generation(l.id)) ++ l.parent.map(Link.Generation(_)))
      case r: Record.Interval => Vector(Link.Generation(r.lineage), Link.Generation(r.origin)) ++ r.stagedBy.map(Link.Generation(_))
      case r: Record.Passage => Vector(Link.Generation(r.origin))
      case r: Record.Span => Vector(Link.PassageId(r.origin, r.passage))
      case r: Record.Context => Vector(Link.Generation(r.origin))
      case r: Record.Piece => Vector(Link.Generation(r.id.origin))
      case r: Record.PieceLink => Vector(Link.PieceId(r.origin, r.id), Link.PassageAt(r.origin, r.passageOrdinal))
      case r: Record.PublicationTag => Vector(Link.Generation(r.generation))
      case r: Record.LineageTag => Vector(Link.Generation(r.lineage))
      case r: Record.TagDelta => Vector(Link.Generation(r.generation))
      case r: Record.IndexExpectation => Vector(src(r.session)) ++ r.installation.map(installation)
      case r: Record.IndexInstallation => Vector(r.id.subject match {
        case IndexSubject.Head(number) => revision(RevisionId(r.id.session, number))
        case IndexSubject.Publication(id) => Link.Exact(Key(Kind.Generation, generation(GenerationId(r.id.session, id))))
      }) ++ r.binding.toVector.map(b => revision(b.revision))
      case r: Record.IndexPiece => Vector(installation(r.installation)) ++ r.piece.map(p => Link.Exact(Key(Kind.Piece, piece(p))))
      case r: Record.IndexOmission => Vector(Link.Exact(Key(Kind.Generation, generation(GenerationId(r.session, r.candidate)))),
        revision(r.binding.revision), user(r.binding.owner))
      case r: Record.ValueBlock => Vector(Link.Exact(r.parent))
      case _ => Vector.empty
    }
  }

  private def checkBlock(offset: Long, bytes: Bytes, kind: Kind): Unit =
    demand(offset >= 0 && offset % BlockBytes == 0 && bytes.nonEmpty && bytes.size <= BlockBytes,
      Refusal.InvalidBytes, Some(kind))

  /** A streaming byte check (not a hash of hashes). Feed the exact ordered windows; for store blocks, use `block`.
    * Separate checks cover each origin file, each revision prefix, each external extent, and each blocked value. */
  final class ByteCheck(expected: ValueRef) {
    private val hash = sha()
    private var end = 0L
    private var closed = false
    def offset: Long = end
    def window(at: Long, bytes: Bytes): Unit = {
      demand(!closed && at == end && bytes.nonEmpty && bytes.size <= expected.length - end && bytes.size <= BlockBytes, Refusal.InvalidBytes)
      hash.update(bytes.toArray); end += bytes.size
    }
    def block(at: Long, bytes: Bytes): Unit = {
      demand(bytes.size == math.min(BlockBytes.toLong, expected.length - end), Refusal.InvalidBytes)
      window(at, bytes)
    }
    def finish(): Unit = {
      demand(!closed && end == expected.length, Refusal.InvalidBytes)
      closed = true
      demand(Digest(hash.digest().toVector) == expected.sha256, Refusal.InvalidBytes)
    }
  }

  /** Reference validation for a bounded fixture or one lineage. A native exporter can use indexed anti-joins/sweeps
    * instead. Visible rows may have stagedBy too (028 keeps that provenance after the switch); compare them across
    * those identities if their version lifetimes intersect. Staged rows are compared within their own candidate. */
  def validateIntervals(rows: Iterable[Record.Interval]): Unit = {
    import scala.math.Ordered.orderingToOrdered
    val keys = scala.collection.mutable.HashSet.empty[Key]
    rows.foreach { r =>
      demand(keys.add(key(r)), Refusal.Duplicate, Some(Kind.Interval))
      demand(r.lo < r.hi && r.since.forall(_ >= 0) && r.until.forall(u => r.since.exists(_ < u)) &&
        (r.since.nonEmpty || r.stagedBy.nonEmpty), Refusal.InvalidInterval, Some(Kind.Interval))
    }
    rows.groupBy(r => (r.lineage, r.segment, if (r.since.isEmpty) r.stagedBy else None)).values.foreach { same =>
      val ordered = same.toVector.sortBy(_.lo)
      val active = scala.collection.mutable.ArrayBuffer.empty[Record.Interval]
      ordered.foreach { r =>
        active.filterInPlace(_.hi > r.lo)
        demand(!active.exists { other =>
          r.since.isEmpty || (r.until.forall(_ > other.since.get) && other.until.forall(_ > r.since.get))
        }, Refusal.InvalidInterval, Some(Kind.Interval))
        active += r
      }
    }
  }

  /** Check density on the *logical generation* or the installation, not on the raw origin's retained suffix. */
  def validateDense(kind: Kind, first: Long, count: Long, sortedOrdinals: Iterator[Long]): Unit = {
    var seen = 0L
    sortedOrdinals.foreach { ordinal =>
      demand(seen < count && ordinal == Math.addExact(first, seen), Refusal.InvalidDensity, Some(kind)); seen += 1
    }
    demand(seen == count, Refusal.InvalidDensity, Some(kind))
  }

  final case class Bounds(records: Int, bytes: Long) {
    demand(records > 0 && records <= 256 && bytes > 0 && bytes <= 8L * 1024 * 1024, Refusal.Limit)
  }
  object Bounds { val Production: Bounds = Bounds(256, 8L * 1024 * 1024) }
  enum CursorPosition {
    case Keyset(last: Key)
    case Account(issuer: UUID, position: Bytes)
  }
  /** Persisted cursor is private transfer state, not loggable (library positions can contain stored account keys).
    * Issuer is stable across restart but unique to the store issuing the opaque cursor. */
  final case class Cursor(kind: Kind, snapshot: Digest, position: CursorPosition) {
    def check(expected: Kind, at: Digest): Unit = {
      demand(kind == expected && snapshot == at, Refusal.InvalidCursor, Some(expected))
      position match {
        case CursorPosition.Keyset(last) => demand(last.kind == kind && kind.accountKind.isEmpty, Refusal.InvalidCursor, Some(expected)); checkKey(last)
        case CursorPosition.Account(_, raw) => demand(kind.accountKind.nonEmpty && raw.nonEmpty, Refusal.InvalidCursor, Some(expected))
      }
    }
    def accountPosition(issuer: UUID): Bytes = position match {
      case CursorPosition.Account(owner, raw) if owner == issuer => raw
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }
    override def toString: String = s"Cursor($kind,<redacted>)"
  }
  private final class Input(bytes: Bytes) {
    private val in = new DataInputStream(new ByteArrayInputStream(bytes.toArray))
    def byte(): Int = in.readUnsignedByte()
    def int(): Int = in.readInt()
    def long(): Long = in.readLong()
    def uuid(): UUID = new UUID(long(), long())
    def raw(n: Int): Bytes = {
      demand(n >= 0 && n <= in.available(), Refusal.InvalidCursor)
      val raw = new Array[Byte](n); in.readFully(raw); raw.toVector
    }
    def digest(): Digest = Digest(raw(32))
    def framed(): Bytes = raw(int())
    def optional[A](read: => A): Option[A] = byte() match {
      case 0 => None
      case 1 => Some(read)
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
    def archive(): ArchiveOrigin = byte() match {
      case 0 => ArchiveOrigin.Epoch(uuid())
      case 1 => ArchiveOrigin.Legacy(RevisionId(uuid(), int()))
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
    def subject(): IndexSubject = byte() match {
      case 0 => IndexSubject.Head(int())
      case 1 => IndexSubject.Publication(uuid())
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
    def key(parentAllowed: Boolean): Key = {
      val k = kind(int())
      val n = int()
      demand(n == shape(k).length, Refusal.InvalidCursor)
      val parts = Vector.fill(n) { byte() match {
        case 1 => Part.Num(long())
        case 2 => Part.Text(text(framed()))
        case 3 => Part.Id(uuid())
        case 4 => Part.Hash(digest())
        case 5 => Part.Archive(archive())
        case 6 => Part.OptionalNum(optional(int()))
        case 7 => Part.OptionalId(optional(uuid()))
        case 8 if parentAllowed => Part.Parent(new Input(framed()).key(false))
        case 9 => Part.Subject(subject())
        case _ => throw TransferFailure(Refusal.InvalidCursor)
      }}
      val got = Key(k, parts)
      checkKey(got); end(); got
    }
    def end(): Unit = demand(in.available() == 0, Refusal.InvalidCursor)
  }
  private def kind(id: Int): Kind = Kind.values.find(_.id == id).getOrElse(throw TransferFailure(Refusal.InvalidCursor))
  def encodeCursor(cursor: Cursor): String = {
    cursor.check(cursor.kind, cursor.snapshot)
    Base64.getUrlEncoder.withoutPadding().encodeToString(binary { w =>
      w.byte(CodecVersion); w.int(cursor.kind.id); w.digest(cursor.snapshot)
      cursor.position match {
        case CursorPosition.Keyset(last) => w.byte(0); w.bytes(encodeKey(last))
        case CursorPosition.Account(issuer, position) => w.byte(1); w.uuid(issuer); w.bytes(position)
      }
    }.toArray)
  }
  def decodeCursor(encoded: String): Cursor = try {
    demand(encoded.length <= 2 * Bounds.Production.bytes, Refusal.InvalidCursor)
    val in = new Input(Base64.getUrlDecoder.decode(encoded).toVector)
    demand(in.byte() == CodecVersion, Refusal.InvalidCursor)
    val k = kind(in.int()); val snapshot = in.digest()
    val position = in.byte() match {
      case 0 => CursorPosition.Keyset(new Input(in.framed()).key(true))
      case 1 => CursorPosition.Account(in.uuid(), in.framed())
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
    in.end()
    val got = Cursor(k, snapshot, position)
    demand(encodeCursor(got) == encoded, Refusal.InvalidCursor, Some(k)); got
  } catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidCursor) }

  final case class Page(records: Vector[Record], next: Option[Cursor]) {
    def check(kind: Kind, after: Option[Cursor], snapshot: Digest, bounds: Bounds): Unit = {
      after.foreach(_.check(kind, snapshot)); next.foreach(_.check(kind, snapshot))
      demand(records.size <= bounds.records && records.forall(_.kind == kind), Refusal.Limit, Some(kind))
      // A supplied page is not necessarily bounded yet. Retain at most the fitting prefix's frames,
      // but validate *all* rows: a malformed later row precedes the aggregate byte refusal.
      var remaining = bounds.bytes
      records.foreach(r => remaining -= r.frame(remaining).size.toLong)
      demand(remaining >= 0, Refusal.Limit, Some(kind))
      demand(next.isEmpty || next != after, Refusal.InvalidCursor, Some(kind))
      if (kind.accountKind.isEmpty) {
        val keys = records.map(key)
        val prior = after.toVector.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
        (prior ++ keys).iterator.sliding(2).withPartial(false).foreach { pair =>
          demand(keyOrder.lt(pair(0), pair(1)), Refusal.Duplicate, Some(kind))
        }
        next.foreach { c =>
          demand(keys.lastOption.exists(k => c.position == CursorPosition.Keyset(k)), Refusal.InvalidCursor, Some(kind))
        }
      } else for (a <- after; n <- next) {
        demand(a.position.asInstanceOf[CursorPosition.Account].issuer == n.position.asInstanceOf[CursorPosition.Account].issuer,
          Refusal.InvalidCursor, Some(kind))
      }
    }
  }

  /** Fixed 256 ranges per kind (zero ranges are implicit). Ordered kinds partition by the first order component;
    * order within a range is full Key order. Opaque account kinds partition by the first unsigned fingerprint byte.
    * The split never depends on page size, physical storage addresses, or a store's collation. */
  def rangeOf(key: Key): Int = key.parts.headOption.fold(0) {
    case Part.Num(n) => ((n ^ Long.MinValue) >>> 56).toInt
    case Part.Text(t) => utf8(t).headOption.fold(0)(_ & 255)
    case Part.Id(id) => (id.getMostSignificantBits >>> 56).toInt
    case Part.Hash(d) => d.bytes.head & 255
    case Part.Archive(ArchiveOrigin.Epoch(id)) => (id.getMostSignificantBits >>> 57).toInt
    case Part.Archive(ArchiveOrigin.Legacy(r)) => 128 + (r.session.getMostSignificantBits >>> 57).toInt
    case Part.Parent(p) => p.kind.id
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(key.kind))
  }
  final case class RangeSummary(range: Int, count: Long, bytes: Long, digest: Digest)
  final case class KindSummary(kind: Kind, count: Long, bytes: Long, ranges: Vector[RangeSummary], digest: Digest)
  final case class SealedManifest(header: Header, kinds: Vector[KindSummary], root: Digest) {
    def check(): Unit = demand(seal(header, kinds).root == root, Refusal.ManifestMismatch)
    /** One safe localization, never a key, fingerprint or row value. */
    def requireSame(observed: SealedManifest): Unit = {
      check(); observed.check()
      demand(header == observed.header, Refusal.ManifestMismatch)
      kinds.zip(observed.kinds).find { case (expected, actual) => expected != actual }.foreach { (expected, actual) =>
        val byRange = actual.ranges.map(r => r.range -> r).toMap
        val wanted = expected.ranges.map(r => r.range -> r).toMap
        val different = (byRange.keySet ++ wanted.keySet).toVector.sorted.find(r => byRange.get(r) != wanted.get(r))
        throw TransferFailure(Refusal.ManifestMismatch, Some(expected.kind), different)
      }
      demand(root == observed.root, Refusal.ManifestMismatch)
    }
  }
  final case class CompletedRange(summary: RangeSummary, last: Key)
  private val modulus = BigInt(1) << 256
  private def word256(n: BigInt): Bytes = {
    val bytes = n.toByteArray.takeRight(32).toVector
    Vector.fill(32 - bytes.size)(0.toByte) ++ bytes
  }

  /** Mutable, single traversal and O(256) digest state, never retaining row values. For ordered kinds only ranges
    * strictly behind the current range are checkpointable. Restart after the last key of the last *completed* range;
    * an unfinished range is read from its beginning. Native account cursors can interleave all buckets: restart the
    * whole unfinished account kind, not a cursor with half a sum. Library uniqueness remains mandatory. */
  final class KindAccumulator(kind: Kind, resume: Vector[CompletedRange] = Vector.empty) {
    private final class Bucket(val number: Int) {
      val hash = new HashWire
      var count = 0L; var bytes = 0L; var sum = BigInt(0)
      def result(): RangeSummary = RangeSummary(number, count, bytes, if (kind.accountKind.isEmpty) hash.result()
        else Digest.hash(binary { w => w.text("chronicle-transfer-account-bucket-v1"); w.int(kind.id); w.int(number); w.long(count); w.raw(word256(sum)) }))
    }
    demand(resume.isEmpty || kind.accountKind.isEmpty, Refusal.InvalidCursor, Some(kind))
    demand(resume.forall(r => r.last.kind == kind && rangeOf(r.last) == r.summary.range) &&
      resume.map(_.summary.range) == resume.map(_.summary.range).distinct.sorted, Refusal.InvalidCursor, Some(kind))
    private var done = resume
    private var last = resume.lastOption.map(_.last)
    private var ordered = Option.empty[Bucket]
    private val buckets = Array.fill[Option[Bucket]](256)(None)
    private var finished = false
    def completed: Vector[CompletedRange] = done
    def add(row: Record): Unit = {
      demand(!finished && row.kind == kind, Refusal.InvalidRecord, Some(kind))
      val k = key(row); val number = rangeOf(k); val encoded = encode(row)
      val bucket = if (kind.accountKind.nonEmpty) {
        val b = buckets(number).getOrElse { val created = new Bucket(number); buckets(number) = Some(created); created }
        b.sum = (b.sum + BigInt(1, k.parts.head.asInstanceOf[Part.Hash].value.bytes.toArray)).mod(modulus)
        b
      } else {
        demand(last.forall(keyOrder.lt(_, k)) && done.lastOption.forall(_.summary.range < number), Refusal.Duplicate, Some(kind), Some(number))
        if (!ordered.exists(_.number == number)) {
          ordered.foreach(b => done :+= CompletedRange(b.result(), last.get))
          ordered = Some(new Bucket(number))
        }
        last = Some(k)
        ordered.get.hash.raw(encoded)
        ordered.get
      }
      bucket.bytes = Math.addExact(bucket.bytes, encoded.size.toLong); bucket.count = Math.incrementExact(bucket.count)
    }
    def finish(): KindSummary = {
      demand(!finished, Refusal.InvalidRecord, Some(kind)); finished = true
      ordered.foreach(b => done :+= CompletedRange(b.result(), last.get))
      summarize(kind, if (kind.accountKind.nonEmpty) buckets.iterator.flatten.map(_.result()).toVector else done.map(_.summary))
    }
  }

  def summarize(kind: Kind, ranges: Vector[RangeSummary]): KindSummary = {
    demand(ranges.map(_.range) == ranges.map(_.range).distinct.sorted &&
      ranges.forall(r => r.range >= 0 && r.range < 256 && r.count > 0 && r.bytes > 0), Refusal.InvalidRecord, Some(kind))
    val count = ranges.foldLeft(0L)((n, r) => Math.addExact(n, r.count))
    val bytes = ranges.foldLeft(0L)((n, r) => Math.addExact(n, r.bytes))
    val digest = Digest.hash(binary { w =>
      w.text("chronicle-transfer-kind-v1"); w.int(kind.id); w.long(count); w.long(bytes)
      w.seq(ranges)(r => { w.int(r.range); w.long(r.count); w.long(r.bytes); w.digest(r.digest) })
    })
    KindSummary(kind, count, bytes, ranges, digest)
  }
  def encodeHeader(header: Header): Bytes = binary { w =>
    w.int(CodecVersion); w.int(header.sourceLayout); w.uuid(header.archive); w.uuid(header.freeze); w.instant(header.frozenAt)
    w.placement(header.placement); w.digest(header.deployment); w.digest(header.accountKeyIdentity); w.digest(header.adoption); w.digest(header.policy)
  }
  def seal(header: Header, summaries: Vector[KindSummary]): SealedManifest = {
    demand(summaries.map(_.kind) == Kind.values.toVector && summaries.forall(s => summarize(s.kind, s.ranges) == s), Refusal.InvalidRecord)
    val root = Digest.hash(binary { w =>
      w.text("chronicle-transfer-root-v1"); w.bytes(encodeHeader(header))
      w.seq(summaries)(s => { w.int(s.kind.id); w.long(s.count); w.long(s.bytes); w.digest(s.digest) })
    })
    SealedManifest(header, summaries, root)
  }

  // Use the ordinary v1 Wire for lengths and metadata, but send bytes straight to a fresh SHA stream.
  // One bounded scratch array per active stream, never a concatenated copy of a page or range.
  private final class HashWire(hash: MessageDigest = sha())
      extends Wire(new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), hash))) {
    private lazy val scratch = new Array[Byte](8192)
    override def raw(b: Bytes): Unit = {
      val it = b.iterator
      while (it.hasNext) {
        val n = it.copyToArray(scratch)
        hash.update(scratch, 0, n)
      }
    }
    def result(): Digest = Digest(hash.digest().toVector)
  }
  private def writeFields(w: Wire, domain: String, count: Int, fields: Iterator[Bytes]): Unit = {
    w.text(domain); w.int(count); fields.foreach(w.bytes)
  }
  private[transfer] def frameDigest(domain: String, fields: Bytes*): Digest =
    Digest.hash(binary(w => writeFields(w, domain, fields.size, fields.iterator)))

  private[transfer] def recordFieldsDigest(domain: String, metadata: Vector[Bytes], records: Vector[Record]): Digest = {
    val w = new HashWire
    writeFields(w, domain, metadata.size + records.size, metadata.iterator ++ records.iterator.map(encode))
    w.result()
  }
  private[transfer] def uuidBytes(id: UUID): Bytes = binary(_.uuid(id))
  private[transfer] def longBytes(n: Long): Bytes = binary(_.long(n))
  private[transfer] def targetBytes(instance: UUID, database: String, backend: Int): Bytes = binary { w =>
    w.uuid(instance); w.text(database); w.int(backend)
  }
}

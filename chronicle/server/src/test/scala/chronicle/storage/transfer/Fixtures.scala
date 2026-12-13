package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.storage.files.{FileLayout, ObjectId, RootBinding}
import chronicle.{ArchiveProjection, EpochWriter, MessageChain, ResumableSha256, SearchWords, SessionProjection, Wire}
import chronicle.api.{Chunk, Completion, ContentView, IngestRequest, Message, Metadata, PassageInfo, PassagePoint, SessionInfo, SourceFormat, SourceIdentity, Span}
import ponygirls.retrieval.{InputChunk, StageProgress}
import ponygirls.retrieval.lexical.LexicalRule
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.UUID
import scala.collection.immutable.TreeMap
import ponygirls.auth.{AccountImportRefused, AccountOrigin, AccountOutcome, AccountRecord, AccountUser, DeclaredDirectory, Derived, ImperativeSettings, IndexingChoice, IndexingPolicy, IndexingService, ManagedToken, MemoryAccountStorage, NewCredentials, PasswordDerivations, PasswordHasher, SignupResult, Totp, TotpVault}
import Manifest.*

private[chronicle] object Fixtures {
  def id(n: Long): UUID = new UUID(0L, n)
  val now: Instant = Instant.parse("2026-01-02T03:04:05.123456Z")
  val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
  val hash: Digest = Digest.hash(utf8("test"))
  val opaque: Value = Value.Opaque(utf8("{\"x\":-0,\"y\":1.20e+2}"))
  val nil: Value = Value.SemanticJson(Json.Null)
  private val opening = utf8("{\"id\":\"r0\",\"text\":\"")
  val smallPrefix: Bytes = opening ++ utf8("old\"}\n")
  val filePrefix: Bytes = opening ++ Vector.fill(BlockBytes - 1 - opening.size)('x'.toByte) ++ utf8("€\"}\n")
  val tail: Bytes = utf8("{\"id\":\"r1\",\"text\":\"new\"}\n")
  val fileBytes: Bytes = filePrefix ++ tail
  val epoch: ArchiveOrigin = ArchiveOrigin.Epoch(id(12))
  val file: FileId = FileId(epoch, 0)
  val session: UUID = id(11)
  val legacySession: UUID = id(9)
  val legacyRevision: RevisionId = RevisionId(legacySession, 1)
  val legacy: ArchiveOrigin = ArchiveOrigin.Legacy(legacyRevision)
  val gen: UUID = id(19)
  val newer: UUID = id(20)
  val staged: UUID = id(21)
  val firstPassage: UUID = id(30)
  val otherPassage: UUID = id(31)
  val space = "space"
  val profile = "profile"
  val owner = "owner"
  val job: Run = Run(id(24), id(25))
  val checkpoint = CheckpointId(job, Stage.Embedding, 0, 0)
  val checkpointRef = checkpoint.copy(run = job.copy(run = id(26)))
  val waitTime: Instant = now.minusSeconds(30)
  val holdTime: Instant = now.plusSeconds(60)
  val installation = IndexId("chronicle-pieces", session, IndexSubject.Publication(gen), "version")
  val held = installation.copy(subject = IndexSubject.Publication(newer), version = "held")
  val unindexed = id(63)
  val omitted = id(64)
  val omittedRevision = RevisionId(unindexed, 1)
  val omittedOrigin = ArchiveOrigin.Legacy(omittedRevision)
  val omittedPiece = PieceId(omitted, 0, id(65))
  val omissionRun = Run(id(68), id(69))
  val vector = VectorBits.Present(2, Vector(0x80000000, 0x3eaaa000))
  val rawPath = "out.jsonl"
  val fileRoot = RootBinding(FileLayout.Version, id(1), id(3), 9, 17)
  val objectId: ObjectId = ObjectId(17, 81)
  val text = "quartz quartz zebra"
  val summaryText = "snail"
  val tagText = "mink"
  val expectedWords: Vector[CountedWord] = Vector(CountedWord("zebra", 1), CountedWord("quartz", 2),
    CountedWord(summaryText, 1), CountedWord(tagText, 1))
  def nativeChunk(id: UUID, session: UUID): Chunk = Chunk(id, session, text, summaryText, List(tagText), List(Span("text", 0, 1)), 0.0)
  def chunk(id: PieceId, session: UUID): Value = Value.SemanticJson(Wire.encode(Chunk.codecJson, nativeChunk(id.id, session)))
  def semantic(text: String): Value = Value.SemanticJson(chronicle.Wire.parse(text))
  def strings(values: IterableOnce[String]): Value = Value.SemanticJson(Json.fromValues(values.iterator.map(Json.fromString).toVector))
  def raw(b: Bytes): String = new String(b.toArray, java.nio.charset.StandardCharsets.UTF_8)
  private def metadata(label: String): Metadata = Metadata(label, Some("project"), None, None, Some("main"), None, "pi", None,
    Some(now.toString), None, List(tagText))
  private def sourceIdentity(label: String): SourceIdentity = SourceIdentity("transfer-fixture", "native", SourceFormat.Pi, label, None)
  val message: Message = Message("text", None, "user", text, Some(now.toString), 0)
  val secondMessage: Message = Message("second", Some("text"), "assistant", "new", Some(now.plusSeconds(1).toString), 1)
  def envelope(label: String, bytes: Bytes, expectedRevision: Int): Value = semantic(EpochWriter.envelope(IngestRequest(id(71), sourceIdentity(label),
    expectedRevision, ref(bytes).sha256.hex, Completion.Quiescent, false, metadata(label), Nil, Nil)))
  def counted(segments: Vector[String]): Vector[CountedWord] = LexicalRule.analyze(segments).postings.map(p => CountedWord(p.term.text, p.frequency))
  def provenance(in: InputChunk): Value = {
    val p = in.provenance
    Value.SemanticJson(Json.obj("field" -> Json.fromString(p.field), "pointer" -> p.pointer.fold(Json.Null)(Json.fromString),
      "start" -> p.start.fold(Json.Null)(Json.fromInt), "end" -> p.end.fold(Json.Null)(Json.fromInt)))
  }
  def passageRow(origin: UUID, position: Int, id: UUID, count: Long): Record.Passage = Record.Passage(origin, position, id, value(summaryText),
    Value.SemanticJson(Wire.encode(PassageInfo.codecJson, PassageInfo(id, position, summaryText, List(tagText), PassagePoint("text",0,0),
      PassagePoint("text",0,1), 1, 1, count))), 1)
  def value(s: String): Value = Value.Opaque(utf8(s))
  def ref(b: Bytes): ValueRef = ValueRef(b.size.toLong, Digest.hash(b))
  def header(placement: Placement): Header = Header(7, id(1), id(2), now, placement, hash, hash, hash, hash)
  val description: Description = Description(true, false, Some(BigDecimal("0.2500")), Vector("z", "a"), 0, nil, hash)

  final case class Seed(header: Header, records: Vector[Record], objects: Map[ObjectId, Bytes]) {
    def replace(change: PartialFunction[Record, Record]): Seed = copy(records = records.map(change.applyOrElse(_, identity[Record])))
  }
  def jobRow(r: Run = job, revision: Int = 2): Record.Job = Record.Job(r.job, RevisionId(session, revision), profile, r.run,
    JobState.Queued, 1, 23, Some(holdTime), None, Some("Embedding"), 1, Some(3), 2, 1, Some(8), 3, Some(waitTime), Some(false))
  def spanIntervals: Vector[Record.Interval] = Vector(
    Record.Interval(gen, SegmentKind.Span, Some(0), Some(gen), Position(0, 0), gen, None, Position(3, 0)),
    Record.Interval(gen, SegmentKind.Span, Some(0), Some(gen), Position(3, 0), gen, None, Position(4, 0)),
    Record.Interval(gen, SegmentKind.Span, None, Some(staged), Position(3, 0), staged, None, Position(4, 0)))

  /** A closed logical archive, with separate installed/held projections referencing the same immutable origin. */
  def seed(placement: Placement = Placement.Store, large: Boolean = false): Seed = {
    val prefixBytes = if (large) filePrefix else smallPrefix
    val bytes = prefixBytes ++ tail
    val cpBytes = Vector.fill(BlockBytes - 1)('x'.toByte) ++ utf8("😀")
    val cp = Record.Checkpoint(checkpoint, "input", "output", None,
      if (large) Value.Blocked(ValueForm.Opaque, ref(cpBytes)) else opaque)
    val fileEmpty = FileId(legacy, 0)
    val revision = RevisionId(session, 2)
    val earlier = revision.copy(revision = 1)
    val first = PieceId(gen, 0, id(40)); val second = PieceId(gen, 1, id(41))
    val group = id(5)
    val cohort = id(51)
    val terminal = id(70)
    val span = SpanBytes(message.id, 0, 0, 1)
    def prefix(b: Bytes, ms: Vector[Message]): Prefix = Prefix(ms.size, ms.size, b.size.toLong,
      ms.map(m => utf8(Wire.encode(Message.codecJson, m).noSpaces).size.toLong).sum, ms.size.toLong,
      ResumableSha256().update(b.toArray).state.toVector, Digest(MessageChain.extend(MessageChain.initial, ms).toVector),
      ms.last.timestamp.map(Instant.parse))
    val base = prefix(prefixBytes, Vector(message)); val end = prefix(bytes, Vector(message, secondMessage))
    def posting(p: PieceId, at: UUID): PostingEvidence = PostingEvidence.fromWords(owner, at, IndexSubject.Publication(p.origin), p.id.toString, expectedWords)
    val fileRecords = placement match {
      case Placement.Store => bytes.grouped(BlockBytes).zipWithIndex.map { (block, i) => Record.FileBlock(file, i.toLong * BlockBytes, block) }.toVector
      case Placement.Files(root) => Vector(Record.FileExtent(file, 0, objectId, 2, bytes.size.toLong, ref(bytes).sha256, root))
    }
    val valueRecords = if (large) cpBytes.grouped(BlockBytes).zipWithIndex.map { (block, i) =>
      Record.ValueBlock(key(cp), ValueField.Payload, i.toLong * BlockBytes, block)
    }.toVector else Vector.empty
    val core = Vector(
      Record.User(owner, owner, true, "retained-credential"), Record.User("reserved", "reserved", false, "disabled-credential"),
      Record.User("zz134", "zz134", false, "disabled-credential"),
      Record.Group(group, owner, "group"), Record.Member(group, owner), Record.Invite(id(6), group, "reserved", now, false),
      Record.Mutation(owner, id(7), "mut", nil, Some(id(8))), Record.Epochs(12, 3),
      Record.Adoption("chronicle", 1, "model", value("{}"), true, now), Record.Space(space, 2, nil),
      Record.Profile(profile, space, "ContextAwareProblemsV1", nil), Record.OwnerTarget(owner, profile, 2),
      Record.SpaceChange(2, now, profile, space, 1, 1, 0, 0, 0, 0, 0), Record.Source(session, owner, "source", 2, Some(newer), false),
      Record.Source(id(88), owner, "purged", 2, None, true),
      Record.Revision(earlier, id(13), epoch, Some(ref(prefixBytes).sha256.hex), envelope("source", prefixBytes, 0), Some(base), 1, 1),
      Record.Revision(revision, id(14), epoch, Some(ref(bytes).sha256.hex), envelope("source", bytes, 1), Some(end), 2, 1),
      Record.Origin(epoch, session, Some(rawPath), 2, 2),
      Record.Message(epoch, 0, message.id, Value.SemanticJson(Wire.encode(Message.codecJson, message))),
      Record.Message(epoch, 1, secondMessage.id, Value.SemanticJson(Wire.encode(Message.codecJson, secondMessage))),
      Record.RecordKey(epoch, 0, Digest.hash(utf8("r0"))), Record.RecordKey(epoch, 1, Digest.hash(utf8("r1"))),
      Record.RevisionFile(earlier, 0, file, rawPath, ref(prefixBytes)), Record.RevisionFile(revision, 0, file, rawPath, ref(bytes)),
      Record.File(file, ref(bytes)),
      Record.IngestReceipt(owner, "source", id(71), "receipt", nil), Record.TerminalUpload(terminal, owner, "source", id(71), 2,
        session, id(12), true, nil, "intent", UploadBase(base.messageCount, base.rawBytes, base.recordCount, base.messageBytes, base.fragmentCount), end, 1, 1, Terminal.Committed,
        Some(nil), None, now.plusSeconds(3), now), Record.UploadPart(terminal, 0, "part", end.messageCount, end.rawBytes, end.recordCount),
      jobRow(), Record.Collector(owner, "collector", 30, nil, now), Record.CohortRequest(owner, cohort, profile, "selected", nil, now),
      Record.CohortMember(owner, cohort, session, 2, job, 2, Some(gen), Some(newer), None), Record.Continuation(job, checkpointRef.run),
      cp, Record.CheckpointRef(checkpointRef, checkpoint, "ref-input", "output"),
      Record.Attempt(AttemptWindow(job, 2, 0), 1, "attempt", 23, None, Some(0), None, None),
      Record.Partial(AttemptWindow(job, 2, 1), profile, "content", "partial", 1, 2, 1, 1, Vector(1), id(28), "format", nil, "kept"),
      Record.ActiveChain(AttemptWindow(job, 2, 1), Some(id(28))), Record.StagedGeneration(staged, job, PublicationPhase.Pieces, nil),
      Record.Generation(GenerationId(session, gen), 1, profile, Some("ContextAwareProblemsLineage"), 4, false, Some(checkpointRef.run.run),
        Some(Lineage(gen, 0, None, None, None, 2))),
      Record.Generation(GenerationId(session, newer), 2, profile, Some("ContextAwareProblemsLineage"), 4, false, Some(job.run),
        Some(Lineage(gen, 1, Some(gen), Some(1), Some(nil), 2))),
      Record.Generation(GenerationId(session, staged), 2, profile, Some("ContextAwareProblemsLineage"), 0, false, Some(job.run), None),
      Record.Generation(GenerationId(session, id(22)), 1, profile, None, 0, true, None, None),
      Record.Interval(gen, SegmentKind.Piece, Some(0), Some(gen), Position(0, 0), gen, None, Position(0, 2)),
      passageRow(gen, 0, firstPassage, 1), passageRow(gen, 1, id(32), 0), passageRow(gen, 2, id(33), 0), passageRow(gen, 3, otherPassage, 1),
      Record.Span(gen, firstPassage, 0, span), Record.Span(gen, id(32), 0, span), Record.Span(gen, id(33), 0, span), Record.Span(gen, otherPassage, 0, span), Record.Context(gen, 0, span),
      Record.Piece(first, chunk(first, session), vector, Some(LegacySearch(None, vector, posting(first, session)))),
      Record.Piece(second, chunk(second, session), vector, Some(LegacySearch(Some(1), vector, posting(second, session)))),
      Record.PieceLink(gen, first.id, 0, 0), Record.PieceLink(gen, second.id, 1, 3), Record.PublicationTag(gen, "zebra"),
      Record.LineageTag(gen, "zebra", 2), Record.TagDelta(staged, "quartz", -1),
      Record.IndexExpectation(held.namespace, session, 1, true, Some(owner), Some(newer), Some(profile),
        IndexPolicy.Held(Hold.IndexingDisabled), Some(held), Some(description)),
      Record.IndexInstallation(installation, 1, Some(profile), Some(space), Vector(owner), Some(owner), InstallationState.Installed, 2, hash, description, None, LexicalRule.id, Some(HeldVectorForm.Float32)),
      Record.IndexInstallation(held, 1, Some(profile), Some(space), Vector(owner), Some(owner), InstallationState.Held, 2, hash, description,
        Some(IndexBinding(revision, id(14), 2, 1, Some(installation), None, None, 2, Some(hash), 2)), LexicalRule.id, Some(HeldVectorForm.Float16)),
      Record.AdmissionAccount(held.namespace, owner), Record.AdmissionAccount("chronicle-heads", owner),
      Record.AdmissionMember(held.namespace, owner, group.toString), Record.AdmissionMember("chronicle-heads", owner, group.toString))
    val indexPieces = for { install <- Vector(installation, held); p <- Vector(first, second) } yield {
      val in = SessionProjection.pieceChunk(nativeChunk(p.id, session))
      val actual = PostingEvidence.fromWords(owner, session, IndexSubject.Publication(p.origin), in.id, counted(in.segments))
      Record.IndexPiece(install, p.ordinal, in.id, Some(p), Option.when(p.ordinal == 1)(87), true, vector,
        value(in.text), provenance(in), strings(in.segments), actual)
    }
    def head(revision: Record.Revision, account: String, messages: Iterator[Message]): Vector[Record] = {
      val envelope = revision.envelope match {
        case Value.SemanticJson(json) => json.mapObject(_.add("messages", Json.arr()).add("files", Json.arr()))
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(revision.kind))
      }
      val request = Wire.decode(IngestRequest.codecJson, envelope)
      val r = revision.id
      val info = SessionInfo(ContentView(r.revision, None), r.session, account, r.revision, None,
        request.metadata, request.source, request.completion, request.redacted)
      val in = SessionProjection.liveHead(info, ArchiveProjection.latest(request.metadata, messages))
      val subject = IndexSubject.Head(r.revision)
      val id = IndexId(SessionProjection.headsNamespace, r.session, subject, in.version)
      val attrs = Value.SemanticJson(Json.fromValues(in.attributes.map(a => Json.arr(Json.fromString(a.key.value), Json.fromString(a.value.value)))))
      val desc = Description(in.eligible, in.archived, in.expiresAt.map(_.value), in.audience.toVector, in.attributes.size, attrs,
        Digest.hash(canonicalJson(attrs.asInstanceOf[Value.SemanticJson].json)))
      val progress = in.chunks.foldLeft(StageProgress.Empty)((h, c) => StageProgress.append(h, c, None))
      val pieces = in.chunks.zipWithIndex.map { (c, slot) =>
        val words = PostingEvidence.fromWords(account, r.session, subject, c.id, counted(c.segments))
        Record.IndexPiece(id, slot, c.id, None, None, false, VectorBits.Absent, value(c.text), provenance(c), strings(c.segments), words)
      }
      Vector(Record.IndexExpectation(id.namespace, r.session, 1, true, Some(account), None, None, IndexPolicy.Install, Some(id), Some(desc)),
        Record.IndexInstallation(id, 1, None, None, in.owners.toVector, in.admissionOwner, InstallationState.Installed,
          pieces.size, Digest.parse(progress.digest), desc, None, LexicalRule.id, None)) ++ pieces
    }
    val legacyRows = Vector(Record.Source(legacySession, "reserved", "legacy", 1, None, false),
      Record.Revision(legacyRevision, id(91), legacy, Some(ref(Vector.empty).sha256.hex), envelope("legacy", Vector.empty, 0), None, 0, 1),
      Record.Origin(legacy, legacySession, None, 0, 0), Record.RevisionFile(legacyRevision, 0, fileEmpty, "empty", ref(Vector.empty)),
      Record.File(fileEmpty, ref(Vector.empty)))
    val omission = Vector(Record.Source(unindexed, owner, "omission", 1, Some(omitted), false),
      Record.Revision(omittedRevision, id(62), omittedOrigin, Some(ref(Vector.empty).sha256.hex), envelope("omission", Vector.empty, 0), None, 1, 0),
      Record.Origin(omittedOrigin, unindexed, None, 1, 0), Record.Message(omittedOrigin, 0, message.id, Value.SemanticJson(Wire.encode(Message.codecJson, message))),
      jobRow(omissionRun).copy(revision = omittedRevision, state = JobState.Complete, fence = 7L, holdUntil = None),
      Record.Generation(GenerationId(unindexed, omitted), 1, profile, Some("ContextAwareProblems"), 1, false, Some(omissionRun.run), None),
      passageRow(omitted, 0, id(66), 1), Record.Span(omitted, id(66), 0, span),
      Record.Piece(omittedPiece, chunk(omittedPiece, unindexed), vector, Some(LegacySearch(None, vector, posting(omittedPiece, unindexed)))),
      Record.PieceLink(omitted, omittedPiece.id, 0, 0),
      Record.IndexExpectation(held.namespace, unindexed, 2, false, Some(owner), Some(omitted), Some(profile), IndexPolicy.MetadataOnly(Omission.Piece), None, None),
      Record.IndexOmission(held.namespace, unindexed, omitted, 1,
        OmissionBinding(PreparationOrigin.Claimed(omissionRun, 7L), owner, omittedRevision, id(62), profile, 2, 1, None, 1,
          Some(OmissionIndex(IndexLife(1, true), None, HeldVectorForm.Float32, "omitted-version", hash, 0, hash, None))),
        Omission.Piece, OmissionReceipt(Some(Detached(IndexLife(1, true), None)), IndexLife(2, false))))
    val archive = core ++ legacyRows ++ spanIntervals ++ indexPieces ++ fileRecords ++ valueRecords ++ omission
    val heads = archive.collect { case source: Record.Source if !source.tombstone => source }.flatMap { source =>
      val revision = archive.collectFirst {
        case r: Record.Revision if r.id == RevisionId(source.session, source.revision) => r
      }.get
      val messages = archive.collect {
        case m: Record.Message if m.origin == revision.origin && m.position < revision.messages => m
      }.sortBy(_.position).iterator.map { m =>
        Wire.decode(Message.codecJson, m.message.asInstanceOf[Value.SemanticJson].json)
      }
      head(revision, source.owner, messages)
    }
    Seed(header(placement), archive ++ heads,
      if (placement == Placement.Store) Map.empty else Map(objectId -> (utf8("@!") ++ bytes ++ utf8("suffix"))))
  }

  def accountRows(accounts: MemoryAccountStorage): Vector[AccountRecord] = {
    val read = accounts.exported(IndexingService.Chronicle)
    def loop(next: Option[String], seen: Vector[AccountRecord]): Vector[AccountRecord] = {
      val p = read.records(next, 7)
      p.next.fold(seen ++ p.records)(n => loop(Some(n), seen ++ p.records))
    }
    loop(None, Vector.empty)
  }
  val testCredential = "pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
  private def fixtureVault: IO[TotpVault] = IO.blocking {
    // Only the account library's key loader uses disk. No extent or archive fixture is file-backed.
    val dir = Files.createTempDirectory("chronicle-transfer-key-")
    val key = dir.resolve("key")
    try {
      Files.writeString(key, "A" * 43)
      TotpVault.load(key, "chronicle")
    } finally { Files.deleteIfExists(key); Files.delete(dir) }
  }
  private def person(name: String, enabled: Boolean): AccountUser =
    AccountUser(name, "human", name, Some(name), Some(testCredential), enabled, AccountOrigin.Declarative)
  def goldenDirectoryAndPreference: IO[Vector[AccountRecord]] = {
    val stored = new MemoryAccountStorage(clock)
    val people = Vector(person(owner, true), person("reserved", false), person("zz134", false))
    stored.transaction { tx =>
      tx.installDeclared(DeclaredDirectory(people, Set(owner)), people)
      val prefs = tx.indexing(IndexingService.Chronicle, IndexingPolicy(true, true, true))
      prefs.lock(owner)
      prefs.setChoice(owner, IndexingChoice.Disable)
    } *> IO(accountRows(stored))
  }
  def differentOwnerFingerprint: IO[AccountRecord] = {
    val stored = new MemoryAccountStorage(clock)
    val people = Vector(person(owner, false))
    stored.transaction(_.installDeclared(DeclaredDirectory(people, Set.empty), people)) *> IO(accountRows(stored).head)
  }
  private def accepted[A](outcome: AccountOutcome[A]): A = outcome match {
    case AccountOutcome.Completed(value) => value
    case AccountOutcome.Rejected(reason, _) => throw new AssertionError(s"account fixture refused: $reason")
  }
  def accounts: IO[Vector[AccountRecord]] = {
    val stored = new MemoryAccountStorage(clock)
    val people = Vector(person(owner, true), person("reserved", false), person("zz134", false))
    val declared = DeclaredDirectory(people, Set(owner))
    val declaredRows = stored.transaction { tx =>
      tx.install(true, declared, people, Some(Vector(ManagedToken("managed", owner, "6" * 64, "name", Vector("api")))))
      val sessions = tx.sessions(() => people)
      sessions.lockOwners(Vector(owner), Vector.empty)
      val session = sessions.establish(people.head, None)
      val issued = tx.issue(people, session.credential, "revoked")
      tx.revoke(people, session.credential, issued.token.id)
      val pref = tx.indexing(IndexingService.Chronicle, IndexingPolicy(true, true, true))
      pref.lock(owner); pref.setChoice(owner, IndexingChoice.Disable)
      val other = tx.indexing(IndexingService.Manure, IndexingPolicy(true, true, true))
      other.lock(owner); other.setChoice(owner, IndexingChoice.Disable)
      session.credential
    }
    for {
      vault <- fixtureVault
      admin <- declaredRows
      settings = Some(ImperativeSettings("chronicle", true, true, true, 10, Duration.ofDays(1), "Chronicle", Set.empty, vault))
      _ <- stored.transaction { tx =>
        val sessions = tx.sessions(() => people)
        accepted(tx.imperativeOver(settings, declared, sessions, sessions, Derived.none, clock).issueInvitation(admin, "invited"))
      }
      _ <- new PasswordDerivations(PasswordHasher.Pbkdf2).deriving { derived => stored.transaction { tx =>
        val sessions = tx.sessions(() => people)
        val secret = "A" * 32
        val code = Totp.code(Totp.decodeSecret(secret).get, Totp.stepAt(now))
        val credentials = NewCredentials("some synthetic password", secret, code, true)
        val result = accepted(tx.imperativeOver(settings, declared, sessions, sessions, derived, clock).signup("pending", "pending@example.test", credentials, None))
        demand(result == SignupResult.Pending, Refusal.InvalidRecord)
      }}
      exported <- IO(accountRows(stored))
    } yield exported
  }

  enum FailurePoint { case BeforeCommit, LostReply }
  enum Mutation { case MoveHead, SubstitutePosting, SubstituteHeadPosting, SubstituteOwner, RemovePiece, ExtraPosting, RemoveAdmission, SetEligibility, DamageObject, ChangeLegacyRank }
  final case class Options(backend: Backend = Backend.MongoDB, targetPlacement: Option[Placement] = None,
    precision: QueuePrecision = QueuePrecision.Microseconds, emptyAccountPages: Boolean = true,
    targetDeployment: Option[Digest] = None, targetAdoption: Option[Digest] = None,
    targetAccountKey: Option[Digest] = None, targetPolicy: Option[Digest] = None)
  trait Pair {
    def source: StoreRetirement
    def target: StoreImport
    def reopenTarget: IO[StoreImport]
    def targetId: TargetId
    def roots: StoreRootTransfer
    def interrupt(point: FailurePoint): IO[Unit]
    def foreign: IO[Unit]
    def mutate(mutation: Mutation): IO[Unit]
    def ordinaryWrite: IO[Unit]
    def emptyNonfinalPages: IO[Int]
    /** Logical product rows already promoted, not staged rows, account writes or journal markers. */
    def linkedRecords: IO[Int]
    /** If the opaque position is validating an extent, observe its byte offset and uncompressed bytes persisted. */
    def extentCheckpoint(progress: Progress): Option[(Long, Int)]
  }

  def memory(seed: Seed, options: Options): Resource[IO, Pair] = Resource.eval(accounts.map(a => new InMemory(seed, options, a)))

  def observingSource(seed: Seed, options: Options, standing: IO[SourceStanding]): Resource[IO,Pair] =
    Resource.eval(accounts.map(a => new InMemory(seed,options,a,standing)))

  /** A test slice of a live frozen reader, not a certificate of closure for the rest of the archive. */
  def frozenSlice(frozen: Frozen, captured: Map[Kind, Vector[Record]],
    read: (Kind, Option[Cursor], Bounds) => IO[Page], unchanged: IO[Unit]): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = for {
      _ <- unchanged
      result <- work(new ExportView {
        val witness: ExportWitness = ExportWitness.Source(frozen)
        def requireUnchanged: IO[Unit] = unchanged
        def validateClosure: IO[Unit] = unchanged *> IO {
          val rows = captured.valuesIterator.flatten.toVector
          val keys = rows.iterator.map(key).toSet
          demand(keys.size == rows.size, Refusal.Duplicate)
          val logins = rows.collect { case u: Record.User => u.login }
          demand(logins.distinct.size == logins.size, Refusal.Duplicate, Some(Kind.User))
          rows.foreach { row =>
            demand(links(row).forall {
              case Link.Exact(required) => keys(required)
              case _ => false
            }, Refusal.MissingLink, Some(row.kind))
            demand(!values(row).exists { case (_, _: Value.Blocked) => true; case _ => false }, Refusal.InvalidBytes, Some(row.kind))
          }
        }
        def page(kind: Kind, after: Option[Cursor]): IO[Page] = {
          val page = if (captured.contains(kind)) read(kind, after, bounds) else unchanged *> IO {
            demand(after.isEmpty, Refusal.InvalidCursor, Some(kind))
            Page(Vector.empty, None)
          }
          page.flatTap(p => IO(p.check(kind, after, witness.snapshot, bounds)))
        }
        def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
      })
      _ <- unchanged
    } yield result
  }

  private val Extent = 2.toByte
  private val namespaces = Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace)
  private def admissionRows(row: Record): Vector[Record] = row match {
    case u: Record.User if u.enabled => namespaces.map(Record.AdmissionAccount(_, u.id))
    case m: Record.Member => namespaces.map(Record.AdmissionMember(_, m.user, m.group.toString))
    case _ => Vector.empty
  }
  private def isAdmission(row: Record): Boolean = row.kind == Kind.AdmissionAccount || row.kind == Kind.AdmissionMember

  private final case class NativePosting(owner: String, session: UUID, origin: IndexSubject, id: String, words: Vector[CountedWord]) {
    def evidence: PostingEvidence = PostingEvidence.fromWords(owner, session, origin, id, words)
  }
  private final class InMemory(seed: Seed, options: Options, sourceAccounts: Vector[AccountRecord]) extends Pair {
    private val lock = new Object
    private def unit[A](f: => A): IO[A] = IO(lock.synchronized(f))
    val targetId: TargetId = TargetId(id(111), "fixture", options.backend)
    private val adoptedPlacement = options.targetPlacement.getOrElse(seed.header.placement)
    private val deployment = options.targetDeployment.getOrElse(seed.header.deployment)
    private val adoption = options.targetAdoption.getOrElse(seed.header.adoption)
    private val accountKey = options.targetAccountKey.getOrElse(seed.header.accountKeyIdentity)
    private val policy = options.targetPolicy.getOrElse(seed.header.policy)
    private val sourceIssuer = id(112)
    private val targetIssuer = id(113)
    private val pristine = NativeHead(targetId, 0, Vector.empty)
    private var head = pristine
    private var pg: SourceStanding = SourceStanding.Active(seed.header.archive)
    private var external = Option.empty[IO[SourceStanding]]
    def this(seed: Seed, options: Options, sourceAccounts: Vector[AccountRecord], standing: IO[SourceStanding]) = {
      this(seed,options,sourceAccounts)
      external = Some(standing)
    }
    // Keep the paired decision in its original critical section. An external Cancelling or
    // Retired witness cannot be reversed before the corresponding disable or complete.
    // An exact terminal replay doesn't consult even the external source.
    private def atSource[A](expected: SourceStanding, needed: => Boolean)(work: Boolean => A): IO[A] = external match {
      case None => unit(work(pg == expected))
      case Some(read) => unit(needed).ifM(read.map(_ == expected),IO.pure(false)).flatMap(matches => unit(work(matches)))
    }
    private var thawed = Map.empty[FreezeId,ClosedCancellation]
    private var targetReservation = Option.empty[Reservation]
    private var negatives = Map.empty[FreezeId, NegativeDecision]
    private var verified = Option.empty[Verified]
    private var completeReceipt = Option.empty[Complete]
    private var progress = Progress.Initial
    private var ledger = Map.empty[Sequence, JournalEntry]
    private final case class Frame(length: Long, digest: Digest)
    private def frame(row: Record): Frame = {
      val bytes = encode(row)
      Frame(bytes.size.toLong, Digest.hash(bytes))
    }
    private final case class Stored(row: Record, length: Long)
    private def emptyIndex[A]: TreeMap[Key, A] = TreeMap.empty(using keyOrder)
    // Admission results are caller-side read evidence in this fixture, not writes to the target database. Reserve
    // persists the certificate it used. It holds frame proofs, never payloads, and is not used as product data.
    private var pendingCertificates = Map.empty[Admission, TreeMap[Key, Frame]]
    private var certificate = emptyIndex[Frame]
    private var staging = emptyIndex[Stored]
    private var accountFrames = Map.empty[Key, Frame]
    private var promotion = emptyIndex[Stored]
    private var extents = emptyIndex[Record.FileExtent]
    private var postingsToBuild = emptyIndex[Stored]
    private var origins = Map.empty[UUID, UUID]
    private var installations = Map.empty[IndexId, Record.IndexInstallation]
    private var product = Map.empty[Key, Record]
    private var words = Map.empty[Key, NativePosting]
    private val targetAccounts = new MemoryAccountStorage(clock)
    private var objectBytes = seed.objects
    private var foreignObject = false
    private var fault = Option.empty[FailurePoint]
    private var emptyPages = 0
    private var rootOwner = Option.empty[FreezeRequest]
    private var reclaimReceipts = Map.empty[(Cancelling, Disabled), RootReclaim]
    private var handoffReceipt = Option.empty[RootHandoff]
    private var nextToken = 200L
    private def token(): UUID = { nextToken += 1; id(nextToken) }
    private def advanced: NativeHead = NativeHead(targetId, head.generation + 1, uuidBytes(token()))
    private def inventory: RuntimeInventory = RuntimeInventory(head, pristine,
      Vector(RuntimeObject.RequiredHead("runtime", if (options.backend == Backend.MongoDB) 1 else 0), RuntimeObject.AllowedSchema("native", 0)) ++
        Option.when(foreignObject)(RuntimeObject.Foreign("other-width-or-namespace", 1)))
    private def before(): Unit = if (fault.contains(FailurePoint.BeforeCommit)) { fault = None; throw TransferFailure(Refusal.Interrupted) }
    private def after(): Unit = if (fault.contains(FailurePoint.LostReply)) { fault = None; throw TransferFailure(Refusal.Interrupted) }
    private def authorizedRoot(request: FreezeRequest): Unit = request.placement match {
      case Placement.Store => ()
      case Placement.Files(_) => demand(rootOwner.contains(request), Refusal.RootAuthority)
    }
    def reopenTarget: IO[StoreImport] = IO(new Importer)
    def target: StoreImport = new Importer
    def interrupt(point: FailurePoint): IO[Unit] = unit { fault = Some(point) }
    def emptyNonfinalPages: IO[Int] = unit(emptyPages)
    def linkedRecords: IO[Int] = unit(product.size)
    def extentCheckpoint(progress: Progress): Option[(Long, Int)] = progress.phase match {
      case Phase.Link(Some(at)) if at.headOption.contains(Extent) =>
        val n = at.lift(1).fold(0)(_ & 255)
        if (n == 0) Some(0L -> 0)
        else {
          val state = at.slice(2, 2 + n).toArray
          Some(ResumableSha256.resume(state).length -> (n - ResumableSha256().state.length))
        }
      case _ => None
    }
    def foreign: IO[Unit] = unit { foreignObject = true } // does not mutate the runtime head
    def ordinaryWrite: IO[Unit] = unit {
      demand(completeReceipt.nonEmpty, Refusal.NotReady)
      val entry = Record.Epochs(99, 99)
      product = product.updated(key(entry), entry); head = advanced
    }
    def mutate(change: Mutation): IO[Unit] = unit {
      // Deliberately bypass the admission gate, as a storage corruption/fault, not a serving writer.
      def somePie = product.iterator.collectFirst {
        case (k, r: Record.IndexPiece) if r.piece.nonEmpty => k
      }.getOrElse(throw TransferFailure(Refusal.MissingLink))
      change match {
        case Mutation.MoveHead => ()
        case Mutation.SubstitutePosting =>
          val k = somePie; val old = words(k)
          words = words.updated(k, old.copy(words = old.words.updated(0, old.words.head.copy(word = "different"))))
        case Mutation.SubstituteHeadPosting =>
          val k = product.iterator.collectFirst {
            case (k, p: Record.IndexPiece) if p.installation.session == legacySession && words(k).words.nonEmpty => k
          }.get
          val old = words(k)
          words = words.updated(k, old.copy(words = old.words.updated(0, old.words.head.copy(word = "different"))))
        case Mutation.ChangeLegacyRank =>
          val (k, p) = product.iterator.collectFirst { case (k, p: Record.Piece) if p.id == omittedPiece => k -> p }.get
          product = product.updated(k, p.copy(legacySearch = p.legacySearch.map(_.copy(rank = Some(2)))))
        case Mutation.SubstituteOwner =>
          val k = somePie; val old = words(k); words = words.updated(k, old.copy(owner = "reserved"))
        case Mutation.RemovePiece =>
          val k = somePie; product -= k; words -= k
        case Mutation.ExtraPosting =>
          words = words.updated(Key(Kind.User, Vector(Part.Text("orphan"))), words(somePie))
        case Mutation.RemoveAdmission => product -= product.keysIterator.find(_.kind == Kind.AdmissionMember).get
        case Mutation.SetEligibility =>
          val (k, r) = product.iterator.collectFirst { case (k, r: Record.IndexExpectation) if r.description.nonEmpty => k -> r }.get
          product = product.updated(k, r.copy(description = r.description.map(d => d.copy(eligible = !d.eligible))))
        case Mutation.DamageObject => objectBytes = objectBytes.updated(objectId, objectBytes(objectId).updated(2, 0.toByte))
      }
      head = advanced
    }

    val roots: StoreRootTransfer = new StoreRootTransfer {
      def exclusively[A](request: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] = {
        val open = unit {
          demand(request.placement == seed.header.placement && rootOwner.isEmpty, Refusal.RootAuthority)
          val root = request.placement match {
            case Placement.Files(r) => r
            case Placement.Store => throw TransferFailure(Refusal.Placement)
          }
          rootOwner = Some(request)
          root
        }
        Resource.make(open)(_ => unit { rootOwner = None }).use { binding => work(new RootTransferView {
          val root: RootBinding = binding
          def requireUnchanged: IO[Unit] = unit(authorizedRoot(request))
          def reclaim(c: Cancelling, d: Disabled): IO[RootReclaim] = unit {
            authorizedRoot(request)
            demand(pg == SourceStanding.Cancelling(c) && c.frozen.request == request && negatives.get(request.id).contains(NegativeDecision(c,d)), Refusal.RootAuthority)
            reclaimReceipts.getOrElse((c, d), {
              val proof = RootReclaim(root, c, d, token()); reclaimReceipts += ((c, d) -> proof); proof
            })
          }
          def handoff(r: Retirement): IO[RootHandoff] = unit {
            authorizedRoot(request)
            demand(pg == SourceStanding.Retired(r) && r.reservation.frozen.request == request, Refusal.RootAuthority)
            handoffReceipt.getOrElse {
              val proof = RootHandoff(root, r, token()); handoffReceipt = Some(proof); proof
            }
          }
        }) }
      }
    }

    val source: StoreRetirement = new StoreRetirement {
      def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = unit(SourceTerminalEvidence(pg,thawed.get(id),handoffReceipt))
      def finishPreparation(decision: TransferTerminal): IO[Unit] = IO.unit // this source has no preparation directory
      def standing: IO[SourceStanding] = unit(pg)
      def freeze(request: FreezeRequest): IO[Frozen] = unit {
        demand(request.placement == seed.header.placement, Refusal.Placement)
        authorizedRoot(request)
        pg match {
          case SourceStanding.Active(_) if !thawed.contains(request.id) =>
            val frozen = Frozen(request, seed.header.copy(freeze = request.id.value)); pg = SourceStanding.Frozen(frozen); frozen
          case SourceStanding.Frozen(found) if found.request == request => found
          case _ => throw TransferFailure(Refusal.SourceChanged)
        }
      }
      def beginCancel(freeze: FreezeId): IO[Cancelling] = unit { pg match {
        case SourceStanding.Frozen(f) if f.request.id == freeze =>
          val c = Cancelling(f, token()); pg = SourceStanding.Cancelling(c); c
        case SourceStanding.Cancelling(c) if c.frozen.request.id == freeze => c
        case _ => throw TransferFailure(Refusal.SourceChanged)
      }}
      def thaw(c: Cancelling, disabled: Disabled, reclaim: Option[RootReclaim]): IO[SourceStanding] = unit {
        val request = c.frozen.request
        val completed = ClosedCancellation(NegativeDecision(c,disabled),reclaim)
        demand(disabled.id == request.id && disabled.target == request.successor && negatives.get(request.id).exists(_.disabled == disabled), Refusal.Disabled)
        if (thawed.contains(request.id))
          demand(thawed.get(request.id).contains(completed) && pg == SourceStanding.Active(seed.header.archive), Refusal.SourceChanged)
        else {
          demand(pg == SourceStanding.Cancelling(c), Refusal.SourceChanged)
          authorizedRoot(request)
          demand(request.placement match {
            case Placement.Store => reclaim.isEmpty
            case Placement.Files(root) => reclaim.exists(p => p.root == root && p.cancelling == c && p.disabled == disabled && reclaimReceipts.get((c, disabled)).contains(p))
          }, Refusal.RootAuthority)
          pg = SourceStanding.Active(seed.header.archive); thawed += request.id -> completed
        }
        pg
      }
      def retire(r: Reservation, v: Verified): IO[Retirement] = unit { pg match {
        case SourceStanding.Retired(prior) if prior.reservation == r && prior.verified == v => prior
        case SourceStanding.Frozen(f) if f == r.frozen && v.reservation == r && v.verifiedHead.target == r.target &&
            v.readHead.target == r.target && v.verifiedHead != v.readHead =>
          authorizedRoot(f.request)
          val result = Retirement(r, v, token()); pg = SourceStanding.Retired(result); result
        case _ => throw TransferFailure(Refusal.WrongRetirement)
      }}
      private def frozen(): Frozen = pg match {
        case SourceStanding.Frozen(w) => w
        case SourceStanding.Retired(w) => w.reservation.frozen
        case _ => throw TransferFailure(Refusal.SourceChanged)
      }
      def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = unit(frozen()).flatMap { f =>
        def check(): Unit = { demand(frozen() == f, Refusal.SourceChanged); authorizedRoot(f.request) }
        work(view(ExportWitness.Source(f), sourceIssuer, bounds, check, () => seed.records ++ sourceAccounts.map(Record.Account(_))))
      }
    }

    private def view(at: ExportWitness, issuer: UUID, bounds: Bounds, check: () => Unit, rows: () => Vector[Record]): ExportView = new ExportView {
      val witness: ExportWitness = at
      def requireUnchanged: IO[Unit] = unit(check())
      def validateClosure: IO[Unit] = unit { check(); validate(rows(), at.header.placement, at.isInstanceOf[ExportWitness.Source]) }
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = unit {
        check(); window(rows(), file, offset, length)
      }
      def page(kind: Kind, after: Option[Cursor]): IO[Page] = unit {
        check(); after.foreach(_.check(kind, at.snapshot))
        val selected = rows().filter(_.kind == kind)
        val (pending, accountIndex) = if (kind.accountKind.nonEmpty) {
          val ordered = if (issuer == targetIssuer) selected.reverse else selected
          val from = after.map(c => ByteBuffer.wrap(c.accountPosition(issuer).toArray).getLong().toInt).getOrElse(0)
          // Cursor 0 marks a deliberate empty nonfinal page; the initial request is distinct from that cursor.
          if (options.emptyAccountPages && after.isEmpty && ordered.nonEmpty) (Vector.empty[Record], Some(-1))
          else (ordered.drop(from), Some(from))
        } else {
          val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
          (selected.sortBy(key)(using keyOrder).dropWhile(r => last.exists(k => keyOrder.lteq(key(r), k))), None)
        }
        if (accountIndex.contains(-1)) {
          emptyPages += 1
          Page(Vector.empty, Some(Cursor(kind, at.snapshot, CursorPosition.Account(issuer, longBytes(0)))))
        } else {
          var weight = 0L
          val chunk = pending.take(bounds.records).takeWhile { row =>
            weight += encode(row).size; weight <= bounds.bytes
          }
          demand(pending.isEmpty || chunk.nonEmpty, Refusal.Limit, Some(kind))
          val next = Option.when(chunk.size < pending.size) {
            val c = accountIndex.fold[CursorPosition](CursorPosition.Keyset(key(chunk.last)))(i => CursorPosition.Account(issuer, longBytes(i + chunk.size)))
            Cursor(kind, at.snapshot, c)
          }
          Page(chunk, next)
        }
      }
    }

    private def window(rows: Vector[Record], file: FileId, offset: Long, length: Int): Bytes = {
      demand(offset >= 0 && length > 0 && length <= BlockBytes && offset <= Long.MaxValue - length, Refusal.InvalidBytes)
      val end = offset + length
      def clip(at: Long, b: Bytes): Bytes = if (at >= end || at + b.size <= offset) Vector.empty
        else b.slice((offset - at).max(0).toInt, (end - at).min(b.size).toInt)
      val parts = rows.collect {
        case b: Record.FileBlock if b.file == file => (b.offset, b.bytes)
        case e: Record.FileExtent if e.file == file && e.offset < end && e.offset + e.length > offset =>
          val b = objectBytes.getOrElse(e.objectId, throw TransferFailure(Refusal.InvalidBytes))
          demand(e.objectOffset + e.length <= b.size, Refusal.InvalidBytes)
          (e.offset, b.slice(e.objectOffset.toInt, (e.objectOffset + e.length).toInt))
      }
      val bytes = parts.sortBy(_._1).flatMap((at, b) => clip(at, b))
      demand(bytes.size == length, Refusal.InvalidBytes)
      bytes
    }
    private def validate(rows: Vector[Record], placement: Placement, onSource: Boolean): Unit = {
      def types[A <: Record](collect: PartialFunction[Record, A]): Vector[A] = rows.collect(collect)
      val keyed = rows.map(r => key(r) -> r).toMap
      demand(rows.size == keyed.size, Refusal.Duplicate)
      // Target readback compares actual admission to the source seal. On the source (and before any link), insist
      // that the sealed facts agree with the directory; the target's actual missing edge is a seal mismatch.
      if (onSource) {
        val expectedAdmission = rows.iterator.flatMap(admissionRows).map(key).toSet
        val carriedAdmission = rows.iterator.filter(isAdmission).map(key).toSet
        val mismatch = (expectedAdmission -- carriedAdmission) ++ (carriedAdmission -- expectedAdmission)
        demand(mismatch.isEmpty, Refusal.MissingLink, mismatch.headOption.map(_.kind))
      }
      val generations = types { case r: Record.Generation => r }.map(r => r.id.id -> r).toMap
      val passages = types { case r: Record.Passage => r }
      val pieces = types { case r: Record.Piece => r }
      val pieceLinks = types { case r: Record.PieceLink => r }
      val intervals = types { case r: Record.Interval => r }
      validateIntervals(intervals)
      def resolves(link: Link): Boolean = link match {
        case Link.Exact(k) => keyed.contains(k)
        case Link.Generation(id) => generations.contains(id)
        case Link.PassageAt(origin, pos) => passages.exists(p => p.origin == origin && p.position == pos)
        case Link.PassageId(origin, id) => passages.exists(p => p.origin == origin && p.id == id)
        case Link.PieceId(origin, id) => pieces.exists(p => p.id.origin == origin && p.id.id == id)
      }
      rows.foreach(row => demand(links(row).forall(resolves), Refusal.MissingLink, Some(row.kind)))
      demand(pieces.map(p => (p.id.origin, p.id.ordinal)).distinct.size == pieces.size, Refusal.InvalidDensity, Some(Kind.Piece))
      pieceLinks.foreach { l =>
        demand(pieces.exists(p => p.id.origin == l.origin && p.id.id == l.id && p.id.ordinal == l.position), Refusal.MissingLink, Some(Kind.PieceLink))
      }
      val stagedGenerations = types { case r: Record.StagedGeneration => r }.map(_.generation).toSet
      generations.valuesIterator.filterNot(g => g.retired || stagedGenerations(g.id.id)).foreach { g =>
        val (present, expected) = g.lineage match {
          case Some(l) =>
            val observed = pieces.filter(p => intervals.exists(i => i.segment == SegmentKind.Piece && i.lineage == l.id &&
              i.since.exists(_ <= l.version) && i.until.forall(_ > l.version) && i.origin == p.id.origin &&
              i.lo.minor <= p.id.ordinal && p.id.ordinal < i.hi.minor))
            (observed, l.pieces)
          case None =>
            val own = pieces.filter(_.id.origin == g.id.id)
            (own, own.size.toLong)
        }
        if (g.format.exists(chronicle.GenerationRows.formats.contains))
          demand(present.forall(p => pieceLinks.exists(link => link.origin == p.id.origin && link.id == p.id.id)), Refusal.MissingLink, Some(Kind.Piece))
        validateDense(Kind.Piece, 0, expected, present.map(_.id.ordinal.toLong).sorted.iterator)
      }
      val indexPieces = types { case r: Record.IndexPiece => r }
      types { case r: Record.IndexInstallation => r }.foreach { i =>
        val own = indexPieces.filter(_.installation == i.id)
        validateDense(Kind.IndexPiece, 0, i.pieceCount, own.map(_.slot.toLong).sorted.iterator)
      }
      val valueBlocks = types { case r: Record.ValueBlock => r }.groupBy(r => (r.parent, r.field))
      var used = Set.empty[(Key, ValueField)]
      rows.foreach { r => values(r).foreach {
        case (f, Value.Blocked(form, ref)) =>
          val id = (key(r), f); val check = new ByteCheck(ref)
          val blocks = valueBlocks.getOrElse(id, Vector.empty).sortBy(_.offset)
          blocks.foreach(b => check.block(b.offset, b.bytes))
          check.finish()
          if (form == ValueForm.SemanticJson) {
            // The test corpus is small. A native exporter validates and hashes canonical JSON with bounded reads.
            val bytes = blocks.flatMap(_.bytes)
            val decoded = io.circe.parser.parse(raw(bytes)).fold(_ => throw TransferFailure(Refusal.InvalidBytes, Some(r.kind)), identity)
            demand(canonicalJson(decoded) == bytes, Refusal.InvalidBytes, Some(r.kind))
          }
          used += id
        case _ => ()
      }}
      demand(valueBlocks.keySet == used, Refusal.InvalidBytes, Some(Kind.ValueBlock))
      val files = types { case r: Record.File => r }
      val blocks = types { case r: Record.FileBlock => r }
      val extents = types { case r: Record.FileExtent => r }
      files.foreach { f =>
        val proof = new ByteCheck(f.length)
        placement match {
          case Placement.Store =>
            demand(extents.isEmpty, Refusal.Placement)
            blocks.filter(_.file == f.id).sortBy(_.offset).foreach(b => proof.block(b.offset, b.bytes))
          case Placement.Files(root) =>
            demand(blocks.isEmpty, Refusal.Placement)
            extents.filter(_.file == f.id).sortBy(_.offset).foreach { ext =>
              demand(ext.root == root && ext.offset == proof.offset, Refusal.InvalidBytes, Some(Kind.FileExtent))
              val extent = new ByteCheck(ValueRef(ext.length, ext.sha256))
              while (extent.offset < ext.length) {
                val bytes = window(rows, f.id, ext.offset + extent.offset, (ext.length - extent.offset).min(BlockBytes).toInt)
                extent.window(extent.offset, bytes); proof.window(proof.offset, bytes)
              }
              extent.finish()
            }
        }
        proof.finish()
      }
      val origins = types { case r: Record.Origin => r }.map(r => r.id -> r).toMap
      val revisions = types { case r: Record.Revision => r }.map(r => r.id -> r).toMap
      val sources = types { case r: Record.Source => r }.map(r => r.session -> r).toMap
      types { case r: Record.IndexOmission => r }.foreach { r =>
        val current = sources(r.session)
        demand(!current.tombstone && current.published.contains(r.candidate) && current.owner == r.binding.owner &&
          generations(r.candidate).revision == r.binding.revision.revision && revisions(r.binding.revision).binding == r.binding.revisionBinding,
          Refusal.MissingLink, Some(r.kind))
      }
      revisions.valuesIterator.foreach { r =>
        demand(origins(r.origin).session == r.id.session && (r.origin match {
          case ArchiveOrigin.Legacy(id) => id == r.id
          case _: ArchiveOrigin.Epoch => true
        }), Refusal.MissingLink, Some(Kind.Revision))
      }
      types { case r: Record.RevisionFile => r }.foreach { r =>
        demand(revisions(r.revision).origin == r.origin.origin && origins(r.origin.origin).session == r.revision.session,
          Refusal.MissingLink, Some(r.kind))
        val proof = new ByteCheck(r.prefix)
        while (proof.offset < r.prefix.length) {
          val bytes = window(rows, r.origin, proof.offset, (r.prefix.length - proof.offset).min(BlockBytes).toInt)
          proof.window(proof.offset, bytes)
        }
        proof.finish()
      }
      types { case r: Record.CheckpointRef => r }.foreach { r =>
        val found = rows.collectFirst { case c: Record.Checkpoint if c.id == r.source => c }.get
        demand(found.outputHash == r.outputHash && found.id.stage == r.id.stage, Refusal.MissingLink, Some(r.kind))
      }
    }

    private def observed(): Vector[Record] = {
      val read = product.iterator.map {
        case (k, p: Record.IndexPiece) => p.copy(postings = words.getOrElse(k, throw TransferFailure(Refusal.InvalidPosting, Some(p.kind))).evidence)
        case (k, p: Record.Piece) => p.copy(legacySearch = p.legacySearch.map(s =>
          s.copy(postings = words.getOrElse(k, throw TransferFailure(Refusal.InvalidPosting, Some(p.kind))).evidence)))
        case (_, r) => r
      }.toVector
      demand(words.keysIterator.forall(product.contains), Refusal.InvalidPosting)
      read ++ accountRows(targetAccounts).map(Record.Account(_))
    }
    private def semanticInput(row: Record, field: ValueField, value: Value): Json = value match {
      case Value.SemanticJson(json) => json
      case Value.Blocked(ValueForm.SemanticJson, ref) =>
        val check = new ByteCheck(ref)
        val out = Vector.newBuilder[Byte]
        val parent = key(row)
        while (check.offset < ref.length) {
          val at = check.offset
          val k = Key(Kind.ValueBlock, Vector(Part.Parent(parent), Part.Num(field.ordinal), Part.Num(at)))
          val block = product.get(k).collect { case b: Record.ValueBlock => b.bytes }
            .getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(row.kind)))
          check.block(at, block)
          out ++= block
        }
        check.finish()
        io.circe.parser.parse(raw(out.result())).fold(_ => throw TransferFailure(Refusal.InvalidBytes, Some(row.kind)), identity)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind))
    }
    private def postingInput(row: Record): Option[(ValueField, Value)] = row match {
      case p: Record.Piece if p.legacySearch.nonEmpty => Some(ValueField.Payload -> p.payload)
      case p: Record.IndexPiece => Some(ValueField.Segments -> p.segments)
      case _ => None
    }
    private def postingBytes(stored: Stored): Long = {
      val extra = postingInput(stored.row).fold(0L) {
        case (_, Value.Blocked(_, ref)) => ref.length
        case _ => 0L // inline data already counts in the record length
      }
      demand(extra <= Long.MaxValue - stored.length, Refusal.Limit, Some(stored.row.kind))
      stored.length + extra
    }
    private def nativePosting(row: Record): NativePosting = row match {
      case p: Record.Piece =>
        val session = origins(p.id.origin)
        val source = product(Key(Kind.Source, Vector(Part.Id(session)))).asInstanceOf[Record.Source]
        val chunk = Wire.decode(Chunk.codecJson, semanticInput(p, ValueField.Payload, p.payload))
        val terms = SearchWords.of(SearchWords.document(chunk)).groupMapReduce(identity)(_ => 1L)(_ + _).iterator.map(CountedWord.apply).toVector
        NativePosting(source.owner, session, IndexSubject.Publication(p.id.origin), p.id.id.toString, terms)
      case p: Record.IndexPiece =>
        val owner = installations(p.installation).admissionOwner.get
        val segments = semanticInput(p, ValueField.Segments, p.segments).as[Vector[String]].fold(throw _, identity)
        NativePosting(owner, p.installation.session, p.piece.fold(p.installation.subject)(o => IndexSubject.Publication(o.origin)),
          p.id, counted(segments))
      case _ => throw TransferFailure(Refusal.InvalidPosting, Some(row.kind))
    }

    private final class Importer extends StoreImport {
      def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = unit(negatives.get(id))
      private def inspecting(freeze: Option[FreezeId]): TargetStanding = {
        val disabled = freeze.flatMap(negatives.get).orElse(targetReservation.flatMap(r => negatives.get(r.id))).map(_.disabled)
        (disabled, completeReceipt, verified, targetReservation) match {
          case (Some(d), _, _, _) => TargetStanding.Disabled(d)
          case (_, Some(c), _, _) => TargetStanding.Complete(c)
          case (_, _, Some(v), _) => TargetStanding.Verified(v)
          case (_, _, _, Some(r)) => TargetStanding.Reserved(r, progress)
          case _ => if (foreignObject || head != pristine) TargetStanding.Occupied else TargetStanding.Empty(inventory)
        }
      }
      def standing(freeze: Option[FreezeId]): IO[TargetStanding] = unit(inspecting(freeze))
      def preflight(r: Reservation, manifest: SealedManifest, view: ExportView): IO[Admission] = {
        val inspect = unit {
          r.matches(manifest)
          demand(r.target == targetId && view.witness == ExportWitness.Source(r.frozen), Refusal.WrongReservation)
          demand(r.placement == adoptedPlacement, Refusal.Placement)
          val incoming = r.frozen.header
          demand(incoming.accountKeyIdentity == accountKey, Refusal.AccountKey)
          demand(incoming.deployment == deployment && incoming.adoption == adoption && incoming.policy == policy, Refusal.Deployment)
          val observed = inventory; observed.requireEmpty(); Admission(r, observed)
        }
        inspect.flatMap { admission =>
          var certified = emptyIndex[Frame]
          val traced = new ExportView {
            def witness: ExportWitness = view.witness
            def validateClosure: IO[Unit] = view.validateClosure
            def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = view.fileWindow(file, offset, length)
            def requireUnchanged: IO[Unit] = view.requireUnchanged
            def page(kind: Kind, after: Option[Cursor]): IO[Page] = view.page(kind, after).map { page =>
              page.records.foreach { row =>
                row match { case j: Record.Job => options.precision.check(j); case _ => () }
                val k = key(row)
                demand(!certified.contains(k), Refusal.Duplicate, Some(kind))
                val evidence = frame(row)
                if (postingInput(row).nonEmpty)
                  demand(postingBytes(Stored(row, evidence.length)) <= Bounds.Production.bytes, Refusal.Limit, Some(kind), Some(rangeOf(k)))
                certified += k -> evidence
              }
              page
            }
          }
          ExportView.scan(traced, Bounds.Production).flatMap { observed =>
            IO(manifest.requireSame(observed)) *> unit { pendingCertificates += admission -> certified; admission }
          }
        }
      }
      def reserve(admission: Admission): IO[TargetStanding] = unit {
        val r = admission.reservation
        demand(r.target == targetId, Refusal.WrongReservation)
        demand(!negatives.contains(r.id), Refusal.Disabled)
        targetReservation match {
          case Some(prior) => demand(prior == r, Refusal.WrongReservation)
          case None =>
            authorizedRoot(r.frozen.request)
            val observed = inventory; observed.requireEmpty()
            demand(observed == admission.inventory, Refusal.TargetChanged)
            certificate = pendingCertificates.getOrElse(admission, throw TransferFailure(Refusal.WrongReservation))
            pendingCertificates = Map.empty
            targetReservation = Some(r); head = advanced
        }
        inspecting(Some(r.id))
      }
      private def matching(r: Reservation): Unit = demand(targetReservation.contains(r), Refusal.WrongReservation)
      private def writable(r: Reservation): Unit = {
        matching(r); demand(!negatives.contains(r.id), Refusal.Disabled)
        demand(verified.isEmpty && completeReceipt.isEmpty, Refusal.NotImporting)
      }
      def journal(r: Reservation): IO[Progress] = unit { matching(r); progress }
      def committed(r: Reservation, seq: Sequence): IO[Option[JournalEntry]] = unit { matching(r); ledger.get(seq) }
      private def evidence(at: NativeHead, changed: Int, bytes: Long): CommitEvidence = options.backend match {
        case Backend.MongoDB => CommitEvidence.Mongo(at, NativeCost.Mongo(changed + 1, changed + 1, bytes))
        case Backend.ClickHouse => CommitEvidence.ClickHouse(at, NativeCost.ClickHouse(changed + 1, bytes, 0, 0), Vector.empty)
      }
      private def record(r: Reservation, next: Progress, digest: Digest, data: Int, bytes: Long): JournalEntry = {
        val newHead = advanced
        val entry = JournalEntry(r, progress, next, digest, evidence(newHead, data, bytes))
        ledger += progress.sequence -> entry; progress = next; head = newHead
        entry
      }
      def commit(copy: ImportUnit): IO[JournalEntry] = unit {
        val r = copy.reservation
        writable(r); copy.check(Bounds.Production)
        ledger.get(copy.expected.sequence) match {
          case Some(old) =>
            demand(old.digest == copy.digest && old.expected == copy.expected && old.next == copy.next, Refusal.JournalDivergence); old
          case None =>
            demand(copy.expected.sequence == progress.sequence, Refusal.JournalGap)
            demand(copy.expected == progress, Refusal.JournalDivergence)
            val keyed = copy.page.records.map(r => (key(r), r, frame(r)))
            demand(keyed.map(_._1).distinct.size == keyed.size && keyed.forall { (k, _, _) =>
              !staging.contains(k) && !accountFrames.contains(k)
            }, Refusal.Duplicate)
            val next = copy.next
            val bytes = keyed.map(_._3.length).sum
            before()
            try targetAccounts.imported(copy.page.records.collect { case r: Record.Account => r.account })
            catch {
              case e: AccountImportRefused => throw TransferFailure(if (e.refusal == ponygirls.auth.AccountImportRefusal.Duplicate) Refusal.Duplicate else Refusal.InvalidRecord)
            }
            keyed.foreach { (k, row, evidence) => row match {
              case _: Record.Account => accountFrames += k -> evidence
              case _ =>
                val stored = Stored(row, evidence.length)
                staging += k -> stored
                if (!isAdmission(row)) promotion += k -> stored
                admissionRows(row).foreach { a => promotion += key(a) -> Stored(a, encode(a).size.toLong) }
                row match { case e: Record.FileExtent => extents += k -> e; case _ => () }
            }}
            val entry = record(r, next, copy.digest, copy.page.records.size, bytes)
            after(); entry
        }
      }
      private def bounded[A](rows: Iterator[(Key, A)], bounds: Bounds)(weight: A => Long): (Vector[(Key, A)], Boolean, Long) = {
        val pending = rows.buffered
        val out = Vector.newBuilder[(Key, A)]
        var byteCount = 0L
        var count = 0
        var fits = true
        while (pending.hasNext && count < bounds.records && fits) {
          val cost = weight(pending.head._2)
          fits = cost <= bounds.bytes - byteCount
          if (fits) { out += pending.next(); byteCount += cost; count += 1 }
        }
        demand(count != 0 || !pending.hasNext, Refusal.Limit, if (pending.hasNext) Some(pending.head._1.kind) else None)
        (out.result(), pending.hasNext, byteCount)
      }

      // Link's bytes are importer-owned. Distinct durable continuations keep validation and promotion separate.
      private val Proof = 1.toByte
      private val Promote = 3.toByte
      private def cursor(snapshot: Digest, key: Key): Bytes = {
        // Account comparison order is local to this checker, not an export cursor. Its fingerprint key is a
        // private durable position just like the remaining keys (treat the whole position as redacted).
        val portable = if (key.kind.accountKind.isEmpty) Cursor(key.kind, snapshot, CursorPosition.Keyset(key))
          else Cursor(key.kind, snapshot, CursorPosition.Account(targetIssuer, key.parts.head.asInstanceOf[Part.Hash].value.bytes))
        utf8(encodeCursor(portable))
      }
      private def position(snapshot: Digest, bytes: Bytes): Key = {
        val c = decodeCursor(raw(bytes))
        c.check(c.kind, snapshot)
        c.position match {
          case CursorPosition.Keyset(k) => k
          case _: CursorPosition.Account => Key(c.kind, Vector(Part.Hash(Digest(c.accountPosition(targetIssuer)))))
        }
      }
      private def beyond[A](rows: TreeMap[Key, A], after: Bytes, snapshot: Digest): Iterator[(Key, A)] =
        if (after.isEmpty) rows.iterator else {
          val last = position(snapshot, after)
          rows.iteratorFrom(last).dropWhile(_._1 == last)
        }
      private final case class Plan(next: Option[Bytes], digest: Digest, rows: Int, bytes: Long, apply: () => Unit)

      private def prove(after: Bytes, snapshot: Digest, bounds: Bounds): Plan = {
        demand(certificate.size.toLong == staging.size.toLong + accountFrames.size, Refusal.ManifestMismatch)
        // The certificate design avoids rereading an entire file/prefix or reassembling a blocked value in a
        // transaction: source closure is bound to the exact sealed frames; check that exact image piece by piece.
        val (page, more, bytes) = bounded(beyond(certificate, after, snapshot), bounds)(_.length)
        page.foreach { (k, expected) =>
          val found = if (k.kind.accountKind.nonEmpty) accountFrames.get(k) else staging.get(k).filter(_.length == expected.length).map(s => frame(s.row))
          demand(found.contains(expected), Refusal.ManifestMismatch, Some(k.kind), Some(rangeOf(k)))
        }
        val next = if (more) Vector(Proof) ++ cursor(snapshot, page.last._1)
          else if (extents.nonEmpty) Vector(Extent) else Vector(Promote)
        Plan(Some(next), frameDigest("memory-closure", page.map(_._2.digest.bytes)*), page.size, bytes, () => ())
      }

      /** Shared filesystem bytes aren't staged frames: independently rehash each slice before the first link. */
      private def proveExtent(after: Bytes, snapshot: Digest, bounds: Bounds): Plan = {
        val (k, e, hash) = if (after.isEmpty) {
          val (k, e) = extents.head
          (k, e, ResumableSha256())
        } else {
          val n = after.head & 255
          val k = position(snapshot, after.drop(1 + n))
          val state = if (n == 0) ResumableSha256() else ResumableSha256.resume(after.slice(1, 1 + n).toArray)
          (k, extents(k), state)
        }
        val remaining = e.length - hash.length
        val available = math.min(math.min(remaining, bounds.bytes), BlockBytes).toInt
        // The serialized SHA state contains its pending input. A partial extent may commit only compressed blocks;
        // a final short tail can use the digest immediately, without keeping any state in the continuation.
        val count = if (available.toLong == remaining) available else available & ~63
        demand(count > 0, Refusal.Limit, Some(e.kind), Some(rangeOf(k)))
        val start = e.objectOffset + hash.length
        val data = objectBytes.getOrElse(e.objectId, throw TransferFailure(Refusal.InvalidBytes, Some(e.kind)))
        demand(start <= data.size.toLong - count, Refusal.InvalidBytes, Some(e.kind))
        val chunk = data.slice(start.toInt, (start + count).toInt)
        hash.update(chunk.toArray)
        val next = if (hash.length == e.length) {
          demand(Digest(hash.digest.toVector) == e.sha256, Refusal.InvalidBytes, Some(e.kind))
          extents.iteratorFrom(k).drop(1).nextOption().fold(Vector(Promote)) { (nextKey, _) =>
            Vector(Extent, 0.toByte) ++ cursor(snapshot, nextKey)
          }
        } else {
          val state = hash.state.toVector
          Vector(Extent, state.size.toByte) ++ state ++ cursor(snapshot, k)
        }
        Plan(Some(next), frameDigest("memory-extent", encodeKey(k), Digest.hash(chunk).bytes), 1, count, () => ())
      }

      private def link(after: Bytes, snapshot: Digest, bounds: Bounds): Plan = {
        val (page, more, bytes) = bounded(beyond(promotion, after, snapshot), bounds)(_.length)
        val next = Option.when(more)(Vector(Promote) ++ cursor(snapshot, page.last._1))
        Plan(next, frameDigest("memory-link", page.map((_, v) => encode(v.row))*), page.size, bytes, () => {
          page.foreach { (k, stored) =>
            val row = stored.row
            product += k -> row
            if (postingInput(row).nonEmpty) postingsToBuild += k -> stored
            row match {
              case g: Record.Generation => origins += g.id.id -> g.id.session
              case i: Record.IndexInstallation => installations += i.id -> i
              case _ => ()
            }
          }
          if (next.isEmpty) {
            staging = emptyIndex; certificate = emptyIndex; promotion = emptyIndex; extents = emptyIndex; accountFrames = Map.empty
          }
        })
      }

      def fill(r: Reservation, previous: Progress, bounds: Bounds): IO[JournalEntry] = unit {
        writable(r)
        ledger.get(previous.sequence) match {
          case Some(old) => demand(old.expected == previous, Refusal.JournalDivergence); old
          case None =>
            demand(previous.sequence == progress.sequence, Refusal.JournalGap)
            demand(previous == progress, Refusal.JournalDivergence)
            val snapshot = ExportWitness.Source(r.frozen).snapshot
            val plan = previous.phase match {
              case Phase.Link(None) => prove(Vector.empty, snapshot, bounds)
              case Phase.Link(Some(at)) if at.head == Proof => prove(at.tail, snapshot, bounds)
              case Phase.Link(Some(at)) if at.head == Extent =>
                authorizedRoot(r.frozen.request)
                proveExtent(at.tail, snapshot, bounds)
              case Phase.Link(Some(at)) if at.head == Promote => link(at.tail, snapshot, bounds)
              case Phase.Fill(after) =>
                val (page, more, bytes) = bounded(beyond(postingsToBuild, after.getOrElse(Vector.empty), snapshot), bounds)(postingBytes)
                val next = Option.when(more)(cursor(snapshot, page.last._1))
                val made = page.map((k, row) => k -> nativePosting(row.row))
                val digest = frameDigest("memory-postings", made.flatMap((k, p) => Vector(encodeKey(k), p.evidence.digest.bytes))*)
                Plan(next, digest, made.size, bytes, () => { words ++= made })
              case _ => throw TransferFailure(Refusal.NotImporting)
            }
            val digest = TheJournal.maintenanceDigest(r, previous, plan.next, plan.digest)
            val next = Progress.maintained(previous, plan.next)
            before()
            plan.apply()
            val entry = record(r, next, digest, plan.rows, plan.bytes)
            after(); entry
        }
      }
      def disable(c: Cancelling): IO[Disabled] = atSource(SourceStanding.Cancelling(c),!negatives.contains(c.frozen.request.id)) { matches =>
        val request = c.frozen.request
        demand(request.successor == targetId, Refusal.WrongReservation)
        negatives.get(request.id) match {
          case Some(saved) => demand(saved.cancelling == c, Refusal.WrongReservation); saved.disabled
          case None =>
            demand(matches && completeReceipt.isEmpty && targetReservation.forall(_.frozen == c.frozen), Refusal.WrongReservation)
            val d = Disabled(request.id, targetId, token())
            negatives += request.id -> NegativeDecision(c,d)
            if (targetReservation.exists(_.id == request.id)) head = advanced
            d
        }
      }
      def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = unit[ExportWitness.Target] {
        val r = targetReservation.getOrElse(throw TransferFailure(Refusal.NotImporting))
        demand(progress.phase == Phase.Ready && !negatives.contains(r.id), Refusal.NotReady)
        ExportWitness.Target(r, head)
      }.flatMap { at =>
        def check(): Unit = {
          demand(head == at.head && !negatives.contains(at.reservation.id), Refusal.TargetChanged)
          authorizedRoot(at.reservation.frozen.request)
        }
        work(view(at, targetIssuer, bounds, check, () => observed()))
      }
      def verifyAt(r: Reservation, at: ReadbackWitness): IO[Verified] = unit {
        matching(r); demand(at.reservation == r, Refusal.WrongReservation)
        demand(!negatives.contains(r.id), Refusal.Disabled)
        verified match {
          case Some(v) if at.readHead == v.readHead => v
          case _ =>
            writable(r)
            demand(progress.phase == Phase.Ready, Refusal.NotReady)
            demand(at.readHead == head, Refusal.TargetChanged)
            authorizedRoot(r.frozen.request)
            val v = Verified(r, head, advanced); verified = Some(v); head = v.verifiedHead; v
        }
      }
      def complete(v: Verified, r: Retirement, root: Option[RootHandoff]): IO[Complete] = atSource(SourceStanding.Retired(r),completeReceipt.isEmpty) { matches =>
        demand(r.verified == v && r.reservation == v.reservation, Refusal.WrongRetirement)
        completeReceipt match {
          case Some(c) => demand(c.verified == v && c.retirement == r && c.handoff == root, Refusal.WrongRetirement); c
          case None =>
            demand(verified.contains(v) && head == v.verifiedHead, Refusal.TargetChanged)
            demand(matches, Refusal.WrongRetirement)
            authorizedRoot(r.reservation.frozen.request)
            demand(r.reservation.placement match {
              case Placement.Store => root.isEmpty
              case Placement.Files(binding) => root.exists(p => p.root == binding && p.retirement == r && handoffReceipt.contains(p))
            }, Refusal.RootAuthority)
            val c = Complete(v, r, advanced, root); completeReceipt = Some(c); head = c.head; c
        }
      }
    }
  }
}

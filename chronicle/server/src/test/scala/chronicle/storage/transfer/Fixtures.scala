package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.storage.files.{FileLayout, ObjectId, RootBinding}
import chronicle.SearchWords
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.UUID
import ponygirls.auth.{AccountImportRefused, AccountOrigin, AccountOutcome, AccountRecord, AccountUser, DeclaredDirectory, Derived, ImperativeSettings, IndexingChoice, IndexingPolicy, IndexingService, ManagedToken, MemoryAccountStorage, NewCredentials, PasswordDerivations, PasswordHasher, SignupResult, Totp, TotpVault}
import Manifest.*

private[chronicle] object Fixtures {
  def id(n: Long): UUID = new UUID(0L, n)
  val now: Instant = Instant.parse("2026-01-02T03:04:05.123456Z")
  val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
  val hash: Digest = Digest.hash(utf8("test"))
  val opaque: Value = Value.Opaque(utf8("{\"x\":-0,\"y\":1.20e+2}"))
  val nil: Value = Value.SemanticJson(Json.Null)
  val fileBytes: Bytes = Vector.fill(BlockBytes - 1)('x'.toByte) ++ utf8("€!")
  val filePrefix: Bytes = fileBytes.take(BlockBytes + 2)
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
  val vector = VectorBits.Present(2, Vector(0x80000000, 0x3eaaa000))
  val rawPath = "out.jsonl"
  val fileRoot = RootBinding(FileLayout.Version, id(1), id(3), 9, 17)
  val objectId: ObjectId = ObjectId(17, 81)
  val text = "quartz quartz zebra"
  val expectedWords: Vector[CountedWord] = Vector(CountedWord("zebra", 1), CountedWord("quartz", 2))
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
    val bytes = if (large) fileBytes else utf8("old\nnew\n")
    val prefixBytes = if (large) filePrefix else bytes.take(4)
    val cpBytes = Vector.fill(BlockBytes - 1)('x'.toByte) ++ utf8("😀")
    val cp = Record.Checkpoint(checkpoint, "input", "output", None,
      if (large) Value.Blocked(ValueForm.Opaque, ref(cpBytes)) else opaque)
    val fileEmpty = FileId(legacy, 0)
    val revision = RevisionId(session, 2)
    val earlier = revision.copy(revision = 1)
    val first = PieceId(gen, 0, id(40)); val second = PieceId(gen, 1, id(41))
    val message = "text"
    val group = id(5)
    val cohort = id(51)
    val terminal = id(70)
    val span = SpanBytes(message, 0, 0, 1)
    def prefix(b: Bytes): Prefix = Prefix(1, 1, b.size.toLong, 4, 1, Vector.fill(40)(1.toByte), hash, Some(now))
    def posting(p: PieceId): PostingEvidence = PostingEvidence.fromWords(owner, session, IndexSubject.Publication(p.origin), p.id.toString, expectedWords)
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
      Record.Revision(earlier, id(13), epoch, Some(ref(prefixBytes).sha256.hex), nil, Some(prefix(prefixBytes)), 1, 1),
      Record.Revision(revision, id(14), epoch, Some(ref(bytes).sha256.hex), nil, Some(prefix(bytes)), 1, 1),
      Record.Origin(epoch, session, Some(rawPath), 1, 1), Record.Message(epoch, 0, message, value("x")), Record.RecordKey(epoch, 0, hash),
      Record.RevisionFile(earlier, 0, file, rawPath, ref(prefixBytes)), Record.RevisionFile(revision, 0, file, rawPath, ref(bytes)),
      Record.File(file, ref(bytes)),
      Record.IngestReceipt(owner, "source", id(71), "receipt", nil), Record.TerminalUpload(terminal, owner, "source", id(71), 2,
        session, id(12), true, nil, "intent", UploadBase(0, 0, 0, 0, 0), prefix(bytes), 1, 0, Terminal.Committed,
        Some(nil), None, now.plusSeconds(3), now), Record.UploadPart(terminal, 0, "part", 1, bytes.size.toLong, 1),
      jobRow(), Record.Collector(owner, "collector", 30, nil, now), Record.CohortRequest(owner, cohort, profile, "selected", nil, now),
      Record.CohortMember(owner, cohort, session, 2, job, 2, Some(gen), Some(newer), None), Record.Continuation(job, checkpointRef.run),
      cp, Record.CheckpointRef(checkpointRef, checkpoint, "ref-input", "output"),
      Record.Attempt(AttemptWindow(job, 2, 0), 1, "attempt", 23, None, Some(0), None, None),
      Record.Partial(AttemptWindow(job, 2, 1), profile, "content", "partial", 1, 2, 1, 1, Vector(1), id(28), "format", nil, "kept"),
      Record.ActiveChain(AttemptWindow(job, 2, 1), Some(id(28))), Record.StagedGeneration(staged, job, PublicationPhase.Pieces, nil),
      Record.Generation(GenerationId(session, gen), 1, profile, Some("ContextAwareProblemsLineage"), 2, false, Some(checkpointRef.run.run),
        Some(Lineage(gen, 0, None, None, None, 2))),
      Record.Generation(GenerationId(session, newer), 2, profile, Some("ContextAwareProblemsLineage"), 2, false, Some(job.run),
        Some(Lineage(gen, 1, Some(gen), Some(1), Some(nil), 2))),
      Record.Generation(GenerationId(session, staged), 2, profile, Some("ContextAwareProblemsLineage"), 0, false, Some(job.run), None),
      Record.Generation(GenerationId(session, id(22)), 1, profile, None, 0, true, None, None),
      Record.Interval(gen, SegmentKind.Piece, Some(0), Some(gen), Position(0, 0), gen, None, Position(0, 2)),
      Record.Passage(gen, 0, firstPassage, value("s"), nil, 1), Record.Passage(gen, 3, otherPassage, value("s"), nil, 1),
      Record.Span(gen, firstPassage, 0, span), Record.Span(gen, otherPassage, 0, span), Record.Context(gen, 0, span),
      Record.Piece(first, value(text), vector, Some(LegacySearch(None, vector, posting(first)))), Record.Piece(second, value(text), vector, Some(LegacySearch(Some(1), vector, posting(second)))),
      Record.PieceLink(gen, first.id, 0, 0), Record.PieceLink(gen, second.id, 1, 3), Record.PublicationTag(gen, "zebra"),
      Record.LineageTag(gen, "zebra", 2), Record.TagDelta(staged, "quartz", -1),
      Record.IndexExpectation("chronicle-heads", session, 1, true, Some(owner), Some(newer), Some(profile),
        IndexPolicy.MetadataOnly(Omission.Vector), None, Some(description)),
      Record.IndexExpectation(held.namespace, session, 1, true, Some(owner), Some(newer), Some(profile),
        IndexPolicy.Held(Hold.IndexingDisabled), Some(held), Some(description)),
      Record.IndexInstallation(installation, 1, Some(profile), Some(space), Vector(owner), Some(owner), InstallationState.Installed, 2, hash, description, None, ponygirls.retrieval.lexical.LexicalRule.id, Some(HeldVectorForm.Float32)),
      Record.IndexInstallation(held, 1, Some(profile), Some(space), Vector(owner), Some(owner), InstallationState.Held, 2, hash, description,
        Some(IndexBinding(revision, id(14), 2, 1, Some(installation), None, None, 2, Some(hash), 2)),
        ponygirls.retrieval.lexical.LexicalRule.id, Some(HeldVectorForm.Float16)),
      Record.AdmissionAccount(held.namespace, owner), Record.AdmissionAccount("chronicle-heads", owner),
      Record.AdmissionMember(held.namespace, owner, group.toString), Record.AdmissionMember("chronicle-heads", owner, group.toString))
    val indexPieces = for { install <- Vector(installation, held); p <- Vector(first, second) } yield
      Record.IndexPiece(install, p.ordinal, p.id.toString, Some(p), Option.when(p.ordinal == 1)(87), true, vector, value(text), nil, nil, posting(p))
    val legacyRows = Vector(Record.Source(legacySession, owner, "legacy", 1, None, false),
      Record.Revision(legacyRevision, id(91), legacy, Some(ref(Vector.empty).sha256.hex), nil, None, 0, 1),
      Record.Origin(legacy, legacySession, None, 0, 0), Record.RevisionFile(legacyRevision, 0, fileEmpty, "empty", ref(Vector.empty)),
      Record.File(fileEmpty, ref(Vector.empty)))
    Seed(header(placement), core ++ legacyRows ++ spanIntervals ++ indexPieces ++ fileRecords ++ valueRecords,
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
  enum Mutation { case MoveHead, SubstitutePosting, SubstituteOwner, RemovePiece, ExtraPosting, RemoveAdmission, SetEligibility, DamageObject }
  final case class Options(backend: Backend = Backend.MongoDB, targetPlacement: Option[Placement] = None,
    precision: QueuePrecision = QueuePrecision.Microseconds, emptyAccountPages: Boolean = true)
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
  }

  def memory(seed: Seed, options: Options): Resource[IO, Pair] = Resource.eval(accounts.map(a => new InMemory(seed, options, a)))

  private final case class NativePosting(owner: String, session: UUID, origin: UUID, id: UUID, words: Vector[CountedWord]) {
    def evidence: PostingEvidence = PostingEvidence.fromWords(owner, session, IndexSubject.Publication(origin), id.toString, words)
  }
  private final class InMemory(seed: Seed, options: Options, sourceAccounts: Vector[AccountRecord]) extends Pair {
    private val lock = new Object
    private def unit[A](f: => A): IO[A] = IO(lock.synchronized(f))
    val targetId: TargetId = TargetId(id(111), "fixture", options.backend)
    private val adoptedPlacement = options.targetPlacement.getOrElse(seed.header.placement)
    private val sourceIssuer = id(112)
    private val targetIssuer = id(113)
    private val pristine = NativeHead(targetId, 0, Vector.empty)
    private var head = pristine
    private var pg: SourceStanding = SourceStanding.Active(seed.header.archive)
    private var thawed = Option.empty[Cancelling]
    private var targetReservation = Option.empty[Reservation]
    private var negatives = Map.empty[FreezeId, Disabled]
    private var verified = Option.empty[Verified]
    private var completeReceipt = Option.empty[Complete]
    private var progress = Progress.Initial
    private var ledger = Map.empty[Sequence, JournalEntry]
    private var staging = Map.empty[Key, Record]
    private var product = Map.empty[Key, Record]
    private var words = Map.empty[Key, NativePosting]
    private val targetAccounts = new MemoryAccountStorage(clock)
    private var objectBytes = seed.objects
    private var foreignObject = false
    private var fault = Option.empty[FailurePoint]
    private var emptyPages = 0
    private var rootOwner = Option.empty[FreezeRequest]
    private var reclaimReceipt = Option.empty[RootReclaim]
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
    def foreign: IO[Unit] = unit { foreignObject = true } // does not mutate the runtime head
    def ordinaryWrite: IO[Unit] = unit {
      demand(completeReceipt.nonEmpty, Refusal.NotReady)
      val entry = Record.Epochs(99, 99)
      product = product.updated(key(entry), entry); head = advanced
    }
    def mutate(change: Mutation): IO[Unit] = unit {
      // Deliberately bypass the admission gate, as a storage corruption/fault, not a serving writer.
      def somePie = words.keysIterator.find(_.kind == Kind.IndexPiece).getOrElse(throw TransferFailure(Refusal.MissingLink))
      change match {
        case Mutation.MoveHead => ()
        case Mutation.SubstitutePosting =>
          val k = somePie; val old = words(k)
          words = words.updated(k, old.copy(words = old.words.updated(0, old.words.head.copy(word = "different"))))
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
            demand(pg == SourceStanding.Cancelling(c) && c.frozen.request == request && negatives.get(request.id).contains(d), Refusal.RootAuthority)
            reclaimReceipt.getOrElse {
              val proof = RootReclaim(root, c, d, token()); reclaimReceipt = Some(proof); proof
            }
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
      def standing: IO[SourceStanding] = unit(pg)
      def freeze(request: FreezeRequest): IO[Frozen] = unit {
        demand(request.placement == seed.header.placement, Refusal.Placement)
        authorizedRoot(request)
        pg match {
          case SourceStanding.Active(_) if !thawed.exists(_.frozen.request.id == request.id) =>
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
        demand(disabled.id == request.id && disabled.target == request.successor && negatives.get(request.id).contains(disabled), Refusal.Disabled)
        if (!thawed.contains(c)) {
          demand(pg == SourceStanding.Cancelling(c), Refusal.SourceChanged)
          authorizedRoot(request)
          demand(request.placement match {
            case Placement.Store => reclaim.isEmpty
            case Placement.Files(root) => reclaim.exists(p => p.root == root && p.cancelling == c && p.disabled == disabled && reclaimReceipt.contains(p))
          }, Refusal.RootAuthority)
          pg = SourceStanding.Active(seed.header.archive); thawed = Some(c)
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
      def validateClosure: IO[Unit] = unit { check(); validate(rows(), at.header.placement) }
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
    private def validate(rows: Vector[Record], placement: Placement): Unit = {
      def types[A <: Record](collect: PartialFunction[Record, A]): Vector[A] = rows.collect(collect)
      val keyed = rows.map(r => key(r) -> r).toMap
      demand(rows.size == keyed.size, Refusal.Duplicate)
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
      generations.values.foreach { g =>
        g.lineage.foreach { l =>
          val present = pieces.filter(p => intervals.exists(i => i.segment == SegmentKind.Piece && i.lineage == l.id &&
            i.since.exists(_ <= l.version) && i.until.forall(_ > l.version) && i.origin == p.id.origin &&
            i.lo.minor <= p.id.ordinal && p.id.ordinal < i.hi.minor))
          demand(present.forall(p => pieceLinks.exists(link => link.origin == p.id.origin && link.id == p.id.id)), Refusal.MissingLink, Some(Kind.Piece))
          validateDense(Kind.Piece, 0, l.pieces, present.map(_.id.ordinal.toLong).sorted.iterator)
        }
      }
      val indexPieces = types { case r: Record.IndexPiece => r }
      types { case r: Record.IndexInstallation => r }.foreach { i =>
        val own = indexPieces.filter(_.installation == i.id)
        validateDense(Kind.IndexPiece, 0, i.pieceCount, own.map(_.slot.toLong).sorted.iterator)
      }
      val valueBlocks = types { case r: Record.ValueBlock => r }.groupBy(r => (r.parent, r.field))
      var used = Set.empty[(Key, ValueField)]
      rows.foreach { r => values(r).foreach {
        case (f, Value.Blocked(_, ref)) =>
          val id = (key(r), f); val check = new ByteCheck(ref)
          valueBlocks.getOrElse(id, Vector.empty).sortBy(_.offset).foreach(b => check.block(b.offset, b.bytes))
          check.finish(); used += id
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
      types { case r: Record.RevisionFile => r }.foreach { r =>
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
        case (k, p: Record.Piece) => p.copy(legacySearch = p.legacySearch.flatMap(s => words.get(k).map(w => s.copy(postings = w.evidence))))
        case (_, r) => r
      }.toVector
      demand(words.keysIterator.forall(product.contains), Refusal.InvalidPosting)
      read ++ accountRows(targetAccounts).map(Record.Account(_))
    }
    private def nativePosting(row: Record, linked: Map[Key, Record]): Option[NativePosting] = {
      def counted(v: Value): Vector[CountedWord] = {
        val text = v match {
          case Value.Opaque(b) => new String(b.toArray, java.nio.charset.StandardCharsets.UTF_8)
          case _ => throw TransferFailure(Refusal.InvalidPosting)
        }
        SearchWords.of(text).groupMapReduce(identity)(_ => 1L)(_ + _).iterator.map(CountedWord.apply).toVector
      }
      val sources = linked.valuesIterator.collect { case s: Record.Source => s.session -> s.owner }.toMap
      row match {
        case p: Record.Piece if p.legacySearch.nonEmpty =>
          val source = linked.valuesIterator.collectFirst { case g: Record.Generation if g.id.id == p.id.origin => g.id.session }.get
          Some(NativePosting(sources(source), source, p.id.origin, p.id.id, counted(p.payload)))
        case p: Record.IndexPiece =>
          val owner = linked.valuesIterator.collectFirst { case i: Record.IndexInstallation if i.id == p.installation => i.admissionOwner }.flatten.get
          Some(NativePosting(owner, p.installation.session, p.piece.get.origin, UUID.fromString(p.id), counted(p.body)))
        case _ => None
      }
    }

    private final class Importer extends StoreImport {
      private def inspecting(freeze: Option[FreezeId]): TargetStanding = {
        (freeze.flatMap(negatives.get), completeReceipt, verified, targetReservation) match {
          case (Some(d), _, _, _) => TargetStanding.Disabled(d)
          case (_, Some(c), _, _) => TargetStanding.Complete(c)
          case (_, _, Some(v), _) => TargetStanding.Verified(v)
          case (_, _, _, Some(r)) => negatives.get(r.id).fold[TargetStanding](TargetStanding.Reserved(r, progress))(TargetStanding.Disabled(_))
          case _ => if (foreignObject || head != pristine) TargetStanding.Occupied else TargetStanding.Empty(inventory)
        }
      }
      def standing(freeze: Option[FreezeId]): IO[TargetStanding] = unit(inspecting(freeze))
      def preflight(r: Reservation, manifest: SealedManifest, view: ExportView): IO[Admission] = {
        def check(after: Option[Cursor]): IO[Unit] = view.page(Kind.Job, after).flatMap { p =>
          IO(p.records.foreach { case j: Record.Job => options.precision.check(j); case _ => throw TransferFailure(Refusal.InvalidRecord) }) *>
            p.next.fold(IO.unit)(c => check(Some(c)))
        }
        (unit {
          r.matches(manifest)
          demand(r.target == targetId && view.witness == ExportWitness.Source(r.frozen), Refusal.WrongReservation)
          demand(r.placement == adoptedPlacement, Refusal.Placement)
          val observed = inventory; observed.requireEmpty(); observed
        }, view.validateClosure *> check(None) *> view.requireUnchanged).mapN((i, _) => Admission(r, i))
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
            val keyed = copy.page.records.collect { case row if row.kind.accountKind.isEmpty => key(row) -> row }
            demand(keyed.map(_._1).distinct.size == keyed.size && keyed.forall((k, _) => !staging.contains(k)), Refusal.Duplicate)
            val newStaging = staging ++ keyed
            val next = copy.next
            val bytes = copy.page.records.map(r => encode(r).size.toLong).sum
            before()
            try targetAccounts.imported(copy.page.records.collect { case r: Record.Account => r.account })
            catch {
              case e: AccountImportRefused => throw TransferFailure(if (e.refusal == ponygirls.auth.AccountImportRefusal.Duplicate) Refusal.Duplicate else Refusal.InvalidRecord)
            }
            staging = newStaging
            val entry = record(r, next, copy.digest, copy.page.records.size, bytes)
            after(); entry
        }
      }
      def fill(r: Reservation, previous: Progress, bounds: Bounds): IO[JournalEntry] = unit {
        writable(r)
        ledger.get(previous.sequence) match {
          case Some(old) => demand(old.expected == previous, Refusal.JournalDivergence); old
          case None =>
            demand(previous.sequence == progress.sequence, Refusal.JournalGap)
            demand(previous == progress, Refusal.JournalDivergence)
            val (work, next, link) = previous.phase match {
              case Phase.Link(None) =>
                validate(staging.valuesIterator.toVector ++ accountRows(targetAccounts).map(Record.Account(_)), r.placement)
                (Vector.empty[(Key, Record)], None, true)
              case Phase.Fill(after) =>
                val at = after.fold(0)(b => ByteBuffer.wrap(b.toArray).getLong.toInt)
                val pending = product.toVector.filter((k, _) => k.kind == Kind.Piece || k.kind == Kind.IndexPiece).sortBy(_._1)(using keyOrder).drop(at)
                var bytes = 0L
                val page = pending.take(bounds.records).takeWhile { (_, row) => bytes += encode(row).size; bytes <= bounds.bytes }
                demand(pending.isEmpty || page.nonEmpty, Refusal.Limit)
                (page, Option.when(page.size < pending.size)(longBytes(at + page.size)), false)
              case _ => throw TransferFailure(Refusal.NotImporting)
            }
            val made = work.flatMap((k, row) => nativePosting(row, product).map(k -> _))
            val digest = TheJournal.maintenanceDigest(r, previous, next, frameDigest("memory-fill", work.map((_, v) => encode(v))*))
            val updated = Progress.maintained(previous, next)
            before()
            if (link) {
              // Reconcile the two retrieval scopes from directory facts, not from copied admission rows.
              val namespaces = Vector(chronicle.SessionProjection.headsNamespace, chronicle.SessionProjection.piecesNamespace)
              val admission = namespaces.flatMap(ns => staging.valuesIterator.collect {
                case u: Record.User if u.enabled => Record.AdmissionAccount(ns, u.id)
                case m: Record.Member => Record.AdmissionMember(ns, m.user, m.group.toString)
              })
              product = staging.filterNot((k, _) => k.kind == Kind.AdmissionAccount || k.kind == Kind.AdmissionMember) ++
                admission.map(row => key(row) -> row)
              staging = Map.empty
            }
            words ++= made
            val entry = record(r, updated, digest, made.size, work.map((_, row) => encode(row).size.toLong).sum)
            after(); entry
        }
      }
      def disable(c: Cancelling): IO[Disabled] = unit {
        val request = c.frozen.request
        demand(request.successor == targetId && verified.isEmpty && completeReceipt.isEmpty, Refusal.WrongReservation)
        negatives.getOrElse(request.id, {
          val d = Disabled(request.id, targetId, token()); negatives += request.id -> d; d
        })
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
      def complete(v: Verified, r: Retirement, root: Option[RootHandoff]): IO[Complete] = unit {
        demand(r.verified == v && r.reservation == v.reservation, Refusal.WrongRetirement)
        completeReceipt match {
          case Some(c) => demand(c.verified == v && c.retirement == r && c.handoff == root, Refusal.WrongRetirement); c
          case None =>
            demand(verified.contains(v) && head == v.verifiedHead, Refusal.TargetChanged)
            demand(pg == SourceStanding.Retired(r), Refusal.WrongRetirement)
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

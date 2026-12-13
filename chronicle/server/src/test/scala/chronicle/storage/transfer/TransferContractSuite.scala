package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveProjection, SessionProjection, Wire}
import chronicle.api.{Chunk, ContentView, IngestRequest, Message, SessionInfo}
import io.circe.Json
import Fixtures.*
import Manifest.*

/** A pair of independently backed ports; native legs seed the same logical facts and supply equivalent fault hooks.
  * The memory leg does not claim PostgreSQL fencing, runtime durability, GC integration or native serving evidence. */
private[chronicle] abstract class TransferContractSuite extends munit.FunSuite {
  protected def pair(seed: Seed, options: Options): Resource[IO, Pair]
  protected def backend: Backend = Backend.MongoDB
  private val one = Bounds(1, Bounds.Production.bytes)
  private val many = Bounds(11, Bounds.Production.bytes)
  private final case class Prepared(request: FreezeRequest, manifest: SealedManifest, reservation: Reservation)
  private def check[A](run: IO[A], code: Refusal): IO[Unit] = run.attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code, code)
    case Left(other) => throw other
    case Right(_) => fail(s"expected refusal $code")
  }
  private def request(p: Pair, s: Seed): FreezeRequest = FreezeRequest(FreezeId(s.header.freeze), p.targetId, s.header.placement)
  private def exercise(name: String, data: => Seed = seed(), options: Options = Options(backend = backend))(work: (Pair, Seed) => IO[Unit]): Unit =
    test(name) { IO(data).flatMap(s => pair(s, options).use(p => work(p, s))).unsafeToFuture() }
  private def prepare(p: Pair, s: Seed, bounds: Bounds = many): IO[Prepared] = for {
    f <- p.source.freeze(request(p, s))
    m <- p.source.exporting(bounds)(ExportView.scan(_, bounds))
  } yield Prepared(f.request, m, Reservation(f, m.root))
  private def admission(p: Pair, ready: Prepared): IO[Admission] =
    p.source.exporting(many)(p.target.preflight(ready.reservation, ready.manifest, _))
  private def copyUnit(p: Pair, r: Reservation, progress: Progress, bounds: Bounds): IO[ImportUnit] = progress.phase match {
    case Phase.Copy(kind, after) => p.source.exporting(bounds)(_.page(kind, after)).map(ImportUnit.prepare(r, progress, _, bounds))
    case _ => IO.raiseError(TransferFailure(Refusal.NotImporting))
  }
  private def copyAndFill(p: Pair, r: Reservation, bounds: Bounds = many): IO[Unit] = {
    def loop(at: Progress): IO[Unit] = at.phase match {
      case _: Phase.Copy => copyUnit(p, r, at, bounds).flatMap(p.target.commit).flatMap(e => loop(e.next))
      case _: Phase.Link | _: Phase.Fill => p.target.fill(r, at, bounds).flatMap(e => loop(e.next))
      case Phase.Ready => IO.unit
    }
    p.target.journal(r).flatMap(loop)
  }
  private def imported(p: Pair, s: Seed): IO[Prepared] = for {
    prepared <- prepare(p, s)
    a <- admission(p, prepared)
    _ <- p.target.reserve(a)
    _ <- copyAndFill(p, prepared.reservation)
  } yield prepared
  private def readback(p: StoreImport, ready: Prepared, bounds: Bounds = many): IO[ReadbackWitness] =
    p.exporting(bounds)(ReadbackWitness.scan(ready.manifest, _, bounds))
  private def records(view: ExportView, kind: Kind, after: Option[Cursor] = None): IO[Vector[Record]] =
    view.page(kind, after).flatMap(p => p.next.fold(IO.pure(p.records))(c => records(view, kind, Some(c)).map(p.records ++ _)))

  exercise("varied bounds and account order yield the same sealed content, with installed and held rank/bits", seed(large = true)) { (p, s) =>
    for {
      ready <- prepare(p, s, one)
      wide <- p.source.exporting(many)(ExportView.scan(_, many))
      _ <- IO {
        ready.manifest.requireSame(wide)
        val inputCounts = s.records.groupMapReduce(_.kind)(_ => 1L)(_ + _)
        val observed = ready.manifest.kinds.filter(_.kind.accountKind.isEmpty).map(k => k.kind -> k.count).toMap
        inputCounts.foreach((kind, count) => assertEquals(observed(kind), count))
        assert(ready.manifest.kinds.filter(_.kind.accountKind.nonEmpty).forall(_.count > 0))
      }
      a <- admission(p, ready)
      _ <- p.target.reserve(a)
      _ <- copyAndFill(p, ready.reservation, one)
      reopened <- p.reopenTarget
      _ <- readback(reopened, ready, many)
      actual <- reopened.exporting(one)(records(_, Kind.IndexPiece))
      _ <- IO(assertEquals(actual.collect { case r: Record.IndexPiece => (r.installation, r.slot, r.rank, r.vector) }.toSet,
        s.records.collect { case r: Record.IndexPiece => (r.installation, r.slot, r.rank, r.vector) }.toSet))
      bytes <- reopened.exporting(one)(_.fileWindow(file, BlockBytes - 1L, 3))
      _ <- IO(assertEquals(bytes, utf8("€")))
      prefixes <- reopened.exporting(one)(records(_, Kind.Revision))
      _ <- IO {
        val first = prefixes.collectFirst { case r: Record.Revision if r.id == RevisionId(session, 1) => r.prefix.get }.get
        val resumed = chronicle.ResumableSha256.resume(first.rawState.toArray).update(tail.toArray)
        assertEquals(Digest(resumed.digest.toVector), ref(fileBytes).sha256)
        assertEquals(resumed.length, fileBytes.size.toLong)
        val extended = chronicle.MessageChain.extend(first.messageChain.bytes.toArray, Vector(secondMessage))
        val end = prefixes.collectFirst { case r: Record.Revision if r.id == RevisionId(session, 2) => r.prefix.get }.get
        assertEquals(Digest(extended.toVector), end.messageChain)
      }
      holes <- p.emptyNonfinalPages
      _ <- IO(assert(holes > 0))
    } yield ()
  }

  exercise("interval positions, staged identity and versions survive a one-row seek; cursors are bound") { (p, s) =>
    for {
      ready <- prepare(p, s)
      cursor <- p.source.exporting(one) { v => for {
        a <- v.page(Kind.Interval, None)
        position <- IO(decodeCursor(encodeCursor(a.next.get)))
        rest <- records(v, Kind.Interval, Some(position))
        _ <- IO(assertEquals(a.records ++ rest, s.records.filter(_.kind == Kind.Interval).sortBy(key)(using keyOrder)))
        _ <- check(v.page(Kind.Context, Some(position)), Refusal.InvalidCursor)
      } yield position }
      a <- admission(p, ready)
      _ <- p.target.reserve(a)
      _ <- copyAndFill(p, ready.reservation)
      _ <- p.target.exporting(one)(v => check(v.page(Kind.Interval, Some(cursor)), Refusal.InvalidCursor))
    } yield ()
  }

  exercise("completed ranges resume while a partially read range is scanned again",
    seed().copy(records = seed().records ++ Vector(Record.User("α", "alpha", false, "hash"), Record.User("ω", "omega", false, "hash")))) { (p, s) =>
    prepare(p, s).flatMap { prepared => p.source.exporting(one) { v =>
      val partial = new KindAccumulator(Kind.User)
      for {
        rows <- records(v, Kind.User)
        _ <- IO(rows.dropRight(1).foreach(partial.add))
        completed <- IO(partial.completed)
        _ <- IO(assert(completed.nonEmpty && completed.map(_.summary.count).sum < rows.size - 1))
        after = Cursor(Kind.User, v.witness.snapshot, CursorPosition.Keyset(completed.last.last))
        remaining <- records(v, Kind.User, Some(after))
        _ <- IO {
          val resumed = new KindAccumulator(Kind.User, completed)
          remaining.foreach(resumed.add)
          assertEquals(resumed.finish(), prepared.manifest.kinds.find(_.kind == Kind.User).get)
        }
      } yield ()
    }}
  }

  exercise("checkpoint opaque lexemes and nullable content hash remain distinct from both ref hashes") { (p, s) =>
    for {
      ready <- imported(p, s)
      _ <- readback(p.target, ready)
      actual <- p.target.exporting(one)(v => (records(v, Kind.Checkpoint), records(v, Kind.CheckpointRef)).mapN(_ ++ _))
      _ <- IO(assertEquals(actual.toSet, s.records.filter(r => r.kind == Kind.Checkpoint || r.kind == Kind.CheckpointRef).toSet))
    } yield ()
  }

  private def rejectsSeed(name: String, seed: => Seed, code: Refusal): Unit =
    exercise(name, seed) { (p, s) => check(prepare(p, s, one), code) }
  rejectsSeed("duplicate interval keys refuse before keyset can conceal them", seed().copy(records = seed().records :+ spanIntervals.head), Refusal.Duplicate)
  rejectsSeed("overlapping spans of the same visible version refuse even when staged identity differs",
    seed().copy(records = seed().records :+ spanIntervals.head.copy(stagedBy = Some(staged), lo = Position(1, 0))), Refusal.InvalidInterval)
  rejectsSeed("chunk ordinal ties are rejected despite distinct stable IDs", seed().copy(records = seed().records :+
    seed().records.collectFirst { case p: Record.Piece => p.copy(id = p.id.copy(id = id(217))) }.get), Refusal.InvalidDensity)
  rejectsSeed("a sparse publication cannot seal", seed().copy(records = seed().records.filter {
    case p: Record.Piece => p.id.origin != gen || p.id.ordinal != 1
    case p: Record.PieceLink => p.origin != gen || p.position != 1
    case _: Record.IndexPiece | _: Record.IndexInstallation | _: Record.IndexExpectation => false
    case _ => true
  }), Refusal.InvalidDensity)
  rejectsSeed("broken passage link cannot seal", seed().replace { case r: Record.PieceLink => r.copy(passageOrdinal = 25) }, Refusal.MissingLink)
  rejectsSeed("a revision cannot borrow a different session's valid file and prefix proof", seed().replace {
    case r: Record.RevisionFile if r.revision == RevisionId(session, 1) => r.copy(origin = FileId(legacy, 0), prefix = ref(Vector.empty))
  }, Refusal.MissingLink)
  private def flat(ordinal: Int, linked: Boolean): Seed = {
    val source = seed()
    val generation = id(603)
    val a = id(604); val b = id(605); val passage = id(606)
    val rows = Vector(
      Record.Generation(GenerationId(legacySession, generation), 1, profile, Some("ContextAwareProblems"), 1, false, None, None),
      Record.Passage(generation, 0, passage, value("summary"), nil, 1),
      Record.Piece(PieceId(generation, 0, a), chunk(PieceId(generation, 0, a), legacySession), vector, None),
      Record.Piece(PieceId(generation, ordinal, b), chunk(PieceId(generation, ordinal, b), legacySession), vector, None),
      Record.PieceLink(generation, a, 0, 0)
    ) ++ Option.when(linked)(Record.PieceLink(generation, b, ordinal, 0))
    source.copy(records = source.records ++ rows)
  }
  rejectsSeed("flat generation ordinals are checked for gaps", flat(2, linked = true), Refusal.InvalidDensity)
  rejectsSeed("a flat generation must link each piece to its passage", flat(1, linked = false), Refusal.MissingLink)
  rejectsSeed("piece bytes of a referenced value cannot silently disappear", seed(large = true).copy(records = seed(large = true).records.filter {
    case b: Record.ValueBlock => b.offset == 0
    case _ => true
  }), Refusal.InvalidBytes)
  rejectsSeed("closure refuses a missing heads admission edge even with its authoritative membership present", {
    val source = seed()
    source.copy(records = source.records.filterNot {
      case r: Record.AdmissionMember => r.namespace == SessionProjection.headsNamespace && r.account == owner
      case _ => false
    })
  }, Refusal.MissingLink)

  private def blockedChunk(padding: Int): Seed = {
    val archive = seed()
    val chunk = nativeChunk(omittedPiece.id, unindexed).copy(text = text + (" " * padding))
    val bytes = canonicalJson(Wire.encode(Chunk.codecJson, chunk))
    val parent = archive.records.collectFirst { case p: Record.Piece if p.id == omittedPiece => p }.get
    val staged = parent.copy(payload = Value.Blocked(ValueForm.SemanticJson, ref(bytes)))
    val blocks = bytes.grouped(BlockBytes).zipWithIndex.map { (block, i) =>
      Record.ValueBlock(key(staged), ValueField.Payload, i.toLong * BlockBytes, block)
    }.toVector
    archive.copy(records = archive.records.map {
      case p: Record.Piece if p.id == staged.id => staged
      case row => row
    } ++ blocks)
  }
  exercise("a legacy posting is rebuilt by reading the verified blocks of its chunk", blockedChunk(BlockBytes)) { (p, s) =>
    for {
      ready <- imported(p, s)
      _ <- readback(p.target, ready)
      read <- p.target.exporting(one)(records(_, Kind.Piece))
      _ <- IO {
        val piece = read.collectFirst { case row: Record.Piece if row.id == omittedPiece => row }.get
        assert(piece.payload.isInstanceOf[Value.Blocked])
        val evidence = PostingEvidence.fromWords(owner, unindexed, IndexSubject.Publication(omitted), omittedPiece.id.toString, expectedWords)
        assertEquals(piece.legacySearch.get.postings, evidence)
      }
    } yield ()
  }

  exercise("a blocked posting larger than the maximum fill unit refuses at preflight", blockedChunk(Bounds.Production.bytes.toInt)) { (p, s) =>
    for {
      ready <- prepare(p, s)
      before <- p.target.standing()
      _ <- admission(p, ready).attempt.map {
        case Left(e: TransferFailure) =>
          val chunk = s.records.collectFirst { case row: Record.Piece if row.id == omittedPiece => row }.get
          assertEquals(e.code, Refusal.Limit)
          assertEquals(e.kind, Some(Kind.Piece))
          assertEquals(e.range, Some(rangeOf(key(chunk))))
        case Left(other) => throw other
        case Right(_) => fail("expected singleton posting limit before reservation")
      }
      after <- p.target.standing()
      linked <- p.linkedRecords
      _ <- IO {
        assert(before.isInstanceOf[TargetStanding.Empty]); assertEquals(after, before); assertEquals(linked, 0)
      }
    } yield ()
  }

  rejectsSeed("replacement bytes of equal length fail the whole-file proof", seed().replace {
    case b: Record.FileBlock => b.copy(bytes = b.bytes.updated(0, 0.toByte))
  }, Refusal.InvalidBytes)

  exercise("failure before commit and lost reply are distinguished across reopen; reject gaps and divergence") { (p, s) =>
    for {
      ready <- prepare(p, s)
      a <- admission(p, ready)
      r = ready.reservation
      _ <- p.target.reserve(a)
      _ <- check(p.ordinaryWrite, Refusal.NotReady)
      initial <- p.target.journal(r)
      item <- copyUnit(p, r, initial, one)
      _ <- p.interrupt(FailurePoint.BeforeCommit)
      _ <- check(p.target.commit(item), Refusal.Interrupted)
      target <- p.reopenTarget
      untouched <- target.journal(r)
      absent <- target.committed(r, initial.sequence)
      _ <- IO { assertEquals(untouched, initial); assertEquals(absent, None) }
      gap = initial.copy(sequence = initial.sequence.next)
      absentUnit = ImportUnit.prepare(r, gap, item.page, one)
      _ <- check(target.commit(absentUnit), Refusal.JournalGap)
      _ <- p.interrupt(FailurePoint.LostReply)
      _ <- check(target.commit(item), Refusal.Interrupted)
      reopened <- p.reopenTarget
      entry <- reopened.committed(r, initial.sequence).map(_.get)
      replay <- reopened.commit(item)
      changed = item.page.copy(records = item.page.records.map { case u: Record.User => u.copy(enabled = !u.enabled); case r => r })
      _ <- check(reopened.commit(item.copy(page = changed)), Refusal.JournalDivergence)
      _ <- check(reopened.commit(ImportUnit.prepare(r, initial, changed, one)), Refusal.JournalDivergence)
      _ <- check(reopened.journal(r.copy(root = hash)), Refusal.WrongReservation)
      later <- reopened.journal(r)
      _ <- IO { assertEquals(entry, replay); assertEquals(later, item.next) }
      _ <- copyAndFill(p, r)
      _ <- readback(reopened, ready)
    } yield ()
  }

  private def copyToLink(p: Pair, r: Reservation, bounds: Bounds = many)(change: ImportUnit => ImportUnit): IO[Progress] = {
    def loop(at: Progress): IO[Progress] = at.phase match {
      case _: Phase.Link => IO.pure(at)
      case _ => copyUnit(p, r, at, bounds).map(change).flatMap(p.target.commit).flatMap(e => loop(e.next))
    }
    loop(Progress.Initial)
  }
  private def chargedBytes(e: JournalEntry): Long = e.evidence match {
    case CommitEvidence.Mongo(_, cost) => cost.bsonBytes
    case CommitEvidence.ClickHouse(_, cost, _) => cost.chargedBytes
  }

  exercise("bounded link/fill progress is durable and replayable, not an instruction to relink the same data", seed(large = true)) { (p, s) =>
    val bounds = Bounds(1, BlockBytes.toLong + 256)
    def charge(e: JournalEntry): Unit = {
      assert(chargedBytes(e) > 0)
      assert(chargedBytes(e) <= bounds.bytes, "validation, link and fill charge the work within the requested bytes")
    }
    def finish(target: StoreImport, r: Reservation, at: Progress, validationUnits: Long, linked: Int, expected: Long): IO[Unit] =
      at.phase match {
        case Phase.Ready => IO(assert(linked > 0))
        case _ => target.fill(r, at, bounds).flatMap { entry =>
          p.linkedRecords.flatMap { nowLinked => IO {
            charge(entry)
            assert(nowLinked >= linked && nowLinked - linked <= bounds.records)
            if (linked == 0 && nowLinked > 0) assert(validationUnits >= expected,
              s"promotion started after $validationUnits validation units, with $expected frames to check")
          } *> finish(target, r, entry.next, validationUnits + (if (nowLinked == 0) 1 else 0), nowLinked, expected) }
        }
      }
    for {
      ready <- prepare(p, s)
      a <- admission(p, ready)
      r = ready.reservation
      _ <- p.target.reserve(a)
      beforeLink <- copyToLink(p, r)(identity)
      _ <- p.interrupt(FailurePoint.BeforeCommit)
      _ <- check(p.target.fill(r, beforeLink, bounds), Refusal.Interrupted)
      held <- p.target.journal(r)
      _ <- IO(assertEquals(held, beforeLink))
      _ <- p.interrupt(FailurePoint.LostReply)
      _ <- check(p.target.fill(r, beforeLink, bounds), Refusal.Interrupted)
      reopened <- p.reopenTarget
      stored <- reopened.committed(r, beforeLink.sequence).map(_.get)
      replay <- reopened.fill(r, beforeLink, bounds)
      linked <- p.linkedRecords
      _ <- IO {
        assertEquals(replay, stored)
        assert(stored.next.phase match { case Phase.Link(Some(_)) => true; case _ => false }, "more than one link unit must remain")
        charge(stored)
        assertEquals(linked, 0, "first closure unit must not promote data")
      }
      _ <- finish(reopened, r, stored.next, 1, linked, ready.manifest.kinds.map(_.count).sum)
      _ <- readback(reopened, ready)
    } yield ()
  }

  exercise("a damaged last staged block refuses during paged validation without any promotion", seed(large = true)) { (p, s) =>
    for {
      ready <- prepare(p, s)
      a <- admission(p, ready)
      r = ready.reservation
      _ <- p.target.reserve(a)
      at <- copyToLink(p, r) { unit =>
        val altered = unit.page.records.map {
          case b: Record.ValueBlock if b.offset > 0 => b.copy(bytes = b.bytes.updated(0, 0.toByte))
          case row => row
        }
        ImportUnit.prepare(r, unit.expected, unit.page.copy(records = altered), many)
      }
      _ <- {
        def untilRefused(at: Progress, units: Int): IO[Unit] = p.target.fill(r, at, one).attempt.flatMap {
          case Right(next) => p.linkedRecords.flatMap(n => IO(assertEquals(n, 0))) *>
            untilRefused(next.next, units + 1)
          case Left(e: TransferFailure) => IO {
            assert(e.code == Refusal.ManifestMismatch || e.code == Refusal.InvalidBytes, s"unexpected staged integrity refusal ${e.code}")
            assert(units > 1, "the defect is in the last staged block, not the first validation page")
          } *> (p.target.journal(r), p.linkedRecords).mapN { (held, linked) =>
            assertEquals(held, at)
            assertEquals(linked, 0)
          }
          case Left(other) => IO.raiseError(other)
        }
        untilRefused(at, 0)
      }
    } yield ()
  }

  exercise("opaque account import refuses a different fingerprint sharing the same native key, atomically") { (p, s) =>
    for {
      ready <- prepare(p, s)
      r = ready.reservation
      a <- admission(p, ready)
      _ <- p.target.reserve(a)
      at <- {
        def toAccounts(at: Progress): IO[Progress] = at.phase match {
          case Phase.Copy(Kind.Fingerprint, _) => IO.pure(at)
          case _ => copyUnit(p, r, at, many).flatMap(p.target.commit).flatMap(e => toAccounts(e.next))
        }
        toAccounts(Progress.Initial)
      }
      genuine <- p.source.exporting(many)(records(_, Kind.Fingerprint))
      duplicate <- differentOwnerFingerprint
      bad = ImportUnit.prepare(r, at, Page(genuine :+ Record.Account(duplicate), None), many)
      _ <- check(p.target.commit(bad), Refusal.Duplicate)
      unchanged <- p.target.journal(r)
      _ <- IO(assertEquals(unchanged, at))
      _ <- copyAndFill(p, r)
      _ <- readback(p.target, ready)
    } yield ()
  }

  private def refusesForeign(backend: Backend): Unit = exercise(s"$backend reserve rechecks unrecognized runtime objects even at pristine head",
    seed(), Options(backend = backend)) { (p, s) =>
    for {
      ready <- prepare(p, s)
      delayed <- admission(p, ready)
      _ <- p.foreign
      _ <- check(p.target.reserve(delayed), Refusal.TargetOccupied)
      _ <- check(admission(p, ready), Refusal.TargetOccupied)
      standing <- p.target.standing()
      _ <- IO(assertEquals(standing, TargetStanding.Occupied))
    } yield ()
  }
  refusesForeign(backend)

  exercise("cancel against an empty target wins against a delayed reservation; thaw requires the stored disable") { (p, s) =>
    for {
      ready <- prepare(p, s)
      delayed <- admission(p, ready)
      c <- p.source.beginCancel(ready.request.id)
      _ <- check(p.source.thaw(c, Disabled(FreezeId(id(1601)), p.targetId, id(1001)), None), Refusal.Disabled)
      d <- p.target.disable(c)
      reopened <- p.reopenTarget
      before <- reopened.standing(Some(c.frozen.request.id))
      _ <- check(reopened.reserve(delayed), Refusal.Disabled)
      thawed <- p.source.thaw(c, d, None)
      _ <- IO {
        assertEquals(before, TargetStanding.Disabled(d)); assertEquals(thawed, SourceStanding.Active(ready.manifest.header.archive))
      }
      _ <- check(p.source.exporting(one)(_.requireUnchanged), Refusal.SourceChanged)
    } yield ()
  }

  exercise("cancellation can disable a verified target before retirement, including after reopen") { (p, s) =>
    for {
      ready <- imported(p, s)
      r = ready.reservation
      read <- readback(p.target, ready)
      verified <- p.target.verifyAt(r, read)
      cancelling <- p.source.beginCancel(r.id)
      reopened <- p.reopenTarget
      disabled <- reopened.disable(cancelling)
      restarted <- p.reopenTarget
      retry <- restarted.disable(cancelling)
      state <- restarted.standing(Some(r.id))
      current <- restarted.standing()
      _ <- IO {
        assertEquals(retry, disabled); assertEquals(state, TargetStanding.Disabled(disabled)); assertEquals(current, state)
      }
      _ <- check(restarted.verifyAt(r, read), Refusal.Disabled)
      _ <- check(p.source.retire(r, verified), Refusal.WrongRetirement)
      thawed <- p.source.thaw(cancelling, disabled, None)
      _ <- IO(assertEquals(thawed, SourceStanding.Active(ready.manifest.header.archive)))
    } yield ()
  }

  exercise("native head changes invalidate a live read view and an already-scanned CAS witness") { (p, s) =>
    for {
      ready <- imported(p, s)
      at <- readback(p.target, ready)
      _ <- p.target.exporting(one) { v => v.page(Kind.User, None).flatMap { page =>
        p.mutate(Mutation.MoveHead) *> check(v.page(Kind.User, page.next), Refusal.TargetChanged)
      }}
      _ <- check(p.target.verifyAt(ready.reservation, at), Refusal.TargetChanged)
      rescanned <- readback(p.target, ready)
      _ <- p.target.verifyAt(ready.reservation, rescanned)
    } yield ()
  }

  exercise("readback cannot relabel a good manifest from H1 as a successful observation at H2") { (p, s) =>
    for {
      ready <- imported(p, s)
      old <- p.target.exporting(many)(ExportView.scan(_, many))
      at <- readback(p.target, ready)
      _ <- p.mutate(Mutation.SubstituteHeadPosting)
      _ <- p.target.exporting(many)(newView => check(ReadbackWitness.scan(old, newView, many), Refusal.ManifestMismatch))
      _ <- check(p.target.verifyAt(ready.reservation, at), Refusal.TargetChanged)
    } yield ()
  }

  exercise("ingested unpublished heads have string IDs, independently verified metadata chunks and postings") { (p, s) =>
    for {
      ready <- imported(p, s)
      _ <- readback(p.target, ready)
      _ <- p.target.exporting(one) { v => for {
        sources <- records(v, Kind.Source)
        installations <- records(v, Kind.IndexInstallation)
        pieces <- records(v, Kind.IndexPiece)
        revisions <- records(v, Kind.Revision)
        messages <- records(v, Kind.Message)
        _ <- IO {
          val source = sources.collectFirst { case r: Record.Source if r.session == legacySession => r }.get
          assertEquals(source.published, None)
          val head = installations.collectFirst { case r: Record.IndexInstallation if r.id.session == legacySession => r }.get
          assertEquals(head.id.subject, IndexSubject.Head(source.revision))
          assertEquals(head.vectorForm, None)
          val part = pieces.collect { case r: Record.IndexPiece if r.installation == head.id => r }
          assert(part.nonEmpty)
          assertEquals(part.head.id, "0")
          assert(part.forall(_.piece.isEmpty))
          val rev = revisions.collectFirst { case r: Record.Revision if r.id.session == legacySession && r.id.revision == source.revision => r }.get
          val envelope = rev.envelope.asInstanceOf[Value.SemanticJson].json.mapObject(
            _.add("messages", Json.arr()).add("files", Json.arr()))
          val request = Wire.decode(IngestRequest.codecJson, envelope)
          val revisionMessages = messages.collect {
            case m: Record.Message if m.origin == rev.origin && m.position < rev.messages => Wire.decode(Message.codecJson, m.message.asInstanceOf[Value.SemanticJson].json)
          }
          val projected = SessionProjection.liveHead(SessionInfo(ContentView(source.revision, None), source.session, source.owner,
            source.revision, None, request.metadata, request.source, request.completion, request.redacted),
            ArchiveProjection.latest(request.metadata, revisionMessages.iterator))
          val pairs = Value.SemanticJson(Json.fromValues(projected.attributes.map(a =>
            Json.arr(Json.fromString(a.key.value), Json.fromString(a.value.value)))))
          assertEquals(head.description.attributes, pairs)
          assertEquals(part.map(p => p.id -> p.segments), projected.chunks.map(c => c.id -> strings(c.segments)).toVector)
          assertEquals(part.map(_.postings), projected.chunks.map { c =>
            PostingEvidence.fromWords(source.owner, source.session, head.id.subject, c.id, counted(c.segments))
          }.toVector)
        }
      } yield () }
      _ <- p.mutate(Mutation.SubstituteHeadPosting)
      _ <- check(readback(p.target, ready), Refusal.ManifestMismatch)
    } yield ()
  }

  exercise("identical widened bits do not make held Float16 and Float32 proofs interchangeable") { (p, s) =>
    val relabeled = s.replace { case i: Record.IndexInstallation if i.id == held => i.copy(vectorForm = Some(HeldVectorForm.Float32)) }
    for {
      installed <- imported(p, s)
      _ <- readback(p.target, installed)
      _ <- pair(relabeled, Options(backend = backend)).use { other => for {
        alternative <- imported(other, relabeled)
        _ <- readback(other.target, alternative)
        _ <- IO {
          assertNotEquals(alternative.manifest.root, installed.manifest.root)
          assertEquals(alternative.manifest.kinds.find(_.kind == Kind.IndexPiece), installed.manifest.kinds.find(_.kind == Kind.IndexPiece))
        }
      } yield () }
    } yield ()
  }

  exercise("legacy NULL rank without a shared installation is compared independently of chunk order") { (p, s) =>
    for {
      ready <- imported(p, s)
      _ <- readback(p.target, ready)
      _ <- p.target.exporting(one) { v => for {
        installations <- records(v, Kind.IndexInstallation)
        pieces <- records(v, Kind.Piece)
        _ <- IO {
          assert(!installations.exists { case i: Record.IndexInstallation => i.id.subject == IndexSubject.Publication(omitted); case _ => false })
          val row = pieces.collectFirst { case r: Record.Piece if r.id == omittedPiece => r }.get
          assertEquals(row.legacySearch.get.rank, None)
          val summaryAndTag = PostingEvidence.fromWords(owner, unindexed, IndexSubject.Publication(omitted), omittedPiece.id.toString, expectedWords)
          val bodyOnly = PostingEvidence.fromWords(owner, unindexed, IndexSubject.Publication(omitted), omittedPiece.id.toString,
            expectedWords.filterNot(w => w.word == summaryText || w.word == tagText))
          assertEquals(row.legacySearch.get.postings, summaryAndTag)
          assertNotEquals(row.legacySearch.get.postings.digest, bodyOnly.digest)
        }
      } yield () }
      _ <- p.mutate(Mutation.ChangeLegacyRank)
      _ <- check(readback(p.target, ready), Refusal.ManifestMismatch)
    } yield ()
  }

  exercise("current noninstalled candidate retains detach-without-pin versus no detach") { (p, s) =>
    val noDetach = s.replace { case r: Record.IndexOmission => r.copy(receipt = OmissionReceipt(None, IndexLife(2, true)))
      case r: Record.IndexExpectation if r.session == unindexed && r.namespace == held.namespace => r.copy(live = true) }
    for {
      ready <- imported(p, s)
      _ <- readback(p.target, ready)
      actual <- p.target.exporting(one)(records(_, Kind.IndexOmission))
      _ <- IO(assertEquals(actual, s.records.filter(_.kind == Kind.IndexOmission)))
      _ <- pair(noDetach, Options(backend = backend)).use { other => for {
        alternative <- imported(other, noDetach)
        _ <- readback(other.target, alternative)
        _ <- IO(assertNotEquals(ready.manifest.kinds.find(_.kind == Kind.IndexOmission), alternative.manifest.kinds.find(_.kind == Kind.IndexOmission)))
      } yield () }
    } yield ()
  }

  exercise("Verified persists both heads and fences writes; matching Complete ignores later serving writes") { (p, s) =>
    for {
      ready <- prepare(p, s)
      r = ready.reservation
      first <- copyUnit(p, r, Progress.Initial, one)
      a <- admission(p, ready)
      _ <- p.target.reserve(a)
      _ <- copyAndFill(p, r)
      at <- readback(p.target, ready)
      v <- p.target.verifyAt(r, at)
      reopened <- p.reopenTarget
      state <- reopened.standing(Some(r.id))
      _ <- IO { assertEquals(state, TargetStanding.Verified(v)); assertEquals(v.readHead, at.readHead); assert(v.readHead != v.verifiedHead) }
      _ <- check(reopened.commit(first), Refusal.NotImporting)
      progress <- reopened.journal(r)
      _ <- check(reopened.fill(r, progress, many), Refusal.NotImporting)
      _ <- check(reopened.complete(v, Retirement(r.copy(root = hash), v, id(909)), None), Refusal.WrongRetirement)
      _ <- check(p.source.retire(r.copy(root = hash), v), Refusal.WrongRetirement)
      retirement <- p.source.retire(r, v)
      _ <- check(p.source.beginCancel(r.id), Refusal.SourceChanged)
      _ <- check(reopened.complete(v.copy(verifiedHead = v.readHead), retirement, None), Refusal.WrongRetirement)
      completed <- reopened.complete(v, retirement, None)
      _ <- p.ordinaryWrite
      _ <- check(readback(reopened, ready), Refusal.ManifestMismatch)
      retry <- reopened.complete(v, retirement, None)
      _ <- IO(assertEquals(retry, completed))
    } yield ()
  }

  Vector(
    Mutation.SubstitutePosting -> Refusal.ManifestMismatch, Mutation.SubstituteOwner -> Refusal.ManifestMismatch,
    Mutation.RemovePiece -> Refusal.InvalidDensity, Mutation.ExtraPosting -> Refusal.InvalidPosting,
    Mutation.RemoveAdmission -> Refusal.ManifestMismatch, Mutation.SetEligibility -> Refusal.ManifestMismatch
  ).foreach { (change, code) =>
    exercise(s"independent native observation detects $change without comparing journal echoes") { (p, s) =>
      for {
        ready <- imported(p, s)
        _ <- p.mutate(change)
        _ <- check(readback(p.target, ready), code)
      } yield ()
    }
  }

  /** Only the capability double can switch precision at will. Native legs exercise the queue layout they ship with. */
  protected final def precisionCases(): Unit = {
    val second = jobRow(job.copy(job = id(501), run = id(502))).copy(revision = omittedRevision,
      waitingSince = Some(waitTime.plusNanos(100000)), holdUntil = Some(holdTime.plusNanos(100000)))
    def collisions: Seed = seed().copy(records = seed().records :+ second)
    refusesForeign(Backend.ClickHouse)
    exercise("ClickHouse preflight refuses order-decisive submillisecond times on a coarse queue",
      collisions, Options(backend = Backend.ClickHouse, precision = QueuePrecision.Milliseconds)) { (p, s) =>
      for {
        prepared <- prepare(p, s)
        _ <- check(admission(p, prepared), Refusal.QueuePrecision)
        standing <- p.target.standing()
        _ <- IO(assert(standing.isInstanceOf[TargetStanding.Empty]))
      } yield ()
    }
    exercise("the same seal can round-trip both exact times on a microsecond queue", collisions,
      Options(backend = Backend.ClickHouse, precision = QueuePrecision.Microseconds)) { (p, s) =>
      imported(p, s).flatMap(r => readback(p.target, r)).void
    }
  }

  exercise("placement changes refuse before reservation", seed(), Options(backend = backend, targetPlacement = Some(Placement.Files(fileRoot)))) { (p, s) =>
    prepare(p, s).flatMap(r => check(admission(p, r), Refusal.Placement))
  }
  exercise("differently bound filesystem root refuses even with the same archive UUID", seed(Placement.Files(fileRoot)),
    Options(backend = backend, targetPlacement = Some(Placement.Files(fileRoot.copy(inode = 35))))) { (p, s) =>
    p.roots.exclusively(request(p, s))(_ => prepare(p, s).flatMap(r => check(admission(p, r), Refusal.Placement)))
  }
  exercise("filesystem import carries extent maps, re-reads bytes and completes only with a matching root handoff", seed(Placement.Files(fileRoot))) { (p, s) =>
    p.roots.exclusively(request(p, s)) { root => for {
      prepared <- imported(p, s)
      extent <- p.target.exporting(one)(records(_, Kind.FileExtent))
      blocks <- p.target.exporting(one)(records(_, Kind.FileBlock))
      _ <- IO { assertEquals(extent, s.records.filter(_.kind == Kind.FileExtent)); assert(blocks.isEmpty) }
      at <- readback(p.target, prepared)
      verified <- p.target.verifyAt(prepared.reservation, at)
      retired <- p.source.retire(prepared.reservation, verified)
      _ <- check(p.target.complete(verified, retired, None), Refusal.RootAuthority)
      handoff <- root.handoff(retired)
      _ <- p.target.complete(verified, retired, Some(handoff))
    } yield () }
  }
  // Leave room for a native marker and continuation, but require a non-final step even when starting mid-extent.
  private val extentPage = Bounds(1, 64L * 1024)
  private def extentSeed: Seed = {
    val archive = seed(Placement.Files(fileRoot), large = true)
    val cp = archive.records.collectFirst { case c: Record.Checkpoint if c.id == checkpoint => c }.get
    // Keep the large extent, not the unrelated MiB checkpoint block that this discovery budget could not page.
    archive.copy(records = archive.records.filterNot {
      case b: Record.ValueBlock => b.parent == key(cp) && b.field == ValueField.Payload
      case _ => false
    }).replace { case c: Record.Checkpoint if c.id == checkpoint => c.copy(payload = opaque) }
  }
  private def atExtent(p: Pair, s: Seed): IO[(Prepared, Progress)] = {
    def advance(r: Reservation, at: Progress): IO[Progress] =
      if (p.extentCheckpoint(at).nonEmpty) IO.pure(at)
      else at.phase match {
        case _: Phase.Link => p.target.fill(r, at, extentPage).flatMap(entry => advance(r, entry.next))
        case _ => IO(fail("filesystem validation never reached the extent"))
      }
    for {
      ready <- prepare(p, s)
      a <- admission(p, ready)
      r = ready.reservation
      _ <- p.target.reserve(a)
      link <- copyToLink(p, r, extentPage)(identity)
      extent <- advance(r, link)
    } yield (ready, extent)
  }

  private def stepExtent(p: Pair, s: Seed, target: StoreImport, r: Reservation, at: Progress, bounds: Bounds): IO[JournalEntry] = {
    val length = s.records.collectFirst { case e: Record.FileExtent => e.length }.get
    val from = p.extentCheckpoint(at).get._1
    IO(assert(length - from > bounds.bytes, "enough extent bytes must remain for a non-final checkpoint")) *>
      target.fill(r, at, bounds).map { entry =>
        assertEquals(entry.expected, at)
        val (offset, pending) = p.extentCheckpoint(entry.next).getOrElse(fail("expected a non-final extent checkpoint"))
        assert(offset > from && offset - from <= bounds.bytes)
        assertEquals(offset % 64, 0L)
        assertEquals(pending, 0)
        entry
      }
  }

  exercise("a reopened extent step refuses outside root authority and resumes under the matching lease", extentSeed) { (p, s) =>
    val lease = request(p, s)
    for {
      before <- p.roots.exclusively(lease) { _ => atExtent(p, s).flatMap { (ready, start) =>
        stepExtent(p, s, p.target, ready.reservation, start, extentPage).map(entry => ready -> entry.next)
      }}
      (ready, at) = before
      r = ready.reservation
      reopened <- p.reopenTarget
      _ <- check(reopened.fill(r, at, extentPage), Refusal.RootAuthority)
      held <- reopened.journal(r)
      absent <- reopened.committed(r, at.sequence)
      _ <- IO { assertEquals(held, at); assertEquals(absent, None) }
      _ <- p.roots.exclusively(lease) { _ => for {
        _ <- stepExtent(p, s, reopened, r, at, extentPage)
        _ <- copyAndFill(p, r)
        _ <- readback(reopened, ready)
      } yield () }
    } yield ()
  }

  exercise("an extent continuation cannot commit pending filesystem bytes", extentSeed) { (p, s) =>
    p.roots.exclusively(request(p, s)) { _ => for {
      before <- atExtent(p, s)
      (ready, at) = before
      r = ready.reservation
      _ <- check(p.target.fill(r, at, Bounds(1, 63)), Refusal.Limit)
      held <- p.target.journal(r)
      absent <- p.target.committed(r, at.sequence)
      _ <- IO { assertEquals(held, at); assertEquals(absent, None) }
      e <- stepExtent(p, s, p.target, r, at, extentPage)
      reopened <- p.reopenTarget
      stored <- reopened.committed(r, at.sequence).map(_.get)
      resumed <- reopened.journal(r)
      _ <- IO {
        assertEquals(stored, e)
        assertEquals(resumed, stored.next)
      }
      _ <- copyAndFill(p, r)
      _ <- readback(reopened, ready)
    } yield () }
  }

  /** The memory ledger has no native marker overhead; these exact budgets are not native acceptance cases. */
  protected final def memoryExtentBudgets(): Unit =
    exercise("the memory importer checkpoints with exact 64- and 65-byte budgets", extentSeed) { (p, s) =>
      p.roots.exclusively(request(p, s)) { _ => for {
        before <- atExtent(p, s)
        (ready, at) = before
        r = ready.reservation
        first <- stepExtent(p, s, p.target, r, at, Bounds(1, 64))
        _ <- stepExtent(p, s, p.target, r, first.next, Bounds(1, 65))
        _ <- copyAndFill(p, r)
        _ <- readback(p.target, ready)
      } yield () }
    }

  exercise("missing or changed disk bytes cannot pass readback by echoing the extent metadata", seed(Placement.Files(fileRoot))) { (p, s) =>
    p.roots.exclusively(request(p, s)) { _ => for {
      prepared <- imported(p, s)
      _ <- p.mutate(Mutation.DamageObject)
      _ <- check(readback(p.target, prepared), Refusal.InvalidBytes)
    } yield () }
  }
  private val differentIdentity: Digest = Digest.hash(utf8("another target configuration"))
  Vector[(String, Options, Refusal)](
    ("account key", Options(backend = backend, targetAccountKey = Some(differentIdentity)), Refusal.AccountKey),
    ("deployment", Options(backend = backend, targetDeployment = Some(differentIdentity)), Refusal.Deployment),
    ("adoption", Options(backend = backend, targetAdoption = Some(differentIdentity)), Refusal.Deployment),
    ("policy", Options(backend = backend, targetPolicy = Some(differentIdentity)), Refusal.Deployment)
  ).foreach { (label, options, refusal) =>
    exercise(s"target $label mismatch refuses preflight without writes", seed(), options) { (p, s) =>
      for {
        ready <- prepare(p, s)
        pristine <- p.target.standing(Some(ready.request.id))
        _ <- check(admission(p, ready), refusal)
        reopened <- p.reopenTarget
        after <- reopened.standing(Some(ready.request.id))
        _ <- IO { assert(pristine.isInstanceOf[TargetStanding.Empty]); assertEquals(after, pristine) }
      } yield ()
    }
  }

  exercise("filesystem cancel needs reclaim after durable disable", seed(Placement.Files(fileRoot))) { (p, s) =>
    p.roots.exclusively(request(p, s)) { root => for {
      prepared <- prepare(p, s)
      cancelling <- p.source.beginCancel(prepared.request.id)
      disabled <- p.target.disable(cancelling)
      _ <- check(p.source.thaw(cancelling, disabled, None), Refusal.RootAuthority)
      proof <- root.reclaim(cancelling, disabled)
      thaw <- p.source.thaw(cancelling, disabled, Some(proof))
      _ <- IO(assertEquals(thaw, SourceStanding.Active(s.header.archive)))
    } yield () }
  }

  exercise("two filesystem cancellations on the same bound root get separate reclaim receipts", seed(Placement.Files(fileRoot))) { (p, s) =>
    def cancel(request: FreezeRequest): IO[RootReclaim] = p.roots.exclusively(request) { root => for {
      _ <- p.source.freeze(request)
      c <- p.source.beginCancel(request.id)
      d <- p.target.disable(c)
      proof <- root.reclaim(c, d)
      retry <- root.reclaim(c, d)
      thawed <- p.source.thaw(c, d, Some(proof))
      _ <- IO { assertEquals(proof, retry); assertEquals(thawed, SourceStanding.Active(s.header.archive)) }
    } yield proof }
    val first = request(p, s)
    for {
      a <- cancel(first)
      b <- cancel(first.copy(id = FreezeId(id(182))))
      _ <- IO { assertEquals(a.root, b.root); assertNotEquals(a.cancelling, b.cancelling); assertNotEquals(a.transition, b.transition) }
    } yield ()
  }

}

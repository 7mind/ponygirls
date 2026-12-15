package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{Fixtures as _, Wire as _, *}
import chronicle.GenerationRows.Kind as Lane
import chronicle.PiecesPreparationJournal as J
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate}
import chronicle.storage.clickhouse.StoreCommand.{Ran, World, inOrder, load, phasesOf, run, same, show, timed}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.{Json, JsonNumber}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.Row
import ponygirls.retrieval.ManifestVectorForm
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** What the three classes below share. Each of them makes the smallest real transfer of the Store command (`StoreCommand`:
  * the real unsliced `TransferCommand.execute`, the actual adapter, production bounds) up to the point where the fill has
  * returned Ready and the reply was lost; then, for each plant in turn, it
  *   1. changes ONE native value of the target in place (`ALTER TABLE ... UPDATE ... SETTINGS mutations_sync = 2` on the one
  *      row, in the store's own stored form, built by the product's own row codec; no version is appended, so no head moves),
  *   2. reads the plant back on a fresh engine of the fixture, with an untouched neighbour as control,
  *   3. runs the real command again (`resume`, a fresh invocation) and requires its readback to refuse it, by code, with the
  *      kind and the canonical range that the SEALED SOURCE's record of the damaged subject (or of the record that derives
  *      from it) has,
  *   4. reads both stores afresh (the source still Frozen and fenced, the target still Reserved at that Ready, the same
  *      head, the same journal entries, nothing Verified, retired or completed), and restores the exact value.
  * After the last plant the target is as at Ready again; the command's resume is then the control: it must get past the readback.
  *
  * The records that the ranges are derived from are read from the frozen source by an independent preparation of it. */
private[clickhouse] object RetirementComparison {
  private val wide = Pair.Wide
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  def lit(text: String): String = "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"
  def hex(text: String): String = java.util.HexFormat.of().formatHex(text.getBytes(UTF_8))
  /** What a log or a failure may say of a stored value: a digest, never the value. */
  def sha(text: String): String = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8))).take(16)
  def clip(text: String): String = Option(text).getOrElse("").take(900)
  def missing(what: String): Nothing = throw new AssertionError(s"setup: $what")

  // ---- the world --------------------------------------------------------------------------------------------------------

  /** The archive is written with indexing enabled (the publications install their pieces), the command's own default is off,
    * as in the composed pairs: the owner's pieces are held. */
  def inWorld[A](use: (World, Config) => A): A = Pair.postgres { base =>
    val enabled = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = true))
    val disabled = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
    Pair.started(base) { db =>
      ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
        try use(new World(disabled, db, f, dir), enabled)
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }

  // ---- the histories, written through the product -------------------------------------------------------------------------

  private def publish(a: PostgresArchive, enabled: Config, owner: String, vector: List[Double]): Unit = {
    val claim = a.claim(Set(enabled.profile), ClaimScope.Owner(owner), Worker.Leases.production.lease.toSeconds.toInt).getOrElse(missing("no claim"))
    if (!a.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, vector))) missing("the publication did not switch")
  }

  /** One session published by the worker (its attempt is a claimed one) and one published without preparation and then filled by the
    * product's own fill (its attempt is a published fill: no job, the pointer names the publication). Each is published once. */
  def publications(db: Database, enabled: Config, owner: String): (UUID, UUID) = {
    val archive = new PostgresArchive(db, enabled)
    val worker = archive.ingest(owner, PiecesPreparationContract.request(1, None, 0)).sessionId
    publish(archive, enabled, owner, List(-0.0, -0.5, 0.875))
    val bare = new PostgresArchive(db, enabled) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    val fill = bare.ingest(owner, PiecesPreparationContract.request(1, None, 0)).sessionId
    publish(bare, enabled, owner, List(0.125, -0.5, 0.875))
    val outcome = archive.fillPieces(fill, ponygirls.retrieval.RetrievalUnit.MaxManifestPieces)
    if (outcome != PiecesFill.Outcome.Installed) missing(s"the fill did not install: $outcome")
    worker -> fill
  }

  /** One source with a committed upload of two parts on a base revision: one terminal header and two part markers. */
  def upload(db: Database, enabled: Config, owner: String): UUID = {
    import UploadFixtures.{declaration, part, pi, request, send}
    val archive = new PostgresArchive(db, enabled, RevisionLayoutPolicy.Epochs)
    val uploads = new PostgresUploads(db, enabled, UploadPolicy.production)
    val source = UploadFixtures.source()
    val base = UploadFixtures.header(3) ++ pi("m", "s", "user", "nonzero base", 1)
    val one = pi("r", "m", "assistant", "first delta", 2)
    val two = pi("n", "r", "user", "second delta", 3)
    archive.ingest(owner, request(source, 0, base))
    val ask = declaration(source, 1, base ++ one ++ two, Some(base))
    val id = uploads.open(owner, ask).uploadId
    send(uploads, owner, id, part(0, one))
    send(uploads, owner, id, part(1, two))
    uploads.commit(owner, id)
    id
  }

  /** Two collectors' last reports, of two owners. */
  def reports(db: Database): Unit = {
    val at = Instant.parse("2026-03-01T01:02:03.123456Z")
    def collected(n: Long) = CollectorProgressUpdate("shared", n, UUID.randomUUID(), CollectorPhase.Uploading, at.toString,
      CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 9007199254740993L), 100L, 90L, Some(10L), None)
    val store = new PostgresCollectorProgressStore(db)
    store.update("a", collected(9007199254740993L), at)
    store.update("b", collected(9007199254740994L), at.plusNanos(1000L))
    ()
  }

  // ---- the stop at Ready, and what both stores stand at --------------------------------------------------------------------

  final case class Ready(frozen: Frozen, reservation: Reservation, progress: Progress)

  /** The real command, run until the real fill returns Ready; its reply is lost there (an unknown outcome, never a verdict). */
  def toReady(w: World): Ready = {
    w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
    val first = w.invoke("run")
    w.hooks.afterFill = _ => ()
    same((first.code, first.out.isEmpty, first.unknown, first.refusal), (1, true, true, None), first.text)
    w.sanitized(first)
    println(s"  first invocation sealed: ${first.sealedLine.getOrElse("no line")}")
    val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
    val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
    same(progress.phase, Phase.Ready)
    Ready(frozen, reservation, progress)
  }

  /** Both stores read afresh: the source's standing and terminal evidence, the target's standing, the physical head and the receipts'
    * counts, every journal entry before Ready (their contents) and the absence of an entry at Ready. */
  final case class Standing(source: SourceStanding, evidence: SourceTerminalEvidence, target: TargetStanding, head: Long, ledger: Map[String, Long],
    journal: Vector[Option[JournalEntry]], after: Option[JournalEntry])
  def standing(w: World, r: Ready): Standing = {
    val (journal, after) = w.native(Some(r.frozen)) { n => for {
      saved <- (0L until r.progress.sequence.value).toVector.traverse(i => n.committed(r.reservation, Sequence(i)))
      next <- n.committed(r.reservation, r.progress.sequence)
    } yield (saved, next) }
    Standing(w.sourceNow(), w.evidenceNow(), w.targetNow(Some(r.frozen)), w.head(), w.ledger(), journal, after)
  }
  /** What Ready is: the source Frozen under this request and nothing decided; the target Reserved at Ready after its journal's last unit, with no
    * unit after it and no verification, completion or negative decision. */
  def atReady(w: World, r: Ready): Standing = {
    val s = standing(w, r)
    same(s.source, SourceStanding.Frozen(r.frozen), "source")
    same((s.evidence.standing, s.evidence.cancellation, s.evidence.handoff), (SourceStanding.Frozen(r.frozen), None, None), "evidence")
    same(s.target, TargetStanding.Reserved(r.reservation, r.progress), "target")
    assert(s.journal.nonEmpty && s.journal.forall(_.nonEmpty) && s.after.isEmpty && s.journal.last.exists(_.next == r.progress), "the journal does not end at Ready")
    assert(!Seq("ch.transfer.verified", "ch.transfer.complete", "ch.transfer.negative").exists(s.ledger.contains), s.ledger.toString)
    w.sourceWriteRefused()
    s
  }

  // ---- the sealed source ---------------------------------------------------------------------------------------------------

  /** The records of the frozen source, read by an independent preparation of it (its own directory), through the source's own pages. */
  def sealedSource(w: World, frozen: Frozen, kinds: Vector[Logical]): Map[Logical, Vector[Record]] = {
    val fence = new PostgresTransferFence(w.db, w.authority.bindings)
    val base = Files.createDirectory(w.dir.resolve("sealed"), privateMode)
    def drain(read: PostgresTransferPreparation, kind: Logical, after: Option[Cursor]): IO[Vector[Record]] = read.page(kind, after, wide).flatMap { page =>
      page.next.fold(IO.pure(page.records))(next => IO.defer(drain(read, kind, Some(next))).map(page.records ++ _))
    }
    run(PostgresTransferPreparation.open(fence, frozen, base, w.db.profiles, w.authority.defaultIndexing.enabled, None).use { read =>
      read.prepareForSeal(wide, wide) *> kinds.traverse(k => drain(read, k, None).map(k -> _)).map(_.toMap)
    })
  }

  // ---- the target, read and changed ---------------------------------------------------------------------------------------

  /** A control row by its whole key (a point read of one kind and key), on a fresh engine of the fixture. */
  def getRow(f: ClickHouseFixture, kind: String, address: String): Option[Row] = run(f.engine().read(_.get(kind, address)))
  def digest(row: Row): String = sha(s"${row.kind}|${row.key}|${row.body}|${row.columns}")
  private def seen(f: ClickHouseFixture, row: Row): String = getRow(f, row.kind, row.key).fold("absent")(digest)

  /** The one row changed in place: its body, and the columns that differ (`s1`, `s2`, `n1`, `n2`) in the same statement of one mutation, on the
    * newest version of the key (the one that is there: no version is appended). `t1` and the arrays are never changed. */
  def mutate(f: ClickHouseFixture, from: Row, to: Row): Unit = {
    if (from.kind != to.kind || from.key != to.key || from.columns.t1 != to.columns.t1 || from.columns.a1 != to.columns.a1 || from.columns.a2 != to.columns.a2)
      missing("a plant may change only the body and the s1, s2, n1, n2 columns of one row")
    val where = s"kind = ${lit(from.kind)} AND key = ${lit(from.key)}"
    val newest = f.db.rows(s"SELECT max(seq) AS newest FROM control WHERE $where").head.whole("newest")
    val set = List(Some(s"body = unhex('${hex(to.body)}')"),
      Option.when(from.columns.s1 != to.columns.s1)(s"s1 = ${lit(to.columns.s1)}"), Option.when(from.columns.s2 != to.columns.s2)(s"s2 = ${lit(to.columns.s2)}"),
      Option.when(from.columns.n1 != to.columns.n1)(s"n1 = ${to.columns.n1}"), Option.when(from.columns.n2 != to.columns.n2)(s"n2 = ${to.columns.n2}")).flatten
    f.db.command(s"ALTER TABLE control UPDATE ${set.mkString(", ")} WHERE $where AND seq = $newest SETTINGS mutations_sync = 2")
  }

  /** One changed native value, as the case describes it, with how the readback must refuse it. */
  final class Plant(val label: String, val part: String, val physical: String, val code: Refusal, val kind: Logical, val ranges: Set[Int], val derived: String,
    val current: () => String, val original: String, val planted: String, val make: () => Unit, val undo: () => Unit, val neighbour: () => String)

  def controlPlant(f: ClickHouseFixture, label: String, part: String, physical: String, code: Refusal, kind: Logical, ranges: Set[Int], derived: String,
      from: Row, to: Row, near: Row): Plant =
    new Plant(label, part, physical, code, kind, ranges, derived, () => seen(f, from), digest(from), digest(to), () => mutate(f, from, to), () => mutate(f, to, from), () => seen(f, near))

  // ---- one challenge ------------------------------------------------------------------------------------------------------

  /** The plant is made once and read back independently, with its neighbour untouched; the real command is run again in a fresh invocation and
    * must refuse in its readback with the derived code, kind and range; both stores are read afresh and stand as they stood after the plant; the
    * exact value is restored and read back, and both stores stand as at Ready. */
  def challenge(w: World, r: Ready, base: Standing, p: Plant): Unit = {
    val started = System.nanoTime(); val before = load
    same(p.current(), p.original, s"${p.label}: the subject is not as the history left it")
    val near = p.neighbour()
    assert(p.planted != p.original, s"${p.label}: the plant changes nothing")
    p.make()
    try {
      same(p.current(), p.planted, s"${p.label}: the plant is not what the store holds")
      same(p.neighbour(), near, s"${p.label}: the neighbour moved")
      same((w.head(), w.ledger()), (base.head, base.ledger), s"${p.label}: an in-place change moved the head or a receipt")
      val ran = w.invoke("resume")
      println(s"  CHALLENGE ${p.label}: ${p.part}; physical ${p.physical}; derived ${p.kind} ${p.ranges.toList.sorted.mkString("/")} (${p.derived}) -> " +
        s"exit ${ran.code}, phase ${ran.phaseAtRefusal}, code ${ran.refusal}, kind ${ran.kind}, range ${ran.range}; sealed ${ran.sealedLine}")
      w.refused(ran, p.code)
      same(ran.phaseAtRefusal, Some("Readback"), s"${p.label}: the phase: ${ran.text}")
      same(ran.kind, Some(p.kind.toString), s"${p.label}: the kind: ${ran.text}")
      assert(ran.range.flatMap(_.toIntOption).exists(p.ranges.contains), s"${p.label}: range ${ran.range}, derived ${p.ranges}")
      val after = standing(w, r)
      println(s"  CHALLENGE ${p.label}: source ${show(after.source)}; target ${show(after.target)}; physical head ${after.head}; receipts ${after.ledger.toList.sorted}")
      same(after, base, s"${p.label}: a standing moved")
      w.sourceWriteRefused()
    } finally p.undo()
    same(p.current(), p.original, s"${p.label}: the restored value is not the original")
    same(p.neighbour(), near, s"${p.label}: the neighbour moved on restore")
    same((w.head(), w.ledger()), (base.head, base.ledger), s"${p.label}: the head or a receipt moved on restore")
    println(f"  CHALLENGE ${p.label}: completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  /** Every plant in turn, each built (its subject read, its change made ready) when its turn comes, so that a plant that cannot be set up is reported as that and
    * the others are still made. A plant that the comparison does not catch exactly is reported with its case; the loop ends at the first one after which the source is
    * no longer Frozen under this request (the world is spent). */
  def challenges(w: World, r: Ready, base: Standing, plants: Vector[(String, () => Plant)]): Vector[String] = {
    val failures = ListBuffer.empty[String]
    var intact = true
    plants.foreach { (label, build) =>
      if (intact) {
        try challenge(w, r, base, build())
        catch { case NonFatal(e) => failures += s"$label: ${e.getClass.getSimpleName}: ${clip(e.getMessage)}" }
        intact = scala.util.Try(w.sourceNow() == SourceStanding.Frozen(r.frozen)).getOrElse(false)
        if (!intact) failures += s"$label: the source no longer stands Frozen under this request; the remaining plants were not reached"
      }
    }
    failures.toVector
  }

  /** The product's own codec must write again the row that the importer stored, or the plant is not in the store's own form. */
  def reproduced(what: String, stored: String, again: String): Unit =
    if (stored != again) {
      val at = stored.indices.find(i => i >= again.length || stored(i) != again(i)).getOrElse(stored.length)
      missing(s"$what: the codec does not reproduce the stored row; they differ at $at (${stored.length}, ${again.length} characters; digests ${sha(stored)}, ${sha(again)})")
    }

  /** The control: with every value restored the same command passes its readback, verifies, retires and completes. */
  def restoredControl(w: World, r: Ready, base: Standing): Unit = {
    same(standing(w, r), base, "control: both stores do not stand as at Ready")
    val ran = w.invoke("resume")
    val phases = phasesOf(ran)
    println(s"  CONTROL: exit ${ran.code}, phases ${phases.mkString(", ")}, code ${ran.refusal}, kind ${ran.kind}, range ${ran.range}")
    assert(inOrder(phases, List("Inspect", "Seal", "Readback", "Verify")), s"control: the readback was not passed: ${ran.text}")
    same(ran.code, 0, "control: the command did not complete on the restored target")
    w.decision()
    w.sanitized(ran)
  }

  // ---- the staged tables of the target, read and changed in place --------------------------------------------------------

  final case class PieceRow(stage: String, ordinal: Long, value: String, words: String, cost: String, link: String)
  /** The rows of a session's pieces in the staged table `ch_pieces`, by the prefix (namespace, source) of its sort key: the owner and the session. */
  def pieceRows(f: ClickHouseFixture, owner: String, session: UUID): Vector[PieceRow] =
    f.db.rows(s"SELECT stage, ordinal, value, words, cost, link FROM ${ChronicleTables.Pieces.name} WHERE namespace = ${lit(owner)} AND source = ${lit(session.toString)} ORDER BY stage, ordinal")
      .map(r => PieceRow(r.text("stage"), r.whole("ordinal"), r.text("value"), r.text("words"), r.text("cost"), r.text("link"))).toVector
  /** One piece's `value` replaced, at its stage and ordinal. */
  def setPiece(f: ClickHouseFixture, owner: String, session: UUID, at: PieceRow, value: String): Unit =
    f.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} UPDATE value = unhex('${hex(value)}') WHERE namespace = ${lit(owner)} AND source = ${lit(session.toString)} " +
      s"AND stage = ${lit(at.stage)} AND ordinal = ${at.ordinal} SETTINGS mutations_sync = 2")
  def parse(text: String): Json = io.circe.parser.parse(text).getOrElse(missing("a piece is not JSON"))
  /** The piece's JSON with its score's first digit replaced by another digit: well formed, the same length. */
  def anotherScore(value: String): String = {
    val json = parse(value)
    val text = json.hcursor.downField("score").focus.getOrElse(missing("the piece holds no score")).noSpaces
    val at = if (text.startsWith("-")) 1 else 0
    if (at >= text.length || !text(at).isDigit) missing("the piece's score has no digit to change")
    val swapped = text.substring(0, at) + (if (text(at) == '1') '0' else '1') + text.substring(at + 1)
    val number = JsonNumber.fromString(swapped).getOrElse(missing("the changed score is no number"))
    json.mapObject(_.add("score", Json.fromJsonNumber(number))).noSpaces
  }

  val HeldVectors = "retrieval_manifest_held_vectors"
  /** The held table names a stage's source by the base64url of the session's text. */
  def sourceOf(session: UUID): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(session.toString.getBytes(UTF_8))
  /** A session's held native words, by the sort key's prefix `source`: each ordinal's row. */
  def heldWords(f: ClickHouseFixture, session: UUID): Vector[(Long, Vector[Long])] =
    f.db.rows(s"SELECT ordinal, embedding FROM $HeldVectors WHERE source = ${lit(sourceOf(session))} ORDER BY ordinal").map(r => r.whole("ordinal") -> r.wholes("embedding").toVector).toVector
  def half(word: Long): Boolean = {
    val x = java.lang.Float.intBitsToFloat(word.toInt)
    java.lang.Float.floatToRawIntBits(x) == java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x)))
  }
  /** One bit of the half mantissa's last place of the second native word of ordinal 0: the value stays an exact half and changes. */
  def flip(f: ClickHouseFixture, session: UUID): Unit =
    f.db.command(s"ALTER TABLE $HeldVectors UPDATE embedding = arrayMap((x, n) -> if(n = 2, bitXor(x, 8192), x), embedding, arrayEnumerate(embedding)) " +
      s"WHERE source = ${lit(sourceOf(session))} AND ordinal = 0 SETTINGS mutations_sync = 2")
  def flipped(words: Vector[(Long, Vector[Long])]): Vector[(Long, Vector[Long])] =
    words.map((ordinal, vector) => ordinal -> (if (ordinal == 0L) vector.updated(1, vector(1) ^ 8192L) else vector))

  /** The attempts of the pieces journal that the target holds: the whole kind (a handful of rows), as a fixture engine reads it. */
  def attempts(f: ClickHouseFixture): Vector[J.Attempt] =
    run(f.engine().read(v => v.range(ClickHousePiecesJournalRows.kind.page()(None, 100)).map(ClickHousePiecesJournalRows.value))).toVector

  def finish(w: World, r: Ready, base: Standing, failures: Vector[String]): Unit = {
    println(s"  native units:\n    ${w.measure.summary}")
    if (failures.nonEmpty) throw new AssertionError(failures.mkString("\n", "\n", ""))
    restoredControl(w, r, base)
  }
}

/** Registry, Archive and Work: a changed stored profile (descriptor), owner target, terminal upload header and collector report, each alone. */
final class PostgresToClickHouseStoreRetirementComparisonTest extends munit.FunSuite {
  // Measured on 15 Dec 2026: the case completed in 516.9 s (one run, host load 30 to 50). The limit is three times
  // that, rounded up to 15 s.
  override val munitTimeout: Duration = 1560.seconds

  test("a changed profile descriptor, owner target, terminal upload header or collector report of the target is refused by the readback; nothing is verified or retired") {
    import RetirementComparison.*
    timed("registry, archive and work") { inWorld { (w, enabled) =>
      val f = w.f
      val uploaded = upload(w.db, enabled, w.owner)
      reports(w.db)
      val ready = toReady(w)
      val sealedRecords = sealedSource(w, ready.frozen, Vector(Logical.Profile, Logical.OwnerTarget, Logical.TerminalUpload, Logical.Collector))
      val base = atReady(w, ready)
      println(s"  records of the sealed source: profiles ${sealedRecords(Logical.Profile).size}, targets ${sealedRecords(Logical.OwnerTarget).size}, headers ${sealedRecords(Logical.TerminalUpload).size}, reports ${sealedRecords(Logical.Collector).size}")

      val plants: Vector[(String, () => Plant)] = Vector(
        "Registry: profile descriptor" -> (() => {
          val profile = sealedRecords(Logical.Profile).collect { case p: Record.Profile => p }.headOption.getOrElse(missing("the source holds no profile"))
          val profileRow = getRow(f, ProfileRow.kind.name, ProfileRow.kind.key(profile.id)).getOrElse(missing("the target holds no row of the profile"))
          val space = getRow(f, SpaceRow.kind.name, SpaceRow.kind.key(profile.space)).getOrElse(missing("the target holds no row of the profile's space"))
          val stored = ProfileRow.value(profileRow)
          reproduced("profile", profileRow.body, ProfileRow.row(stored).body)
          val changed = stored.descriptor.asArray.filter(_.nonEmpty).fold(Json.fromString("changed"))(a => Json.fromValues(a.updated(0, Json.fromString("changed"))))
          controlPlant(f, "Registry: profile descriptor", "registry importer", "control row of kind ch.profile, key Text(profile name)", Refusal.ManifestMismatch, Logical.Profile,
            Set(rangeOf(key(profile))), "the source's Profile record by the profile's name", profileRow, profileRow.copy(body = ProfileRow.row(stored.copy(descriptor = changed)).body), space)
        }),
        "Registry: owner target epoch" -> (() => {
          val target = sealedRecords(Logical.OwnerTarget).collect { case t: Record.OwnerTarget if t.owner == "b" => t }.headOption.getOrElse(missing("the source holds no target of b"))
          val targetRow = getRow(f, TargetRow.kind.name, TargetRow.kind.key("b")).getOrElse(missing("the target holds no row of the target of b"))
          val near = getRow(f, TargetRow.kind.name, TargetRow.kind.key("c")).getOrElse(missing("the target holds no row of the target of c"))
          val held = TargetRow.value(targetRow)
          reproduced("owner target", targetRow.body, TargetRow.row(held).body)
          val moved = TargetRow.row("b" -> OwnerTarget(held._2.profile, held._2.epoch + 1L))
          controlPlant(f, "Registry: owner target epoch", "registry importer", "control row of kind ch.target, key Text(owner); body and n1", Refusal.ManifestMismatch, Logical.OwnerTarget,
            Set(rangeOf(key(target))), "the source's OwnerTarget record of b", targetRow, targetRow.copy(body = moved.body, columns = targetRow.columns.copy(n1 = moved.columns.n1)), near)
        }),
        "Archive: terminal upload header (expiry)" -> (() => {
          val header = sealedRecords(Logical.TerminalUpload).collect { case t: Record.TerminalUpload if t.upload == uploaded => t }.headOption.getOrElse(missing("the source holds no header of the upload"))
          val headerRow = getRow(f, ChronicleKinds.Upload.name, ChronicleKinds.Upload.key(uploaded)).getOrElse(missing("the target holds no header of the upload"))
          val near = getRow(f, ChronicleKinds.Part.name, ChronicleKinds.Part.key(uploaded, 0))
            .orElse(getRow(f, ChronicleKinds.Src.name, ChronicleKinds.Src.key(header.session))).getOrElse(missing("the target holds no neighbour of the upload's header"))
          val held = ClickHouseUploadRows.attempt(headerRow, 0L)
          val history = held.history.getOrElse(missing("the imported header holds no terminal history"))
          reproduced("terminal upload header", headerRow.body, ClickHouseUploadRows.attemptRow(held).body)
          val moved = ClickHouseUploadRows.attemptRow(held.copy(history = Some(history.copy(expires = history.expires + 1000000L))))
          controlPlant(f, "Archive: terminal upload header (expiry)", "uploads importer", "control row of kind ch.upload, key Id(upload); body (history expiry)", Refusal.ManifestMismatch, Logical.TerminalUpload,
            Set(rangeOf(key(header))), "the source's TerminalUpload record of the upload", headerRow, headerRow.copy(body = moved.body), near)
        }),
        "Work: collector report (received)" -> (() => {
          val report = sealedRecords(Logical.Collector).collect { case c: Record.Collector if c.owner == "a" => c }.headOption.getOrElse(missing("the source holds no report of a"))
          val reportRow = getRow(f, ChronicleKinds.Collector.name, ChronicleKinds.Collector.key(report.owner, report.collector)).getOrElse(missing("the target holds no report of a"))
          val near = getRow(f, ChronicleKinds.Collector.name, ChronicleKinds.Collector.key("b", report.collector)).getOrElse(missing("the target holds no report of b"))
          val held = CollectorRow.value(reportRow)
          reproduced("collector report", reportRow.body, CollectorRow.row(held).body)
          val moved = CollectorRow.row(held.copy(received = held.received.plusSeconds(1L)))
          controlPlant(f, "Work: collector report (received)", "work-queue importer", "control row of kind ch.collector, key Text(owner)/Text(collector); body", Refusal.ManifestMismatch, Logical.Collector,
            Set(rangeOf(key(report))), "the source's Collector record of a", reportRow, reportRow.copy(body = moved.body), near)
        }))
      finish(w, ready, base, challenges(w, ready, base, plants))
    } }
  }
}

/** Publication: a wrong publishing job in a generation, a wrong piece form in an installed generation, and one changed piece of the generation. */
final class PostgresToClickHouseStoreRetirementPublicationComparisonTest extends munit.FunSuite {
  // Measured on 15 Dec 2026: the case completed in 657.3 s (one run, host load 30 to 50). The limit is three times
  // that, rounded up to 15 s.
  override val munitTimeout: Duration = 1980.seconds

  test("a wrong publishing job or piece form of a generation, or a changed piece, of the target is refused by the readback; nothing is verified or retired") {
    import RetirementComparison.*
    timed("publication") { inWorld { (w, enabled) =>
      val f = w.f
      val (worker, fill) = publications(w.db, enabled, w.owner)
      val ready = toReady(w)
      val sealedRecords = sealedSource(w, ready.frozen, Vector(Logical.Job, Logical.Generation, Logical.Piece, Logical.IndexInstallation))
      val base = atReady(w, ready)
      println(s"  records of the sealed source: jobs ${sealedRecords(Logical.Job).size}, generations ${sealedRecords(Logical.Generation).size}, pieces ${sealedRecords(Logical.Piece).size}, installations ${sealedRecords(Logical.IndexInstallation).size}")

      def generation(session: UUID): Record.Generation = sealedRecords(Logical.Generation).collect { case g: Record.Generation if g.id.session == session && !g.retired => g }
        .headOption.getOrElse(missing(s"the source holds no published generation of $session"))
      def job(session: UUID): UUID = sealedRecords(Logical.Job).collect { case j: Record.Job if j.revision.session == session => j.job }
        .headOption.getOrElse(missing(s"the source holds no job of $session"))
      def installation(session: UUID): Record.IndexInstallation = sealedRecords(Logical.IndexInstallation).collect {
        case i: Record.IndexInstallation if i.id.session == session && i.id.namespace == SessionProjection.piecesNamespace => i }
        .headOption.getOrElse(missing(s"the source holds no installation of $session"))
      def generationRow(g: Record.Generation): Row = getRow(f, GenRow.kind.name, GenRow.key(g.id.session, g.id.id)).getOrElse(missing("the target holds no row of a generation"))
      /** The worker's generation as the target holds it, and the fill's row as the control. */
      def workerGeneration: (Record.Generation, Row, StoredGeneration, Row) = {
        val record = generation(worker)
        val row = generationRow(record)
        val held = GenRow.value(row)
        reproduced("generation", row.body, GenRow.row(held).body)
        if (!held.publishingJob.contains(job(worker))) missing("the worker's generation does not name the job that the source holds for it")
        (record, row, held, generationRow(generation(fill)))
      }

      val plants: Vector[(String, () => Plant)] = Vector(
        "Publication: publishing job of a generation" -> (() => {
          val (record, row, held, near) = workerGeneration
          val other = job(fill)
          if (other == job(worker)) missing("the two sessions have one job")
          controlPlant(f, "Publication: publishing job of a generation", "publication core importer", "control row of kind ch.gen, key Id(source)/Id(generation); body (job)",
            Refusal.MissingLink, Logical.Generation, Set(rangeOf(key(record))), "the Generation record of the worker's session: its job is read through the job index",
            row, row.copy(body = GenRow.row(held.copy(publishingJob = Some(other))).body), near)
        }),
        "Publication: piece form of an installed generation" -> (() => {
          val (_, row, held, near) = workerGeneration
          if (held.pieceForm != ManifestVectorForm.Float16) missing(s"the worker's generation is not in the half form: ${held.pieceForm}")
          if (installation(worker).vectorForm != Some(HeldVectorForm.Float16)) missing("the worker's sealed installation is not in the half form")
          controlPlant(f, "Publication: piece form of an installed generation", "publication core importer", "control row of kind ch.gen, key Id(source)/Id(generation); body (pieceForm)",
            Refusal.ManifestMismatch, Logical.IndexInstallation, Set(rangeOf(key(installation(worker)))), "the IndexInstallation of the worker's session, which derives the form of its generation",
            row, row.copy(body = GenRow.row(held.copy(pieceForm = ManifestVectorForm.Float32)).body), near)
        }),
        "Publication: one piece of a generation" -> (() => {
          val (_, _, held, _) = workerGeneration
          // The generation's first piece, through the stage that its batch names, at its ordinal.
          val named = f.db.rows(s"SELECT s1 FROM control WHERE kind = ${lit(ChronicleKinds.Batch.name)} AND startsWith(key, ${lit(BatchRow.of(held.lineage, Lane.Piece, held.id))})")
            .map(_.text("s1")).toVector
          val piece = pieceRows(f, w.owner, worker).find(r => named.contains(r.stage)).getOrElse(missing("none of the worker's pieces is in a stage that its batch names"))
          val sourcePiece = sealedRecords(Logical.Piece).collect { case p: Record.Piece if p.id.origin == held.id && p.id.ordinal.toLong == piece.ordinal => p }
            .headOption.getOrElse(missing("the source holds no piece at that stage's ordinal"))
          val moved = anotherScore(piece.value)
          if (moved == piece.value || moved.getBytes(UTF_8).length != piece.value.getBytes(UTF_8).length) missing("the changed piece is not another value of the same length")
          ClickHouseTransferPublicationPiecesRows.chunk(key(sourcePiece), sourcePiece.id.id, worker, parse(moved))
          if (ReadBudget.bytes(Json.obj("value" -> parse(moved))).toString != piece.cost) missing("the changed piece has another read cost")
          def seen(): String = pieceRows(f, w.owner, worker).find(r => r.stage == piece.stage && r.ordinal == piece.ordinal).fold("absent")(r => sha(r.toString))
          println(s"  the worker's pieces: ${pieceRows(f, w.owner, worker).size}, named stages ${named.size}; the piece at ordinal ${piece.ordinal}")
          new Plant("Publication: one piece of a generation", "publication pieces importer", "row of staged table ch_pieces, sort key (namespace, source, stage, ordinal); column value",
            Refusal.ManifestMismatch, Logical.Piece, Set(rangeOf(key(sourcePiece))), "the source's Piece record at that origin and ordinal",
            () => seen(), sha(piece.toString), sha(piece.copy(value = moved).toString),
            () => setPiece(f, w.owner, worker, piece, moved), () => setPiece(f, w.owner, worker, piece, piece.value),
            () => sha(pieceRows(f, w.owner, fill).toString))
        }))
      finish(w, ready, base, challenges(w, ready, base, plants))
    } }
  }
}

/** Search: the stored pointer of a published fill, a held native word of an installation, and a registered profile that the installations derive from. */
final class PostgresToClickHouseStoreRetirementSearchComparisonTest extends munit.FunSuite {
  // Measured on 15 Dec 2026: the case completed in 581.2 s (one run, host load 30 to 50). The limit is three times
  // that, rounded up to 15 s.
  override val munitTimeout: Duration = 1755.seconds

  test("a changed pointer of a published fill, held native word or registered profile of the target is refused by the readback; nothing is verified or retired") {
    import RetirementComparison.*
    timed("search") { inWorld { (w, enabled) =>
      val f = w.f
      val (worker, fill) = publications(w.db, enabled, w.owner)
      val ready = toReady(w)
      val sealedRecords = sealedSource(w, ready.frozen, Vector(Logical.Generation, Logical.IndexInstallation, Logical.Profile))
      val base = atReady(w, ready)
      println(s"  records of the sealed source: generations ${sealedRecords(Logical.Generation).size}, installations ${sealedRecords(Logical.IndexInstallation).size}, profiles ${sealedRecords(Logical.Profile).size}")

      def generation(session: UUID): Record.Generation = sealedRecords(Logical.Generation).collect { case g: Record.Generation if g.id.session == session && !g.retired => g }
        .headOption.getOrElse(missing(s"the source holds no published generation of $session"))
      def installation(session: UUID): Record.IndexInstallation = sealedRecords(Logical.IndexInstallation).collect {
        case i: Record.IndexInstallation if i.id.session == session && i.id.namespace == SessionProjection.piecesNamespace => i }
        .headOption.getOrElse(missing(s"the source holds no installation of $session"))

      val plants: Vector[(String, () => Plant)] = Vector(
        "Search: pointer of a published fill" -> (() => {
          // The published fill's attempt names the publication it filled; the plant names another generation (the worker's).
          val journal = attempts(f)
          val fillAttempt = journal.find(_.key.session == fill).getOrElse(missing("the target holds no attempt of the fill"))
          val workerAttempt = journal.find(_.key.session == worker).getOrElse(missing("the target holds no attempt of the worker's session"))
          if (fillAttempt.binding.origin != J.Origin.PublishedFill || !fillAttempt.binding.pointer.contains(generation(fill).id.id)) missing("the fill's attempt is not a published fill with its pointer present")
          if (!workerAttempt.binding.origin.isInstanceOf[J.Origin.Claimed]) missing("the worker's attempt is not a claimed one")
          def attemptRow(a: J.Attempt): Row = getRow(f, ClickHousePiecesJournalRows.kind.name, ClickHousePiecesJournalRows.key(a.key, a.number)).getOrElse(missing("the target holds no row of an attempt"))
          val fillRow = attemptRow(fillAttempt)
          reproduced("pieces journal attempt", fillRow.body, ClickHousePiecesJournalRows.row(fillAttempt).body)
          val repointed = ClickHousePiecesJournalRows.row(fillAttempt.copy(binding = fillAttempt.binding.copy(pointer = Some(generation(worker).id.id))))
          controlPlant(f, "Search: pointer of a published fill", "search pieces importer", "control row of kind ch.piecesprep, key Id(session)/Id(candidate)/Number(attempt); body (binding.pointer)",
            Refusal.ManifestMismatch, Logical.IndexInstallation, Set(rangeOf(key(installation(fill)))), "the IndexInstallation of the fill's session, whose binding must name its generation",
            fillRow, fillRow.copy(body = repointed.body), attemptRow(workerAttempt))
        }),
        "Search: held native word of an installation" -> (() => {
          // One exact half of the worker's installation, with the fill's words as the neighbour.
          val words = heldWords(f, worker)
          val changed = flipped(words)
          if (words.isEmpty || words.head._2.size < 2 || !changed.flatMap(_._2).forall(half) || changed == words) missing("the held words cannot be changed to another exact half")
          def seen(session: UUID): String = sha(heldWords(f, session).toString)
          new Plant("Search: held native word of an installation", "search pieces importer", "row of the held vectors table, sort key by source and ordinal; column embedding",
            Refusal.ManifestMismatch, Logical.IndexInstallation, Set(rangeOf(key(installation(worker)))), "the IndexInstallation of the worker's session: its pieces are digested from the held words",
            () => seen(worker), sha(words.toString), sha(changed.toString), () => flip(f, worker), () => flip(f, worker), () => seen(fill))
        }),
        "Registry: profile descriptor under installations" -> (() => {
          // The registered profile that the installations derive from (a dependent of the Search family).
          val profile = sealedRecords(Logical.Profile).collect { case p: Record.Profile => p }.headOption.getOrElse(missing("the source holds no profile"))
          val profileRow = getRow(f, ProfileRow.kind.name, ProfileRow.kind.key(profile.id)).getOrElse(missing("the target holds no row of the profile"))
          val space = getRow(f, SpaceRow.kind.name, SpaceRow.kind.key(profile.space)).getOrElse(missing("the target holds no row of the profile's space"))
          val stored = ProfileRow.value(profileRow)
          reproduced("profile", profileRow.body, ProfileRow.row(stored).body)
          val changed = stored.descriptor.asArray.filter(_.nonEmpty).fold(Json.fromString("changed"))(a => Json.fromValues(a.updated(0, Json.fromString("changed"))))
          controlPlant(f, "Registry: profile descriptor under installations", "registry importer", "control row of kind ch.profile, key Text(profile name)",
            Refusal.ManifestMismatch, Logical.IndexInstallation, Set(rangeOf(key(installation(worker))), rangeOf(key(installation(fill)))),
            "the first installation whose derived registry check reads the profile", profileRow, profileRow.copy(body = ProfileRow.row(stored.copy(descriptor = changed)).body), space)
        }))
      finish(w, ready, base, challenges(w, ready, base, plants))
    } }
  }
}

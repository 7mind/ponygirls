package chronicle.storage.clickhouse

import chronicle.{OwnerTarget, StorageFailure, StorageFailureClass}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row}

/** The declaration of Chronicle's kinds and tables on ClickHouse and the codec of the rows this storage writes: what
  * holds of every kind's keys, whoever fills the kind (ChronicleKinds, ChronicleTables, ChronicleRows). No server. */
final class ClickHouseKindsTest extends munit.FunSuite {
  import ChronicleKinds.*
  /** Texts a component can be: the separator, its escape and the escape's own character, the empty text, texts of which
    * one begins another, and characters beyond ASCII. */
  private val texts = List("a", "ab", "a/b", "a/", "/", "%", "%2F", "%25", "a%2Fb", "", " ", "é", "😀", "a\u0000b")
  private val ids = List(new UUID(0L, 0L), new UUID(0L, 1L), new UUID(-1L, -1L), UUID.fromString("11111111-2222-3333-4444-555555555555"))
  private def numbers(digits: Int): List[Long] = List(0L, 1L, 9L, 10L, 99L, 100L, if (digits == 19) Long.MaxValue else math.pow(10, digits).toLong - 1)
  private def values(part: KeyPart): List[KeyValue] = part match {
    case KeyPart.Text(_) => texts
    case KeyPart.Id(_) => ids
    case KeyPart.Number(_, digits) => numbers(digits)
    case KeyPart.Fixed(fixed) => fixed
  }
  /** Some keys' components of a kind: for each part each of its values once, the other parts at their first value. */
  private def samples(kind: Kind): List[List[KeyValue]] = {
    val first = kind.parts.map(part => values(part).head)
    (first :: kind.parts.indices.toList.flatMap(index => values(kind.parts(index)).tail.map(value => first.updated(index, value)))).distinct
  }
  private def bytes(one: String, other: String): Int = java.util.Arrays.compareUnsigned(one.getBytes(UTF_8), other.getBytes(UTF_8))

  test("every kind of the design is declared once, under a name of its own that begins with ch. and is no kind of the engine, the accounts or the index") {
    assertEquals(All.map(_.name).distinct.size, All.size, s"two kinds under one name: ${All.groupBy(_.name).collect { case (name, kinds) if kinds.size > 1 => name }}")
    All.foreach { kind =>
      assert(kind.name.startsWith(Prefix) && kind.name.length > Prefix.length && kind.name != "commit", kind.name)
      assert(kind.parts.nonEmpty && kind.slice.nonEmpty && kind.replaces.nonEmpty && kind.body.nonEmpty, kind.name)
    }
    assertEquals((LayoutKey, SecurityKey, IndexingKey), ("chronicle", "security", "indexing"))
  }
  test("a text is written as a component without the separator, never empty, and read back as it was; two texts never share a component") {
    texts.foreach { text =>
      val component = Keys.text(text)
      assert(component.nonEmpty && !component.contains(Keys.Separator), s"$text as $component")
      assertEquals(Keys.textOf(component), text)
    }
    assertEquals(texts.map(Keys.text).distinct.size, texts.size)
    List("a/b", "%2", "%zz", "a%").foreach(component => intercept[IllegalArgumentException](Keys.textOf(component)))
  }
  test("of every kind, two keys are equal only when their components are, and the keys under a prefix are exactly those of its components") {
    All.foreach { kind =>
      val all = samples(kind)
      val keys = all.map(components => kind.key(components*))
      assertEquals(keys.distinct.size, all.size, kind.name)
      keys.foreach(key => assert(key.nonEmpty && key.split(Keys.Separator, -1).length == kind.parts.size, s"${kind.name}: $key"))
      for (leading <- 1 until kind.parts.size; of <- all; other <- all) {
        val under = kind.key(other*).startsWith(kind.prefix(of.take(leading)*))
        assertEquals(under, other.take(leading) == of.take(leading), s"${kind.name}: ${kind.key(other*)} under ${kind.prefix(of.take(leading)*)}")
      }
      assertEquals(kind.prefix(), "", kind.name)
    }
  }
  test("a number inside a key orders the keys as the numbers order, by the keys' bytes") {
    val source = ids.head
    val revisions = List(0, 1, 9, 10, 99, 100, 1000000, Int.MaxValue)
    val keys = revisions.map(revision => Rev.key(source, revision))
    assertEquals(keys.sortWith((one, other) => bytes(one, other) < 0), keys)
    assertEquals(Rev.key(source, 7), s"$source/0000000007")
    assertEquals(Att.key(source, source, Long.MaxValue, 0, 1), s"$source/$source/${Long.MaxValue}/0000000000/0000000001")
    intercept[IllegalArgumentException](Rev.key(source, -1))
    intercept[IllegalArgumentException](Seg.key(source, source, 10000000000L))
  }
  test("numbers in keys use ASCII digits whatever the process's format locale") {
    import java.util.Locale
    val original = Locale.getDefault(Locale.Category.FORMAT)
    try {
      Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
      assertEquals(String.format("%d", Integer.valueOf(7)), "\u0667")
      assertEquals(Keys.number(7L, 10), "0000000007")
      assertEquals(Keys.number(Long.MaxValue, 19), "9223372036854775807")
    } finally Locale.setDefault(Locale.Category.FORMAT, original)
  }
  test("cohort source keys order epochs numerically independently of the default format locale") {
    import java.util.Locale
    val original = Locale.getDefault(Locale.Category.FORMAT)
    val epochs = List(0L, 1L, 9L, 10L, 99L, 100L, Long.MaxValue)
    val links = epochs.map(epoch => SourceMemberLink(MemberRef("a/%😀", ids.last, ids.head), OwnerOperationRows.digest("profile"), epoch))
    try {
      Locale.setDefault(Locale.Category.FORMAT, Locale.ROOT)
      val root = links.map(SourceMemberLinkRow.row)
      Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
      val localized = links.map(SourceMemberLinkRow.row)
      assertEquals(localized, root)
      assertEquals(localized.sortWith((one, other) => bytes(one.key, other.key) < 0).map(SourceMemberLinkRow.value), links)
      intercept[IllegalArgumentException](SourceMemberLinkRow.row(links.head.copy(targetEpoch = -1L)))
    } finally Locale.setDefault(Locale.Category.FORMAT, original)
  }
  test("a key is built from all components of its kind, each of what its part is written from") {
    intercept[IllegalArgumentException](User.key())
    intercept[IllegalArgumentException](User.key("a", "b"))
    intercept[IllegalArgumentException](User.key(ids.head))
    intercept[IllegalArgumentException](Src.key("not an id"))
    intercept[IllegalArgumentException](Rev.key(ids.head, "1"))
    intercept[IllegalArgumentException](Epoch.key("other"))
    intercept[IllegalArgumentException](User.prefix("a"))
    assertEquals(SrcBy.prefix("a/b"), "a%2Fb/")
    assertEquals(SrcBy.key("a/b", ids.head), s"a%2Fb/${ids.head}")
    assertEquals(SrcBy.page("a")(Some("a/x"), 5), ponygirls.clickhouse.KeyRange("ch.srcby", "a/", Some("a/x"), 5, reverse = false))
  }
  test("the staged tables are declared once each; a store's tables are the fixed ones and one of vectors for each dimension of its spaces") {
    assertEquals(ChronicleTables.Fixed.map(_.name), List("ch_messages", "ch_raw", "ch_records", "ch_fragments", "ch_passages", "ch_spans", "ch_context", "ch_pieces", "ch_values"))
    assertEquals(ChronicleTables.all(List(1024, 3, 1024)).map(_.name), ChronicleTables.Fixed.map(_.name) ++ List("ch_vectors_3", "ch_vectors_1024"))
    assert(ChronicleTables.Pieces.create.contains("INDEX words_text"), "the pieces' words are under the text index")
    assert(ChronicleTables.vectors(3).create.contains("length(embedding) = 3"))
  }
  test("a row is read back as the value it was written from, equal values are written as equal rows, and a typed column repeats what a statement filters by") {
    val users = for (id <- texts; login <- List("login", "a/b", ""); enabled <- List(true, false)) yield StoredUser(id, login, enabled, admin = !enabled, "pbkdf2$\"quoted\"\n")
    users.foreach { user =>
      val row = UserRow.row(user)
      assertEquals(UserRow.value(row), user)
      assertEquals((row.kind, row.key, row.columns), ("ch.user", User.key(user.id), Columns.empty.copy(s1 = user.login)))
      assertEquals(UserRow.row(user.copy()), row)
    }
    for (login <- texts; id <- texts) {
      val row = LoginRow.row(login -> id)
      assertEquals(LoginRow.value(row), login -> id)
      assertEquals((row.kind, row.key, row.body), ("ch.login", Login.key(login), User.key(id)))
    }
    texts.foreach { owner =>
      val row = TargetRow.row(owner -> OwnerTarget("profile/1", 7L))
      assertEquals(TargetRow.value(row), owner -> OwnerTarget("profile/1", 7L))
      assertEquals(row.columns, Columns.empty.copy(s1 = "profile/1", n1 = 7L))
    }
    assertEquals(EpochRow.value(EpochRow.row(SecurityKey, 41L)), 41L)
    assertEquals(EpochRow.row(IndexingKey, 0L), Row("ch.epoch", "indexing", "", Columns.empty))
    assertEquals(LayoutRow.row(7), Row("ch.layout", "chronicle", "7", Columns.empty.copy(n1 = 7L)))
    assertEquals(LayoutRow.version(LayoutRow.row(LayoutVersion)), Some(LayoutVersion))
  }
  test("a user's change is one the security epoch counts when its login, its credential or whether it is enabled differs, and not otherwise") {
    val user = StoredUser("a", "login", enabled = true, admin = false, "credential")
    assert(!user.changes(user) && !user.copy(admin = true).changes(user))
    List(user.copy(login = "other"), user.copy(enabled = false), user.copy(credential = "another")).foreach(changed => assert(changed.changes(user), changed.toString))
    assert(!user.toString.contains("credential"), "a stored user is printed without its credential")
  }
  test("a stored row that cannot be read is a storage failure of the class Fault, and a layout row that is no number of this form is no layout this code knows") {
    val unreadable = List[() => Any](
      () => UserRow.value(Row("ch.user", "a", "{}", Columns.empty)),
      () => UserRow.value(Row("ch.user", "a", "not json", Columns.empty)),
      () => UserRow.value(Row("ch.user", "a/b", UserRow.row(StoredUser("a", "a", true, false, "c")).body, Columns.empty)),
      () => TargetRow.value(Row("ch.target", "a", """{"profile":"p","epoch":"0"}""", Columns.empty)),
      () => LoginRow.value(Row("ch.login", "a", "a/b", Columns.empty)),
      () => EpochRow.value(Row("ch.epoch", "security", "", Columns.empty.copy(n1 = -1L))),
      () => EpochRow.value(Row("ch.epoch", "security", "7", Columns.empty)))
    unreadable.foreach { read =>
      val failure = intercept[StorageFailure](read())
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("stored-row")))
    }
    List("", "01", "1/importing", "-1", "one", "1.0", " 1").foreach(body => assertEquals(LayoutRow.version(Row("ch.layout", "chronicle", body, Columns.empty)), None, body))
    assertEquals(LayoutRow.version(Row("ch.layout", "chronicle", "2", Columns.empty)), Some(2))
  }
  test("a caller's text within the bound of a component gives a key the engine takes whatever its characters, in every kind that has one text component; a longer text is no component of a key") {
    // The characters a component writes longest: each `%` and each `/` as three.
    val longest = List("x" * Keys.MaxText, "%" * (Keys.MaxText / 3), "/" * (Keys.MaxText / 3), "😀" * (Keys.MaxText / 2), "é" * Keys.MaxText)
    assert(longest.forall(Keys.fits), "texts at the bound")
    List("x" * (Keys.MaxText + 1), "%" * (Keys.MaxText / 3 + 1), "/" * (Keys.MaxText / 3 + 1)).foreach(text => assert(!Keys.fits(text), s"${text.take(3)}… of ${text.length}"))
    val single = All.filter(kind => kind.parts.count { case KeyPart.Text(_) => true; case _ => false } == 1)
    assert(List(User, Login, Target, SrcBy, JobBy, JobKey, Profile, Space).forall(single.contains), "the kinds an owner, a login and a profile key")
    def other(part: KeyPart): KeyValue = part match {
      case KeyPart.Id(_) => ids.last
      case KeyPart.Number(_, digits) => numbers(digits).last
      case KeyPart.Fixed(fixed) => fixed.maxBy(_.length)
      // The one text beside an owner in a key of this slice is a digest of 64 characters.
      case KeyPart.Text(_) => "f" * 64
    }
    for (kind <- single; text <- longest) {
      val key = kind.key(kind.parts.map { case KeyPart.Text(_) => text; case part => other(part) }*)
      assert(key.length <= Keys.AlwaysFits, s"${kind.name}: a key of ${key.length} characters")
    }
    // An owner with the digest of a source key: the one kind of this slice with a second text.
    longest.foreach(owner => assert(Source.key(owner, "f" * 64).length <= Keys.AlwaysFits))
    longest.foreach { owner =>
      val link = SourceMemberLink(MemberRef(owner, ids.last, ids.head), OwnerOperationRows.digest(owner), Long.MaxValue)
      val row = SourceMemberLinkRow.row(link)
      assert(row.key.length <= Keys.AlwaysFits)
      assertEquals(SourceMemberLinkRow.value(row), link)
    }
    assertEquals((Keys.MaxText, Keys.AlwaysFits), (14000, 14563))
  }
  test("the rows of a source, a revision, a segment, a head's description, a receipt and a job are read back as the values they were written from, and the typed columns repeat what a statement selects by") {
    import chronicle.api.{IngestReceipt, JobState}
    import io.circe.Json
    val (source, epoch, job) = (ids(3), ids(2), ids(1))
    for (owner <- texts) {
      val stored = StoredSource(source, owner, "f" * 64, 7, epoch, Some(PublishedGeneration(job, 5, epoch, 3)), tombstone = true)
      assertEquals(SrcRow.value(SrcRow.row(stored)), stored)
      assertEquals((SrcRow.row(stored).key, SrcRow.row(stored).columns), (source.toString, Columns.empty.copy(s1 = owner, n1 = 7L)))
      assertEquals(SrcRow.value(SrcRow.row(stored.copy(published = None, tombstone = false))), stored.copy(published = None, tombstone = false))
      val named = SourceRow.row(owner, "f" * 64, source)
      assertEquals((named.key, named.body, SourceRow.source(named)), (Source.key(owner, "f" * 64), source.toString, source))
      val described = HeadDescription(owner, source, 3, 12, Some("2026-01-01T00:00:00Z"), "a-stage")
      assertEquals(SrcByRow.value(SrcByRow.row(described)), described)
      assertEquals((SrcByRow.row(described).key, SrcByRow.row(described).columns), (SrcBy.key(owner, source), Columns.empty.copy(s1 = "a-stage", n1 = 3L)))
      assertEquals(SrcByRow.value(SrcByRow.row(described.copy(last = None, metadataStage = ""))), described.copy(last = None, metadataStage = ""))
      val kept = StoredJob(job, source, owner, 3, "profile/1", JobState.Running, 4L, epoch, 2, Some(1700000000123000L), Some("model-http"), Some("Embedding"), 1, Some(3), 5L, 6L, Some(JobWait.fromMillis(1700000000000L)), bulk = Some(true), 2)
      List(kept, kept.copy(state = JobState.Queued, until = None, error = None, failureStage = None, total = None, bulk = Some(false))).foreach { job =>
        val List(byId, byOwner, bySource) = JobRows.rows(job)
        assertEquals(List(byId, byOwner, bySource).map(_.body).distinct, List(JobRows.body(job)))
        List(Job -> byId, JobBy -> byOwner, JobSrc -> bySource).foreach((kind, row) => assertEquals((row.kind, JobRows.value(kind, row.body)), (kind.name, job)))
        assertEquals((byId.key, byId.columns), (job.id.toString, Columns.empty.copy(s1 = owner, s2 = source.toString, t1 = job.until.getOrElse(0L))))
        assertEquals((byOwner.key, byOwner.columns), (JobBy.key(owner, job.id), Columns.empty.copy(s2 = source.toString, n1 = JobRows.state(job.state), n2 = JobRows.cost(job),
          a1 = Vector(JobRows.cost(job.parked).toString, "5"))))
        assertEquals((bySource.key, bySource.columns), (JobSrc.key(source, job.id), Columns.empty.copy(n1 = JobRows.state(job.state))))
        val queued = JobRows.queue(job)
        assertEquals((queued.key, queued.body, queued.columns), (job.id.toString, "", Columns.empty.copy(s1 = owner, s2 = "profile/1", n1 = JobRows.state(job.state), n2 = 3L,
          t1 = job.until.getOrElse(0L), a1 = Vector(source.toString, if (job.bulk.contains(true)) "bulk" else "fresh", "1700000000000", job.total.fold("")(_.toString), "2", "5",
            JobRows.pair(owner, "profile/1")))))
        assertEquals(job.info, chronicle.api.JobInfo(job.id, source, 3, job.state, 2, job.error, 1, job.total, job.failureStage.map(_ => chronicle.api.IndexingFailureStage.Embedding)))
      }
    }
    val revision = StoredRevision(source, 12, job, epoch, 3, 40, 41, 12345L, 17L, List(StoredFile("a/b.jsonl", "f" * 64, 99L), StoredFile("", "0" * 64, 0L)), "ab" * 32, Some("cd" * 52),
      Some("2026-01-01T00:00:01Z"), 321L, Json.obj("requestId" -> Json.fromString(job.toString), "digest" -> Json.fromString("\"quoted\"\n")))
    List(revision, revision.copy(rawState = None, messageTime = None, files = Nil)).foreach { value =>
      assertEquals(RevRow.value(RevRow.row(value)), value)
      val row = RevRow.row(value)
      assertEquals((row.key, row.columns), (s"$source/0000000012", Columns.empty.copy(s1 = epoch.toString, s2 = "3", n1 = 40L, n2 = 321L)))
      // The typed columns are what a page reads of a revision, in place of its row.
      assertEquals(RevRow.extent(row.key, row.columns.s1, row.columns.s2, row.columns.n1), RevisionExtent(source, epoch, 3, 40))
      assertEquals(value.extent, RevisionExtent(source, epoch, 3, 40))
    }
    val segment = StoredSegment(source, epoch, 11, 100, 20, List(RawRange(0, 1000L, 2000L), RawRange(1, 0L, 5L)), 30, 21, 44, Vector("m", "", "k", "f"))
    assertEquals(SegRow.value(SegRow.row(segment)), segment)
    assertEquals((SegRow.row(segment).key, SegRow.row(segment).columns), (s"$source/$epoch/0000000011", Columns.empty.copy(n1 = 100L, n2 = 20L, a1 = Vector("m", "", "k", "f"))))
    intercept[IllegalArgumentException](SegRow.row(segment.copy(stages = Vector("m"))))
    val receipt = IngestReceipt(ids(0), source, 12, job)
    assertEquals(ReceiptRow.value(ReceiptRow.row("digest", receipt)), "digest" -> receipt)
    assertEquals(ReceiptRow.row("digest", receipt).key, s"$source/${ids(0)}")
    // What a description costs is the port's measure of its row: the stored members and the source's three.
    assertEquals(RevRow.description(chronicle.ReadBudget.bytes(Json.obj("metadata" -> Json.obj(), "source" -> Json.fromString("s"), "completion" -> Json.fromString("Closed"), "redacted" -> Json.True)), "owner \"a\"", 12, Some(3)),
      chronicle.ReadBudget.bytes(Json.obj("owner" -> Json.fromString("owner \"a\""), "revision" -> Json.fromInt(12), "indexed" -> Json.fromInt(3), "metadata" -> Json.obj(), "source" -> Json.fromString("s"),
        "completion" -> Json.fromString("Closed"), "redacted" -> Json.True)))
    val unreadable = List[() => Any](
      () => SrcRow.value(Row("ch.src", "not-an-id", SrcRow.row(StoredSource(source, "a", "k", 1, epoch, None, false)).body, Columns.empty)),
      () => RevRow.value(Row("ch.rev", s"$source/12", RevRow.row(revision).body, Columns.empty)),
      () => RevRow.value(Row("ch.rev", s"$source/0000000012", "{}", Columns.empty)),
      // The typed columns of a revision's row as the layout before this one wrote them, without a count of segments.
      () => RevRow.extent(s"$source/0000000012", epoch.toString, "", 40L),
      () => RevRow.extent(s"$source/0000000012", epoch.toString, "03", 40L),
      () => RevRow.extent(s"$source/0000000012", epoch.toString, "-1", 40L),
      () => RevRow.extent(s"$source/0000000012", epoch.toString, "3", -1L),
      () => RevRow.extent(s"$source/0000000012", epoch.toString, "3", Int.MaxValue + 1L),
      () => RevRow.extent(s"$source/0000000012", "not-an-id", "3", 40L),
      () => RevRow.extent("not-a-key", epoch.toString, "3", 40L),
      () => SegRow.value(SegRow.row(segment).copy(columns = Columns.empty.copy(a1 = Vector("one")))),
      () => JobRows.value(Job, JobRows.body(StoredJob(job, source, "a", 1, "p", JobState.Queued, 0L, epoch, 0, None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMillis(0)), Some(false), 0)).replace("Queued", "Waiting")),
      () => ReceiptRow.value(Row("ch.receipt", "k", """{"digest":"d","receipt":{}}""", Columns.empty)))
    unreadable.foreach(read => assertEquals(intercept[StorageFailure](read()).failureClass, StorageFailureClass.Fault))
  }
  test("the rows of a publication are read back as the values they were written from: a staged generation, a generation, a segment, a recorded part, a version and a retirement; the typed columns hold what a statement of a read joins and filters by") {
    import chronicle.{GenerationRows, ProblemRows, StagedPhase}
    import io.circe.Json
    val (job, run, generation, source, lineage) = (ids(0), ids(1), ids(2), ids(3), ids(1))
    val last = Map(GenerationRows.Kind.Piece -> (0, 41L), GenerationRows.Kind.Passage -> (0, 7L), GenerationRows.Kind.Span -> (7, 3L), GenerationRows.Kind.Context -> (0, 12L))
    val staging = StoredStaging(job, run, generation, source, lineage, Some(ids(0)), Int.MaxValue, StagedPhase.Pieces, 9, Some(ProblemRows.Counts(12, 8, 42)), invalid = true, last,
      Vector(ids(2) -> 7), Vector(30L, 36L), 5, described = true, abandoned = false, invalidations = 3)
    val fresh = StoredStaging(job, run, generation, source, generation, None, 3, StagedPhase.Passages, 0, None, invalid = false, Map.empty, Vector.empty, Vector.empty, 0, described = false, abandoned = true,
      invalidations = 0)
    List(staging, fresh).foreach { value =>
      val row = SGenRow.row(value)
      assertEquals((row.kind, row.key), ("ch.sgen", s"$job/$run"))
      // A kind without a point reads as none added.
      assertEquals(SGenRow.value(row), value.copy(last = Points.kinds.map(kind => kind -> value.added(kind)).toMap))
      assertEquals(SGenRow.row(SGenRow.value(row)), row)
      // The row a call holds is the row it reads back: whole, whichever of the two a value came from.
      assert(SGenRow.same(value, SGenRow.value(row)) && SGenRow.same(SGenRow.value(row), value))
    }
    // Two staged generations are one row only when every member is: the count of invalidations is one of them, and
    // the one by which a row that a removal of no discarded piece leaves differs from the row before the discard.
    val changed = List[StoredStaging => StoredStaging](_.copy(invalidations = staging.invalidations + 1), _.copy(step = 8), _.copy(parts = 6), _.copy(invalid = false), _.copy(abandoned = true),
      _.copy(last = last.updated(GenerationRows.Kind.Piece, (0, 40L))), _.copy(rewritten = Vector(30L)), _.copy(open = Vector.empty), _.copy(generation = ids(3)), _.copy(run = ids(0)), _.copy(counts = None),
      _.copy(phase = StagedPhase.Passages), _.copy(described = false), _.copy(horizon = 2), _.copy(parent = None), _.copy(lineage = ids(2)), _.copy(source = ids(0)), _.copy(job = ids(1)))
    assertEquals(changed.map(change => SGenRow.same(staging, change(staging))), changed.map(_ => false))
    assertEquals(io.circe.parser.parse(SGenRow.row(staging).body).toOption.flatMap(_.hcursor.get[Int]("invalidations").toOption), Some(3))
    assertEquals(staging.point, chronicle.StagedGeneration(generation, StagedPhase.Pieces, 9, Some(ProblemRows.Counts(12, 8, 42)), invalid = true, lineageTags = false, Some(ids(0)), Some(Int.MaxValue)))
    assertEquals((fresh.point.lineageTags, fresh.added(GenerationRows.Kind.Span), Points.after(fresh.added(GenerationRows.Kind.Span))), (true, (0, -1L), (0, 0L)))
    val cut = Json.obj("window" -> Json.fromInt(3))
    for ((published, version) <- List(true -> Some(4), false -> None); stored <- List(Some(cut), None)) {
      val value = StoredGeneration(source, generation, 6, "profile", "ContextAwareProblemsLineage", lineage, version, run, job, Some(ids(0)), 8, 42, stored, retired = !published, published, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
      val row = GenRow.row(value)
      assertEquals((row.key, row.columns.s1, row.columns.s2), (s"$source/$generation", if (published) "published" else "staged", run.toString))
      assertEquals((GenRow.value(row), value.current), (value, true))
    }
    assert(!StoredGeneration(source, generation, 6, "profile", "LegacyAnnotations", lineage, Some(4), run, job, None, 0, 0, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32).current)
    val segment = Segment(lineage, GenerationRows.Kind.Span, 4, (7, 3L), Points.Open, generation, Segment.Open)
    val closed = segment.copy(until = 6L, hi = (9, 0L))
    List(segment, closed).foreach { value =>
      val row = LSegRow.row(value)
      assertEquals((row.key, row.columns.s1, row.columns.n1, row.columns.n2), (s"$lineage/span/0000000004/0000000007/0000000000000000003", generation.toString, 4L, value.until))
      assertEquals(LSegRow.value(row), value)
    }
    assertEquals(LSegRow.row(segment).columns.a1, Vector("7", "3", "2147483647", "9223372036854775807"))
    val batch = StoredBatch(lineage, GenerationRows.Kind.Piece, generation, 3, "stage-of-pieces", "stage-of-vectors", (0, 30L), (0, 42L), 11, 12L)
    val batched = BatchRow.row(batch)
    assertEquals((batched.key, batched.columns.s1, batched.columns.s2, batched.columns.a1, batched.columns.a2),
      (s"$lineage/piece/$generation/0000000003", "stage-of-pieces", "stage-of-vectors", Vector("0", "30", "0", "42"), Vector(generation.toString)))
    assertEquals((BatchRow.value(batched), BatchRow.value(BatchRow.row(batch.copy(second = ""))).second), (batch, ""))
    assert(batched.key.startsWith(BatchRow.of(lineage, GenerationRows.Kind.Piece, generation)))
    val version = StoredVersion(lineage, 4, generation, run, job)
    assertEquals((LVerRow.row(version).key, LVerRow.row(version).columns.s1, LVerRow.value(LVerRow.row(version))), (s"$lineage/0000000004", run.toString, version))
    for (what <- List(RetireRow.Staged, RetireRow.Lineage)) {
      val entry = Retirement(source, what, generation, lineage)
      assertEquals((RetireRow.row(entry).key, RetireRow.value(RetireRow.row(entry))), (s"$source/$what/$generation", entry))
    }
    List[() => Any](() => SGenRow.value(SGenRow.row(staging).copy(body = "{}")), () => GenRow.value(GenRow.row(StoredGeneration(source, generation, 6, "p", "f", lineage, Some(4), run, job, None, 0, 0, None, false, true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)).copy(columns = Columns.empty)),
      () => LSegRow.value(LSegRow.row(segment).copy(columns = Columns.empty.copy(s1 = generation.toString, a1 = Vector("7", "3")))), () => BatchRow.value(batched.copy(columns = batched.columns.copy(a2 = Vector(lineage.toString)))),
      () => RetireRow.value(RetireRow.row(Retirement(source, "other", generation, lineage)))).foreach { read =>
      assertEquals(chronicle.StorageFailure.classOf(intercept[Throwable](read())), Some(chronicle.StorageFailureClass.Fault))
    }
  }
}

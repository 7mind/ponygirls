package chronicle.storage.clickhouse

import chronicle.{AnnotationAttempts, AnnotationLedgerRow, IndexingStage}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, Stage, StagedRow, StagedValue, Staging, WriteView}

/** The values that a job's accepted work and its kept partial answers hold, staged in `ch_values` (the design's 2.3):
  * a value is text, cut into rows; the row of `control` that keeps the value names the stage of its rows and how many
  * they are, and no reader finds a value otherwise (I5). A staged row never changes: a value is read as it was
  * written for as long as a row names its stage. */
private[clickhouse] object Work {
  /** The most characters of one staged row of a value. A value of a megabyte is one row; an embedding part of many
    * vectors is a few. */
  val ValueRowChars: Int = 1 << 20
  /** Rows of a value that one read fetches: 8 MiB of characters, which the engine's answer bound holds whatever
    * they are. */
  val PageRows = 8
  /** `text` cut into rows of at most [[ValueRowChars]] characters, none of which ends inside a character. */
  def cut(text: String): Vector[String] = {
    val parts = Vector.newBuilder[String]
    var from = 0
    while (from < text.length) {
      var until = math.min(text.length, from + ValueRowChars)
      if (until < text.length && Character.isLowSurrogate(text.charAt(until)) && Character.isHighSurrogate(text.charAt(until - 1))) until -= 1
      parts += text.substring(from, until)
      from = until
    }
    parts.result()
  }
  /** Stages `text` as a value of `owner`'s `source`, outside any unit: the stage, which the unit that keeps the value
    * records, and the number of its rows. Nothing names the stage before that unit commits. */
  def stage(staging: Staging, owner: String, source: UUID, text: String): (Stage, Int) = {
    val stage = staging.open(ChronicleTables.Values, owner, source.toString)
    val rows = cut(text)
    rows.zipWithIndex.grouped(PageRows).foreach(batch => stage.insert(batch.map((part, ordinal) => StagedRow(ordinal.toLong, List(StagedValue.Text(part))))))
    stage -> rows.size
  }
  /** The value of `rows` rows under `stage`, a stage that a row of the unit's state names. Rows that are not there
    * are a broken invariant of the store. */
  def value(view: ReadView, of: Kind, owner: String, source: UUID, stage: String, rows: Int): String = {
    val text = new StringBuilder
    var from = 0
    while (from < rows) {
      val page = view.staged(ChronicleTables.Values, owner, source.toString, stage, from.toLong, math.min(PageRows, rows - from))
      if (page.isEmpty || page.map(_.ordinal) != page.indices.map(index => (from + index).toLong)) Stored.broken(of)
      page.foreach(_.values match { case List(StagedValue.Text(part)) => text.append(part); case _ => Stored.broken(of) })
      from += page.size
    }
    text.result()
  }
}

/** A run's accepted work at its coordinates ([[ChronicleKinds.Ckpt]]): the hash of its input, the hash of its output,
  * the content hash under which another run may reuse it, and where its value is staged. */
private[clickhouse] final case class StoredCheckpoint(job: UUID, run: UUID, stage: IndexingStage, window: Int, part: Int, input: String, output: String, content: Option[String],
  value: String, rows: Int) {
  def coordinates: (IndexingStage, Int, Int) = (stage, window, part)
}
private[clickhouse] object CkptRow extends RowCodec[StoredCheckpoint] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Ckpt
  def key(job: UUID, run: UUID, stage: IndexingStage, window: Int, part: Int): String = kind.key(job, run, stage.toString, window, part)
  def row(value: StoredCheckpoint): Row = Row(kind.name, key(value.job, value.run, value.stage, value.window, value.part),
    Json.obj("input" -> Json.fromString(value.input), "output" -> Json.fromString(value.output), "rows" -> Json.fromInt(value.rows)).noSpaces,
    Columns.empty.copy(s1 = value.value, s2 = value.content.getOrElse("")))
  def stage(text: String): IndexingStage = IndexingStage.values.find(_.toString == text).getOrElse(broken(kind))
  def value(row: Row): StoredCheckpoint = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    if (row.columns.s1.isEmpty) broken(kind)
    StoredCheckpoint(id(kind, key(0)), id(kind, key(1)), stage(key(2)), number(kind, key(3), 10), number(kind, key(4), 10), body.text(kind, "input"), body.text(kind, "output"),
      Option.when(row.columns.s2.nonEmpty)(row.columns.s2), row.columns.s1, body.number(kind, "rows"))
  }
  /** Every checkpoint of a run's window and stage. */
  def window(job: UUID, run: UUID, stage: IndexingStage, window: Int): String = kind.prefix(job, run, stage.toString, window)
}

/** That a job's run accepted work for a content hash ([[ChronicleKinds.CkHash]]): the checkpoint by its key, with the
  * revision of its job and the hash of its output. */
private[clickhouse] final case class StoredContent(source: UUID, profile: String, content: String, job: UUID, run: UUID, window: Int, part: Int, revision: Int, stage: IndexingStage,
  output: String)
private[clickhouse] object CkHashRow extends RowCodec[StoredContent] {
  import Stored.*
  val kind: Kind = ChronicleKinds.CkHash
  def row(value: StoredContent): Row = Row(kind.name, kind.key(value.source, value.profile, value.content, value.job, value.run, value.window, value.part),
    Json.obj("revision" -> Json.fromInt(value.revision), "stage" -> Json.fromString(value.stage.toString), "output" -> Json.fromString(value.output)).noSpaces, Columns.empty)
  def value(row: Row): StoredContent = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    StoredContent(id(kind, key(0)), text(kind, key(1)), text(kind, key(2)), id(kind, key(3)), id(kind, key(4)), number(kind, key(5), 10), number(kind, key(6), 10),
      body.number(kind, "revision"), CkptRow.stage(body.text(kind, "stage")), body.text(kind, "output"))
  }
  def of(source: UUID, profile: String, revision: Int, checkpoint: StoredCheckpoint, content: String): StoredContent =
    StoredContent(source, profile, content, checkpoint.job, checkpoint.run, checkpoint.window, checkpoint.part, revision, checkpoint.stage, checkpoint.output)
  def key(source: UUID, profile: String, checkpoint: StoredCheckpoint, content: String): String =
    kind.key(source, profile, content, checkpoint.job, checkpoint.run, checkpoint.window, checkpoint.part)
}

/** A run's reference to the work another run accepted ([[ChronicleKinds.CkRef]]), at the run's own coordinates: the
  * hash of the input it was taken for, the checkpoint it names, and the output that checkpoint held. */
private[clickhouse] final case class StoredReference(job: UUID, run: UUID, stage: IndexingStage, window: Int, part: Int, input: String, sourceJob: UUID, sourceRun: UUID,
  sourceStage: IndexingStage, sourceWindow: Int, sourcePart: Int, output: String) {
  def named: String = CkptRow.key(sourceJob, sourceRun, sourceStage, sourceWindow, sourcePart)
}
private[clickhouse] object CkRefRow extends RowCodec[StoredReference] {
  import Stored.*
  val kind: Kind = ChronicleKinds.CkRef
  def key(job: UUID, run: UUID, stage: IndexingStage, window: Int, part: Int): String = kind.key(job, run, stage.toString, window, part)
  def row(value: StoredReference): Row = Row(kind.name, key(value.job, value.run, value.stage, value.window, value.part), Json.obj("input" -> Json.fromString(value.input),
    "job" -> Json.fromString(value.sourceJob.toString), "run" -> Json.fromString(value.sourceRun.toString), "stage" -> Json.fromString(value.sourceStage.toString),
    "window" -> Json.fromInt(value.sourceWindow), "part" -> Json.fromInt(value.sourcePart), "output" -> Json.fromString(value.output)).noSpaces, Columns.empty)
  def value(row: Row): StoredReference = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    StoredReference(id(kind, key(0)), id(kind, key(1)), CkptRow.stage(key(2)), number(kind, key(3), 10), number(kind, key(4), 10), body.text(kind, "input"), body.id(kind, "job"),
      body.id(kind, "run"), CkptRow.stage(body.text(kind, "stage")), body.number(kind, "window"), body.number(kind, "part"), body.text(kind, "output"))
  }
  def window(job: UUID, run: UUID, stage: IndexingStage, window: Int): String = kind.prefix(job, run, stage.toString, window)
}

/** One authorization of a window's annotation call ([[ChronicleKinds.Att]]): the input it was reserved for, the fence
  * of the claim that reserved it, and what its answer left: a rejection's reason or the reason of a kept answer, the
  * hash of the window's kept parts after a kept answer with its chain, or the kept answers before its acceptance. */
private[clickhouse] final case class StoredAttempt(job: UUID, run: UUID, epoch: Long, window: Int, attempt: Int, input: String, fence: Long, reason: Option[String], kept: Option[String],
  chain: Option[UUID], accepted: Option[Int]) {
  def ledger: AnnotationLedgerRow = AnnotationLedgerRow(attempt, reason, kept, chain)
}
private[clickhouse] object AttRow extends RowCodec[StoredAttempt] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Att
  def row(value: StoredAttempt): Row = Row(kind.name, kind.key(value.job, value.run, value.epoch, value.window, value.attempt), Json.obj("input" -> Json.fromString(value.input),
    "fence" -> Json.fromLong(value.fence), "reason" -> maybe(value.reason), "kept" -> maybe(value.kept), "chain" -> maybe(value.chain.map(_.toString)),
    "accepted" -> value.accepted.fold(Json.Null)(Json.fromInt)).noSpaces, Columns.empty)
  def value(row: Row): StoredAttempt = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    StoredAttempt(id(kind, key(0)), id(kind, key(1)), key(2).toLongOption.filter(epoch => epoch >= 0 && Keys.number(epoch, 19) == key(2)).getOrElse(broken(kind)), number(kind, key(3), 10),
      number(kind, key(4), 10), body.text(kind, "input"), body.whole(kind, "fence"), body.maybeText(kind, "reason"), body.maybeText(kind, "kept"),
      body.maybeText(kind, "chain").map(id(kind, _)), body.maybeWhole(kind, "accepted").map(value => if (value.isValidInt) value.toInt else broken(kind)))
  }
  /** The ledger of one window in one budget epoch of a run: at most `AnnotationAttempts.reservationLimit` rows. */
  def window(job: UUID, run: UUID, epoch: Long, window: Int): KeyRange = kind.page(job, run, epoch, window)(None, AnnotationAttempts.reservationLimit + 1)
}

/** The kept parts of a window's unfinished chain, as `continueAnnotation` stored them: what `loadPartial` returns of
  * them, and where the kept parts themselves are staged. */
private[clickhouse] final case class KeptPartial(profile: String, content: String, input: String, attempt: Int, windowFragments: Int, covered: Int, continuations: Int, stops: Vector[Int],
  chain: UUID, format: String, keptHash: String, value: String, rows: Int)
/** A window's row of [[ChronicleKinds.Partial]]: its partial answer, if it has one, and its chain marker, the chain
  * whose partial answer may be resumed (None: no chain of the window may). The row is there from the window's first
  * kept answer until the window is accepted or its job ends superseded; a discard and a request for the whole window
  * leave it without a partial or without a chain. */
private[clickhouse] final case class StoredWindow(job: UUID, run: UUID, epoch: Long, window: Int, partial: Option[KeptPartial], active: Option[UUID])
private[clickhouse] object PartialRow extends RowCodec[StoredWindow] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Partial
  def key(job: UUID, run: UUID, epoch: Long, window: Int): String = kind.key(job, run, epoch, window)
  def row(value: StoredWindow): Row = Row(kind.name, key(value.job, value.run, value.epoch, value.window), Json.obj(
    "partial" -> value.partial.fold(Json.Null)(kept => Json.obj("profile" -> Json.fromString(kept.profile), "content" -> Json.fromString(kept.content), "input" -> Json.fromString(kept.input),
      "attempt" -> Json.fromInt(kept.attempt), "windowFragments" -> Json.fromInt(kept.windowFragments), "covered" -> Json.fromInt(kept.covered),
      "continuations" -> Json.fromInt(kept.continuations), "stops" -> Json.fromValues(kept.stops.map(Json.fromInt)), "chain" -> Json.fromString(kept.chain.toString),
      "format" -> Json.fromString(kept.format), "keptHash" -> Json.fromString(kept.keptHash), "rows" -> Json.fromInt(kept.rows))),
    "active" -> maybe(value.active.map(_.toString))).noSpaces, Columns.empty.copy(s1 = value.partial.fold("")(_.value)))
  def value(row: Row): StoredWindow = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val partial = body("partial").filterNot(_.isNull).map { json =>
      val kept = json.asObject.getOrElse(broken(kind))
      if (row.columns.s1.isEmpty) broken(kind)
      KeptPartial(kept.text(kind, "profile"), kept.text(kind, "content"), kept.text(kind, "input"), kept.number(kind, "attempt"), kept.number(kind, "windowFragments"),
        kept.number(kind, "covered"), kept.number(kind, "continuations"), kept.json(kind, "stops").as[Vector[Int]].getOrElse(broken(kind)), kept.id(kind, "chain"),
        kept.text(kind, "format"), kept.text(kind, "keptHash"), row.columns.s1, kept.number(kind, "rows"))
    }
    StoredWindow(id(kind, key(0)), id(kind, key(1)), key(2).toLongOption.filter(epoch => epoch >= 0 && Keys.number(epoch, 19) == key(2)).getOrElse(broken(kind)),
      number(kind, key(3), 10), partial, body.maybeText(kind, "active").map(id(kind, _)))
  }
  /** The rows of a job's windows, of every run and budget epoch: a few, one for each window whose chain is unfinished. */
  val Page = 1000
  def ofJob(job: UUID, beyond: Option[String] = None): KeyRange = kind.page(job)(beyond, Page)
}

/** The partial answers and chain markers of jobs that end ([[ChronicleKinds.Partial]]). No claim reads them again, so
  * the unit that ends a job superseded removes them, as `Jobs.supersede` does on PostgreSQL. */
private[clickhouse] object Partials {
  /** Every row of `job` under [[ChronicleKinds.Partial]] in the unit's state, given its first page. */
  def rest(view: ReadView, job: UUID, first: Vector[Row]): Vector[Row] = {
    val rows = Vector.newBuilder[Row] ++= first
    var last = first
    while (last.size == PartialRow.Page) {
      last = view.range(PartialRow.ofJob(job, Some(last.last.key)))
      rows ++= last
    }
    rows.result()
  }
  /** Removes the rows of the windows of `jobs` that have any ([[StoredJob.kept]]); returns each job as it is to be
    * written, without the mark. One statement reads the rows of every such job; a job that never kept a part costs
    * none. */
  def dropped(view: WriteView, jobs: Seq[StoredJob]): Seq[StoredJob] = {
    val kept = jobs.filter(_.kept)
    kept.grouped(ponygirls.clickhouse.ReadLimits.MaxRanges).foreach { group =>
      val found = view.getAll(Nil, group.map(job => PartialRow.ofJob(job.id)))
      group.zip(found.ranges).foreach((job, first) => rest(view, job.id, first).foreach(row => view.delete(PartialRow.kind.name, row.key)))
    }
    jobs.map(job => if (job.kept) job.copy(kept = false) else job)
  }
  /** Ends `jobs` superseded (`Jobs.supersede`): each Failed under a new fence, without a lease or a hold, and without
    * the rows of its windows. */
  def superseded(view: WriteView, jobs: Seq[StoredJob]): Unit = dropped(view, jobs).foreach(job => JobRows.put(view, job.superseded))
}

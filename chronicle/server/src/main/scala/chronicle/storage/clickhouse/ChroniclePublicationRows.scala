package chronicle.storage.clickhouse

import chronicle.{GenerationRows, ProblemRows, PublicationRules, StagedGeneration, StagedPhase}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row}
import ponygirls.retrieval.ManifestVectorForm

/** A position in the rows of one kind that a generation holds (`PublicationRules.Point`): (major, ordinal), the major
  * the passage's ordinal of a span and 0 for every other kind. A range of points is written into a typed column as
  * four numbers in digits, `lo major, lo, hi major, hi`, the end exclusive; the open end is `GenerationRows`'. */
private[clickhouse] object Points {
  type Point = PublicationRules.Point
  val Open: Point = (GenerationRows.openMajor, GenerationRows.openEnd)
  /** Before every point: what a run has added of a kind before its first part. */
  val Before: Point = (0, -1L)
  def after(point: Point): Point = (point._1, point._2 + 1)
  def column(lo: Point, hi: Point): Vector[String] = Vector(lo._1.toString, lo._2.toString, hi._1.toString, hi._2.toString)
  def range(kind: Kind, column: Vector[String]): (Point, Point) = column.map(_.toLongOption) match {
    case Vector(Some(loMajor), Some(lo), Some(hiMajor), Some(hi)) if loMajor.isValidInt && hiMajor.isValidInt => ((loMajor.toInt, lo), (hiMajor.toInt, hi))
    case _ => Stored.broken(kind)
  }
  def json(point: Point): Json = Json.arr(Json.fromInt(point._1), Json.fromLong(point._2))
  def of(kind: Kind, json: Json): Point = json.as[(Int, Long)].getOrElse(Stored.broken(kind))
  val kinds: List[GenerationRows.Kind] = GenerationRows.Kind.values.toList
  def kind(of: Kind, text: String): GenerationRows.Kind = kinds.find(_.sql == text).getOrElse(Stored.broken(of))
}

/** A run's staged generation ([[ChronicleKinds.SGen]]): the generation, its source and the lineage it is staged for
  * (its own, as a root; its parent's), the parent and the metadata horizon it was staged under, and where its
  * publication continues.
  *
  * The row is also what a call of a publication is held to. A call forms a part from the row as one of its units
  * left it, stages the part outside every unit, and records it in a unit of its own; that unit writes only while the
  * row at its head is the row the call holds, whole ([[SGenRow.same]], [[Publication.held]]). Every unit that
  * changes the staged generation changes this row, except the removal of discarded pieces that finds none to
  * remove, which would leave the row as it was before the pieces were invalidated: `invalidations` tells the two
  * apart.
  *
  * @param step the first step of `phase` whose rows are not all recorded
  * @param last for each kind of row the last point that a recorded part of the run added ([[Points.Before]]: none)
  * @param open the passages that were open when the last recorded part ended, each with its ordinal: a passage's
  *             row is staged when it closes, and the spans a later step releases of one that opened in an earlier
  *             step name it by its id alone
  * @param rewritten of the windows before the parent's cut, the first pieces of those this run wrote again
  * @param parts how many recorded parts the run has numbered
  * @param described whether the generation's row is written (`ch.gen`, staged): with the last part of its passages
  * @param abandoned no run continues it: its job's next start or the maintenance deletes it
  * @param invalidations the revision of the pieces' staging: how often discarded embedding parts invalidated the
  *                      pieces of this generation while they were being staged ([[Publication.invalidate]], the one
  *                      place that advances it; nothing takes it back). A part of pieces that a call formed
  *                      before an invalidation is thereby never the part of a row that follows it */
private[clickhouse] final case class StoredStaging(job: UUID, run: UUID, generation: UUID, source: UUID, lineage: UUID, parent: Option[UUID], horizon: Int, phase: StagedPhase, step: Int,
  counts: Option[ProblemRows.Counts], invalid: Boolean, last: Map[GenerationRows.Kind, Points.Point], open: Vector[(UUID, Int)], rewritten: Vector[Long], parts: Int, described: Boolean,
  abandoned: Boolean, invalidations: Int) {
  /** The staged generation as the publication's rules read it. */
  def point: StagedGeneration = StagedGeneration(generation, phase, step, counts, invalid, lineageTags = parent.isEmpty, parent, Some(horizon))
  def added(kind: GenerationRows.Kind): Points.Point = last.getOrElse(kind, Points.Before)
}
private[clickhouse] object SGenRow extends RowCodec[StoredStaging] {
  import Stored.*
  val kind: Kind = ChronicleKinds.SGen
  def key(job: UUID, run: UUID): String = kind.key(job, run)
  def row(value: StoredStaging): Row = Row(kind.name, key(value.job, value.run), Json.obj("generation" -> Json.fromString(value.generation.toString),
    "source" -> Json.fromString(value.source.toString), "lineage" -> Json.fromString(value.lineage.toString), "parent" -> maybe(value.parent.map(_.toString)),
    "horizon" -> Json.fromInt(value.horizon), "phase" -> Json.fromString(value.phase.toString), "step" -> Json.fromInt(value.step),
    "counts" -> value.counts.fold(Json.Null)(counts => Json.arr(Json.fromInt(counts.steps), Json.fromInt(counts.passages), Json.fromInt(counts.pieces))),
    "invalid" -> Json.fromBoolean(value.invalid), "last" -> Json.obj(Points.kinds.map(of => of.sql -> Points.json(value.added(of)))*),
    "open" -> Json.arr(value.open.map((id, ordinal) => Json.arr(Json.fromString(id.toString), Json.fromInt(ordinal)))*), "rewritten" -> Json.arr(value.rewritten.map(Json.fromLong)*),
    "parts" -> Json.fromInt(value.parts), "described" -> Json.fromBoolean(value.described), "abandoned" -> Json.fromBoolean(value.abandoned),
    "invalidations" -> Json.fromInt(value.invalidations)).noSpaces, Columns.empty.copy(s1 = value.source.toString))
  def value(row: Row): StoredStaging = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val last = body.json(kind, "last").asObject.getOrElse(broken(kind))
    StoredStaging(id(kind, key(0)), id(kind, key(1)), body.id(kind, "generation"), body.id(kind, "source"), body.id(kind, "lineage"), body.maybeText(kind, "parent").map(id(kind, _)),
      body.number(kind, "horizon"), StagedPhase.values.find(_.toString == body.text(kind, "phase")).getOrElse(broken(kind)), body.number(kind, "step"),
      body("counts").filterNot(_.isNull).map(_.as[(Int, Int, Int)].getOrElse(broken(kind))).map(ProblemRows.Counts.apply.tupled), body.flag(kind, "invalid"),
      Points.kinds.map(of => of -> Points.of(kind, last(of.sql).getOrElse(broken(kind)))).toMap,
      body.json(kind, "open").as[Vector[(String, Int)]].getOrElse(broken(kind)).map((text, ordinal) => id(kind, text) -> ordinal),
      body.json(kind, "rewritten").as[Vector[Long]].getOrElse(broken(kind)), body.number(kind, "parts"), body.flag(kind, "described"), body.flag(kind, "abandoned"),
      body.number(kind, "invalidations"))
  }
  /** Whether two staged generations are one row, whole: the key and every member of the body, as this codec writes
    * them (a point that no part added and a point that is not given are one). */
  def same(one: StoredStaging, other: StoredStaging): Boolean = row(one) == row(other)
  /** Every staged generation of a job: a job has one for each of its runs that staged and neither switched nor was
    * deleted, which is one or two. */
  val OfJob = 64
  def ofJob(job: UUID): ponygirls.clickhouse.KeyRange = kind.page(job)(None, OfJob)
}

/** A generation ([[ChronicleKinds.Gen]]). `pieceForm`: the vector form that its pieces projection is in, as a fact of the
  * generation: `Float32` for what this store builds, `Float16` for the pieces of a publication that a transfer imported in
  * the half form. It has no default: whoever builds a generation says which. `published`: a switch made it its source's published generation; it stays
  * so for the views that name it when a later switch replaces it. `version`: its version of its lineage, from its
  * switch on. `cut`: where its lineage's next version continues, as `ProblemRows.Cut.json` wrote it. */
private[clickhouse] final case class StoredGeneration(source: UUID, id: UUID, revision: Int, profile: String, format: String | Null, lineage: UUID, version: Option[Int], publishingRun: Option[UUID], publishingJob: Option[UUID],
  parent: Option[UUID], passages: Int, pieces: Int, cut: Option[Json], retired: Boolean, published: Boolean, publishedBy: Option[UUID], retiredBy: Option[UUID], pieceForm: ManifestVectorForm) {
  def formatLabel: Option[String] = Option(format)
  // Ordinary staging always knows both. Historical work readers test their presence before use.
  def run: UUID = publishingRun.getOrElse(Stored.broken(ChronicleKinds.Gen))
  def job: UUID = publishingJob.getOrElse(Stored.broken(ChronicleKinds.Gen))
  /** A flat's batch namespace is its own id, not a lineage claim. A staged description also lacks a
    * version, but is never a pin. */
  def flat: Boolean = published && version.isEmpty && parent.isEmpty && lineage == id
  def pointer: PublishedGeneration = version match {
    case Some(v) if published => PublishedGeneration.Lineage(id, revision, lineage, v)
    case None if flat => PublishedGeneration.Flat(id, revision)
    case _ => Stored.broken(ChronicleKinds.Gen)
  }

  // A retired publishing root still activates its dependent markers until they are all materialized or folded.
  def activates(witness: TicketWitness): Boolean = published && id == witness.root && version.contains(0) && lineage == id && parent.isEmpty && publishedBy.contains(witness.ticket)

  /** In a format that this release's readers answer. */
  def current: Boolean = formatLabel.exists(GenerationRows.formats.contains)

  /** This generation with its pieces projection marked as in `form`: the one way to set the mark ([[pieceForm]]).
    * `Float32` is the absence of the mark; nothing else of the generation changes. */
  def withPieceForm(form: ManifestVectorForm): StoredGeneration = copy(pieceForm = form)
}
private[clickhouse] object StoredGeneration {
  def apply(source: UUID, id: UUID, revision: Int, profile: String, format: String, lineage: UUID, version: Option[Int], run: UUID, job: UUID,
    parent: Option[UUID], passages: Int, pieces: Int, cut: Option[Json], retired: Boolean, published: Boolean, publishedBy: Option[UUID] = None, retiredBy: Option[UUID] = None, pieceForm: ManifestVectorForm): StoredGeneration =
    StoredGeneration(source, id, revision, profile, format, lineage, version, Some(run), Some(job), parent, passages, pieces, cut, retired, published, publishedBy, retiredBy, pieceForm)
}
private[clickhouse] object GenRow extends RowCodec[StoredGeneration] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Gen
  val Staged = "staged"
  val Published = "published"
  /** The member of the body that marks the half form; the native form is its absence, so that every row written before the
    * mark decodes and encodes as it did. */
  val PieceForm = "pieceForm"
  def key(source: UUID, generation: UUID): String = kind.key(source, generation)
  /** The unique job of a pin's coordinates, with its HISTORICAL publishing run. A retry of
    * that job can have a different run today. Missing evidence is not publishing authority. */
  def publishingWork(view: ponygirls.clickhouse.ReadView, owner: String, gen: StoredGeneration): Option[(UUID, UUID)] = for {
    run <- gen.publishingRun
    index <- view.get(ChronicleKinds.JobKey.name, ChronicleKinds.JobKey.key(gen.source,gen.revision,gen.profile))
    jobId = id(ChronicleKinds.JobKey,index.body) if gen.publishingJob.forall(_ == jobId)
    row <- view.get(JobRows.kind.name,JobRows.kind.key(jobId))
    job = JobRows.value(JobRows.kind,row.body) if job.id == jobId && job.source == gen.source && job.owner == owner && job.revision == gen.revision && job.profile == gen.profile
  } yield job.id -> run
  def row(value: StoredGeneration): Row = Row(kind.name, key(value.source, value.id), Json.obj("revision" -> Json.fromInt(value.revision), "profile" -> Json.fromString(value.profile),
    "format" -> maybe(value.formatLabel), "lineage" -> Json.fromString(value.lineage.toString), "version" -> value.version.fold(Json.Null)(Json.fromInt),
    "run" -> maybe(value.publishingRun.map(_.toString)), "job" -> maybe(value.publishingJob.map(_.toString)), "parent" -> maybe(value.parent.map(_.toString)),
    "passages" -> Json.fromInt(value.passages), "pieces" -> Json.fromInt(value.pieces), "cut" -> value.cut.getOrElse(Json.Null), "retired" -> Json.fromBoolean(value.retired)).mapObject { fields =>
      val publishing = value.publishedBy.fold(fields)(ticket => fields.add("publishedBy", Json.fromString(ticket.toString)))
      val retiring = value.retiredBy.fold(publishing)(ticket => publishing.add("retiredBy", Json.fromString(ticket.toString)))
      value.pieceForm match {
        case ManifestVectorForm.Float32 => retiring
        case form @ ManifestVectorForm.Float16 => retiring.add(PieceForm, Json.fromString(form.toString))
      }
    }.noSpaces,
    Columns.empty.copy(s1 = if (value.published) Published else Staged, s2 = value.publishingRun.fold("")(_.toString)))
  def value(row: Row): StoredGeneration = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    if (row.columns.s1 != Published && row.columns.s1 != Staged) broken(kind)
    val format = body.json(kind, "format").as[Option[String]].getOrElse(broken(kind))
    def optionalId(name: String): Option[UUID] = body.json(kind, name).as[Option[String]].getOrElse(broken(kind)).map(id(kind, _))
    val (run, job) = optionalId("run") -> optionalId("job")
    if (row.columns.s2 != run.fold("")(_.toString) || (row.columns.s1 == Staged && (run.isEmpty || job.isEmpty || format.isEmpty))) broken(kind)
    // Absent is the native form; present is only the text of the half form. Null, another text or another type is a bad row.
    val form = body(PieceForm) match {
      case None => ManifestVectorForm.Float32
      case Some(mark) if mark.asString.contains(ManifestVectorForm.Float16.toString) => ManifestVectorForm.Float16
      case Some(_) => broken(kind)
    }
    StoredGeneration(id(kind, key(0)), id(kind, key(1)), body.number(kind, "revision"), body.text(kind, "profile"), format.orNull, body.id(kind, "lineage"),
      body.maybeWhole(kind, "version").map(version => if (version.isValidInt) version.toInt else broken(kind)), run, job,
      body.maybeText(kind, "parent").map(id(kind, _)), body.number(kind, "passages"), body.number(kind, "pieces"), body("cut").filterNot(_.isNull), body.flag(kind, "retired"),
      row.columns.s1 == Published, body.maybeText(kind, "publishedBy").map(id(kind, _)), body.maybeText(kind, "retiredBy").map(id(kind, _)), form)
  }
}

/** A range of an origin's rows that versions of a lineage hold ([[ChronicleKinds.LSeg]]): the versions from `since`
  * to below `until`, [[Segment.Open]] for a range that the lineage's latest version holds. */
private[clickhouse] final case class Segment(lineage: UUID, kind: GenerationRows.Kind, since: Int, lo: Points.Point, hi: Points.Point, origin: UUID, until: Long)
private[clickhouse] object LSegRow extends RowCodec[Segment] {
  import Stored.*
  val kind: Kind = ChronicleKinds.LSeg
  def key(value: Segment): String = kind.key(value.lineage, value.kind.sql, value.since, value.lo._1, value.lo._2)
  def row(value: Segment): Row = Row(kind.name, key(value), "", Columns.empty.copy(s1 = value.origin.toString, n1 = value.since.toLong, n2 = value.until, a1 = Points.column(value.lo, value.hi)))
  def value(row: Row): Segment = {
    val key = parts(kind, row.key)
    val (lo, hi) = Points.range(kind, row.columns.a1)
    if (!row.columns.n1.isValidInt || row.columns.n1 < 0 || lo._1 < 0 || lo._2 < 0) broken(kind)
    val segment = Segment(id(kind, key(0)), Points.kind(kind, text(kind, key(1))), row.columns.n1.toInt, lo, hi, id(kind, row.columns.s1), row.columns.n2)
    if (LSegRow.row(segment) != row) broken(kind)
    segment
  }
}
private[clickhouse] object Segment {
  /** The `until` of a range that no version has closed. */
  val Open: Long = Long.MaxValue
}

/** A recorded part's rows of one kind ([[ChronicleKinds.Batch]]): the stage that holds them and the range of points
  * the part adds. `second`: of a part of pieces, the stage of their vectors (the empty text once a retirement took
  * its name away). */
private[clickhouse] final case class StoredBatch(lineage: UUID, kind: GenerationRows.Kind, origin: UUID, n: Int, stage: String, second: String, lo: Points.Point, hi: Points.Point,
  step: Int, rows: Long)
private[clickhouse] object BatchRow extends RowCodec[StoredBatch] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Batch
  def row(value: StoredBatch): Row = Row(kind.name, kind.key(value.lineage, value.kind.sql, value.origin, value.n),
    Json.obj("step" -> Json.fromInt(value.step), "rows" -> Json.fromLong(value.rows)).noSpaces,
    Columns.empty.copy(s1 = value.stage, s2 = value.second, a1 = Points.column(value.lo, value.hi), a2 = Vector(value.origin.toString)))
  def value(row: Row): StoredBatch = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val (lo, hi) = Points.range(kind, row.columns.a1)
    if (row.columns.s1.isEmpty || row.columns.a2 != Vector(key(2))) broken(kind)
    StoredBatch(id(kind, key(0)), Points.kind(kind, text(kind, key(1))), id(kind, key(2)), number(kind, key(3), 10), row.columns.s1, row.columns.s2, lo, hi, body.number(kind, "step"),
      body.whole(kind, "rows"))
  }
  /** The recorded parts of `origin` of one kind, in the order they were recorded. */
  def of(lineage: UUID, of: GenerationRows.Kind, origin: UUID): String = kind.prefix(lineage, of.sql, origin)
}

/** A version of a lineage ([[ChronicleKinds.LVer]]): the generation, and the run and job that published it. */
private[clickhouse] final case class StoredVersion(lineage: UUID, version: Int, generation: UUID, publishingRun: Option[UUID], publishingJob: Option[UUID])
private[clickhouse] object StoredVersion {
  def apply(lineage: UUID, version: Int, generation: UUID, run: UUID, job: UUID): StoredVersion = StoredVersion(lineage, version, generation, Some(run), Some(job))
}
private[clickhouse] object LVerRow extends RowCodec[StoredVersion] {
  import Stored.*
  val kind: Kind = ChronicleKinds.LVer
  def row(value: StoredVersion): Row = Row(kind.name, kind.key(value.lineage, value.version), Json.obj("job" -> maybe(value.publishingJob.map(_.toString))).noSpaces,
    Columns.empty.copy(s1 = value.publishingRun.fold("")(_.toString), s2 = value.generation.toString, n1 = value.version.toLong))
  def value(row: Row): StoredVersion = {
    val key = parts(kind, row.key)
    val v = StoredVersion(id(kind, key(0)), number(kind, key(1), 10), id(kind, row.columns.s2), Option.when(row.columns.s1.nonEmpty)(id(kind, row.columns.s1)),
      fields(kind, row.body).json(kind, "job").as[Option[String]].getOrElse(broken(kind)).map(id(kind, _)))
    if (LVerRow.row(v) != row) broken(kind)
    v
  }
  /** The newest version of a lineage: the last key under it. */
  def latest(lineage: UUID): ponygirls.clickhouse.KeyRange = ponygirls.clickhouse.KeyRange(kind.name, kind.prefix(lineage), None, 1, reverse = true)
}

/** What is left to remove in bounded units ([[ChronicleKinds.Retire]]). */
private[clickhouse] final case class Retirement(source: UUID, what: String, id: UUID, lineage: UUID)
private[clickhouse] object RetireRow extends RowCodec[Retirement] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Retire
  /** The rows of the recorded parts of a staged generation that was deleted: `id` is the generation. */
  val Staged = "staged"
  /** The names of the vectors' stages of a lineage that a root's switch replaced: `id` is the lineage. */
  val Lineage = "lineage"
  def key(value: Retirement): String = kind.key(value.source, value.what, value.id)
  def row(value: Retirement): Row = Row(kind.name, key(value), Json.obj("lineage" -> Json.fromString(value.lineage.toString)).noSpaces, Columns.empty)
  def value(row: Row): Retirement = {
    val key = parts(kind, row.key)
    val what = text(kind, key(1))
    if (what != Staged && what != Lineage) broken(kind)
    Retirement(id(kind, key(0)), what, id(kind, key(2)), fields(kind, row.body).id(kind, "lineage"))
  }
}

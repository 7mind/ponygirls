package chronicle.storage.clickhouse

import chronicle.{Claim, SearchPolicy, TextFold, Wire}
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, WriteView}

/** A run of pieces that a published generation holds: the ordinals from `lo` to below `hi` of the pieces staged under
  * `stage`, whose vectors are staged under `vectors` (the empty text: a retirement took the name away, which it does
  * only of a lineage that is no longer published). */
private[clickhouse] final case class PieceRun(stage: String, vectors: String, lo: Long, hi: Long)

/** What a source has published, as a search reads it ([[ChronicleKinds.Pub]]): the row of the search's scope.
  *
  * @param current whether the generation is in a format this release's readers answer
  * @param retired whether an explicit rebuild retired the generation
  * @param described what the stored members of the published revision's description cost a read ([[RevRow.described]])
  * @param start the microsecond of the published revision's start (`SearchPolicy.microsecond`); None for a revision
  *              without a start and for a stored start that the rule does not place: to a filter both are no start */
private[clickhouse] final case class PublishedScope(owner: String, source: UUID, generation: UUID, revision: Int, lineage: UUID, version: Int, profile: String, current: Boolean,
  retired: Boolean, described: Long, start: Option[Long], project: Option[String], branch: Option[String], runs: Vector[PieceRun])
private[clickhouse] object PubRow extends RowCodec[PublishedScope] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Pub
  /** `n1` of a source whose published revision has no start that a filter places: below every microsecond the rule gives. */
  val NoStart: Long = Long.MinValue
  /** The places of `a1`, from 1 as a statement counts them. */
  val Current = 1; val Retired = 2; val Described = 3; val Lineage = 4; val Version = 5; val HasProject = 6; val Project = 7; val HasBranch = 8; val Branch = 9
  private def flag(value: Boolean): String = if (value) "1" else "0"
  def key(owner: String, source: UUID): String = kind.key(owner, source)
  def row(value: PublishedScope): Row = Row(kind.name, key(value.owner, value.source), "", Columns.empty.copy(s1 = value.generation.toString, s2 = value.profile,
    n1 = value.start.getOrElse(NoStart), n2 = value.revision.toLong,
    a1 = Vector(flag(value.current), flag(value.retired), value.described.toString, value.lineage.toString, value.version.toString, flag(value.project.nonEmpty), value.project.getOrElse(""),
      flag(value.branch.nonEmpty), value.branch.getOrElse("")),
    a2 = value.runs.flatMap(run => Vector(run.stage, run.vectors, run.lo.toString, run.hi.toString))))
  private def flagOf(text: String): Boolean = text match { case "1" => true; case "0" => false; case _ => broken(kind) }
  /** The runs of a row's `a2`. */
  def runs(column: Vector[String]): Vector[PieceRun] = {
    if (column.size % 4 != 0) broken(kind)
    column.grouped(4).toVector.map { case Vector(stage, vectors, lo, hi) => PieceRun(stage, vectors, lo.toLongOption.getOrElse(broken(kind)), hi.toLongOption.getOrElse(broken(kind))); case _ => broken(kind) }
  }
  def value(row: Row): PublishedScope = {
    val key = parts(kind, row.key)
    val fields = row.columns.a1
    if (fields.size != 9 || !row.columns.n2.isValidInt) broken(kind)
    def optional(has: Int, at: Int): Option[String] = Option.when(flagOf(fields(has - 1)))(fields(at - 1))
    PublishedScope(text(kind, key(0)), id(kind, key(1)), id(kind, row.columns.s1), row.columns.n2.toInt, id(kind, fields(Lineage - 1)), fields(Version - 1).toIntOption.getOrElse(broken(kind)),
      row.columns.s2, flagOf(fields(Current - 1)), flagOf(fields(Retired - 1)), fields(Described - 1).toLongOption.getOrElse(broken(kind)), Option.when(row.columns.n1 != NoStart)(row.columns.n1),
      optional(HasProject, Project), optional(HasBranch, Branch), runs(row.columns.a2))
  }
}

/** The tags of what a source has published ([[ChronicleKinds.PubTag]]): `generated`, the tag set of the published
  * generation's lineage, and `metadata`, the tags of the published revision's metadata that are not among them; each
  * tag once and as it is stored. */
private[clickhouse] final case class PublishedTags(owner: String, source: UUID, generated: Vector[String], metadata: Vector[String])
private[clickhouse] object PubTagRow extends RowCodec[PublishedTags] {
  import Stored.*
  val kind: Kind = ChronicleKinds.PubTag
  def key(owner: String, source: UUID): String = kind.key(owner, source)
  /** The tags of a publication whose pieces carry `generated` and whose revision's metadata has `metadata`: each once,
    * the generation's in the order of their code points. */
  def of(owner: String, source: UUID, generated: Iterable[String], metadata: List[String]): PublishedTags = {
    val own = generated.toVector.distinct.sorted(using chronicle.TextOrder.codePoints)
    PublishedTags(owner, source, own, metadata.distinct.filterNot(own.toSet).toVector)
  }
  def row(value: PublishedTags): Row = {
    val tags = value.generated ++ value.metadata
    Row(kind.name, key(value.owner, value.source), "", Columns.empty.copy(n1 = value.generated.size.toLong, a1 = tags, a2 = tags.map(TextFold.fold)))
  }
  def value(row: Row): PublishedTags = {
    val key = parts(kind, row.key)
    val (tags, own) = (row.columns.a1, row.columns.n1)
    if (own < 0 || own > tags.size || row.columns.a2.size != tags.size) broken(kind)
    PublishedTags(text(kind, key(0)), id(kind, key(1)), tags.take(own.toInt), tags.drop(own.toInt))
  }
}

/** The two kinds that count the pieces with a tag: a staged generation's change of its lineage's counts
  * ([[ChronicleKinds.GCount]]) and a lineage's counts ([[ChronicleKinds.LTag]]). A row is keyed by a digest of its tag
  * (a tag is any text, and a key is bounded) and keeps the tag in `s1`. */
private[clickhouse] object TagCounts {
  import ChronicleKinds.{GCount, LTag}
  /** Rows of one page of a range of counts: a row is its tag and some two hundred bytes. */
  val PageRows = 1000
  def digest(tag: String): String = Wire.hash(tag)
  def row(kind: Kind, of: UUID, tag: String, count: Long): Row = Row(kind.name, kind.key(of, digest(tag)), "", Columns.empty.copy(s1 = tag, n1 = count))
  /** Every count of `kind` under `of` (a generation, a lineage) in the unit's state, with the unit's own writes, page
    * by page given its first page: each row's key with its tag and its count. */
  def rest(view: ReadView, kind: Kind, of: UUID, first: Vector[Row]): Vector[(String, String, Long)] = {
    val rows = Vector.newBuilder[Row] ++= first
    var last = first
    while (last.size == PageRows) { last = view.range(page(kind, of, Some(last.last.key))); rows ++= last }
    rows.result().map(row => (row.key, row.columns.s1, row.columns.n1))
  }
  def page(kind: Kind, of: UUID, beyond: Option[String] = None): KeyRange = kind.page(of)(beyond, PageRows)
  def all(view: ReadView, kind: Kind, of: UUID): Vector[(String, String, Long)] = rest(view, kind, of, view.range(page(kind, of)))

  /** How many pieces carry each tag: a piece counts once for a tag, however often it names it. */
  def counted(pieces: Iterable[List[String]]): Map[String, Long] = pieces.iterator.flatMap(_.distinct).toVector.groupMapReduce(identity)(_ => 1L)(_ + _)
  /** A part's change of its staged generation's counts: `added`, the tags of each piece the part adds; `replaced`,
    * those of each piece of the parent that one of them replaces. The rows of the tags it changes are read at the
    * unit's head and written as the sums; a sum of 0 is no row. */
  def change(view: WriteView, generation: UUID, added: Iterable[List[String]], replaced: Iterable[List[String]]): Unit = {
    val delta = (counted(added).toVector ++ counted(replaced).toVector.map((tag, count) => tag -> -count)).groupMapReduce(_._1)(_._2)(_ + _).filter(_._2 != 0L).toVector.sortBy(_._1)
    delta.grouped(ponygirls.clickhouse.ReadLimits.MaxKeys).foreach { group =>
      val held = Reads.all(view, group.map((tag, _) => GCount.name -> GCount.key(generation, digest(tag)))).rows
      group.zip(held).foreach { case ((tag, by), row) =>
        val next = row.fold(0L)(_.columns.n1) + by
        if (next == 0L) view.delete(GCount.name, GCount.key(generation, digest(tag))) else view.put(TagCounts.row(GCount, generation, tag, next))
      }
    }
  }
  /** The switch's fold (the design's 2.4, Publication, point 4): the staged generation's changes, `changes` as
    * [[rest]] read them, are added to the counts of `lineage` and deleted; a count that reaches 0 is deleted. A root
    * begins its lineage's counts; a version (`version` above 0) reads its lineage's counts first. Returns the
    * lineage's tag set as the fold leaves it. */
  def fold(view: WriteView, lineage: UUID, version: Int, changes: Vector[(String, String, Long)]): Vector[String] = {
    val held = if (version == 0) Map.empty[String, Long] else all(view, LTag, lineage).map((_, tag, count) => tag -> count).toMap
    val folded = changes.foldLeft(held) { case (counts, (key, tag, by)) =>
      view.delete(GCount.name, key)
      val next = counts.getOrElse(tag, 0L) + by
      if (next < 0L) Stored.broken(LTag)
      if (next == 0L) { view.delete(LTag.name, LTag.key(lineage, digest(tag))); counts - tag } else { view.put(row(LTag, lineage, tag, next)); counts.updated(tag, next) }
    }
    folded.keysIterator.toVector
  }
}

/** A source under its producer's session id ([[ChronicleKinds.Producer]]). */
private[clickhouse] object ProducerRow {
  val kind: Kind = ChronicleKinds.Producer
  def digest(producer: String): String = Wire.hash(producer)
  /** What the keys of an owner's sources that carry `producer` begin with. */
  def prefix(owner: String, producer: String): String = kind.prefix(owner, digest(producer))
  def row(owner: String, source: UUID, identity: chronicle.api.SourceIdentity): Row = Row(kind.name, kind.key(owner, digest(identity.producerSessionId), source), "",
    Columns.empty.copy(s1 = identity.producerSessionId, s2 = identity.subagentId.getOrElse(""), n1 = if (identity.subagentId.nonEmpty) 1L else 0L))
}

/** What a search reads of a source, written by the units that change what the source has published: the scope row
  * ([[ChronicleKinds.Pub]]) and the tags ([[ChronicleKinds.PubTag]]). */
private[clickhouse] object PublishedRows {
  import ChronicleKinds.*
  /** The rows of the source of `claim` for the generation that this unit publishes, `generation` as the switch
    * leaves its row: the published revision's filter values and the cost of its description from the claim's
    * snapshot, which is that revision's stored envelope (a claim that is current holds the snapshot its binding
    * captured from the revision's row, `RevisionBinding`); `generated`, the tag set of its lineage as the switch's
    * fold left it; and the runs of pieces the version holds, read in this unit after its segments were put
    * ([[Generations.runs]]; a generation without pieces has none, and is in the corpus all the same). */
  def publish(view: WriteView, claim: Claim, generation: StoredGeneration, generated: Vector[String], most: Int): Unit = {
    val version = generation.version.getOrElse(Stored.broken(Gen))
    val runs = if (generation.pieces == 0) Vector.empty else Generations.runs(view, generation.lineage, version, most)
    val metadata = claim.snapshot.metadata
    view.put(PubRow.row(PublishedScope(claim.owner, generation.source, generation.id, generation.revision, generation.lineage, version, generation.profile, generation.current,
      generation.retired, RevRow.described(claim.snapshot), metadata.startedAt.flatMap(SearchPolicy.microsecond), metadata.project, metadata.gitBranch, runs)))
    view.put(PubTagRow.row(PubTagRow.of(claim.owner, generation.source, generated, metadata.tags)))
  }
  /** A published generation's row written again with another format or as retired: the generation's row and, where
    * it is what its source has published, the scope row's two flags, in one unit. The one place that changes them:
    * an explicit rebuild's publication (slice A5) retires through it, as a case's fixture does today. */
  def relabel(view: WriteView, owner: String, generation: StoredGeneration): Unit = {
    view.put(GenRow.row(generation))
    view.get(Pub.name, PubRow.key(owner, generation.source)).map(PubRow.value).filter(_.generation == generation.id)
      .foreach(scope => view.put(PubRow.row(scope.copy(current = generation.current, retired = generation.retired))))
  }
}

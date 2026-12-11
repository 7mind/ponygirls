package chronicle.storage.mongodb

import baboon.runtime.shared.BaboonJsonCodec
import chronicle.{DomainError, GenerationRows, ProblemRows, StagedGeneration, StagedPhase, StorageFailure, Wire}
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.{BsonArray, BsonDocument, BsonInt32, BsonInt64, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** What the documents of publications share: how a field that may be null, an id, an array of documents and a value
  * of the wire model are read. A stored value that is not what this storage writes is the store's `stored-row`, never
  * a default. */
private[mongodb] object PublicationRows {
  def broken(collection: Collection, field: String): Nothing = throw MongoFailure.stored(collection.name, field)
  /** The field of a row that holds a value of the wire model: the value's JSON text ([[text]]), read back as that
    * value or not at all ([[value]]). */
  val Value = "value"
  def text[A](codec: BaboonJsonCodec[A], value: A): String = Wire.encode(codec, value).noSpaces
  def value[A](collection: Collection, codec: BaboonJsonCodec[A], text: String): A =
    io.circe.parser.parse(text).toOption.flatMap(json => codec.decode(Wire.ctx, json).toOption).getOrElse(broken(collection, Value))
  /** The ordinal that ends the key `id`, a key of `parts` components. */
  def ordinal(collection: Collection, id: String, parts: Int): Int = ContentRows.int(collection, ContentRows.parts(collection, id, parts)(parts - 1))
  /** The id that the field holds as text: a UUID in its canonical form. */
  def id(collection: Collection, stored: Stored, field: String): UUID = ContentRows.uuid(collection, field, stored.text(field))
  def idOption(collection: Collection, stored: Stored, field: String): Option[UUID] = stored.textOption(field).map(ContentRows.uuid(collection, field, _))
  /** The documents that an array holds. */
  def documents(collection: Collection, stored: Stored, field: String): Vector[Stored] = stored.array(field).map {
    case document: BsonDocument => Stored(collection.name, document)
    case _ => broken(collection, field)
  }
  /** The whole numbers that an array holds, each of 64 bits. */
  def longs(collection: Collection, stored: Stored, field: String): Vector[Long] = stored.array(field).map { case value: BsonInt64 => value.getValue; case _ => broken(collection, field) }
  /** The field's value where it is there and not null, as `read` reads it; None for null. */
  def nullable[A](collection: Collection, stored: Stored, field: String)(read: BsonValue => A): Option[A] = stored.document.get(field) match {
    case null => broken(collection, field)
    case value if value.isNull => None
    case value => Some(read(value))
  }
}

/** The last point that a recorded part of a staged generation added of each kind of row: a repeat's part writes the
  * points above it and no other. -1 where no part added a row of the kind; the point of a span is its passage's
  * ordinal and its own. */
private[mongodb] final case class Last(passage: Long, spanMajor: Int, span: Long, piece: Long) {
  def spanPoint: Points.Point = (spanMajor, span)
}
private[mongodb] object Last {
  /** Before every point: what a run has added before its first part. */
  val none: Last = Last(-1L, 0, -1L, -1L)
}

/** A run's staged generation: the generation, its source and the lineage it is staged for (its own, as a root; its
  * parent's), the parent and the metadata horizon it was staged under, and where its publication continues.
  *
  * The document is also what a call of a publication is held to. A call forms a part between two units and records
  * it in a unit of its own; that unit writes only while the document in its state names the generation and the
  * revision `rev` that the call holds and is not abandoned. Every unit that changes the document advances `rev`, so
  * another call of the claim, or discarded embedding parts, in between are always a difference.
  *
  * @param step the first step of `phase` whose rows are not all recorded
  * @param counts the publication's steps, passages and pieces, from the last part of its passages on
  * @param invalid embedding parts of the run were discarded while its pieces were being staged: the recorded pieces
  *                are removed and written again from the first step
  * @param last for each kind of row the last point that a recorded part of the run added
  * @param open the passages that were open when the last recorded part ended, each with its ordinal: a passage's
  *             row is written when it closes, and the spans that a later step releases of one that opened in an
  *             earlier step name it by its id alone
  * @param rewritten of the windows before the parent's cut, the first pieces of those that this run wrote again
  * @param rows whether a recorded part wrote a row: what is left to remove once the staged generation is deleted
  * @param described whether the generation's document is written: with the last part of its passages
  * @param abandoned no run continues it: its job's next start or the maintenance deletes it
  * @param rev the revision of the document, which every unit that changes it advances */
private[mongodb] final case class StoredStaging(job: UUID, run: UUID, generation: UUID, source: UUID, lineage: UUID, parent: Option[UUID], horizon: Int, phase: StagedPhase, step: Int,
  counts: Option[ProblemRows.Counts], invalid: Boolean, last: Last, open: Vector[(UUID, Int)], rewritten: Vector[Long], rows: Boolean, described: Boolean, abandoned: Boolean, rev: Long) {
  /** The staged generation as the publication's rules read it. */
  def point: StagedGeneration = StagedGeneration(generation, phase, step, counts, invalid, lineageTags = parent.isEmpty, parent, Some(horizon))
}

/** The staged generations of the store, a document each under `<job>/<run>` (`ch_staged`), so that a job's are the
  * keys under its id:
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `generation`, `source`, `lineage` | text | the generation, its source, the lineage it is staged for |
  * | `parent` | text or null | the published generation that it continues |
  * | `horizon`, `step` | int | the metadata horizon; the first step of the phase whose rows are not all recorded |
  * | `phase` | text | `Passages` or `Pieces` |
  * | `counts` | array of three int, or null | the publication's steps, passages and pieces |
  * | `invalid`, `rows`, `described`, `abandoned` | flag | [[StoredStaging]] |
  * | `last` | document | `passage` long, `spanMajor` int, `span` long, `piece` long ([[Last]]) |
  * | `open` | array of {`id` text, `ordinal` int} | the passages open after the last recorded part |
  * | `rewritten` | array of long | the first pieces of the windows before the parent's cut that it wrote again |
  * | `rev` | long | the document's revision |
  *
  * No index beside the key's. A document is small but for `rewritten`, which holds a number for each window that the
  * passage open at the parent's cut spans. */
private[mongodb] object StagedDocs {
  val collection: Collection = Collection("ch_staged", Vector.empty)
  private val Source = "source"
  /** The most staged generations of one job that a start reads: a job has one for each of its runs that staged and
    * neither switched nor was deleted, which is one or two. */
  val OfJob = 64
  def key(job: UUID, run: UUID): String = Keys.of(Keys.id(job), Keys.id(run))
  def document(staging: StoredStaging): BsonDocument = Doc("_id" -> Doc.text(key(staging.job, staging.run)), "generation" -> Doc.text(staging.generation.toString),
    Source -> Doc.text(staging.source.toString), "lineage" -> Doc.text(staging.lineage.toString), "parent" -> Doc.optional(staging.parent)(parent => Doc.text(parent.toString)),
    "horizon" -> Doc.int(staging.horizon), "phase" -> Doc.text(staging.phase.toString), "step" -> Doc.int(staging.step),
    "counts" -> Doc.optional(staging.counts)(counts => Doc.array(List(counts.steps, counts.passages, counts.pieces).map(Doc.int))), "invalid" -> Doc.flag(staging.invalid),
    "last" -> Doc("passage" -> Doc.long(staging.last.passage), "spanMajor" -> Doc.int(staging.last.spanMajor), "span" -> Doc.long(staging.last.span), "piece" -> Doc.long(staging.last.piece)),
    "open" -> Doc.array(staging.open.map((id, ordinal) => Doc("id" -> Doc.text(id.toString), "ordinal" -> Doc.int(ordinal)))), "rewritten" -> Doc.array(staging.rewritten.map(Doc.long)),
    "rows" -> Doc.flag(staging.rows), "described" -> Doc.flag(staging.described), "abandoned" -> Doc.flag(staging.abandoned), "rev" -> Doc.long(staging.rev))
  /** The staged generation that a document of the collection holds. */
  def staging(document: BsonDocument): StoredStaging = {
    import PublicationRows.*
    val stored = Stored(collection.name, document)
    val key = ContentRows.parts(collection, stored.id, 2).map(ContentRows.uuid(collection, "_id", _))
    val counts = nullable(collection, stored, "counts") {
      case array: BsonArray => array.getValues.asScala.toList match {
        case List(steps: BsonInt32, passages: BsonInt32, pieces: BsonInt32) => ProblemRows.Counts(steps.getValue, passages.getValue, pieces.getValue)
        case _ => broken(collection, "counts")
      }
      case _ => broken(collection, "counts")
    }
    val last = stored.nested("last")
    StoredStaging(key(0), key(1), id(collection, stored, "generation"), id(collection, stored, Source), id(collection, stored, "lineage"), idOption(collection, stored, "parent"),
      stored.int("horizon"), StagedPhase.values.find(_.toString == stored.text("phase")).getOrElse(broken(collection, "phase")), stored.int("step"), counts, stored.flag("invalid"),
      Last(last.long("passage"), last.int("spanMajor"), last.long("span"), last.long("piece")), documents(collection, stored, "open").map(open => id(collection, open, "id") -> open.int("ordinal")),
      longs(collection, stored, "rewritten"), stored.flag("rows"), stored.flag("described"), stored.flag("abandoned"), stored.long("rev"))
  }
  /** The staged generation of the run `run` of the job `job`, in the unit's state. */
  def get(unit: ReadUnit, job: UUID, run: UUID): Option[StoredStaging] = collection.in(unit).get(key(job, run)).map(staging)
  /** The staged generations of a job, in the unit's state: at most one more than [[OfJob]]. */
  def ofJob(unit: ReadUnit, job: UUID): Vector[StoredStaging] = collection.in(unit).all(Query(Keys.under(Keys.id(job))).sorted(ContentRows.ascending).limited(OfJob + 1)).map(staging)
  /** Staged generations eligible for sweep, in key order. Leave purged cursors to `deletePurged`; filter them
    * before limiting the page so a run of purged keys does not end the sweep early. */
  def sweepPage(unit: ReadUnit, beyond: Option[String], limit: Int): Vector[StoredStaging] = {
    val after = beyond.fold[Bson](new BsonDocument())(Filters.gt("_id", _))
    val pipeline = Vector(Aggregates.`match`(after), Aggregates.sort(ContentRows.ascending)) ++
      PurgedSources.excludingMarked(Source) :+ Aggregates.limit(limit)
    collection.in(unit).aggregate(pipeline, None).map(staging)
  }
  /** A staged generation that the unit creates. The unit has read that its key names none, or has deleted the one
    * it named. */
  def insert(unit: WriteUnit, staging: StoredStaging): Unit = collection.in(unit).insert(document(staging))
  /** `staging` as a unit leaves a staged generation that it read and changed, written whole under the document's
    * next revision; the staged generation as it is kept from then on. */
  def advance(unit: WriteUnit, staging: StoredStaging): StoredStaging = {
    val next = staging.copy(rev = staging.rev + 1)
    collection.in(unit).put(document(next))
    next
  }
  def delete(unit: WriteUnit, staging: StoredStaging): Unit = { collection.in(unit).delete(key(staging.job, staging.run)); () }
}

/** A version of a lineage: its generation, and the run and the job that published it. */
private[mongodb] final case class StoredVersion(lineage: UUID, version: Int, generation: UUID, run: UUID, job: UUID)

/** A generation as the store keeps it, without its cut ([[GenerationDocs.cut]]).
  *
  * A generation is written staged, with the last part of its passages: without a version and without what it
  * holds, and no reader selects it. Its switch gives it its version of its lineage and what it holds; from then on
  * it is a published generation, and stays one for the views that name it when a later switch replaces it. Nothing
  * else changes a published generation but the marks `format` and `retired`.
  *
  * @param format the passage format it was published in; a version of a lineage after its root has
  *               `GenerationRows.lineageFormat`
  * @param passages its count of passages, and `pieces` of pieces: of everything that it holds
  * @param version its version of its lineage, from its switch on; None while it is staged
  * @param parent the published generation that it continues; None for a root
  * @param retired an explicit rebuild retired it: a view of it is refused
  * @param held what it holds, from its switch on ([[Held]]) */
private[mongodb] final case class StoredGeneration(id: UUID, source: UUID, profile: String, format: String, lineage: UUID, run: UUID, job: UUID, revision: Int, passages: Int, pieces: Int,
  version: Option[Int], parent: Option[UUID], retired: Boolean, held: Option[Held]) extends ViewedGeneration {
  /** In a format that this release's readers answer. */
  def current: Boolean = GenerationRows.formats.contains(format)
  /** What a published generation holds; a generation that holds nothing yet is `stored-row` to whoever reads its
    * rows. */
  def holds: Held = held.getOrElse(PublicationRows.broken(GenerationDocs.collection, GenerationDocs.HeldField))
}

/** The generations of the store, a document each under the generation's id (`ch_generations`):
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `source`, `profile`, `format`, `lineage`, `run`, `job` | text | the source, the profile and the format it was published under, its lineage, and the run and the job that published it |
  * | `revision`, `passages`, `pieces` | int | the revision, and its counts of passages and pieces |
  * | `version` | int or null | its version of its lineage; null while it is staged |
  * | `parent` | text or null | the generation that it continues |
  * | `cut` | text or null | where its lineage's next version continues, as JSON (`ProblemRows.Cut.json`) |
  * | `retired` | flag | an explicit rebuild retired it |
  * | `held` | document or null | for each of `piece`, `passage` and `span` an array of runs {`g` text, `loMajor` int, `lo` long, `hiMajor` int, `hi` long}, the end exclusive; null while it is staged |
  *
  * The index [[Lineage]] (`lineage`, `version`) answers the versions of a lineage in their order, and its latest. A
  * staged generation has no version and is none of them.
  *
  * '''Bounds.''' A generation holds at most `PublicationLimits.runs` runs over its kinds, about 250 bytes each, and a
  * cut of at most `PublicationLimits.cutBytes`: a publication beyond either is refused before the unit that would
  * write the document, so that one document holds a generation. The cut is megabytes at the most and only a
  * publication's parent is asked for it: every other read of a generation leaves it in the store. */
private[mongodb] object GenerationDocs {
  val HeldField = "held"
  private val Cut = "cut"
  private val Version = "version"
  private val LineageOf = "lineage"
  val Lineage: Index = Index("lineage", Doc(LineageOf -> Doc.int(1), Version -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_generations", Vector(Lineage, Index("source", Doc("source" -> Doc.int(1), "_id" -> Doc.int(1)), unique = false)))
  private def runs(of: Vector[Run]): BsonValue = Doc.array(of.map(run => Doc("g" -> Doc.text(run.origin.toString), "loMajor" -> Doc.int(run.lo._1), "lo" -> Doc.long(run.lo._2),
    "hiMajor" -> Doc.int(run.hi._1), "hi" -> Doc.long(run.hi._2))))
  private def held(of: Held): BsonValue = Doc(Points.kinds.map(kind => kind.sql -> runs(of.of(kind)))*)
  /** A generation's document, with its cut. */
  def document(generation: StoredGeneration, cut: Option[String]): BsonDocument = Doc("_id" -> Doc.text(generation.id.toString), "source" -> Doc.text(generation.source.toString),
    "profile" -> Doc.text(generation.profile), "format" -> Doc.text(generation.format), LineageOf -> Doc.text(generation.lineage.toString), "run" -> Doc.text(generation.run.toString),
    "job" -> Doc.text(generation.job.toString), "revision" -> Doc.int(generation.revision), "passages" -> Doc.int(generation.passages), "pieces" -> Doc.int(generation.pieces),
    Version -> Doc.optional(generation.version)(Doc.int), "parent" -> Doc.optional(generation.parent)(parent => Doc.text(parent.toString)), Cut -> Doc.optional(cut)(Doc.text),
    "retired" -> Doc.flag(generation.retired), HeldField -> Doc.optional(generation.held)(held))
  /** The generation that a document of the collection holds, whole or without its cut. */
  def generation(document: BsonDocument): StoredGeneration = {
    import PublicationRows.*
    val stored = Stored(collection.name, document)
    def read(of: Stored, kind: GenerationRows.Kind): Vector[Run] = documents(collection, of, kind.sql).map(run => Run(id(collection, run, "g"), (run.int("loMajor"), run.long("lo")), (run.int("hiMajor"), run.long("hi"))))
    val holds = nullable(collection, stored, HeldField) {
      case value: BsonDocument => val of = Stored(collection.name, value); Held(read(of, GenerationRows.Kind.Piece), read(of, GenerationRows.Kind.Passage), read(of, GenerationRows.Kind.Span))
      case _ => broken(collection, HeldField)
    }
    StoredGeneration(ContentRows.uuid(collection, "_id", stored.id), id(collection, stored, "source"), stored.text("profile"), stored.text("format"), id(collection, stored, LineageOf),
      id(collection, stored, "run"), id(collection, stored, "job"), stored.int("revision"), stored.int("passages"), stored.int("pieces"), stored.intOption(Version),
      idOption(collection, stored, "parent"), stored.flag("retired"), holds)
  }
  private val withoutCut: Bson = Doc(Cut -> Doc.int(0))
  /** The generation `id` in the unit's state, without its cut; `within` is the statement's own time bound. */
  def get(unit: ReadUnit, id: UUID, within: Option[FiniteDuration]): Option[StoredGeneration] =
    collection.in(unit).first(ContentRows.bounded(Query.id(id.toString).projected(withoutCut), within)).map(generation)
  /** The cut of the generation `id`, by a statement that answers nothing else of it; None for a generation that the
    * store does not have and for one that recorded none. */
  def cut(unit: ReadUnit, id: UUID): Option[String] = collection.in(unit).first(Query.id(id.toString).projected(ContentRows.only(Cut))).flatMap(document => Stored(collection.name, document).textOption(Cut))
  /** The cut that `text` holds, the cut of a generation's document, as the run `run` of the session `session`
    * continues it. A text that is no JSON, JSON of another shape, a cut that the rule of a cut refuses
    * (`ProblemRows.Cut`) or one with a value that cannot be read as what it stands for (an id that is none) is no
    * cut that this storage wrote: whatever fails while the text is decoded is `stored-row`, as every stored value
    * that cannot be read. A fatal error of the JVM is not caught, and a failure of the store is passed on as it
    * is. */
  def restored(text: String, session: UUID, run: UUID): ProblemRows.Cut = {
    val json = io.circe.parser.parse(text).getOrElse(PublicationRows.broken(collection, Cut))
    try ProblemRows.Cut.decode(json, session, run)
    catch { case NonFatal(failure) if !failure.isInstanceOf[MongoFailure] && StorageFailure.classOf(failure).isEmpty => PublicationRows.broken(collection, Cut) }
  }
  private def version(document: BsonDocument): StoredVersion = {
    val stored = Stored(collection.name, document)
    StoredVersion(PublicationRows.id(collection, stored, LineageOf), stored.int(Version), ContentRows.uuid(collection, "_id", stored.id), PublicationRows.id(collection, stored, "run"),
      PublicationRows.id(collection, stored, "job"))
  }
  private val versionFields: Bson = ContentRows.only(LineageOf, Version, "run", "job")
  private def versioned(lineage: UUID, upTo: Option[Int]): Bson =
    Filters.and((List(Filters.eq(LineageOf, lineage.toString), Filters.gte(Version, Doc.int(0))) ++ upTo.map(version => Filters.lte(Version, Doc.int(version))))*)
  /** The versions of `lineage` up to the version `upTo`, in their order, the root's first: by [[Lineage]]. A lineage
    * has a version for each publication that continued it. */
  def versions(unit: ReadUnit, lineage: UUID, upTo: Int): Vector[StoredVersion] =
    collection.in(unit).all(Query(versioned(lineage, Some(upTo))).sorted(Lineage.keys).projected(versionFields).hinted(Lineage.keys)).map(version)
  /** The latest version of `lineage` in the unit's state: the last key of [[Lineage]] under it. */
  def latest(unit: ReadUnit, lineage: UUID): Option[StoredVersion] =
    collection.in(unit).first(Query(versioned(lineage, None)).sorted(Doc(LineageOf -> Doc.int(-1), Version -> Doc.int(-1))).projected(versionFields).hinted(Lineage.keys)).map(version)
  /** The generation of the version `version` of `lineage`, in the unit's state. */
  def versionOf(unit: ReadUnit, lineage: UUID, version: Int): Option[UUID] =
    collection.in(unit).first(Query(Filters.and(Filters.eq(LineageOf, lineage.toString), Filters.eq(Version, Doc.int(version)))).projected(ContentRows.only(Version)).hinted(Lineage.keys))
      .map(document => ContentRows.uuid(collection, "_id", Stored(collection.name, document).id))
  /** A staged generation's document, with the last part of its passages. The unit has read that its staged
    * generation is not described yet. */
  def insert(unit: WriteUnit, generation: StoredGeneration, cut: Option[String]): Unit = collection.in(unit).insert(document(generation, cut))
  private def set(unit: WriteUnit, id: UUID, fields: (String, BsonValue)*): Unit =
    if (!collection.in(unit).update(Filters.eq("_id", id.toString), Doc("$set" -> Doc(fields*)))) throw DomainError("internal", "a generation that a unit writes to is not in the unit's state")
  /** The switch of a generation that the unit has read staged: its version of its lineage and what it holds. */
  def publish(unit: WriteUnit, id: UUID, version: Int, holds: Held): Unit = set(unit, id, Version -> Doc.int(version), HeldField -> held(holds))
  /** The marks of a generation that the unit has read: its format and whether it is retired. */
  def mark(unit: WriteUnit, id: UUID, format: String, retired: Boolean): Unit = set(unit, id, "format" -> Doc.text(format), "retired" -> Doc.flag(retired))
  def delete(unit: WriteUnit, id: UUID): Unit = { collection.in(unit).delete(id.toString); () }
}

/** What is left to remove in bounded units once the names that readers select by are gone, an entry each under
  * `<source>/<kind>/<id>` and, for a range, `/<first ordinal>` (`ch_leftovers`), so that a source's are the keys under
  * its id: `kind` text, `id` text, `lo` and `hi` long or null, `next` int. An entry is its own cursor: the unit that
  * removes a part of what it names moves it on, and the unit that finds nothing more deletes it. No index beside the
  * key's: the upkeep reads the collection. */
private[mongodb] sealed trait Leftover {
  def source: UUID
  def key: String
}
private[mongodb] object Leftover {
  /** The rows of a staged generation that was deleted: its pieces with their search entries, its passages, its
    * spans and its changes of its lineage's tag counts. No reader could select any of them. */
  final case class Staged(source: UUID, generation: UUID) extends Leftover {
    def key: String = Leftovers.key(source, Leftovers.StagedKind, generation)
  }
  /** The search entries and the tag counts of a lineage that a root's switch replaced. `next`: the first version of
    * the lineage whose entries are not all removed. */
  final case class Lineage(source: UUID, lineage: UUID, next: Int) extends Leftover {
    def key: String = Leftovers.key(source, Leftovers.LineageKind, lineage)
  }
  /** A generation retired by an explicit rebuild; its view stays retired after its payload is gone. */
  final case class Rebuilt(source: UUID, generation: UUID) extends Leftover {
    def key: String = Leftovers.key(source, Leftovers.RebuiltKind, generation)
  }
  /** The search entries of the pieces of `origin` at the ordinals from `lo` to below `hi`, which a version put
    * pieces of its own in the place of. `first`: the ordinal that the range began at, which names the entry. */
  final case class Range(source: UUID, origin: UUID, first: Long, lo: Long, hi: Long) extends Leftover {
    def key: String = Keys.of(Keys.id(source), Keys.text(Leftovers.RangeKind), Keys.id(origin), Keys.number(first))
  }
}
private[mongodb] object Leftovers {
  val collection: Collection = Collection("ch_leftovers", Vector.empty)
  val StagedKind = "staged"
  val RebuiltKind = "rebuilt"
  val LineageKind = "lineage"
  val RangeKind = "range"
  def key(source: UUID, kind: String, id: UUID): String = Keys.of(Keys.id(source), Keys.text(kind), Keys.id(id))
  private def long(value: Option[Long]): BsonValue = Doc.optional(value)(Doc.long)
  def document(entry: Leftover): BsonDocument = {
    val (kind, id, lo, hi, next) = entry match {
      case Leftover.Staged(_, generation) => (StagedKind, generation, None, None, 0)
      case Leftover.Rebuilt(_, generation) => (RebuiltKind, generation, None, None, 0)
      case Leftover.Lineage(_, lineage, next) => (LineageKind, lineage, None, None, next)
      case Leftover.Range(_, origin, _, lo, hi) => (RangeKind, origin, Some(lo), Some(hi), 0)
    }
    Doc("_id" -> Doc.text(entry.key), "kind" -> Doc.text(kind), "id" -> Doc.text(id.toString), "lo" -> long(lo), "hi" -> long(hi), "next" -> Doc.int(next))
  }
  /** The entry that a document of the collection holds. */
  def entry(document: BsonDocument): Leftover = {
    import PublicationRows.*
    val stored = Stored(collection.name, document)
    val parts = stored.id.split(Keys.Separator, -1)
    if (parts.length < 3) broken(collection, "_id")
    val (source, named, next) = (ContentRows.uuid(collection, "_id", parts(0)), id(collection, stored, "id"), stored.int("next"))
    val found = (stored.text("kind"), stored.longOption("lo"), stored.longOption("hi"), parts.length) match {
      case (StagedKind, None, None, 3) => Leftover.Staged(source, named)
      case (RebuiltKind, None, None, 3) => Leftover.Rebuilt(source, named)
      case (LineageKind, None, None, 3) => Leftover.Lineage(source, named, next)
      case (RangeKind, Some(lo), Some(hi), 4) => Leftover.Range(source, named, ContentRows.long(collection, parts(3)), lo, hi)
      case _ => broken(collection, "kind")
    }
    if (found.key != stored.id) broken(collection, "_id")
    found
  }
  /** The entry of the key `key`, in the unit's state. */
  def get(unit: ReadUnit, key: String): Option[Leftover] = collection.in(unit).get(key).map(entry)
  private def paged(unit: ReadUnit, under: Bson, beyond: Option[String], limit: Int): Vector[Leftover] =
    collection.in(unit).all(Query(beyond.fold(under)(last => Filters.and(under, Filters.gt("_id", last)))).sorted(ContentRows.ascending).limited(limit)).map(entry)
  /** The entries of `source` whose keys follow `beyond` (None: from the first), at most `limit`, in the order of
    * their keys. */
  def of(unit: ReadUnit, source: UUID, beyond: Option[String], limit: Int): Vector[Leftover] = paged(unit, Keys.under(Keys.id(source)), beyond, limit)
  /** The entries of every source, as [[of]] pages a source's. */
  def all(unit: ReadUnit, beyond: Option[String], limit: Int): Vector[Leftover] = paged(unit, new BsonDocument(), beyond, limit)
  /** Writes `entry` in the place of the entry of its key, or as a new one. */
  def put(unit: WriteUnit, entry: Leftover): Unit = collection.in(unit).put(document(entry))
  def delete(unit: WriteUnit, entry: Leftover): Unit = { collection.in(unit).delete(entry.key); () }
}

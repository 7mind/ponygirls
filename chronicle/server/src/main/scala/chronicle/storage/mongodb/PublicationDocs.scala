package chronicle.storage.mongodb

import baboon.runtime.shared.BaboonJsonCodec
import chronicle.{DomainError, GenerationRows, ProblemRows, StagedGeneration, StagedPhase, StorageFailure, Wire}
import chronicle.storage.transfer.Manifest
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.{BsonArray, BsonDocument, BsonInt32, BsonInt64, BsonString, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.ManifestVectorForm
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
private[mongodb] final case class Last(passage: Long, spanMajor: Int, span: Long, piece: Long, context: Long = -1L) {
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
  * @param openings the original payloads of opened passages not yet closed by a recorded part
  * @param open the passages that were open when the last recorded part ended, each with its ordinal: a passage's
  *             row is written when it closes, and the spans that a later step releases of one that opened in an
  *             earlier step name it by its id alone
  * @param rewritten of the windows before the parent's cut, the first pieces of those that this run wrote again
  * @param rows whether a recorded part wrote a row: what is left to remove once the staged generation is deleted
  * @param described whether the generation's document is written: with the last part of its passages
  * @param abandoned no run continues it: its job's next start or the maintenance deletes it
  * @param rev the revision of the document, which every unit that changes it advances */
private[mongodb] final case class StoredStaging(job: UUID, run: UUID, generation: UUID, source: UUID, lineage: UUID, parent: Option[UUID], horizon: Int, phase: StagedPhase, step: Int,
  counts: Option[ProblemRows.Counts], invalid: Boolean, last: Last, open: Vector[(UUID, Int)], rewritten: Vector[Long], rows: Boolean, described: Boolean, abandoned: Boolean, rev: Long,
  openings: Vector[PassageDocs.Opening] = Vector.empty) {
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
  * | `last` | document | `passage` long, `spanMajor` int, `span` long, `piece` long, and `context` long once recorded ([[Last]]) |
  * | `openings` | array, optional | the original passage payloads held until closure |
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
  def document(staging: StoredStaging): BsonDocument = {
    val row = Doc("_id" -> Doc.text(key(staging.job, staging.run)), "generation" -> Doc.text(staging.generation.toString),
    Source -> Doc.text(staging.source.toString), "lineage" -> Doc.text(staging.lineage.toString), "parent" -> Doc.optional(staging.parent)(parent => Doc.text(parent.toString)),
    "horizon" -> Doc.int(staging.horizon), "phase" -> Doc.text(staging.phase.toString), "step" -> Doc.int(staging.step),
    "counts" -> Doc.optional(staging.counts)(counts => Doc.array(List(counts.steps, counts.passages, counts.pieces).map(Doc.int))), "invalid" -> Doc.flag(staging.invalid),
    "last" -> Doc((Vector("passage" -> Doc.long(staging.last.passage), "spanMajor" -> Doc.int(staging.last.spanMajor), "span" -> Doc.long(staging.last.span), "piece" -> Doc.long(staging.last.piece)) ++
      Option.when(staging.last.context >= 0)("context" -> Doc.long(staging.last.context)))*),
    "open" -> Doc.array(staging.open.map((id, ordinal) => Doc("id" -> Doc.text(id.toString), "ordinal" -> Doc.int(ordinal)))), "rewritten" -> Doc.array(staging.rewritten.map(Doc.long)),
    "rows" -> Doc.flag(staging.rows), "described" -> Doc.flag(staging.described), "abandoned" -> Doc.flag(staging.abandoned), "rev" -> Doc.long(staging.rev))
    if (staging.openings.nonEmpty) row.put("openings", Doc.array(staging.openings.map(PassageDocs.openingDocument)))
    row
  }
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
      Last(last.long("passage"), last.int("spanMajor"), last.long("span"), last.long("piece"),
        if (last.document.containsKey("context")) last.long("context") else -1L), documents(collection, stored, "open").map(open => id(collection, open, "id") -> open.int("ordinal")),
      longs(collection, stored, "rewritten"), stored.flag("rows"), stored.flag("described"), stored.flag("abandoned"), stored.long("rev"),
      if (document.containsKey("openings")) documents(collection, stored, "openings").map(PassageDocs.opening) else Vector.empty)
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
private[mongodb] final case class StoredVersion(lineage: UUID, version: Int, generation: UUID, publishingRun: Option[UUID], publishingJob: Option[UUID]) {
  def coordinates: Option[(UUID, UUID)] = publishingJob.flatMap(id => publishingRun.map(id -> _))
  def run: UUID = publishingRun.getOrElse(PublicationRows.broken(GenerationDocs.collection, "run"))
  def job: UUID = publishingJob.getOrElse(PublicationRows.broken(GenerationDocs.collection, "job"))
}
private[mongodb] object StoredVersion {
  def apply(lineage: UUID, version: Int, generation: UUID, run: UUID, job: UUID): StoredVersion =
    StoredVersion(lineage, version, generation, Some(run), Some(job))
}

/** A generation as the store keeps it, without its cut ([[GenerationDocs.cut]]).
  *
  * A generation is written staged, with the last part of its passages: without a version and without what it
  * holds, and no reader selects it. Its switch gives it its version of its lineage and what it holds; from then on
  * it is a published generation, and stays one for the views that name it when a later switch replaces it. Nothing
  * else changes a published generation but the marks `format` and `retired`.
  *
  * @param format the nullable passage format it was published in; a version of a lineage after its root has
  *               `GenerationRows.lineageFormat`
  * @param passages its count of passages, and `pieces` of pieces: of everything that it holds
  * @param version its version of its lineage, absent while staged or for a flat publication
  * @param parent the published generation that it continues; None for a root
  * @param retired an explicit rebuild retired it: a view of it is refused
  * @param held what it holds, from its switch on ([[Held]])
  * @param pieceForm the vector form that this generation's pieces projection is in: `Float32` for what this store
  *                  publishes natively, `Float16` for a generation that a store transfer imported from a `text`
  *                  space (each piece's vector is a single-precision cell that holds the exact half-precision value).
  *                  It is a fact of the generation, set only by [[GenerationDocs.withPieceForm]]; a new generation
  *                  is always `Float32`, whatever its parent is. */
private[mongodb] final case class StoredGeneration(id: UUID, source: UUID, profile: String, format: String | Null, lineageId: Option[UUID], publishingRun: Option[UUID],
  publishingJob: Option[UUID], revision: Int, passages: Int, pieces: Int, version: Option[Int], parent: Option[UUID], retired: Boolean, held: Option[Held],
  pieceForm: ManifestVectorForm = ManifestVectorForm.Float32) extends ViewedGeneration {
  /** A flat singleton may use its own UUID in a serving projection. It still has no wire lineage. */
  def lineage: UUID = lineageId.getOrElse(id)
  def flat: Boolean = version.isEmpty && held.contains(Runs.root(id)) && parent.isEmpty && lineageId.forall(_ == id)
  def published: Boolean = flat || (held.nonEmpty && version.exists(_ >= 0) && lineageId.nonEmpty)
  def formatLabel: Option[String] = Option(format)
  def run: UUID = publishingRun.getOrElse(PublicationRows.broken(GenerationDocs.collection, "run"))
  def job: UUID = publishingJob.getOrElse(PublicationRows.broken(GenerationDocs.collection, "job"))
  /** In a format that this release's readers answer. */
  def current: Boolean = formatLabel.exists(GenerationRows.formats.contains)
  /** What a published generation holds; a generation that holds nothing yet is `stored-row` to whoever reads its
    * rows. */
  def holds: Held = held.getOrElse(PublicationRows.broken(GenerationDocs.collection, GenerationDocs.HeldField))
}
private[mongodb] object StoredGeneration {
  /** The product's normal writer always knows the run, job, format and lineage. */
  def apply(id: UUID, source: UUID, profile: String, format: String, lineage: UUID, run: UUID, job: UUID, revision: Int, passages: Int, pieces: Int,
    version: Option[Int], parent: Option[UUID], retired: Boolean, held: Option[Held]): StoredGeneration =
    StoredGeneration(id, source, profile, format, Some(lineage), Some(run), Some(job), revision, passages, pieces, version, parent, retired, held)
}

/** The generations of the store, a document each under the generation's id (`ch_generations`):
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `source`, `profile`, `format`, `lineage`, `run`, `job` | text | the source, the profile and the format it was published under, its lineage, and the run and the job that published it |
  * | `revision`, `passages`, `pieces` | int | the revision, and its counts of passages and pieces |
  * | `version` | int or null | its version of its lineage; null while staged or if published flat |
  * | `parent` | text or null | the generation that it continues |
  * | `cut` | text or null | where its lineage's next version continues, as JSON (`ProblemRows.Cut.json`) |
  * | `retired` | flag | an explicit rebuild retired it |
  * | `held` | document or null | active membership, null while staged. The three serving lanes contain the origin and half-open points; exact version membership additionally has the Context lane and each interval's introduction and provenance. An ordinary root's intervals are implicit in its ownership. |
  * | `closedIntervals` | document, optional | that version's closed intervals, under their lane; their exclusive end version is the enclosing generation's version |
  * | `lastWindow` | int or null, optional | the historical decision boundary, only when it is not the cut's window |
  * | `pieceForm` | text, optional | `Float16` when the pieces projection is in the imported half form; absent for the native single form, which is never written as a value. Any other stored value is `stored-row` |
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
  val Cut = "cut"
  private val LastWindow = "lastWindow"
  /** The generation's mark of the imported half form ([[StoredGeneration.pieceForm]]). */
  val PieceForm = "pieceForm"
  private val Version = "version"
  private val LineageOf = "lineage"
  private val Closed = "closedIntervals"
  private val Exact = "exactMembership"
  val Lineage: Index = Index("lineage", Doc(LineageOf -> Doc.int(1), Version -> Doc.int(1)), unique = false)
  val BySource: Index = Index("source", Doc("source" -> Doc.int(1), "_id" -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_generations", Vector(Lineage, BySource))
  private def runDocument(run: Run): BsonDocument = Doc("g" -> Doc.text(run.origin.toString), "loMajor" -> Doc.int(run.lo._1), "lo" -> Doc.long(run.lo._2),
    "hiMajor" -> Doc.int(run.hi._1), "hi" -> Doc.long(run.hi._2))
  private def readRun(run: Stored): Run = Run(PublicationRows.id(collection, run, "g"), (run.int("loMajor"), run.long("lo")), (run.int("hiMajor"), run.long("hi")))
  private def runs(of: Vector[Run]): BsonValue = Doc.array(of.map(runDocument))
  private def interval(active: PublicationMembership.Active): BsonDocument = {
    val row = runDocument(active.run)
    row.put("since", Doc.int(active.since))
    row.put("stage", Doc.optional(active.stagedBy)(id => Doc.text(id.toString)))
    row
  }
  private def readInterval(row: Stored): PublicationMembership.Active =
    PublicationMembership.Active(readRun(row), row.int("since"), PublicationRows.idOption(collection, row, "stage"))
  private def open(of: PublicationMembership.Slice): BsonDocument =
    Doc(PublicationMembership.lanes.map(kind => kind.sql -> Doc.array(of.of(kind).map(interval)))*)
  private def closed(of: PublicationMembership.Slice): BsonDocument =
    Doc(PublicationMembership.lanes.map(kind => kind.sql -> Doc.array(of.closed.collect { case PublicationMembership.Closed(`kind`, row) => interval(row) }))*)
  private def held(of: Held): BsonValue = Doc(Points.kinds.map(kind => kind.sql -> runs(of.of(kind)))*)
  /** A generation's document, with its cut. */
  def document(generation: StoredGeneration, cut: Option[String]): BsonDocument = {
    val native = Doc("_id" -> Doc.text(generation.id.toString), "source" -> Doc.text(generation.source.toString),
      "profile" -> Doc.text(generation.profile), "format" -> Doc.optional(generation.formatLabel)(Doc.text), LineageOf -> Doc.optional(generation.lineageId)(id => Doc.text(id.toString)),
      "run" -> Doc.optional(generation.publishingRun)(id => Doc.text(id.toString)), "job" -> Doc.optional(generation.publishingJob)(id => Doc.text(id.toString)),
      "revision" -> Doc.int(generation.revision), "passages" -> Doc.int(generation.passages), "pieces" -> Doc.int(generation.pieces),
      Version -> Doc.optional(generation.version)(Doc.int), "parent" -> Doc.optional(generation.parent)(parent => Doc.text(parent.toString)), Cut -> Doc.optional(cut)(Doc.text),
      "retired" -> Doc.flag(generation.retired), HeldField -> Doc.optional(generation.held)(held))
    withPieceForm(native, generation.pieceForm)
  }
  /** The form of the pieces projection that a generation document records: `Float32` where the field is absent
    * (every document this store wrote before the mark), `Float16` where it holds exactly that name. Anything else
    * (null, another name, another type, `Float32` written out) is `stored-row`, never absence. */
  def pieceForm(document: BsonDocument): ManifestVectorForm = document.get(PieceForm) match {
    case null => ManifestVectorForm.Float32
    case value: BsonString if value.getValue == ManifestVectorForm.Float16.toString => ManifestVectorForm.Float16
    case _ => PublicationRows.broken(collection, PieceForm)
  }
  /** `document` as a copy that records its pieces projection in `form`. `Float32` is the absence of the field, so
    * a document with it is the document that was written before the mark existed, byte for byte; `Float16` is the
    * mark of a generation that a transfer imported in the half form. Nothing else of the document changes. */
  def withPieceForm(document: BsonDocument, form: ManifestVectorForm): BsonDocument = {
    val marked = document.clone()
    form match {
      case ManifestVectorForm.Float32 => marked.remove(PieceForm)
      case ManifestVectorForm.Float16 => marked.put(PieceForm, Doc.text(form.toString))
    }
    marked
  }
  /** The generation that a document of the collection holds, whole or without its cut. */
  def generation(document: BsonDocument): StoredGeneration = {
    import PublicationRows.*
    val stored = Stored(collection.name, document)
    def read(of: Stored, kind: GenerationRows.Kind): Vector[Run] = documents(collection, of, kind.sql).map(readRun)
    val holds = nullable(collection, stored, HeldField) {
      case value: BsonDocument => val of = Stored(collection.name, value); Held(read(of, GenerationRows.Kind.Piece), read(of, GenerationRows.Kind.Passage), read(of, GenerationRows.Kind.Span))
      case _ => broken(collection, HeldField)
    }
    StoredGeneration(ContentRows.uuid(collection, "_id", stored.id), id(collection, stored, "source"), stored.text("profile"), stored.textOption("format").orNull, idOption(collection, stored, LineageOf),
      idOption(collection, stored, "run"), idOption(collection, stored, "job"), stored.int("revision"), stored.int("passages"), stored.int("pieces"), stored.intOption(Version),
      idOption(collection, stored, "parent"), stored.flag("retired"), holds, pieceForm(document))
  }
  private val PublicationTags = "publicationTags"
  val PublicationTagRows: Int = 12000
  /** An exact generated set for a compatible flat pin. Absence uses the own-origin inverse; an empty
    * array suppresses it. Versioned serving uses lineage counts, so it has no exception field. */
  def publicationTags(document: BsonDocument): Option[Vector[String]] = Option.when(document.containsKey(PublicationTags)) {
    val gen = generation(document)
    val tags = Stored(collection.name, document).texts(PublicationTags)
    if (!gen.flat || gen.lineageId.nonEmpty || gen.retired || tags.size > PublicationTagRows || !tags.forall(TagCounts.valid) ||
      tags.iterator.sliding(2).withPartial(false).exists(pair => !chronicle.TextOrder.codePoints.lt(pair(0), pair(1))))
      PublicationRows.broken(collection, PublicationTags)
    tags
  }
  def withPublicationTags(document: BsonDocument, tags: Iterable[String], documentBytes: Long): BsonDocument = {
    import chronicle.storage.transfer.{Refusal, TransferFailure}
    val gen = generation(document)
    val kind = Manifest.Kind.PublicationTag
    def check(ok: Boolean, code: Refusal): Unit =
      if (!ok) throw TransferFailure(code, Some(kind), Some(Manifest.rangeOf(Manifest.Key(kind, Vector(Manifest.Part.Id(gen.id))))))
    check(gen.flat && gen.lineageId.isEmpty && !gen.retired, Refusal.InvalidRecord)
    val here = tags.iterator.take(PublicationTagRows + 1).toVector
    check(here.size <= PublicationTagRows, Refusal.Limit)
    check(here.forall(TagCounts.valid), Refusal.InvalidRecord)
    check(here.distinct.size == here.size, Refusal.Duplicate)
    val result = document.clone()
    result.put(PublicationTags, Doc.texts(here.sorted(using chronicle.TextOrder.codePoints)))
    check(ContentRows.size(result) <= math.min(documentBytes, ponygirls.mongodb.MongoStore.DocumentBytes.toLong), Refusal.Limit)
    result
  }
  /** Payload retirement clears the compatibility set in the same generation write. Ordinary replacement
    * does not call this; purge already deletes the whole generation. */
  def retireFlat(unit: WriteUnit, id: UUID, format: Option[String]): Unit = {
    val flat = Filters.and(Filters.eq("_id", id.toString), Filters.eq(LineageOf, org.bson.BsonNull.VALUE), Filters.eq(Version, org.bson.BsonNull.VALUE))
    if (!collection.in(unit).update(flat, Doc("$set" -> Doc("format" -> Doc.optional(format)(Doc.text), "retired" -> Doc.flag(true)),
      "$unset" -> Doc(PublicationTags -> Doc.text(""))))) PublicationRows.broken(collection, PublicationTags)
  }

  /** `closedIntervals` is publication history, never part of a serving selection or the parent switch. */
  private val withoutCut: Bson = Doc(Cut -> Doc.int(0), Closed -> Doc.int(0), LastWindow -> Doc.int(0))
  val membershipFields: Bson = Doc(Cut -> Doc.int(0), LastWindow -> Doc.int(0))
  final case class IntervalLocation(generation: UUID, kind: GenerationRows.Kind, index: Int, closed: Boolean)

  /** A point lookup of one descriptor, not a read of the lineage or of another lane. The identity
    * of an implicit root's interval is proved by the generation census before a locator exists. */
  def locatedInterval(unit: ReadUnit, at: IntervalLocation): Manifest.Record.Interval = {
    val path = (if (at.closed) Closed else HeldField) + "." + at.kind.sql
    val descriptor = Doc("$arrayElemAt" -> Doc.array(List(Doc.text(s"$$$path"), Doc.int(at.index))))
    val fields = Doc(LineageOf -> Doc.int(1), Version -> Doc.int(1), Exact -> Doc.int(1), "interval" -> descriptor)
    val document = collection.in(unit).aggregate(Seq(Aggregates.`match`(Filters.eq("_id", at.generation.toString)), Aggregates.project(fields)), None)
      .headOption.getOrElse(PublicationRows.broken(collection, "_id"))
    val doc = Stored(collection.name, document)
    val lineage = PublicationRows.id(collection, doc, LineageOf)
    val version = doc.int(Version)
    val active = if (document.containsKey(Exact)) {
      if (!doc.flag(Exact)) PublicationRows.broken(collection, Exact)
      readInterval(doc.nested("interval"))
    } else {
      if (lineage != at.generation || version != 0 || at.closed || at.index != 0) PublicationRows.broken(collection, Exact)
      PublicationMembership.root(lineage).of(at.kind).head
    }
    PublicationMembership.record(lineage, at.kind, active, Option.when(at.closed)(version))
  }
  /** The comparison supplies one bounded locator batch. Project only those descriptors, never the
    * carried active arrays of the introducing or closing generations. */
  def locatedIntervals(unit: ReadUnit, locations: Vector[IntervalLocation]): Map[IntervalLocation, Manifest.Record.Interval] = {
    if (locations.isEmpty) return Map.empty
    val requested = locations.groupBy(_.generation.toString)
    def descriptor(address: IntervalLocation): BsonDocument = {
      val path = (if (address.closed) Closed else HeldField) + "." + address.kind.sql
      Doc("$arrayElemAt" -> Doc.array(List(Doc.text(s"$$$path"), Doc.int(address.index))))
    }
    val cases = requested.iterator.map { (id, addresses) =>
      Doc("case" -> Doc("$eq" -> Doc.array(List(Doc.text("$_id"), Doc.text(id)))), "then" -> Doc.array(addresses.map(descriptor)))
    }.toVector
    val fields = Doc(LineageOf -> Doc.int(1), Version -> Doc.int(1), Exact -> Doc.int(1),
      "selected" -> Doc("$switch" -> Doc("branches" -> Doc.array(cases), "default" -> Doc.array(Vector.empty))))
    val rows = collection.in(unit).aggregate(Seq(Aggregates.`match`(Filters.in("_id", requested.keys.toSeq.asJava)), Aggregates.project(fields)), None)
    if (rows.size != requested.size) PublicationRows.broken(collection, Exact)
    rows.iterator.flatMap { doc =>
      val row = Stored(collection.name, doc)
      val lineage = PublicationRows.id(collection, row, LineageOf)
      val version = row.int(Version)
      val selected = requested(row.id)
      val active = if (doc.containsKey(Exact)) {
        if (!row.flag(Exact)) PublicationRows.broken(collection, Exact)
        PublicationRows.documents(collection, row, "selected").map(readInterval)
      } else selected.map { address =>
        if (row.id != lineage.toString || version != 0 || address.closed || address.index != 0) PublicationRows.broken(collection, Exact)
        PublicationMembership.root(lineage).of(address.kind).head
      }
      if (active.size != selected.size) PublicationRows.broken(collection, Exact)
      selected.iterator.zip(active).map { (address, value) =>
        address -> intervalAtVersion(lineage, address, value, version)
      }
    }.toMap
  }
  private def intervalAtVersion(lineage: UUID, address: IntervalLocation, value: PublicationMembership.Active, version: Int): Manifest.Record.Interval =
    PublicationMembership.record(lineage, address.kind, value, Option.when(address.closed)(version))

  /** A point seek to one version in one group, capped before materializing its descriptor array. */
  def activeAt(unit: ReadUnit, lineage: UUID, kind: GenerationRows.Kind, version: Int, limit: Int): Vector[Manifest.Record.Interval] = {
    val path = s"$HeldField.${kind.sql}"
    val fields = Doc(Version -> Doc.int(1), Exact -> Doc.int(1), path -> Doc("$slice" -> Doc.int(limit + 1)))
    val matching = Filters.and(Filters.eq(LineageOf, lineage.toString), Filters.eq(Version, Doc.int(version)))
    val docs = collection.in(unit).all(Query(matching).projected(fields).hinted(Lineage.keys).limited(2))
    if (docs.size != 1) PublicationRows.broken(collection, Version)
    val doc = docs.head
    val row = Stored(collection.name, doc)
    val active = if (doc.containsKey(Exact)) {
      if (!row.flag(Exact)) PublicationRows.broken(collection, Exact)
      val raw = row.nested(HeldField)
      val key = Manifest.Key(Manifest.Kind.Interval, Vector(Manifest.Part.Id(lineage)))
      if (raw.array(kind.sql).size > limit) throw chronicle.storage.transfer.TransferFailure(chronicle.storage.transfer.Refusal.Limit, Some(key.kind), Some(Manifest.rangeOf(key)))
      PublicationRows.documents(collection, raw, kind.sql).map(readInterval)
    } else {
      if (row.id != lineage.toString || version != 0) PublicationRows.broken(collection, Exact)
      PublicationMembership.root(lineage).of(kind)
    }
    active.map(PublicationMembership.record(lineage, kind, _, None))
  }
  def membership(document: BsonDocument, of: StoredGeneration, history: Boolean): Option[PublicationMembership.Slice] = {
    val stored = Stored(collection.name, document)
    if (document.containsKey(Exact)) {
      import PublicationMembership.*
      if (!stored.flag(Exact) || !of.published || of.version.isEmpty) PublicationRows.broken(collection, Exact)
      val current = stored.nested(HeldField)
      val opened = lanes.iterator.map(kind => kind -> PublicationRows.documents(collection, current, kind.sql).map(readInterval)).toMap
      val shut = if (!history) Vector.empty else {
        val prior = stored.nested(GenerationDocs.Closed)
        lanes.toVector.flatMap(kind => PublicationRows.documents(collection, prior, kind.sql).map(row => PublicationMembership.Closed(kind, readInterval(row))))
      }
      Some(Slice(opened, shut))
    } else Option.when(of.lineageId.contains(of.id) && of.version.contains(0) && of.held.contains(Runs.root(of.id)))(PublicationMembership.root(of.id))
  }
  def forSwitch(unit: ReadUnit, id: UUID): Option[(StoredGeneration, Option[PublicationMembership.Slice])] =
    collection.in(unit).first(Query.id(id.toString).projected(withoutCut)).map { doc =>
      val gen = generation(doc)
      gen -> membership(doc, gen, history = false)
    }

  /** A snapshot of active and closed intervals is a product membership; active serving runs are encoded in
    * its three lanes. An ordinary root's implicit lanes cost only what they did before. */
  private def exactMembership(generation: UUID, version: Int, of: PublicationMembership.Slice): Vector[(String, BsonValue)] =
    if (version == 0 && of == PublicationMembership.root(generation)) Vector(HeldField -> held(of.held))
    else Vector(HeldField -> open(of), Exact -> Doc.flag(true), Closed -> closed(of))

  def withMembership(document: BsonDocument, of: PublicationMembership.Slice, limits: PublicationLimits = PublicationLimits.production,
    documentBytes: Long = ponygirls.mongodb.MongoStore.DocumentBytes): BsonDocument = {
    val gen = generation(document)
    val v = gen.version.getOrElse(PublicationRows.broken(collection, Version))
    val key = Manifest.Key(Manifest.Kind.Generation, Vector(Manifest.Part.Id(gen.source), Manifest.Part.Id(gen.id)))
    def limit(): Nothing = throw chronicle.storage.transfer.TransferFailure(chronicle.storage.transfer.Refusal.Limit, Some(key.kind), Some(Manifest.rangeOf(key)))
    if (of.held.size > limits.runs || cut(document).exists(_.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong > limits.cutBytes)) limit()
    PublicationMembership.lanes.foreach { kind =>
      PublicationMembership.validateLane(gen.lineage, kind, of.of(kind).iterator.map(r => (r.run.lo, r.run.hi)))
    }
    val combined = document.clone()
    exactMembership(gen.id, v, of).foreach((field, value) => combined.put(field, value))
    if (ContentRows.size(combined) > math.min(documentBytes, ponygirls.mongodb.MongoStore.DocumentBytes.toLong)) limit()
    combined
  }
  def preparingSwitch(unit: ReadUnit, id: UUID): Option[BsonDocument] = collection.in(unit).get(id.toString)
  def writeSwitch(unit: WriteUnit, document: BsonDocument, version: Int, holds: Held, membership: Option[PublicationMembership.Slice]): Unit = {
    val key = Stored(collection.name, document).id
    val id = ContentRows.uuid(collection, "_id", key)
    val fields = Vector(Version -> Doc.int(version)) ++ membership.fold(Vector(HeldField -> held(holds)))(exactMembership(id, version, _))
    val combined = document.clone()
    fields.foreach((name, value) => combined.put(name, value))
    if (ContentRows.size(combined) > ponygirls.mongodb.MongoStore.DocumentBytes)
      Publication.tooLarge(Publication.Beyond.Runs, "the cut and interval membership do not fit their generation document")
    set(unit, id, fields*)
  }
  /** The generation `id` in the unit's state, without its cut; `within` is the statement's own time bound. */
  def get(unit: ReadUnit, id: UUID, within: Option[FiniteDuration]): Option[StoredGeneration] =
    collection.in(unit).first(ContentRows.bounded(Query.id(id.toString).projected(withoutCut), within)).map(generation)
  /** Whether an origin can have published payload. Flat compatibility rows must also prove self-ownership. */
  def ownsPublishedPayload(unit: ReadUnit, id: UUID): Option[Boolean] = {
    val fields = Doc("heldType" -> Doc("$type" -> Doc.text(s"$$$HeldField")), Version -> Doc.int(1), LineageOf -> Doc.int(1), "parent" -> Doc.int(1))
    collection.in(unit).aggregate(Seq(Aggregates.`match`(Filters.eq("_id", id.toString)), Aggregates.project(fields)), None).headOption.map { doc =>
      val row = Stored(collection.name, doc)
      val lineage = PublicationRows.idOption(collection, row, LineageOf)
      row.text("heldType") == "object" && row.intOption(Version).fold(
        lineage.forall(_ == id) && PublicationRows.idOption(collection, row, "parent").isEmpty && get(unit, id, None).exists(_.flat))(v => v >= 0 && lineage.nonEmpty)
    }
  }
  def cut(document: BsonDocument): Option[String] = Stored(collection.name, document).textOption(Cut)
  /** The cut of the generation `id`, by a statement that answers nothing else of it; None for a generation that the
    * store does not have and for one that recorded none. */
  def cut(unit: ReadUnit, id: UUID): Option[String] = collection.in(unit).first(Query.id(id.toString).projected(ContentRows.only(Cut))).flatMap(cut)

  /** A historical decision boundary may be absent even with a cut, or may be another window. Keep this
    * distinction on the cut's owning document, only when it is not recoverable by decoding the cut. */
  def lastWindow(document: BsonDocument, session: UUID, namespace: UUID): Option[Int] = {
    val stored = Stored(collection.name, document)
    val inferred = cut(document).map(restored(_, session, namespace).window)
    if (document.containsKey(LastWindow)) stored.intOption(LastWindow) else inferred
  }
  def withLastWindow(document: BsonDocument, session: UUID, namespace: UUID, exact: Option[Int]): BsonDocument = {
    if (exact.exists(_ < 0)) PublicationRows.broken(collection, LastWindow)
    if (cut(document).map(restored(_, session, namespace).window) != exact) document.put(LastWindow, Doc.optional(exact)(Doc.int))
    else document.remove(LastWindow)
    document
  }
  def decisionStart(unit: ReadUnit, id: UUID, session: UUID, run: UUID): Option[Int] =
    collection.in(unit).first(Query.id(id.toString).projected(ContentRows.only(Cut, LastWindow))).flatMap(lastWindow(_, session, run))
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
    StoredVersion(PublicationRows.id(collection, stored, LineageOf), stored.int(Version), ContentRows.uuid(collection, "_id", stored.id), PublicationRows.idOption(collection, stored, "run"),
      PublicationRows.idOption(collection, stored, "job"))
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
  def publish(unit: WriteUnit, id: UUID, version: Int, membership: PublicationMembership.Slice): Unit =
    set(unit, id, (Vector(Version -> Doc.int(version)) ++ exactMembership(id, version, membership))*)
  /** The marks of a generation that the unit has read: its format and whether it is retired. */
  def mark(unit: WriteUnit, id: UUID, format: String, retired: Boolean): Unit = mark(unit, id, Some(format), retired)
  def mark(unit: WriteUnit, id: UUID, format: Option[String], retired: Boolean): Unit = set(unit, id, "format" -> Doc.optional(format)(Doc.text), "retired" -> Doc.flag(retired))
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

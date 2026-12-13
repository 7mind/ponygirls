package chronicle.storage.mongodb

import chronicle.{Check, CheckpointInputMismatch, CheckpointKey, Claim, DomainError, IndexCheckpoints, IndexingStage, PublishedDecisions}
import com.mongodb.client.model.Filters
import io.circe.Json
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored}

/** Where accepted work stands: at a part of a window of a stage, in a run of a job. */
private[mongodb] final case class Coordinates(job: UUID, run: UUID, stage: IndexingStage, window: Int, part: Int) {
  def key: String = Keys.of(Keys.id(job), Keys.id(run), Keys.text(stage.toString), Keys.number(window), Keys.number(part))
}
private[mongodb] object Coordinates {
  /** The coordinates of `key` in the claim's run. */
  def of(claim: Claim, key: CheckpointKey): Coordinates = Coordinates(claim.jobId, claim.runId, key.stage, key.window, key.part)
}

/** What a run holds at coordinates: its own accepted work or its reference to the work of another run, never both.
  * `input` is the hash of the input the work was accepted or taken for, and `output` the hash of the accepted
  * output; `source`, `profile` and `revision` are those of the run's job, which never change. */
private[mongodb] sealed trait StoredWork {
  def at: Coordinates
  def input: String
  def output: String
  def source: UUID
  def profile: String
  def revision: Int
}
/** A run's own accepted work: the content hash under which another run may take it (None: never), and the number
  * of the chunks of its value ([[Values.ofWork]]). */
private[mongodb] final case class StoredCheckpoint(at: Coordinates, input: String, output: String, source: UUID, profile: String, revision: Int, content: Option[String], chunks: Int)
  extends StoredWork {
  /** Where the value of the work is. */
  def place: Values.Place = Values.ofWork(at)
}
/** A run's reference to the work that another run accepted: the checkpoint it names, and as `output` the output
  * that the checkpoint held when the reference was taken. */
private[mongodb] final case class StoredReference(at: Coordinates, input: String, output: String, source: UUID, profile: String, revision: Int, named: Coordinates) extends StoredWork

/** The accepted work of the runs (`ch_work`): a document for what a run holds at its coordinates, its own checkpoint
  * or its reference, under `<job>/<run>/<stage>/<window>/<part>`. One collection holds both, so that a run never has
  * both at its coordinates and reads either by one key.
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `kind` | text | `own` or `reference` |
  * | `stage` | text | the stage, which the key holds too: what a reuse selects the candidates of a content hash by |
  * | `input` | text | the hash of the input the work was accepted or taken for |
  * | `output` | text | the hash of the accepted output; of a reference, of the output that the named checkpoint held when it was taken |
  * | `source`, `profile`, `revision` | text, text, int | the source, the profile and the revision of the run's job |
  * | `content` | text or null | of a checkpoint the content hash under which another run may take it; null of a reference |
  * | `chunks` | int or null | of a checkpoint the chunks of its value; null of a reference |
  * | `named` | text or null | of a reference the key of the checkpoint it names; null of a checkpoint |
  *
  * A document is never changed: accepted work is immutable, and `discardCheckpoints` removes it. The work of one
  * window and stage of a run is the documents of one range of keys, in the order of the parts, and so is a job's. A
  * checkpoint's value is a value of its own under the document's key ([[Values.ofWork]]), written and deleted with
  * it. A document is below 1 KiB.
  *
  * The index [[Content]] (`content`, `source`, `_id`) answers the checkpoints that the runs of a source accepted for
  * a content hash, in the order of their keys ([[candidates]]). The store has no partial index, so it holds every
  * document, a reference and a checkpoint without a content hash under null. [[EmbeddingOwn]] pages own embedding
  * parts and [[NamedKey]] probes exact inbound links for [[PartRetiring]]. */
private[mongodb] object Work {
  private val Id = "_id"
  private val Kind = "kind"
  private val Stage = "stage"
  private val Own = "own"
  private val Referenced = "reference"
  private val Hashed = "content"
  private val Source = "source"
  private val Profile = "profile"
  private val Chunks = "chunks"
  private val Named = "named"
  val Content: Index = Index("content", Doc(Hashed -> Doc.int(1), Source -> Doc.int(1), Id -> Doc.int(1)), unique = false)
  val EmbeddingOwn: Index = Index("embedding_own", Doc(Stage -> Doc.int(1), Kind -> Doc.int(1), Id -> Doc.int(1)), unique = false)
  val NamedKey: Index = Index("named", Doc(Named -> Doc.int(1), Id -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_work", Vector(Content, EmbeddingOwn, NamedKey))

  def retirementPage(scope: Option[Bson], after: Option[String], limit: Int): Query = {
    val filters = Vector(Filters.eq(Stage, IndexingStage.Embedding.toString), Filters.eq(Kind, Own)) ++ scope ++ after.map(Filters.gt(Id, _))
    Query(Filters.and(filters*)).sorted(StoredKeys.ascending).hinted(EmbeddingOwn.keys).limited(limit)
  }
  /** One equality arm of a transfer seek, ordered solely by coordinates within the fixed stage. */
  def transferRange(stage: IndexingStage, reference: Boolean, after: Option[String]): Bson =
    Filters.and((Vector(Filters.eq(Stage, stage.toString), Filters.eq(Kind, if (reference) Referenced else Own)) ++ after.map(Filters.gt(Id, _)))*)

  def inbound(at: Coordinates, limit: Int): Query =
    Query(Filters.eq(Named, at.key)).sorted(StoredKeys.ascending).hinted(NamedKey.keys).limited(limit)
  private def internal(detail: String): Nothing = throw DomainError("internal", detail)

  def document(work: StoredWork): BsonDocument = {
    val (kind, content, chunks, named) = work match {
      case own: StoredCheckpoint => (Own, own.content, Some(own.chunks), None)
      case reference: StoredReference => (Referenced, None, None, Some(reference.named))
    }
    Doc(Id -> Doc.text(work.at.key), Kind -> Doc.text(kind), Stage -> Doc.text(work.at.stage.toString), "input" -> Doc.text(work.input), "output" -> Doc.text(work.output),
      Source -> Doc.text(work.source.toString),
      Profile -> Doc.text(work.profile), "revision" -> Doc.int(work.revision), Hashed -> Doc.optional(content)(Doc.text), Chunks -> Doc.optional(chunks)(Doc.int),
      Named -> Doc.optional(named)(at => Doc.text(at.key)))
  }
  /** The coordinates that `key` names, the key of a document as the field `field` holds it. */
  def coordinates(field: String, key: String): Coordinates = {
    val parts = StoredKeys.parts(collection, field, key, 5)
    Coordinates(StoredKeys.id(collection, field, parts(0)), StoredKeys.id(collection, field, parts(1)), StoredKeys.stage(collection, field, parts(2)), StoredKeys.int(collection, field, parts(3)),
      StoredKeys.int(collection, field, parts(4)))
  }
  /** The work that a whole document of the collection holds. A document of one kind that holds a field of the other
    * is `stored-row`, as one of neither kind is, and one whose stage is not its key's. */
  def work(document: BsonDocument): StoredWork = {
    val stored = Stored(collection.name, document)
    val at = coordinates(Id, stored.id)
    if (stored.text(Stage) != at.stage.toString) StoredKeys.broken(collection, Stage)
    val (input, output, source, profile, revision) = (stored.text("input"), stored.text("output"), StoredKeys.id(collection, Source, stored.text(Source)), stored.text(Profile), stored.int("revision"))
    (stored.text(Kind), stored.textOption(Hashed), stored.intOption(Chunks), stored.textOption(Named)) match {
      case (Own, content, Some(chunks), None) => StoredCheckpoint(at, input, output, source, profile, revision, content, chunks)
      case (Referenced, None, None, Some(named)) => StoredReference(at, input, output, source, profile, revision, coordinates(Named, named))
      case _ => StoredKeys.broken(collection, Kind)
    }
  }
  /** What a run holds at `at` in the unit's state. */
  def get(unit: ReadUnit, at: Coordinates): Option[StoredWork] = collection.in(unit).get(at.key).map(work)
  private def ofWindow(job: UUID, run: UUID, stage: IndexingStage, window: Int) = Keys.under(Keys.id(job), Keys.id(run), Keys.text(stage.toString), Keys.number(window))
  /** What a run holds of one window and stage, its checkpoints and its references, in the order of the parts: the
    * first `limit`. */
  def parts(unit: ReadUnit, job: UUID, run: UUID, stage: IndexingStage, window: Int, limit: Int): Vector[StoredWork] =
    collection.in(unit).all(Query(ofWindow(job, run, stage, window)).sorted(StoredKeys.ascending).limited(limit)).map(work)
  /** Everything that the runs of a job hold, in the order of the keys. */
  def ofJob(job: UUID): Query = Query(Keys.under(Keys.id(job))).sorted(StoredKeys.ascending)
  /** The checkpoints of the stage `stage` that the jobs of `profile` of the source `source` accepted for the content
    * hash `content` in another run than `beside`, a job's run, in the order of their keys: the first `limit`,
    * through [[Content]]. The statement selects them, so the bound is of the checkpoints that a run may take: what
    * the run itself accepted for the content, however much, and work of another stage take no place among them. It
    * reads the keys of the content hash and the source in their order and passes those by. */
  def candidates(unit: ReadUnit, source: UUID, profile: String, content: String, stage: IndexingStage, beside: (UUID, UUID), limit: Int): Vector[StoredCheckpoint] =
    collection.in(unit).all(Query(Filters.and(Filters.eq(Hashed, content), Filters.eq(Source, source.toString), Filters.eq(Profile, profile), Filters.eq(Stage, stage.toString),
      Filters.nor(Keys.under(Keys.id(beside._1), Keys.id(beside._2))))).sorted(Content.keys).hinted(Content.keys).limited(limit)).map(work).collect { case own: StoredCheckpoint => own }
  /** One page of the decision lookup's content range, by the existing content index and a strict `_id` cursor.
    * Part zero is selected by the caller so even a page of non-decision parts advances the cursor. */
  def decisionPage(unit: ReadUnit, claim: Claim, profile: String, content: String, after: Option[String], limit: Int): Vector[StoredCheckpoint] = {
    val filters = Vector(Filters.eq(Hashed, content), Filters.eq(Source, claim.sessionId.toString), Filters.eq(Profile, profile),
      Filters.eq(Stage, IndexingStage.Annotation.toString), Filters.eq(Kind, Own), Filters.nor(Keys.under(Keys.id(claim.jobId), Keys.id(claim.runId)))) ++
      after.map(Filters.gt(Id, _))
    collection.in(unit).all(Query(Filters.and(filters*)).sorted(Content.keys).hinted(Content.keys).limited(limit)).map(work).collect { case own: StoredCheckpoint => own }
  }
  /** The references of the stage `stage` of the run `run` of `job` that name one of `named`: one range of keys, the
    * run's work of the stage, of which the server answers the documents that name one of them. */
  def naming(unit: ReadUnit, job: UUID, run: UUID, stage: IndexingStage, named: Seq[Coordinates]): Vector[StoredReference] = if (named.isEmpty) Vector.empty else
    collection.in(unit).all(Query(Filters.and(Keys.under(Keys.id(job), Keys.id(run), Keys.text(stage.toString)), Filters.in(Named, named.map(_.key)*)))).map(work)
      .collect { case reference: StoredReference => reference }

  /** The value of a checkpoint, read from its chunks and held to the hash it was accepted with: a value that is not
    * of that output is a corrupt part, `internal`. */
  def value(unit: ReadUnit, checkpoint: StoredCheckpoint): Json =
    io.circe.parser.parse(Values.read(unit, checkpoint.place, checkpoint.chunks)).toOption.filter(value => IndexCheckpoints.hash(value) == checkpoint.output)
      .getOrElse(internal("corrupt checkpoint output"))
  /** The run's accepted work at the key's coordinates in the unit's state, given what the run holds there
    * (`IndexCheckpoints.checkpoint`): its own checkpoint, or the checkpoint that its reference names, each read from
    * its chunks and held to its hash. Work that the run holds there for another input is a mismatch of the
    * checkpoint's identity. A reference is read when the checkpoint it names holds the output that the reference
    * recorded and is accepted work for the key's input ([[PublishedDecisions.names]]); the registry and positional
    * proof are only consulted if the content hash does not suffice. */
  def accepted(unit: ReadUnit, key: CheckpointKey, held: Option[StoredWork])(secondSpace: => Boolean, verifies: StoredCheckpoint => Boolean): Option[Json] = held.map { work =>
    if (work.input != key.inputHash) throw new CheckpointInputMismatch
    work match {
      case own: StoredCheckpoint => value(unit, own)
      case reference: StoredReference => get(unit, reference.named) match {
        case Some(named: StoredCheckpoint) if named.source == reference.source && named.at.stage == reference.at.stage && named.output == reference.output &&
            PublishedDecisions.names(key, named.content.filter(_.nonEmpty), secondSpace, verifies(named)) => value(unit, named)
        case _ => internal("checkpoint reference does not name its accepted output")
      }
    }
  }
  /** What inserting `work` holds, at coordinates that hold nothing in the unit's state: a document and the
    * collection's index entries. */
  def inserting(work: StoredWork): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).insert(document(work)))
  /** `checkpoint` (write): the value accepted at the key's coordinates, put if absent and compared if present
    * (`IndexCheckpoints.write`), given what the run holds there. Never beside a reference; work that the run holds
    * there must be for the key's input and of the value's output, and then nothing is written. Else the checkpoint
    * with `chunks`, the chunks of its value: a document with the collection's index entries, and a document and an
    * index entry a chunk. `job`: the claim's job, whose source, profile and revision the checkpoint records. */
  def accepting(job: StoredJob, at: Coordinates, key: CheckpointKey, value: Json, chunks: Vector[String], held: Option[StoredWork]): JobWrites = {
    val output = IndexCheckpoints.hash(value)
    held match {
      case Some(_: StoredReference) => internal("checkpoint coordinates hold a reference")
      case Some(own: StoredCheckpoint) =>
        Check(own.input == key.inputHash && own.output == output, "internal", "immutable checkpoint output mismatch")
        JobWrites.none
      case None =>
        val stored = StoredCheckpoint(at, key.inputHash, output, job.source, job.profile, job.revision, key.contentHash, chunks.size)
        inserting(stored).and(Values.writing(stored.place, chunks))
    }
  }
  /** What removing `parts` holds, everything that a run holds of one window and stage as the unit read it: each
    * document with the collection's index entries, and the chunks of each checkpoint's value. The removal deletes
    * the range of the window's work and the range of its values, which are those documents. */
  def discarding(job: UUID, run: UUID, stage: IndexingStage, window: Int, parts: Vector[StoredWork]): JobWrites = if (parts.isEmpty) JobWrites.none else {
    val chunks = parts.collect { case own: StoredCheckpoint => own.chunks.toLong }.sum
    JobWrites(parts.size + chunks, parts.size.toLong * collection.entries + chunks, unit => {
      collection.in(unit).deleteAll(ofWindow(job, run, stage, window))
      if (chunks > 0) Values.collection.in(unit).deleteAll(Values.ofParts(job, run, stage, window))
      ()
    })
  }

  /** The checkpoint that another run accepted for the key's content hash, of `candidates`, the checkpoints of the
    * claim's source and profile under that hash (`IndexCheckpoints.windowWork`): of the key's stage and never of the
    * claim's own run; first one that the published lineage accepted (`lineage`, asked with those), then the newest
    * revision's, then in the order of job, run, window and part. */
  def reusable(claim: Claim, key: CheckpointKey, candidates: Vector[StoredCheckpoint], lineage: Vector[StoredCheckpoint] => StoredCheckpoint => Boolean): Option[StoredCheckpoint] = {
    val others = candidates.filter(candidate => candidate.at.stage == key.stage && (candidate.at.job, candidate.at.run) != (claim.jobId, claim.runId))
    val accepted = lineage(others)
    others.sortBy(candidate => (!accepted(candidate), -candidate.revision, candidate.at.job.toString, candidate.at.run.toString, candidate.at.window, candidate.at.part)).headOption
  }
}

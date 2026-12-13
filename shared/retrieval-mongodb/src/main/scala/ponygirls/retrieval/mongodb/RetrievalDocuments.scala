package ponygirls.retrieval.mongodb

import io.circe.Json
import java.math.{MathContext, RoundingMode}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.Base64
import org.bson.{BsonBinary, BsonBinaryWriter, BsonBoolean, BsonDocument, BsonInt32, BsonNumber, BsonValue}
import org.bson.codecs.{BsonDocumentCodec, EncoderContext}
import org.bson.io.BasicOutputBuffer
import ponygirls.mongodb.{Doc, MongoFailure, Stored}
import ponygirls.retrieval.{AttributeKey, AttributeValue, ChunkProvenance, EpochSeconds, InputChunk, ProjectionAttribute, RetrievalChecks, ValueCount, Vectors}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.mutable

/** The keys of the index's documents.
  *
  * A source's document has the `_id` `<namespace>/<source>`, both in the base64url form (without padding) of their
  * UTF-8 bytes. That form holds no `/`, so two namespaces never share a key and no namespace's beginning is the
  * beginning of another's; and it is ASCII, which the server orders by its bytes: the `_id`s of one namespace are in
  * the order the port gives ids ("Order": the base64url form of their UTF-8 bytes). A page of chunks is
  * `<head>/<k>`, the head's id and the page's number from 0; a page of vectors is `<job>/<first>`, the job's id and
  * the first ordinal the page can hold, a multiple of [[MongoRetrieval.PageVectors]]. Ids of heads and jobs are
  * UUIDs, drawn where the head or the job is made: a page's key is of one head or one job for ever. */
private[mongodb] object Keys {
  def base64(text: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(UTF_8))
  def text(base64: String): String = new String(Base64.getUrlDecoder.decode(base64), UTF_8)
  /** The `_id` of the document of the source `id` in the namespace whose form is `ns`. */
  def source(ns: String, id: String): String = ns + "/" + base64(id)
  /** The id of the source whose document has the `_id` `key`. */
  def id(ns: String, key: String): String = text(key.substring(ns.length + 1))
  def chunkPage(head: String, number: Int): String = s"$head/$number"
  def vectorPage(job: String, first: Int): String = s"$job/$first"
  /** The pages of vectors a job of `count` chunks has, whether they exist yet or not. */
  def vectorPages(job: String, count: Int): Vector[String] = (0 until count by MongoRetrieval.PageVectors).toVector.map(vectorPage(job, _))
  /** How many pages of vectors a job of `count` chunks has. */
  def vectorPageCount(count: Int): Int = (count + MongoRetrieval.PageVectors - 1) / MongoRetrieval.PageVectors
  /** The first ordinal of the page of vectors that holds the ordinal `n`. */
  def firstOf(n: Int): Int = n - n % MongoRetrieval.PageVectors
  /** What an account's key in the preference documents is made of. */
  val Plain = "[A-Za-z0-9_-]+"
}

/** An expiry or a query's time as text that orders as the number does, byte by byte: a sign, 38 digits before the
  * decimal point and 38 after it (what [[EpochSeconds]] bounds a value to), a negative number by the complement of its
  * digits. Two values are compared exactly, as the port demands, by comparing their texts, here and on the server. */
private[mongodb] object Moment {
  private val Digits = EpochSeconds.MaxIntegerDigits + EpochSeconds.MaxFractionDigits
  /** `invalid` for a value outside [[EpochSeconds]]' bounds. */
  def code(seconds: EpochSeconds): String = {
    EpochSeconds.check(seconds)
    val scaled = seconds.value.bigDecimal.setScale(EpochSeconds.MaxFractionDigits)
    val digits = scaled.unscaledValue.abs.toString
    val padded = "0" * (Digits - digits.length) + digits
    if (scaled.signum >= 0) "1" + padded else "0" + padded.map(digit => ('9' - (digit - '0')).toChar)
  }
  def of(instant: Instant): String = code(EpochSeconds.fromInstant(instant))
}

/** Single-precision vectors, as the index keeps them. */
private[mongodb] object Singles {
  /** Decimal digits that tell any two single-precision numbers apart. */
  private val Digits = 9
  /** The vector as it is stored: each component the single-precision number nearest to its decimal form. `invalid`
    * unless it has `dimensions` finite components, not all zero. */
  def of(vector: List[Double], dimensions: Int): Array[Float] = {
    Vectors.validate(vector, dimensions)
    vector.iterator.map(component => java.lang.Float.parseFloat(component.toString)).toArray
  }
  /** A stored component as the port returns it: the shortest decimal that names the single-precision number. */
  def shown(single: Float): Double =
    if (single == 0.0f) single.toDouble
    else {
      val exact = new java.math.BigDecimal(single.toDouble)
      (1 to Digits).iterator.map(digits => exact.round(new MathContext(digits, RoundingMode.HALF_EVEN))).find(_.floatValue == single).get.doubleValue
    }
}

/** Reads of a stored document that [[Stored]] does not have: a value that may be null, and the numbers of a
  * statement's answer. As there, a field that is missing or of another type is `stored-row`, never a default. */
private[mongodb] object Fields {
  def nested(stored: Stored, name: String): Option[Stored] = stored.document.get(name) match {
    case null => throw MongoFailure.stored(stored.collection, name)
    case value if value.isNull => None
    case value: BsonDocument => Some(Stored(stored.collection, value))
    case _ => throw MongoFailure.stored(stored.collection, name)
  }
  def flag(stored: Stored, name: String): Option[Boolean] = stored.document.get(name) match {
    case null => throw MongoFailure.stored(stored.collection, name)
    case value if value.isNull => None
    case value: BsonBoolean => Some(value.getValue)
    case _ => throw MongoFailure.stored(stored.collection, name)
  }
  def ints(stored: Stored, name: String): Vector[Int] = stored.array(name).map {
    case value: BsonInt32 => value.getValue
    case _ => throw MongoFailure.stored(stored.collection, name)
  }
  def documents(stored: Stored, name: String): Vector[Stored] = stored.array(name).map {
    case value: BsonDocument => Stored(stored.collection, value)
    case _ => throw MongoFailure.stored(stored.collection, name)
  }
  /** A number that a statement computed, of whichever width the server gave it. */
  def number(stored: Stored, name: String): BsonNumber = stored.document.get(name) match {
    case value: BsonNumber => value
    case _ => throw MongoFailure.stored(stored.collection, name)
  }
}

/** The size of a document as the server stores it. */
private[mongodb] object Encoded {
  private val codec = new BsonDocumentCodec()
  private val context = EncoderContext.builder().build()
  /** The bytes of the document's BSON form. */
  def bytes(document: BsonDocument): Int = {
    val buffer = new BasicOutputBuffer()
    try {
      val writer = new BsonBinaryWriter(buffer)
      try { codec.encode(writer, document, context); buffer.getPosition } finally writer.close()
    } finally buffer.close()
  }
  /** The bytes of a text's UTF-8 form: one to three for a character of the Basic Multilingual Plane, four for a pair. */
  def utf8(text: String): Int = text.getBytes(UTF_8).length
}

/** The chunks of one head: its id, how many chunks it has, and the first ordinal of each of its pages
  * ([[ChunkPages]]). A source's document names a head's pages by this value, so the pages of a head, and the pages
  * that hold one chunk of it, are known from that document alone. */
private[mongodb] final case class Head(id: String, count: Int, starts: Vector[Int]) {
  /** The keys of its pages, in their order. */
  def pages: Vector[String] = starts.indices.toVector.map(Keys.chunkPage(id, _))
  /** The keys of the pages that hold chunk `n`, in their order: those that begin with it (several where the chunk's
    * text is cut), or else the last one that begins before it. */
  def pagesOf(n: Int): Vector[String] = {
    val beginning = starts.indices.filter(starts(_) == n)
    if (beginning.nonEmpty) beginning.toVector.map(Keys.chunkPage(id, _))
    else starts.lastIndexWhere(_ < n) match {
      case -1 => throw MongoFailure.stored(MongoRetrieval.Sources, "starts")
      case number => Vector(Keys.chunkPage(id, number))
    }
  }
  def document: BsonValue = Doc("id" -> Doc.text(id), "count" -> Doc.int(count), "starts" -> Doc.array(starts.map(Doc.int)), "rule" -> Doc.text(LexicalRule.id.specSha256))
}
private[mongodb] object Head {
  def of(stored: Stored): Head = {
    if (Doc.text(LexicalRule.id.specSha256) != stored.document.get("rule")) throw MongoFailure.stored(stored.collection, "rule")
    Head(stored.text("id"), stored.int("count"), Fields.ints(stored, "starts"))
  }
}

private[mongodb] enum JobState(val code: String) {
  case Queued extends JobState("queued")
  case Running extends JobState("running")
  case Complete extends JobState("complete")
  case Superseded extends JobState("superseded")
}

/** The indexing job of a source's head: one for a source, replaced when a new head queues a job. `count`: the chunks
  * of the head it was queued for, which says which pages of vectors are its own. `fence` counts its claims and
  * supersessions, `run` never changes. `lease`: until when the current claim holds it, on the store's clock, in
  * microseconds. `retry`: its earliest retry on the caller's clock, in microseconds. `preference`: the fence of the
  * owners' preferences its last claim was taken under. */
private[mongodb] final case class JobDoc(id: String, run: String, epoch: Long, profile: String, count: Int, state: JobState, fence: Long, attempts: Int, lease: Option[Long],
  retry: Option[Long], preference: Option[Long]) {
  /** Queued or claimed: the job can still be claimed, at once or later. */
  def unfinished: Boolean = state == JobState.Queued || state == JobState.Running
  /** The keys of the pages its accepted vectors are in. */
  def pages: Vector[String] = Keys.vectorPages(id, count)
  def document: BsonValue = Doc("id" -> Doc.text(id), "run" -> Doc.text(run), "epoch" -> Doc.long(epoch), "profile" -> Doc.text(profile), "count" -> Doc.int(count),
    "state" -> Doc.text(state.code), "fence" -> Doc.long(fence), "attempts" -> Doc.int(attempts), "lease" -> Doc.optional(lease)(Doc.long), "retry" -> Doc.optional(retry)(Doc.long),
    "preference" -> Doc.optional(preference)(Doc.long))
}
private[mongodb] object JobDoc {
  def queued(id: String, run: String, epoch: Long, profile: String, count: Int): JobDoc = JobDoc(id, run, epoch, profile, count, JobState.Queued, 0L, 0, None, None, None)
  def of(stored: Stored): JobDoc = {
    val state = JobState.values.find(_.code == stored.text("state")).getOrElse(throw MongoFailure.stored(stored.collection, "state"))
    JobDoc(stored.text("id"), stored.text("run"), stored.long("epoch"), stored.text("profile"), stored.int("count"), state, stored.long("fence"), stored.int("attempts"),
      stored.longOption("lease"), stored.longOption("retry"), stored.longOption("preference"))
  }
}

/** The publication of a source: the vectors of one version under one profile. It names the chunks it was built from
  * (`chunks`, a head's) and the job whose accepted vectors are its own (`job`): nothing is copied into it. `owners`:
  * the keys of the owners of the version it was built from. */
private[mongodb] final case class PubDoc(id: String, version: String, profile: String, space: String, owners: Vector[String], job: String, chunks: Head) {
  /** The keys of the pages its vectors are in. */
  def pages: Vector[String] = Keys.vectorPages(job, chunks.count)
  def document: BsonValue = Doc("id" -> Doc.text(id), "version" -> Doc.text(version), "profile" -> Doc.text(profile), "space" -> Doc.text(space), "owners" -> Doc.texts(owners),
    "job" -> Doc.text(job), "chunks" -> chunks.document)
}
private[mongodb] object PubDoc {
  def of(stored: Stored): PubDoc =
    PubDoc(stored.text("id"), stored.text("version"), stored.text("profile"), stored.text("space"), stored.texts("owners"), stored.text("job"), Head.of(stored.nested("chunks")))
}

/** A source: its head, what decides whether it is in a query's scope, its job and its publication, in one document.
  *
  * `digest` names the chunks of `version` and is kept after `remove`. `head`: the chunks of the head, whose id names
  * the head for the delivery of a hit by words; none after `remove`. `parked`: the head was projected while an owner
  * refused. `indexed`: the chunks an index without account control reads by words, those of an earlier head while
  * `parked`. `expires`: [[Moment.code]] of the expiry. `audience`: the labels as written, sorted. `attributes`: each
  * as `key=value` ([[SourceDoc.attribute]]), sorted. `owners`: the keys of the head's owners' preference documents,
  * sorted; none in an index without account control.
  *
  * The document's field `queue` is no value of its own: it is the job's profile exactly while the job can be claimed
  * at some time ([[queue]]), written wherever the document is, so that the claim's index holds the jobs that can be
  * claimed and no other. */
private[mongodb] final case class SourceDoc(version: String, digest: String, target: String, epoch: Long, head: Option[Head], parked: Boolean, indexed: Option[Head],
  eligible: Boolean, archived: Boolean, expires: Option[String], audience: Vector[String], attributes: Vector[ProjectionAttribute], owners: Vector[String], job: Option[JobDoc], pub: Option[PubDoc], admissionOwner: Option[String], attributeRevision: String) {
  /** The profile whose queue the job is in: the job is unfinished, is the job of the head (their epochs are equal),
    * and the source is eligible and targets the job's profile. What no passing of time and no account's preference
    * changes; whether the job is due is then a matter of the two clocks, of the expiry and of the owners. */
  def queue: Option[String] = job.filter(held => held.unfinished && held.epoch == epoch && eligible && target == held.profile).map(_.profile)
  /** The keys of every page of chunks the document names. */
  def chunkPages: Set[String] = (head.toList ++ indexed ++ pub.map(_.chunks)).flatMap(_.pages).toSet
  /** The keys of every page of vectors the document names, whether the page exists yet or not. */
  def vectorPages: Set[String] = (job.toList.flatMap(_.pages) ++ pub.toList.flatMap(_.pages)).toSet
  /** The entries the document has in the collection's indexes: its `_id`, its place in the queue's index, and one
    * for each label of its audience (one for an audience without a label). */
  def entries: Int = 2 + math.max(audience.size, 1)
  /** Of those entries, the ones that the document `next` of the same source has not: an entry for each label that
    * `next` has not (the one entry of an audience without a label, where `next` has labels), and the place in the
    * queue's index where that of `next` is another. What a replacement of this document by `next` deletes. */
  def entriesGone(next: SourceDoc): Int = {
    val labels = if (audience.isEmpty) (if (next.audience.isEmpty) 0 else 1) else { val kept = next.audience.toSet; audience.count(label => !kept(label)) }
    labels + (if (queue == next.queue) 0 else 1)
  }
  /** What a call leaves of the document where it changes what the document names; the pages that the call deletes
    * are those that this document names and the one it leaves does not.
    *
    * With a new head, of the version, the digest of its chunks and the profile `target` it is projected for.
    * `queued`: the ids of the job and of its run where the index has a profile, and the job of the new head takes
    * the place of the source's earlier job, so that no claim of that one stays current; without a profile the
    * earlier job stays, a complete one as it is and any other superseded. A head that is `parked` leaves beside it
    * what was indexed before. */
  def headed(version: String, digest: String, target: String, head: Head, parked: Boolean, queued: Option[(String, String)]): SourceDoc = {
    val next = epoch + 1
    val job = queued match {
      case Some((id, run)) => Some(JobDoc.queued(id, run, next, target, head.count))
      case None => this.job.map(earlier => if (earlier.state == JobState.Complete) earlier else earlier.copy(state = JobState.Superseded, fence = earlier.fence + 1))
    }
    copy(version = version, digest = digest, target = target, epoch = next, head = Some(head), parked = parked, indexed = if (parked) indexed else Some(head), job = job)
  }
  /** With its parked head as the indexed one. */
  def settled: SourceDoc = copy(parked = false, indexed = head)
  /** Removed from the index: no head, no audience and no publication, and its job superseded; the job's pages of
    * vectors stay named until the next head's job or a purge. */
  def removed: SourceDoc = copy(eligible = false, epoch = epoch + 1, head = None, parked = false, indexed = None, audience = Vector.empty, pub = None,
    job = job.map(withdrawn => withdrawn.copy(state = JobState.Superseded, fence = withdrawn.fence + 1)))
  /** With `head`, its own, published under `generation` by its job `taken`: the document comes to name the head's
    * pages and the job's pages as its publication, and the head is the indexed one. */
  def published(generation: String, profile: String, space: String, taken: JobDoc, head: Head): SourceDoc =
    copy(parked = false, indexed = Some(head), job = Some(taken.copy(state = JobState.Complete, lease = None)), pub = Some(PubDoc(generation, version, profile, space, owners, taken.id, head)))
  /** With a new job queued for the head it has, in the place of its job. */
  def queuedAgain(id: String, run: String, profile: String): SourceDoc = {
    val next = epoch + 1
    copy(epoch = next, job = Some(JobDoc.queued(id, run, next, profile, head.fold(0)(_.count))))
  }
  /** The room a unit must have for this source while it is projected with audiences of no more labels and heads of
    * no more pages than this one's, of chunks and of their jobs' vectors: the documents and the index entries that
    * one call about the source can then come to declare at the most. With `p` the pages of this head's chunks and
    * `q` the pages of the vectors of a job of this head, two calls are the largest.
    *
    * '''A purge of the document when it names the most''' (`named`). Until a head is published again, that is the
    * pages of chunks this document names or, where that is more, the publication's with those of two such heads (a
    * parked head and the head that was indexed before it); and the pages of vectors it names or, where that is more,
    * those of a job of this head beside the publication's. Once such a head is published, the chunks of three such
    * heads and the vectors of two such jobs. A removal and a publication delete no more, and their document's
    * entries are within four and the labels.
    *
    * '''A replacement as large over the document from which it deletes the most''' (`replaced`): the pages of
    * chunks that are not the publication's, which are this document's or, where that is more, those of two such
    * heads (a parked head and the head that was indexed before it); and the pages of vectors of one job, this
    * document's or, where that is more, one of this head. It writes a document of as many labels and a head of `p`
    * pages, and takes the labels and the place in the queue away.
    *
    * What the document names of a larger earlier head, job or publication is counted as it is, so the room is closed:
    * a projection that is no larger, over whatever this document has become, leaves a document whose room is no
    * greater, and a publication, an attribution that queues a job again and a removal change nothing that the room
    * is taken from. A projection or `describe` can increase the room, and every later call about the source declares no more
    * than this unless it increases the room again. */
  def need: (Long, Long) = {
    val (p, q) = (head.fold(0)(_.starts.size), head.fold(0)(found => Keys.vectorPageCount(found.count)))
    val (publishedChunks, publishedVectors) = pub.fold((0, 0))(found => (found.chunks.starts.size, Keys.vectorPageCount(found.chunks.count)))
    val (chunks, vectors, labels) = (chunkPages.size, vectorPages.size, audience.size)
    val named = math.max(math.max(chunks, 2 * p + publishedChunks) + math.max(vectors, q + publishedVectors), 3 * p + 2 * q).toLong
    val replaced = (math.max(chunks - publishedChunks, 2 * p) + math.max(job.fold(0)(found => Keys.vectorPageCount(found.count)), q)).toLong
    (math.max(1 + named, 1 + p + replaced), math.max(4 + labels + named, 3 + math.max(labels, 1) + labels + p + replaced))
  }
  def document(key: String, ns: String): BsonDocument = Doc("_id" -> Doc.text(key), "ns" -> Doc.text(ns), "version" -> Doc.text(version), "digest" -> Doc.text(digest),
    "target" -> Doc.text(target), "epoch" -> Doc.long(epoch), "head" -> Doc.optional(head)(_.document), "parked" -> Doc.flag(parked), "indexed" -> Doc.optional(indexed)(_.document),
    "eligible" -> Doc.flag(eligible), "archived" -> Doc.flag(archived), "expires" -> Doc.optional(expires)(Doc.text), "audience" -> Doc.texts(audience),
    "attributes" -> Doc.array(attributes.map(SourceDoc.attributeDocument)), "attributeRevision" -> Doc.text(attributeRevision), "owners" -> Doc.texts(owners), "queue" -> Doc.optional(queue)(Doc.text), "job" -> Doc.optional(job)(_.document),
    "pub" -> Doc.optional(pub)(_.document), "admissionOwner" -> Doc.optional(admissionOwner)(Doc.text))
}
private[mongodb] object SourceDoc {
  def attributeDocument(attribute: ProjectionAttribute): BsonDocument =
    Doc("k" -> Doc.text(attribute.key.value), "v" -> Doc.text(attribute.value.value), "b" -> Doc.long(ValueCount.bytes(attribute.value, 1L)))
  def attributes(stored: Stored): Vector[ProjectionAttribute] = Fields.documents(stored, "attributes").map { pair =>
    val key = try AttributeKey.parse(pair.text("k")) catch { case _: ponygirls.retrieval.RetrievalError => throw MongoFailure.stored(stored.collection, "attributes.k") }
    ProjectionAttribute(key, AttributeValue(pair.text("v")))
  }
  def of(stored: Stored): SourceDoc = SourceDoc(stored.text("version"), stored.text("digest"), stored.text("target"), stored.long("epoch"), Fields.nested(stored, "head").map(Head.of),
    stored.flag("parked"), Fields.nested(stored, "indexed").map(Head.of), stored.flag("eligible"), stored.flag("archived"), stored.textOption("expires"), stored.texts("audience"),
    attributes(stored), stored.texts("owners"), Fields.nested(stored, "job").map(JobDoc.of), Fields.nested(stored, "pub").map(PubDoc.of), stored.textOption("admissionOwner"), stored.text("attributeRevision"))
}

/** The pages of one head's chunks as a unit writes them: the head that names them, and the pages, each with an upper
  * estimate of its bytes. */
private[mongodb] final case class Packed(head: Head, pages: Vector[(BsonDocument, Long)])

/** Immutable chunk pages. A large chunk's body, analysis, keys and explicit segments may span pages of their own;
  * every continuation names the same ordinal. Publications retain those very pages. */
private[mongodb] object ChunkPages {
  import LexicalPages.{Analysis, KeysField, Segments}

  private val PageFraming = 48
  private val PieceFraming = 12
  private val CharacterBytes = 4
  // BSON binary array element: tag, up to 10 index digits and NUL, length and subtype, SHA-256 bytes.
  private val KeyBytes = 49
  private val Explicit = "explicit"

  private def provenance(value: ChunkProvenance): String = Json.arr(Json.fromString(value.field), value.pointer.fold(Json.Null)(Json.fromString),
    value.start.fold(Json.Null)(Json.fromInt), value.end.fold(Json.Null)(Json.fromInt)).noSpaces
  /** The name of the chunks of one version: what a claim's chunks are held against. */
  def digest(chunks: List[InputChunk]): String = RetrievalChecks.hash(Json.arr(chunks.map(chunk =>
    Json.arr(Json.fromString(chunk.id), Json.fromString(chunk.text), Json.fromString(provenance(chunk.provenance)), Json.fromString(chunk.segmentsDigest)))*).noSpaces)

  private def first(n: Int, chunk: InputChunk, text: String, explicit: Boolean, keys: Vector[BsonBinary]): BsonDocument = Doc("n" -> Doc.int(n), "id" -> Doc.text(chunk.id),
    "text" -> Doc.text(text), "field" -> Doc.text(chunk.provenance.field), "pointer" -> Doc.optional(chunk.provenance.pointer)(Doc.text),
    "start" -> Doc.optional(chunk.provenance.start)(Doc.int), "end" -> Doc.optional(chunk.provenance.end)(Doc.int), Explicit -> Doc.flag(explicit), KeysField -> Doc.array(keys))
  private def part(n: Int, text: String): BsonDocument = Doc("n" -> Doc.int(n), "text" -> Doc.text(text))
  /** The longest beginning of `text` of whole characters whose UTF-8 form has at most `budget` bytes, and the rest. */
  private def cut(text: String, budget: Int): (String, String) = {
    var (at, bytes) = (0, 0)
    var full = false
    while (at < text.length && !full) {
      val point = text.codePointAt(at)
      val width = if (point < 0x80) 1 else if (point < 0x800) 2 else if (point < 0x10000) 3 else 4
      if (bytes + width > budget) full = true else { bytes += width; at += Character.charCount(point) }
    }
    (text.substring(0, at), text.substring(at))
  }

  def pack(head: String, chunks: List[InputChunk], limits: RetrievalLimits): Packed = {
    val framing = PageFraming + Encoded.utf8(head)
    val pages = Vector.newBuilder[(BsonDocument, Long)]
    val starts = Vector.newBuilder[Int]
    var pieces = Vector.newBuilder[BsonValue]
    var (number, held, size, firstOrdinal) = (0, 0, 0, 0)
    var charged = 0L
    def tooLarge = StorageFailure(StorageFailureClass.UnitTooLarge, None)
    def close(): Unit = if (held > 0) {
      val bytes = (framing + size).toLong
      charged += bytes
      if (charged > limits.unitBytes) throw tooLarge
      pages += Doc("_id" -> Doc.text(Keys.chunkPage(head, number)), "pieces" -> Doc.array(pieces.result())) -> bytes
      starts += firstOrdinal
      pieces = Vector.newBuilder[BsonValue]
      number += 1; held = 0; size = 0
    }
    def add(n: Int, piece: BsonDocument, bytes: Int): Unit = {
      if (held == 0) firstOrdinal = n
      pieces += piece
      held += 1; size += bytes + PieceFraming
    }
    def room(bare: BsonDocument): Int = limits.pageBytes - framing - PieceFraming - Encoded.bytes(bare)
    def alone(n: Int, piece: BsonDocument): Unit = {
      close()
      val bytes = Encoded.bytes(piece)
      if (framing + PieceFraming + bytes > limits.pageBytes) throw tooLarge
      add(n, piece, bytes); close()
    }
    val rawSizes = chunks.map { chunk =>
      val textBytes = Encoded.utf8(chunk.text)
      val explicit = chunk.segments != Vector(chunk.text)
      val segmentBytes = if (explicit) chunk.segments.iterator.map(s => Encoded.utf8(s).toLong).sum else 0L
      (textBytes, explicit, segmentBytes)
    }
    if (rawSizes.iterator.map((body, _, segments) => body + segments).sum > limits.unitBytes) throw tooLarge
    chunks.iterator.zip(rawSizes.iterator).zipWithIndex.foreach { case ((chunk, (textBytes, explicit, segmentBytes)), n) =>
      if (textBytes + segmentBytes + charged + size > limits.unitBytes) throw tooLarge
      val doc = LexicalRule.analyze(chunk.segments)
      val analysis = LexicalPages.analysis(doc, limits.unitBytes)
      val segments = if (explicit) LexicalPages.segments(chunk.segments, limits.unitBytes) else Array.emptyByteArray
      val keys = doc.postings.map(p => new BsonBinary(p.term.prefilterKey)).distinct
      def complete(): BsonDocument = {
        val piece = first(n, chunk, chunk.text, explicit, keys).append(Analysis, new BsonBinary(analysis))
        if (explicit) piece.append(Segments, new BsonBinary(segments)) else piece
      }
      val whole = Option.when(textBytes + analysis.length.toLong + segments.length + keys.size.toLong * KeyBytes <= limits.pageBytes)(complete())
        .map(piece => (piece, Encoded.bytes(piece))).filter((_, bytes) => framing + bytes + PieceFraming <= limits.pageBytes)
      whole match {
        case Some((piece, bytes)) =>
          if (held == limits.pageChunks || framing + size + bytes + PieceFraming > limits.pageBytes) close()
          add(n, piece, bytes)
        case None =>
          val keyRoom = room(first(n, chunk, "", explicit, Vector.empty)) / KeyBytes
          val (firstKeys, moreKeys) = keys.splitAt(keyRoom.max(0))
          val textRoom = room(first(n, chunk, "", explicit, firstKeys))
          val (beginning, rest) = cut(chunk.text, textRoom)
          alone(n, first(n, chunk, beginning, explicit, firstKeys))
          if (moreKeys.nonEmpty) {
            def slice(ks: Vector[BsonBinary]): BsonDocument = part(n, "").append(KeysField, Doc.array(ks))
            val perPage = room(slice(Vector.empty)) / KeyBytes
            if (perPage <= 0) throw tooLarge
            moreKeys.grouped(perPage).foreach(ks => alone(n, slice(ks)))
          }
          if (rest.nonEmpty) {
            val further = room(part(n, ""))
            if (further < CharacterBytes) throw tooLarge
            var left = rest
            while (left.nonEmpty) {
              val (next, after) = cut(left, further)
              alone(n, part(n, next)); left = after
            }
          }
          def binary(name: String, data: Array[Byte]): Unit = if (data.nonEmpty) {
            def slice(bytes: Array[Byte]): BsonDocument = part(n, "").append(name, new BsonBinary(bytes))
            val perPage = room(slice(Array.emptyByteArray))
            if (perPage <= 0) throw tooLarge
            data.grouped(perPage).foreach(bytes => alone(n, slice(bytes)))
          }
          binary(Analysis, analysis)
          binary(Segments, segments)
      }
    }
    close()
    Packed(Head(head, chunks.size, starts.result()), pages.result())
  }

  /** The chunks that pieces hold, by their ordinals: `pieces` in the order of their pages, the parts of a cut chunk
    * joined. */
  def chunks(pieces: Iterable[Stored]): Vector[(Int, InputChunk)] = {
    val found = Vector.newBuilder[(Int, InputChunk)]
    var open = Option.empty[(Int, Stored, StringBuilder, mutable.ArrayBuffer[Stored])]
    def close(): Unit = {
      open.foreach { (n, head, text, parts) =>
        val raw = text.result()
        val segments = if (head.flag(Explicit)) LexicalPages.segments(LexicalPages.slices(parts.iterator, Segments)) else Vector(raw)
        found += n -> InputChunk.withSegments(head.text("id"), raw,
          ChunkProvenance(head.text("field"), head.textOption("pointer"), head.intOption("start"), head.intOption("end")), segments)
      }
      open = None
    }
    pieces.foreach { piece =>
      val n = piece.int("n")
      if (piece.document.containsKey("id")) {
        close()
        open = Some((n, piece, new StringBuilder(piece.text("text")), mutable.ArrayBuffer(piece)))
      } else open match {
        case Some((`n`, _, text, parts)) => text.append(piece.text("text")); parts += piece
        case _ => throw MongoFailure.stored(piece.collection, "pieces")
      }
    }
    close()
    found.result()
  }
}

/** An accepted vector as a page of [[MongoRetrieval.Vectors]] holds it: its ordinal, the digest of the vector as it
  * was offered, and the vector in single precision. */
private[mongodb] final case class HeldVector(n: Int, digest: String, vector: Array[Float]) {
  def document: BsonDocument = Doc("n" -> Doc.int(n), "digest" -> Doc.text(digest), "v" -> Doc.vector(vector))
}

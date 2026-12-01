package ponygirls.retrieval.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{Base64, Locale}
import ponygirls.clickhouse.{Columns, Row, StagedColumn, StagedTable}
import ponygirls.retrieval.{ChunkProvenance, EpochSeconds, InputChunk, RetrievalChecks}

/** The name space of the index in the service's one `control` table and in its database.
  *
  * Kinds. Every kind of the index begins with `retrieval.`, and the index writes no other kind: an adapter that shares
  * the table takes another beginning. Keys. Every key begins with the base64url form (without padding) of the index's
  * namespace and `/`. That form holds no `/`, so the rows of two namespaces never share a key and no namespace's
  * beginning is the beginning of another's. After it comes the base64url form of the source's id: keys of one
  * namespace are in the order the port gives ids ("Order": the base64url form of their UTF-8 bytes).
  *
  * Staged tables. Their names begin with `retrieval_`; a row carries the namespace and the source in the same two
  * forms, so a table serves every namespace of the database.
  */
private[clickhouse] object Names {
  val Source = "retrieval.source"
  val Job = "retrieval.job"
  val Accepted = "retrieval.accepted"
  val Publication = "retrieval.publication"

  /** A head's chunks as queries by words read them: the text index is over `words`. */
  val Chunks: StagedTable = StagedTable("retrieval_chunks", List(StagedColumn.Text("chunk_id"), StagedColumn.Text("body"), StagedColumn.Text("provenance"),
    StagedColumn.SearchableText("words")))
  /** The chunks of a head that is parked: kept, and in no index. */
  val Parked: StagedTable = StagedTable("retrieval_parked", List(StagedColumn.Text("chunk_id"), StagedColumn.Text("body"), StagedColumn.Text("provenance"),
    StagedColumn.Text("words")))
  /** The accepted vectors of one dimension. No vector index: under a scope the server would not use it (design 2.6). */
  def vectors(dimensions: Int): StagedTable = StagedTable(s"retrieval_vectors_$dimensions", List(StagedColumn.Vector("embedding", dimensions)))

  def base64(text: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(UTF_8))
  def text(base64: String): String = new String(Base64.getUrlDecoder.decode(base64), UTF_8)
  /** A bounded name of any text, made of `A-Z a-z 0-9 _ -`: the base64url form of the SHA-256 of its UTF-8 bytes. */
  def digest(text: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)))
  /** What travels in an array parameter of a statement: nothing that the text form of an array would have to escape. */
  val Plain = "[A-Za-z0-9_-]+"
}

/** The words of a text, under the rule `words-v1`, the lexical rule of this store (the port leaves how words are told
  * apart and compared to the store, owner decision Q254).
  *
  * A word is a longest run of letters and digits (Unicode categories L and N) of the text after it was folded by
  * `toLowerCase(Locale.ROOT)`; everything else separates words and is no part of one, NUL and a lone surrogate
  * included. Nothing is stemmed, no word is left out as a stop word, and a query has no syntax: quotes, `or` and `-`
  * are separators or words like any other. A chunk matches a text when each word of the text is one of its words; its
  * score is the number of its words that are words of the text. A text without a word matches no chunk.
  *
  * The server takes no part in the rule: a chunk's words are stored beside its text, joined by single spaces, and the
  * server's text index over them splits at those spaces only (its tokenizer splits at ASCII characters that are no
  * letter or digit, and a word here holds none; its preprocessor lowers ASCII letters, of which a folded word holds
  * no capital).
  *
  * A text has as many words as its length allows (`RetrievalUnit.MaxQueryLength`: several hundred). The server's
  * function that asks the text index, `hasAllTokens`, is documented to take at most 64 words in one call, so the
  * statements ask it for a longer text in several calls of at most 64 words each, joined by AND
  * (`RetrievalStatements.WordsPerCall`): every word still has to be held. The score and the scan of parked chunks do
  * not go through that function and have no such bound.
  */
private[clickhouse] object Words {
  val Rule = "words-v1"
  private val Separator = "[^\\p{L}\\p{N}]+"
  def of(text: String): Vector[String] = text.toLowerCase(Locale.ROOT).split(Separator).toVector.filter(_.nonEmpty)
  /** The words of a chunk as its row keeps them. */
  def column(text: String): String = of(text).mkString(" ")
}

/** An expiry or a query's time as text that orders as the number does, byte by byte: a sign, 38 digits before the
  * decimal point and 38 after it (what [[EpochSeconds]] bounds a value to), a negative number by the complement of its
  * digits. Two values are compared exactly, as the port demands, by comparing their texts. */
private[clickhouse] object Moment {
  private val Digits = EpochSeconds.MaxIntegerDigits + EpochSeconds.MaxFractionDigits
  /** `invalid` for a value outside [[EpochSeconds]]' bounds. */
  def code(seconds: EpochSeconds): String = {
    EpochSeconds.check(seconds)
    val scaled = seconds.value.bigDecimal.setScale(EpochSeconds.MaxFractionDigits)
    val digits = scaled.unscaledValue.abs.toString
    val padded = "0" * (Digits - digits.length) + digits
    if (scaled.signum >= 0) "1" + padded else "0" + padded.map(digit => ('9' - (digit - '0')).toChar)
  }
  /** An instant of the server's clock, in milliseconds since the epoch. */
  def ofMillis(millis: Long): String = code(EpochSeconds(BigDecimal(millis) / 1000))
}

/** The chunks of one head under one stage of a staged table: nothing when the head has none. */
private[clickhouse] final case class Staged(stage: String, count: Int)

/** A source: its head and what decides whether it is in a query's scope.
  *
  * `digest` names the chunks of `version` and is kept after `remove`. `generation` names the head for the delivery of a
  * hit by words; empty after `remove`. `input`: the chunks of the head, in the parked table while `parked`. `indexed`:
  * the chunks an index without account control reads by words, those of an earlier head while `parked`. `expires`:
  * [[Moment.code]] of the expiry, empty for none. `terms`: the audience and the attributes ([[SourceRow.principal]],
  * [[SourceRow.attribute]]). `owners`: the keys of the head's owners in the accounts' preference rows, sorted. */
private[clickhouse] final case class SourceRow(version: String, digest: String, target: String, epoch: Long, generation: String, eligible: Boolean, archived: Boolean,
  expires: String, owners: Vector[String], parked: Boolean, terms: Vector[String], input: Option[Staged], indexed: Option[Staged]) {
  def row(key: String): Row = Row(Names.Source, key, Json.obj(
    "version" -> Json.fromString(version), "digest" -> Json.fromString(digest), "target" -> Json.fromString(target), "generation" -> Json.fromString(generation),
    "count" -> Json.fromInt(input.fold(0)(_.count)), "indexed" -> Json.fromString(indexed.fold("")(_.stage)), "indexedCount" -> Json.fromInt(indexed.fold(0)(_.count))).noSpaces,
    Columns(input.fold("")(_.stage), expires, (if (eligible) SourceRow.Eligible else 0L) | (if (archived) SourceRow.Archived else 0L) | (if (parked) SourceRow.ParkedHead else 0L),
      epoch, 0L, terms, owners))
}
private[clickhouse] object SourceRow {
  // The bits of `n1`, which the statements read.
  val Eligible = 1L
  val Archived = 2L
  val ParkedHead = 4L
  private val PrincipalTerm = "p"
  private val AttributeTerm = "f"
  /** A label of an audience, or a principal of a query, as a term of `a1`. */
  def principal(label: String): String = PrincipalTerm + Names.digest(label)
  /** An attribute, or a filter of a query, as a term of `a1`: a key holds no `=`. */
  def attribute(key: String, value: String): String = AttributeTerm + Names.digest(key + "=" + value)
  def isAttribute(term: String): Boolean = term.startsWith(AttributeTerm)

  def of(row: Row): SourceRow = {
    val body = Bodies.parse(row)
    def staged(stage: String, count: String): Option[Staged] = Option.when(stage.nonEmpty)(Staged(stage, Bodies.int(body, count)))
    SourceRow(Bodies.string(body, "version"), Bodies.string(body, "digest"), Bodies.string(body, "target"), row.columns.n2, Bodies.string(body, "generation"),
      (row.columns.n1 & Eligible) != 0, (row.columns.n1 & Archived) != 0, row.columns.s2, row.columns.a2, (row.columns.n1 & ParkedHead) != 0, row.columns.a1,
      staged(row.columns.s1, "count"), staged(Bodies.string(body, "indexed"), "indexedCount"))
  }
}

private[clickhouse] enum JobState(val code: String) {
  case Queued extends JobState("queued")
  case Running extends JobState("running")
  case Complete extends JobState("complete")
  case Superseded extends JobState("superseded")
}

/** The indexing job of a source's head: one row per source, replaced when a new head queues a job. `fence` counts its
  * claims and supersessions, `run` never changes. `lease`: until when the current claim holds it, on the server's
  * clock in milliseconds. `retry`: its earliest retry on the caller's clock in microseconds. `preference`: the fence
  * of the owners' preferences its last claim was taken under. */
private[clickhouse] final case class JobRow(id: String, epoch: Long, profile: String, run: String, state: JobState, fence: Long, attempts: Int, lease: Option[Long],
  retry: Option[Long], preference: Option[Long]) {
  /** `n1`, the instant from which the job is due, in microseconds: a queued job's earliest retry on the caller's
    * clock, a running job's lease on the server's. */
  private def due: Long = state match {
    case JobState.Queued => retry.getOrElse(JobRow.AtOnce)
    case JobState.Running => Math.multiplyExact(lease.getOrElse(0L), JobRow.MicrosPerMilli)
    case JobState.Complete | JobState.Superseded => 0L
  }
  def row(key: String): Row = Row(Names.Job, key, Json.obj(
    "id" -> Json.fromString(id), "run" -> Json.fromString(run), "fence" -> Json.fromLong(fence), "attempts" -> Json.fromInt(attempts),
    "lease" -> lease.fold(Json.Null)(Json.fromLong), "retry" -> retry.fold(Json.Null)(Json.fromLong), "preference" -> preference.fold(Json.Null)(Json.fromLong)).noSpaces,
    Columns(profile, state.code, due, epoch, 0L, Vector.empty, Vector.empty))
}
private[clickhouse] object JobRow {
  val AtOnce: Long = Long.MinValue
  val MicrosPerMilli = 1000L
  def queued(id: String, run: String, epoch: Long, profile: String): JobRow = JobRow(id, epoch, profile, run, JobState.Queued, 0L, 0, None, None, None)
  def of(row: Row): JobRow = {
    val body = Bodies.parse(row)
    val state = JobState.values.find(_.code == row.columns.s2).getOrElse(throw Bodies.unreadable(row))
    JobRow(Bodies.string(body, "id"), row.columns.n2, row.columns.s1, Bodies.string(body, "run"), state, Bodies.long(body, "fence"), Bodies.int(body, "attempts"),
      Bodies.optionalLong(body, "lease"), Bodies.optionalLong(body, "retry"), Bodies.optionalLong(body, "preference"))
  }
}

/** What one `accept` added to a job (design 5.6): the stage its vectors are under and the ordinals that stage holds,
  * each with the digest of the vector as it was offered. An ordinal of a job is named by at most one such row. */
private[clickhouse] final case class AcceptedRow(stage: String, entries: Vector[(Int, String)]) {
  def row(key: String): Row = Row(Names.Accepted, key, Json.obj("stage" -> Json.fromString(stage),
    "ordinals" -> Json.fromValues(entries.map(entry => Json.fromInt(entry._1))), "digests" -> Json.fromValues(entries.map(entry => Json.fromString(entry._2)))).noSpaces, Columns.empty)
}
private[clickhouse] object AcceptedRow {
  def of(row: Row): AcceptedRow = {
    val body = Bodies.parse(row)
    val ordinals = body.hcursor.get[Vector[Int]]("ordinals").getOrElse(throw Bodies.unreadable(row))
    val digests = body.hcursor.get[Vector[String]]("digests").getOrElse(throw Bodies.unreadable(row))
    if (ordinals.size != digests.size) throw Bodies.unreadable(row)
    AcceptedRow(Bodies.string(body, "stage"), ordinals.zip(digests))
  }
}

/** The publication of a source: the vectors of one version under one profile. It names the stage of the chunks it
  * was built from and the stages of its vectors, one for each `accept` of its job (design 5.6): a query reads vectors
  * through those stages and no others. `owners`: the keys of the owners of the version it was built from. */
private[clickhouse] final case class PublicationRow(id: String, version: String, profile: String, space: String, owners: Vector[String], chunks: Option[Staged],
  vectors: Vector[String]) {
  def row(key: String): Row = Row(Names.Publication, key, Json.obj("id" -> Json.fromString(id), "version" -> Json.fromString(version), "space" -> Json.fromString(space)).noSpaces,
    Columns(chunks.fold("")(_.stage), profile, chunks.fold(0L)(_.count.toLong), 0L, 0L, vectors, owners))
}
private[clickhouse] object PublicationRow {
  /** The fields of a publication's body that a hit carries. */
  final case class Named(id: String, version: String, space: String)
  def named(body: String): Named = {
    val parsed = Bodies.parse(Names.Publication, body)
    Named(Bodies.string(parsed, "id"), Bodies.string(parsed, "version"), Bodies.string(parsed, "space"))
  }
  def of(row: Row): PublicationRow = {
    val body = named(row.body)
    PublicationRow(body.id, body.version, row.columns.s2, body.space, row.columns.a2, Option.when(row.columns.s1.nonEmpty)(Staged(row.columns.s1, row.columns.n1.toInt)), row.columns.a1)
  }
}

/** The bodies of the index's rows: JSON objects. A body that is not what the index writes is a fault of the store, never
  * a value to continue with. */
private[clickhouse] object Bodies {
  def unreadable(row: Row): IllegalStateException = unreadable(row.kind)
  def unreadable(kind: String): IllegalStateException = new IllegalStateException(s"retrieval invariant: a row of $kind is not what the index writes")
  def parse(row: Row): Json = parse(row.kind, row.body)
  def parse(kind: String, body: String): Json = io.circe.parser.parse(body).toOption.filter(_.isObject).getOrElse(throw unreadable(kind))
  def string(body: Json, field: String): String = body.hcursor.get[String](field).getOrElse(throw unreadable("retrieval"))
  def long(body: Json, field: String): Long = body.hcursor.get[Long](field).getOrElse(throw unreadable("retrieval"))
  def int(body: Json, field: String): Int = body.hcursor.get[Int](field).getOrElse(throw unreadable("retrieval"))
  def optionalLong(body: Json, field: String): Option[Long] = body.hcursor.get[Option[Long]](field).getOrElse(throw unreadable("retrieval"))
}

/** A chunk as a row of [[Names.Chunks]] or [[Names.Parked]] keeps it. */
private[clickhouse] object ChunkRows {
  private def provenance(value: ChunkProvenance): String = Json.arr(Json.fromString(value.field), value.pointer.fold(Json.Null)(Json.fromString),
    value.start.fold(Json.Null)(Json.fromInt), value.end.fold(Json.Null)(Json.fromInt)).noSpaces
  /** The values of a chunk's row, in the order of the tables' columns. */
  def values(chunk: InputChunk): List[String] = List(chunk.id, chunk.text, provenance(chunk.provenance), Words.column(chunk.text))
  def chunk(id: String, text: String, provenance: String): InputChunk = {
    val fields = io.circe.parser.parse(provenance).toOption.flatMap(_.asArray).filter(_.size == 4).getOrElse(throw Bodies.unreadable(Names.Chunks.name))
    InputChunk(id, text, ChunkProvenance(fields(0).asString.getOrElse(throw Bodies.unreadable(Names.Chunks.name)), fields(1).asString,
      fields(2).asNumber.flatMap(_.toInt), fields(3).asNumber.flatMap(_.toInt)))
  }
  /** The name of the chunks of one version: what a claim's chunks are held against. */
  def digest(chunks: List[InputChunk]): String = RetrievalChecks.hash(Json.arr(chunks.map(chunk =>
    Json.arr(Json.fromString(chunk.id), Json.fromString(chunk.text), Json.fromString(provenance(chunk.provenance))))*).noSpaces)
}

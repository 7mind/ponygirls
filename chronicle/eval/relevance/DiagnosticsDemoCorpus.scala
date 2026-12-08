package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.UUID

/** The corpus and the inputs of `diagnostics-demo.sh`, the on-demand demonstration of `SearchDiagnostics`.
  * Evaluation-only, outside the server's source directories, compiled beside the tool. It is given the configuration
  * of an EMPTY database that its caller owns (a database that holds any relation is refused `demo-input` before
  * anything is started or written), starts the schema there (`Database.initialize`), and publishes a few
  * sessions through the archive's own publication (`publishProblems`), so that every stored row is one this tree
  * writes. No model is called: the pieces' texts and vectors are the ones below.
  *
  * The space of the corpus is of the stored form `piece` (`ch_embedding_spaces.vector_form`, migration 044). A start
  * of this tree registers the space of an empty database in the form `text`, of which the diagnostics and their
  * demonstration are not: they read and plant vectors of search rows, which a space of that form does not have
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A22). So before anything is published
  * the program takes out what its start registered (the space's row, its profiles and its two tables, all empty),
  * writes the row by the statement of the release before the forms, which names no form (`IndexProfiles.register` at
  * 1936d9ca7), so that it is as migration 044 leaves a space that was registered before it, and starts the database
  * again: that start finds the space registered, registers its profiles and builds the vector index over the search
  * rows. It is what the suites' adapter does for a store of the form `piece` (`PostgresAdapter.planted`).
  *
  * What the corpus is made to hold:
  *  - a piece with a plain word that one query has (`copper`), and a second one with the word twice;
  *  - a piece with a term that the word lists cut at its inner punctuation (`flake.lock`);
  *  - a piece one word of which is the text of a Semantic case (`harbor`);
  *  - two sessions of one piece each with the same vector, and one session of two pieces with the same vector: values
  *    that are exactly equal, so that their order is the tie order alone;
  *  - chunk ids that fall as the session ids and the ordinals rise: an order by chunk id is the reverse of the
  *    product's order of equal values (`session_id, ordinal, id`) for every pair of pieces.
  *
  * Output directory: `fixture.json`, `request-<name>.json` (one case each, and `request-all.json` with every case),
  * `corpus.json` (the published ids, the texts and each case's text as the product binds it), and `classpath` with
  * `classpath.d` (copies of this JVM's class path, with which the caller runs the tool again without sbt). */
object DiagnosticsDemoCorpus {
  private val dimensions = 768
  /** The database's user id (the request's `principal`) and the fixture's principal (`evaluatorPrincipal`). */
  private val owner = "a"
  private val evaluator = "reader"
  private val summary = "synthetic problem"
  /** A document's pieces in their order: the text and the angle of its vector. */
  private final case class Document(id: String, pieces: List[(String, Double)])
  private final case class Task(id: String, query: String, mode: SearchMode, angle: Double, relevant: List[String])
  private val documents = List(
    Document("d01", List("the copper bridge crosses the river" -> 0.10, "a narrow tunnel under the hill" -> 0.80)),
    Document("d02", List("update flake.lock and commit the change" -> 0.30)),
    Document("d03", List("the harbor crane lifts containers at night" -> 0.50)),
    Document("d04", List("weather notes for the first week" -> 1.00)),
    Document("d05", List("weather notes for the second week" -> 1.00)),
    Document("d06", List("meeting agenda part one" -> 1.20, "meeting agenda part two" -> 1.20)),
    Document("d07", List("copper wire beside a copper pipe" -> 0.90)))
  private val tasks = List(
    Task("q-plain", "copper", SearchMode.Hybrid, 0.12, List("d01", "d07")),
    Task("q-dotted", "flake.lock", SearchMode.Hybrid, 0.28, List("d02")),
    Task("q-semantic", "harbor", SearchMode.Semantic, 0.52, List("d03")))
  /** A unit vector in the plane of the first two axes: equal angles are equal vectors. */
  private def vector(angle: Double): List[Double] = math.cos(angle) :: math.sin(angle) :: List.fill(dimensions - 2)(0.0)
  private def sha256(bytes: Array[Byte]): String = MessageDigest.getInstance("SHA-256").digest(bytes).map(b => f"${b & 255}%02x").mkString
  private def bytes(text: String): Int = text.getBytes(UTF_8).length

  /** One message a piece, the message's whole text. */
  private def snapshot(document: Document): IngestRequest = {
    val messages = document.pieces.zipWithIndex.map { case ((text, _), position) => Message(s"m$position", None, "user", text, None, position) }
    val raw = messages.map(message => s"{\"id\":\"${message.id}\"}\n").mkString
    IngestRequest(UUID.randomUUID(), SourceIdentity(s"diagnostics-demo-${document.id}", "native", SourceFormat.Pi, "session", None), 0, Wire.hash(raw),
      Completion.Quiescent, false, Metadata("synthetic", None, None, None, None, None, "pi", None, None, None, Nil), messages, List(RawFile("session.jsonl", Wire.hash(raw), raw)))
  }
  /** The publication of a session as one step: a passage of one span and one piece for each message, no Context. */
  private def publication(session: UUID, texts: List[(UUID, String, Double)]): ProblemRows = {
    val spans = texts.zipWithIndex.map { case ((_, text, _), position) => ProblemPassages.SourceSpan(s"m$position", position, 0, bytes(text)) }
    val chunks = texts.zip(spans).map { case ((id, text, _), span) => Chunk(id, session, text, summary, Nil, List(Span(span.messageId, span.start, span.end)), 0.0) }
    val stored = chunks.zip(spans).zipWithIndex.map { case ((chunk, span), ordinal) =>
      ProblemPassages.Passage(UUID.nameUUIDFromBytes(s"diagnostics-demo-passage:${chunk.id}".getBytes(UTF_8)), ordinal, summary, summary, Nil,
        span.startPoint, span.endPoint, span.end.toLong - span.start, 1L, 1L)
    }.toVector
    new ProblemRows {
      def parent: Option[PublicationParent] = None
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
        if(from == 0) write(0, ProblemRows.Passages(Vector.empty, stored, stored.zip(spans).map((passage, span) => ProblemPassages.SpanUpdate(passage.id, 0L, span)), Vector.empty))
        ProblemRows.Replayed(ProblemRows.Counts(1, stored.size, chunks.size), None)
      }
      def pieces(from: Int, read: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
        if(from == 0) write(0, chunks.zip(spans).zip(texts).zipWithIndex.map { case (((chunk, span), (_, _, angle)), ordinal) =>
          ProblemRows.Piece(ordinal, ordinal, chunk, ProblemRows.Embedded.Accepted(vector(angle)), span)
        }.toVector)
    }
  }

  def main(args: Array[String]): Unit = {
    try run(args)
    catch { case error: DomainError => System.err.println(s"diagnostics-demo corpus failed: ${error.code}: ${error.detail}"); System.exit(1) }
  }
  private def run(args: Array[String]): Unit = {
    Check(args.length == 2, "demo-usage", "CONFIG OUTPUT_DIRECTORY required")
    val config = Config.load(args(0))
    val output = Path.of(args(1))
    Check(config.embedding.dimensions == dimensions, "demo-input", "768-dimensional embedding configuration required")
    val db = new Database(config, IndexProfileCatalog.current(config))
    val published = try {
      // Before anything is started: a start runs this tree's migrations, and on a database of an earlier release some
      // of their steps are not undone by a later start. The database must hold no relation at all (table, index,
      // sequence, view) outside PostgreSQL's own schemas: so none of the service, of whatever release, name or schema,
      // and nothing else either. Extensions that bring no relation (vector, pg_trgm) pass. Read-only: nothing is written.
      val relations = db.transaction { c =>
        Sql.exec(c, "SET LOCAL transaction_read_only = on")
        Sql.one(c, """SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
          WHERE n.nspname NOT IN ('pg_catalog','information_schema') AND n.nspname !~ '^pg_(toast|temp)'""")(_.getLong(1)).get
      }
      Check(relations == 0, "demo-input", "the database already holds relations: an empty one of the caller's own is required; nothing was started or written")
      db.initialize()
      // The space in the form `piece` (the head of this file), in the place of the row that the start registered.
      val space = EmbeddingSpaceDescriptor.from(config.embedding)
      db.transaction { c =>
        StoredVector.of(c, space.id).collect { case text: StoredVector.Text =>
          Sql.exec(c, s"DROP TABLE ${text.pieces}")
          Sql.exec(c, s"DROP TABLE ${text.vectors}")
          Sql.exec(c, "DELETE FROM ch_index_profiles WHERE embedding_space=?", space.id)
          Sql.exec(c, "DELETE FROM ch_embedding_spaces WHERE id=?", space.id)
          Sql.exec(c, "INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb)", space.id, space.json.noSpaces)
        }
      }
      db.initialize()
      Check(db.transaction(c => StoredVector.of(c, space.id)).contains(StoredVector.Piece), "demo-corpus", "the corpus's embedding space is not of the stored form piece")
      val archive = new PostgresArchive(db, config)
      val sessions = documents.map(document => document -> archive.ingest(owner, snapshot(document)))
      // Chunk ids fall as (session id, ordinal) rises.
      val ordered = sessions.sortBy(_._2.sessionId.toString).flatMap((document, receipt) => document.pieces.indices.map(ordinal => (receipt.sessionId, ordinal)))
      val ids = ordered.zipWithIndex.map { case (key, place) => key -> UUID.fromString(f"d0000000-0000-4000-8000-${4096 - place}%012x") }.toMap
      val bySession = sessions.map((document, receipt) => receipt.sessionId -> (document, receipt)).toMap
      sessions.foreach { _ =>
        val claim = archive.claim(Set(config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw DomainError("demo-corpus", "no claimable indexing job"))
        val (document, _) = bySession(claim.sessionId)
        val pieces = document.pieces.zipWithIndex.map { case ((text, angle), ordinal) => (ids((claim.sessionId, ordinal)), text, angle) }
        Check(archive.publishProblems(claim, publication(claim.sessionId, pieces)), "demo-corpus", "publication did not switch")
        archive.retire(claim)
      }
      sessions.map { (document, receipt) =>
        val (generation, revision) = db.transaction(c => Sql.one(c, "SELECT s.published,g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?", receipt.sessionId)(r =>
          (r.getObject(1, classOf[UUID]), r.getInt(2)))).getOrElse(throw DomainError("demo-corpus", "session not published"))
        (document, receipt.sessionId, generation, revision, document.pieces.indices.map(ordinal => ids((receipt.sessionId, ordinal))).toList)
      }
    } finally db.close()

    val fixture = Json.obj(
      "tasks" -> Json.arr(tasks.map(task => Json.obj("id" -> Json.fromString(task.id), "query" -> Json.fromString(task.query), "principal" -> Json.fromString(evaluator),
        "relevant" -> Json.arr(task.relevant.map(Json.fromString)*)))*),
      "documents" -> Json.arr(documents.map(document => Json.obj("id" -> Json.fromString(document.id), "principal" -> Json.fromString(evaluator)))*))
    val fixtureBytes = (fixture.spaces2 + "\n").getBytes(UTF_8)
    Files.write(output.resolve("fixture.json"), fixtureBytes)
    val publications = Json.arr(published.map((document, session, generation, revision, _) => Json.obj("documentId" -> Json.fromString(document.id),
      "sessionId" -> Json.fromString(session.toString), "generation" -> Json.fromString(generation.toString), "revision" -> Json.fromInt(revision)))*)
    def requestCase(task: Task): Json = Json.obj("namespace" -> Json.fromString(s"demo.${task.id}"), "caseId" -> Json.fromString(task.id),
      "principal" -> Json.fromString(owner), "evaluatorPrincipal" -> Json.fromString(evaluator),
      "searchQuery" -> Wire.encode(SearchQuery.codecJson, SearchQuery(task.query, task.mode, SearchFilter(None, None, None, None, Nil), 100, 0)),
      "vector" -> Json.arr(vector(task.angle).map(Json.fromDoubleOrNull)*), "expectedPublications" -> publications)
    def request(cases: List[Task]): String = Json.obj("fixtureSha256" -> Json.fromString(sha256(fixtureBytes)), "maxCorpusChunks" -> Json.fromInt(1000),
      "statementTimeoutSeconds" -> Json.fromInt(60), "cases" -> Json.arr(cases.map(requestCase)*)).noSpaces + "\n"
    tasks.foreach(task => Files.writeString(output.resolve(s"request-${task.id}.json"), request(List(task))))
    Files.writeString(output.resolve("request-all.json"), request(tasks))
    val corpus = Json.obj(
      "principal" -> Json.fromString(owner),
      "documents" -> Json.arr(published.map { (document, session, generation, revision, chunks) =>
        Json.obj("documentId" -> Json.fromString(document.id), "sessionId" -> Json.fromString(session.toString), "generation" -> Json.fromString(generation.toString),
          "revision" -> Json.fromInt(revision), "pieces" -> Json.arr(document.pieces.zip(chunks).zipWithIndex.map { case (((text, angle), id), ordinal) =>
            Json.obj("id" -> Json.fromString(id.toString), "ordinal" -> Json.fromInt(ordinal), "text" -> Json.fromString(text), "angle" -> Json.fromDoubleOrNull(angle))
          }*))
      }*),
      // The text of each case as the product binds it (WordRule.websearch), beside the typed one.
      "cases" -> Json.arr(tasks.map(task => Json.obj("caseId" -> Json.fromString(task.id), "mode" -> Json.fromString(task.mode.toString), "typed" -> Json.fromString(task.query),
        "bound" -> Json.fromString(WordRule.websearch(task.query)), "angle" -> Json.fromDoubleOrNull(task.angle)))*))
    Files.writeString(output.resolve("corpus.json"), corpus.spaces2 + "\n")
    // sbt runs a forked main on copies of the class path that it removes when it exits: the caller gets copies of its own.
    val copies = Files.createDirectory(output.resolve("classpath.d"))
    val entries = System.getProperty("java.class.path").split(java.io.File.pathSeparator).toList.filter(_.nonEmpty).zipWithIndex.map { (entry, index) =>
      val source = Path.of(entry)
      Check(Files.isRegularFile(source), "demo-classpath", "a class path of files is expected")
      Files.copy(source, copies.resolve(f"$index%03d-${source.getFileName}")).toString
    }
    Files.writeString(output.resolve("classpath"), entries.mkString(java.io.File.pathSeparator) + "\n")
  }
}

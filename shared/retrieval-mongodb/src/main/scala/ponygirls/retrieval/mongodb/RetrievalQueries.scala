package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.Doc

/** The scope of a query as the statements take it: its principals, its filters as elements of a source's `attributes`
  * ([[SourceDoc.attribute]]) and its time ([[Moment.code]]). */
private[mongodb] final case class Scope(principals: Vector[String], filters: Vector[String], includeArchived: Boolean, now: String) {
  private val labels = principals.toSet
  /** Whether the source is in the scope: eligible, not archived unless the query includes archived sources, not
    * expired at the query's time, with a principal of the query in its audience and an attribute equal to each
    * filter. What [[RetrievalQueries.scope]] asks of the server, for one document that was read. */
  def holds(source: SourceDoc): Boolean =
    source.eligible && (includeArchived || !source.archived) && source.expires.forall(_ > now) && source.audience.exists(labels) && filters.forall(source.attributes.contains)
}

/** Which sets of owners allow indexing, at the state of one unit: the accounts whose preference documents decide
  * against the service's default, read once for a call that asks about many sources. */
private[mongodb] enum Allowance {
  /** An index without account control: every source is allowed, whatever its owners. */
  case Everyone
  /** The service's default allows: a set is allowed when it has an owner and none of `refusing`. */
  case Unless(refusing: Vector[String])
  /** The service's default refuses: a set is allowed when it has an owner and every one of them is of `allowing`. */
  case Only(allowing: Vector[String])
  def allows(owners: Vector[String]): Boolean = this match {
    case Everyone => true
    case Unless(refusing) => owners.nonEmpty && !owners.exists(refusing.contains)
    case Only(allowing) => owners.nonEmpty && owners.forall(allowing.contains)
  }
}

/** The filters and pipelines of the index's statements over one namespace (`ns`: its key).
  *
  * Every statement that selects sources begins with the namespace and reads the collection through one of its two
  * indexes: `audience` for a scope, `queue` for a claim. A page of chunks or of vectors is read by its `_id` alone,
  * which a stage computes from the source's document ([[chunkPages]], [[vectorPages]]). Scope and the owners'
  * preferences are in the first stage of each statement, before any candidate is taken, counted or limited.
  *
  * A filter is a list of clauses, joined by `$and` where it is sent: no two clauses share a document, so none can
  * replace another's operator. */
private[mongodb] final class RetrievalQueries(ns: String) {
  import RetrievalQueries.*

  val namespace: BsonDocument = Doc("ns" -> Doc.text(ns))
  def all(clauses: Seq[BsonDocument]): BsonDocument = Doc("$and" -> Doc.array(clauses))
  private def any(clauses: BsonDocument*): BsonDocument = Doc("$or" -> Doc.array(clauses))
  /** The documents of these keys. */
  def keyed(keys: Iterable[String]): BsonDocument = Doc("_id" -> Doc("$in" -> Doc.texts(keys)))

  /** No expiry, or one after `now`: both are [[Moment.code]]s, which order as their numbers do. */
  def unexpired(now: String): BsonDocument = any(Doc("expires" -> BsonNull.VALUE), Doc("expires" -> Doc("$gt" -> Doc.text(now))))
  /** The sources in a query's scope ([[Scope.holds]]). */
  def scope(scope: Scope): Vector[BsonDocument] =
    Vector(namespace, Doc("eligible" -> Doc.flag(true))) ++ Option.when(!scope.includeArchived)(Doc("archived" -> Doc.flag(false))) ++
      Vector(Doc("audience" -> Doc("$in" -> Doc.texts(scope.principals)))) ++ Option.when(scope.filters.nonEmpty)(Doc("attributes" -> Doc("$all" -> Doc.texts(scope.filters)))) :+
      unexpired(scope.now)
  /** The owners under `field` allow indexing ([[Allowance.allows]]): there is one, and each of them allows. */
  def allowed(field: String, allowance: Allowance): Vector[BsonDocument] = allowance match {
    case Allowance.Everyone => Vector.empty
    case Allowance.Unless(refusing) => Vector(Doc(s"$field.0" -> Exists), Doc(field -> Doc("$nin" -> Doc.texts(refusing))))
    case Allowance.Only(allowing) => Vector(Doc(s"$field.0" -> Exists), Doc(field -> Doc("$not" -> Doc("$elemMatch" -> Doc("$nin" -> Doc.texts(allowing))))))
  }
  /** The source has a publication under `profile` whose own owners allow: what a semantic query may read. */
  def served(profile: String, allowance: Allowance): Vector[BsonDocument] = Doc("pub.profile" -> Doc.text(profile)) +: allowed("pub.owners", allowance)
  /** The publication is of the head's version. */
  val current: BsonDocument = Doc("$expr" -> op("$eq", Doc.text("$pub.version"), Doc.text("$version")))
  /** The sources in scope, allowed by their owners, whose head has no publication of its own version that `served`
    * would read: a semantic query's `pending`. */
  def pending(scope: Scope, profile: String, allowance: Allowance): BsonDocument =
    all(this.scope(scope) ++ allowed("owners", allowance) :+ Doc("$nor" -> Doc.array(List(all(served(profile, allowance) :+ current)))))

  /** The jobs of `profile`'s queue that a claim may take, by the documents of their sources: not expired at `expiry`
    * (the caller's clock), allowed by their owners, and due. A queued job is due when its earliest retry is not after
    * `retry` (the caller's clock, in microseconds); a claimed job when its lease has ended at `at` (the store's
    * clock, in microseconds: the lease is not after it, which is exactly where its claim is no longer current) or,
    * with `everyClaimed`, whatever its lease: an account-controlled index then decides by the owners' preferences,
    * which no filter can add up. */
  def due(profile: String, expiry: String, retry: Long, at: Long, allowance: Allowance, everyClaimed: Boolean): Vector[BsonDocument] = {
    val queued = all(List(Doc("job.state" -> Doc.text(JobState.Queued.code)), any(Doc("job.retry" -> BsonNull.VALUE), Doc("job.retry" -> Doc("$lte" -> Doc.long(retry))))))
    val claimed = if (everyClaimed) Doc("job.state" -> Doc.text(JobState.Running.code))
      else all(List(Doc("job.state" -> Doc.text(JobState.Running.code)), Doc("job.lease" -> Doc("$lte" -> Doc.long(at)))))
    Vector(namespace, Doc("queue" -> Doc.text(profile)), unexpired(expiry)) ++ allowed("owners", allowance) :+ any(queued, claimed)
  }
  /** The key of the index `queue`, which the claim's read is told to use. */
  val queueIndex: BsonDocument = Doc("ns" -> Doc.int(1), "queue" -> Doc.int(1), "_id" -> Doc.int(1))
  val byKey: BsonDocument = Doc("_id" -> Doc.int(1))

  /** The keys of the pages of the chunks that `head` names (a path of a source's document), as a stage computes them. */
  private def chunkPages(head: String): BsonValue = Doc("$map" -> Doc(
    "input" -> op("$range", Doc.int(0), Doc("$size" -> Doc.text(s"$$$head.starts"))),
    "in" -> op("$concat", Doc.text(s"$$$head.id"), Doc.text("/"), Doc("$toString" -> Doc.text("$$this")))))
  /** The keys of the pages of the vectors of the source's publication. */
  private val vectorPages: BsonValue = Doc("$map" -> Doc(
    "input" -> op("$range", Doc.int(0), Doc.text("$pub.chunks.count"), Doc.int(MongoRetrieval.PageVectors)),
    "in" -> op("$concat", Doc.text("$pub.job"), Doc.text("/"), Doc("$toString" -> Doc.text("$$this")))))
  /** The pieces of the joined pages of chunks, one a document, with what a match by words reads of each. */
  private val pieces: List[BsonDocument] = List(
    Doc("$project" -> Doc("_id" -> Doc.int(0), "pieces.n" -> Doc.int(1), "pieces.words" -> Doc.int(1), "pieces.counts" -> Doc.int(1))),
    Doc("$unwind" -> Doc.text("$pieces")))
  /** The score of a piece by words: how many of its words are words of the text, which it holds each. */
  private def score(words: Vector[String]): BsonValue = Doc("$sum" -> Doc("$map" -> Doc(
    "input" -> Doc.texts(words),
    "in" -> op("$arrayElemAt", Doc.text("$pieces.counts"), op("$indexOfArray", Doc.text("$pieces.words"), Doc.text("$$this"))))))
  /** The pieces that hold every word of `words`, each with its ordinal and its score. */
  private def holding(words: Vector[String]): List[BsonDocument] = pieces ++ List(
    Doc("$match" -> Doc("pieces.words" -> Doc("$all" -> Doc.texts(words)))),
    Doc("$project" -> Doc("n" -> Doc.text("$pieces.n"), "score" -> score(words))))
  /** The cosine distance of a stored vector from `vector`, as the in-memory index computes it: one less the
    * similarity, which is cut to -1 and 1. */
  private def distance(vector: Array[Float]): BsonValue =
    op("$subtract", Doc.double(1.0), op("$max", Doc.double(-1.0), op("$min", Doc.double(1.0), op("$similarityCosine", Doc.text("$held.v"), Doc.vector(vector)))))
  /** A join of the pages whose keys the field `local` holds, each through `pipeline`; `let`: a variable of the
    * pipeline and the path of the joining document it is. */
  private def lookup(from: String, local: String, as: String, let: Option[(String, String)], pipeline: List[BsonDocument]): BsonDocument = {
    val joined = Doc("from" -> Doc.text(from), "localField" -> Doc.text(local), "foreignField" -> Doc.text("_id"), "as" -> Doc.text(as), "pipeline" -> Doc.array(pipeline))
    let.foreach((name, path) => joined.append("let", Doc(name -> Doc.text(path))))
    Doc("$lookup" -> joined)
  }
  private def set(field: String, value: BsonValue): BsonDocument = Doc("$set" -> Doc(field -> value))
  private def keep(fields: Seq[String]): BsonDocument = Doc("$project" -> Doc(fields.map(_ -> Doc.int(1))*))
  private def sort(order: (String, Int)*): BsonDocument = Doc("$sort" -> Doc(order.map((field, direction) => field -> Doc.int(direction))*))
  private def limit(count: Int): BsonDocument = Doc("$limit" -> Doc.int(count))
  private def unwind(field: String): BsonDocument = Doc("$unwind" -> Doc.text(field))

  /** A query by words: of the sources `filter` selects, those with a chunk of `head` (`indexed` or `head`) that holds
    * every word of `words`, each by its best chunk (the most words of the text; among equals the first of the
    * source), ordered by score, then source. One answer: `total` counts every such source, `page` is the hits from
    * `offset` on, at most `count`. */
  def lexical(filter: BsonDocument, head: String, words: Vector[String], offset: Int, count: Int): Seq[BsonDocument] = Seq(
    Doc("$match" -> filter),
    set("pages", chunkPages(head)),
    lookup(MongoRetrieval.Chunks, "pages", "best", None, holding(words) ++ List(sort("score" -> -1, "n" -> 1), limit(1))),
    unwind("$best"),
    keep(LexicalHit(head)),
    Doc("$facet" -> Doc(
      "total" -> Doc.array(List(Doc("$count" -> Doc.text("n")))),
      "page" -> Doc.array(List(sort("best.score" -> -1, "_id" -> 1), Doc("$skip" -> Doc.int(offset)), limit(count))))))
  /** What a hit by words takes of its source's document: the head's version and id, and the chunks that were read. */
  def lexicalHit(head: String): BsonDocument = Doc(LexicalHit(head).filterNot(_ == "best").map(_ -> Doc.int(1))*)

  /** The number of the page that holds the words of the chunk `n` (a path) among the pages `starts` begin (a path):
    * the first that begins with it, or else the last that begins before it. */
  private def pageOf(starts: String, n: String): BsonValue = Doc("$let" -> Doc(
    "vars" -> Doc("first" -> op("$indexOfArray", Doc.text(starts), Doc.text(n))),
    "in" -> op("$cond", op("$gte", Doc.text("$$first"), Doc.int(0)), Doc.text("$$first"),
      op("$subtract", Doc("$size" -> Doc("$filter" -> Doc("input" -> Doc.text(starts), "cond" -> op("$lt", Doc.text("$$this"), Doc.text(n))))), Doc.int(1)))))

  /** The semantic leg: of the sources `filter` selects (those in scope with a publication the query may read), each
    * by its nearest chunk (among equals the first of the source), the nearest `window` in the order of their
    * distances, then of their sources. With `words`, each candidate also carries the score by words of that chunk:
    * 0 unless it holds every one of them. */
  def nearest(filter: BsonDocument, vector: Array[Float], window: Int, words: Vector[String]): Seq[BsonDocument] = {
    val scored = if (words.isEmpty) Nil else List(
      set("page", op("$concat", Doc.text("$pub.chunks.id"), Doc.text("/"), Doc("$toString" -> pageOf("$pub.chunks.starts", "$best.n")))),
      lookup(MongoRetrieval.Chunks, "page", "lexical", Some("n" -> "$best.n"), pieces ++ List(
        Doc("$match" -> Doc("$expr" -> op("$eq", Doc.text("$pieces.n"), Doc.text("$$n")), "pieces.words" -> Exists)),
        Doc("$project" -> Doc("score" -> op("$cond", op("$setIsSubset", Doc.texts(words), Doc.text("$pieces.words")), score(words), Doc.int(0)))))))
    Seq(
      Doc("$match" -> filter),
      set("pages", vectorPages),
      lookup(MongoRetrieval.Vectors, "pages", "best", None, List(
        unwind("$held"),
        Doc("$project" -> Doc("_id" -> Doc.int(0), "n" -> Doc.text("$held.n"), "d" -> distance(vector))),
        sort("d" -> 1, "n" -> 1), limit(1))),
      unwind("$best"),
      sort("best.d" -> 1, "_id" -> 1), limit(window)) ++ scored :+ keep(Published ++ Seq("best", "lexical"))
  }

  /** The lexical leg of a hybrid query: of the publications `filter` selects, the chunks that hold every word of
    * `words`, the best `window` by score, then source, then place in the source, each with its distance from
    * `vector`. */
  def matching(filter: BsonDocument, vector: Array[Float], window: Int, words: Vector[String]): Seq[BsonDocument] = Seq(
    Doc("$match" -> filter),
    set("pages", chunkPages("pub.chunks")),
    lookup(MongoRetrieval.Chunks, "pages", "found", None, holding(words) ++ List(sort("score" -> -1, "n" -> 1), limit(window))),
    unwind("$found"),
    sort("found.score" -> -1, "_id" -> 1, "found.n" -> 1), limit(window),
    set("page", op("$concat", Doc.text("$pub.job"), Doc.text("/"),
      Doc("$toString" -> op("$subtract", Doc.text("$found.n"), op("$mod", Doc.text("$found.n"), Doc.int(MongoRetrieval.PageVectors)))))),
    lookup(MongoRetrieval.Vectors, "page", "vector", Some("n" -> "$found.n"), List(
      unwind("$held"),
      Doc("$match" -> Doc("$expr" -> op("$eq", Doc.text("$held.n"), Doc.text("$$n")))),
      Doc("$project" -> Doc("_id" -> Doc.int(0), "d" -> distance(vector))))),
    keep(Published ++ Seq("found", "vector")))

  /** The pieces of the pages `pages` whose ordinals are among `ordinals`: the chunks of a page of hits. */
  def piecesOf(pages: Iterable[String], ordinals: Iterable[Int]): Seq[BsonDocument] = Seq(
    Doc("$match" -> keyed(pages)),
    Doc("$project" -> Doc("pieces" -> Doc("$filter" -> Doc("input" -> Doc.text("$pieces"), "cond" -> op("$in", Doc.text("$$this.n"), Doc.array(ordinals.map(Doc.int))))))))
  /** How many vectors the pages `pages` hold together. */
  def heldIn(pages: Iterable[String]): Seq[BsonDocument] = Seq(
    Doc("$match" -> keyed(pages)),
    Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "n" -> Doc("$sum" -> Doc("$size" -> Doc.text("$held"))))))

  /** The state of the index at `now` ([[MongoRetrieval.indexState]]): of the namespace's sources that are eligible,
    * not expired and allowed by their owners, how many there are, how many have their head published under `profile`
    * as a semantic query reads a publication, and of the rest how many have a job of the head under the profile that
    * a failed attempt returned. One answer, of one state. */
  def state(profile: String, now: String, allowance: Allowance): Seq[BsonDocument] = {
    val embedded = all(served(profile, allowance) :+ current)
    val counted = List(Doc("$count" -> Doc.text("n")))
    val returned = all(List(Doc("$nor" -> Doc.array(List(embedded))), Doc("job.profile" -> Doc.text(profile)), Doc("job.state" -> Doc.text(JobState.Queued.code)),
      Doc("job.attempts" -> Doc("$gt" -> Doc.int(0))), Doc("$expr" -> op("$eq", Doc.text("$job.epoch"), Doc.text("$epoch")))))
    Seq(
      Doc("$match" -> all(Vector(namespace, Doc("eligible" -> Doc.flag(true)), unexpired(now)) ++ allowed("owners", allowance))),
      keep(Seq("version", "epoch", "pub.profile", "pub.version", "pub.owners", "job.profile", "job.state", "job.attempts", "job.epoch")),
      Doc("$facet" -> Doc("sources" -> Doc.array(counted), "embedded" -> Doc.array(Doc("$match" -> embedded) :: counted), "failed" -> Doc.array(Doc("$match" -> returned) :: counted))))
  }
}
private[mongodb] object RetrievalQueries {
  private val Exists: BsonValue = Doc("$exists" -> Doc.flag(true))
  /** An operator of an expression over its arguments. */
  private def op(name: String, arguments: BsonValue*): BsonDocument = Doc(name -> Doc.array(arguments))
  /** What the page of a query by words keeps of a source's document, and of its best chunk: the version, the head's
    * id, and the chunks that were read (`head`, a path of the document: the head's own, or `indexed`). */
  private def LexicalHit(head: String): Seq[String] = Seq("version", "best") ++ (if (head == "head") Seq("head") else Seq("head.id", head))
  /** What a candidate of a semantic or hybrid query keeps of its source's publication. */
  private val Published: Seq[String] = Seq("pub.id", "pub.version", "pub.space", "pub.chunks")
}

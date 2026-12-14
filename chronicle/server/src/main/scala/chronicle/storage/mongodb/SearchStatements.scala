package chronicle.storage.mongodb

import chronicle.{Check, DomainError, ProducerSession, SearchPolicy, TagSearchPolicy}
import chronicle.api.{Chunk, Facet, SearchFilter}
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonString, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** A statement of the search index: an aggregation over a collection, which writes nothing, and how its answer is
  * read. */
private[mongodb] final case class SearchStatement[A](collection: Collection, pipeline: List[BsonDocument], answer: Vector[BsonDocument] => A) {
  /** The statement's answer in the unit's state. The server ends the statement after `within` (None: at the store's
    * bound of a statement), and the unit then fails `unit-too-long`. */
  def in(unit: ReadUnit, within: Option[FiniteDuration]): A = answer(collection.in(unit).aggregate(pipeline, within))
}

/** The statements of [[chronicle.SearchIndex]] and of the hints' published tags on this store. Each takes the corpus
  * inside the statement that ranks, counts or lists: the owners whose sessions the reader's corpus holds, the filter
  * and the scope stand in that one reading, before every limit and every count.
  *
  * '''What they read''' is what a publication's units wrote, in the collections that the publications declare: the
  * search entries and the vectors of the pieces ([[SearchDocs]]), the pieces ([[PieceDocs]]) and the scope documents
  * of the published sources ([[Published]]), which a read takes by their owner; and content's sources
  * ([[Sources]]). The search index writes none of them and declares no collection of its own.
  *
  * '''What is published.''' A search entry and a vector are of the corpus exactly when a run of the scope document of
  * their source holds their generation and their ordinal ([[SearchPublication]]). An entry of a staged generation, of
  * a replaced lineage or of a piece that a later version wrote again is in no run, whether or not a retirement has
  * removed it. A statement that begins at the entries joins each entry's scope document by the source's id and tests
  * the entry there ([[held]]); a statement that begins at the scope documents reads each run as a range of keys.
  *
  * '''A document that cannot be read''' fails the read `stored-row`: a scope document whose labels are of other
  * types or whose folds are not as many as its tags, an entry that holds a word without its count. */
private[mongodb] object SearchStatements {
  import SearchPublication.{Branch, Current, Folds, Generated, Metadata, Owner, Profile, Project, Retired, RunFrom, RunGeneration, RunUntil, Runs, Start}
  import SearchDocs.{Embedding, vectors, words}
  private val published: Collection = Published.collection

  private def path(name: String): BsonValue = Doc.text("$" + name)
  private def call(operator: String, arguments: BsonValue*): BsonDocument = Doc(operator -> Doc.array(arguments))
  private def stage(name: String, body: BsonValue): BsonDocument = Doc(name -> body)
  private def among(values: Iterable[String]): BsonDocument = Doc("$in" -> Doc.texts(values))
  private def conditional(test: BsonValue, holds: BsonValue, otherwise: BsonValue): BsonDocument = call("$cond", test, holds, otherwise)
  private def element(array: String, index: Int): BsonDocument = call("$arrayElemAt", path(array), Doc.int(index))
  private val Yes: BsonValue = Doc.int(1)
  private val No: BsonValue = Doc.int(0)
  private val One: BsonValue = Doc.long(1L)
  private val Nought: BsonValue = Doc.long(0L)
  /** How many documents reach it, as one document `n` of 64 bits; none where none does. */
  private val counted: BsonDocument = stage("$group", Doc("_id" -> BsonNull.VALUE, "n" -> Doc("$sum" -> One)))
  private def rows(collection: Collection, found: Vector[BsonDocument]): Vector[Stored] = found.map(Stored(collection.name, _))
  private def one(collection: Collection, found: Vector[BsonDocument]): Stored = found match {
    case Vector(only) => Stored(collection.name, only)
    case _ => throw DomainError("projection", "search projection missing")
  }
  /** The documents of a field that a `$facet` answered. */
  private def listed(row: Stored, field: String): Vector[Stored] = row.array(field).map {
    case document: BsonDocument => Stored(row.collection, document)
    case _ => throw MongoFailure.stored(row.collection, field)
  }
  private def total(row: Stored): Int = {
    val count = listed(row, "total").headOption.fold(0L)(_.long("n"))
    Check(count >= 0 && count.isValidInt, "projection", "invalid search count")
    count.toInt
  }
  private def id(row: Stored, field: String): UUID = SearchEntry.uuid(row.collection, field, row.text(field))

  /** The corpus of a read: the owners whose sessions the reader's corpus holds, the filter, and the sessions of the
    * scope (None: no scope). A time bound is its microsecond, as the filter's validation admitted it. */
  final case class Corpus(owners: Vector[String], filter: SearchFilter, scope: Option[Vector[UUID]]) {
    private def micros(bound: String): Long = SearchPolicy.microsecond(bound).getOrElse(throw DomainError("internal", "a time bound that the filter's validation admitted is not placed"))
    /** The filter as conditions on a scope document: the project and the branch exactly, the start between the bounds,
      * both inclusive (a document without a start passes neither), and each tag among the generation's or the
      * metadata's. */
    private[SearchStatements] val filtered: List[(String, BsonValue)] = List(
      filter.project.map(value => Project -> Doc.text(value)),
      filter.gitBranch.map(value => Branch -> Doc.text(value)),
      Option.when(filter.after.nonEmpty || filter.before.nonEmpty)(Start -> Doc((filter.after.map(bound => "$gte" -> Doc.long(micros(bound))).toList ++ filter.before.map(bound => "$lte" -> Doc.long(micros(bound))))*)),
      Option.when(filter.tags.nonEmpty)("$and" -> Doc.array(filter.tags.map(tag => call("$or", Doc(Generated -> Doc.text(tag)), Doc(Metadata -> Doc.text(tag))))))).flatten
    /** The scope as a condition on the field that holds a session's id. */
    private[SearchStatements] def scoped(field: String): List[(String, BsonValue)] = scope.map(ids => field -> among(ids.map(_.toString))).toList
    private[SearchStatements] val owned: (String, BsonValue) = Owner -> among(owners)
    /** The scope documents of the corpus, of which `more` holds as well. */
    private[SearchStatements] def documents(more: (String, BsonValue)*): BsonDocument = Doc((owned :: filtered ++ scoped("_id") ++ more)*)
    /** What narrows the owners' scope documents to the corpus's, as the first stages of a part of a `$facet`. */
    private[SearchStatements] def narrowing: List[BsonDocument] = if (filtered.isEmpty && scope.isEmpty) Nil else List(stage("$match", Doc((filtered ++ scoped("_id"))*)))
  }

  /** What a read asks of the reader's whole corpus, whatever its filter and scope: the profiles that its publications
    * were published under, and how many of them are not in a current format without being retired. */
  final case class Facts(profiles: Vector[String], stale: Long)
  private def typed(field: String, kind: String): BsonValue = call("$eq", Doc("$type" -> path(field)), Doc.text(kind))
  private def array(field: String): BsonValue = Doc("$isArray" -> path(field))
  private def size(field: String): BsonValue = Doc("$size" -> path(field))
  /** The facts of the scope documents that reach it, with the count of the documents that this store's switch does
    * not write: `mislabelled`, whose profile or flags are of another type, and `mistagged`, whose tags are no arrays
    * or, where the statement reads the folds (`folds`), whose folds are not as many as its tags. */
  private def facts(folds: Boolean): List[BsonDocument] = {
    val labelled = call("$and", typed(Profile, "string"), typed(Current, "bool"), typed(Retired, "bool"))
    val tagged = call("$and", array(Generated), array(Metadata))
    val even = conditional(call("$and", tagged, array(Folds)), call("$eq", size(Folds), call("$add", size(Generated), size(Metadata))), Doc.flag(false))
    List(stage("$group", Doc("_id" -> BsonNull.VALUE, "profiles" -> Doc("$addToSet" -> path(Profile)),
      "stale" -> Doc("$sum" -> conditional(call("$or", path(Current), path(Retired)), Nought, One)),
      "mislabelled" -> Doc("$sum" -> conditional(labelled, Nought, One)),
      "mistagged" -> Doc("$sum" -> conditional(if (folds) even else tagged, Nought, One)))))
  }
  private def facts(found: Vector[Stored]): Facts = found.headOption.fold(Facts(Vector.empty, 0L)) { row =>
    if (row.long("mislabelled") != 0L) throw MongoFailure.stored(published.name, Profile)
    if (row.long("mistagged") != 0L) throw MongoFailure.stored(published.name, Folds)
    Facts(row.texts("profiles"), row.long("stale"))
  }
  /** What a statement over the owners' scope documents reads of each, before its parts. */
  private def taken(fields: String*): BsonDocument = stage("$project", Doc(fields.map(_ -> Yes)*))
  /** The [[Facts]] of the owners' corpus, by a statement of its own. */
  def facts(owners: Vector[String]): SearchStatement[Facts] =
    SearchStatement(published, List(stage("$match", Doc(Owner -> among(owners))), taken(Profile, Current, Retired, Generated, Metadata)) ++ facts(folds = false), found => facts(rows(published, found)))

  // The lexical leg.

  /** The words of a text by which the read asks how many entries hold each, at the most: the choice of the word that
    * the index is read by costs a statement a word, and a text of more words is rare. */
  val ProbedWords = 8
  /** The entries that hold a word are counted up to this many: an exact count of a frequent word costs four to ten
    * times the capped one and changes the choice only among words that this many entries hold. */
  val ProbedEntries = 100000
  /** How many entries of `owners` hold `word`, counted off the index alone and up to [[ProbedEntries]]. The server
    * reads the words' index by the first word it is asked for, so a read of several words asks this of each and puts
    * the rarest first. It changes what a read costs and no answer. */
  def probe(owners: Vector[String], word: String): SearchStatement[Long] = SearchStatement(words,
    List(stage("$match", Doc(SearchEntry.Owner -> among(owners), SearchEntry.Words -> Doc.text(word))), stage("$limit", Doc.int(ProbedEntries)), counted),
    found => found.headOption.fold(0L)(Stored(words.name, _).long("n")))

  /** The lexical score of an entry for `needles`: the sum of their counts. Null where the entry lacks the count of
    * one of them. */
  private def score(needles: Vector[String]): BsonValue =
    Doc("$add" -> Doc.array(needles.map(word => Doc("$getField" -> Doc("field" -> Doc("$literal" -> Doc.text(word)), "input" -> path(SearchEntry.Counts))))))
  /** Whether a statement answered no score of an entry: the entry holds a word without its count. */
  private def unscored(row: Stored): Boolean = { val score = row.document.get("score"); score == null || score.isNull }
  /** Whether a run of `runs` holds the entry of that generation and ordinal. */
  private def held(runs: BsonValue, generation: BsonValue, ordinal: BsonValue): BsonDocument = Doc("$anyElementTrue" -> Doc.array(List(Doc("$map" -> Doc(
    "input" -> runs, "as" -> Doc.text("run"), "in" -> call("$and", call("$eq", Doc.text("$$run." + RunGeneration), generation), call("$lte", Doc.text("$$run." + RunFrom), ordinal), call("$lt", ordinal, Doc.text("$$run." + RunUntil))))))))
  // Imported NULL rank sorts last, not at the membership ordinal. Ordinary rows have no separate rank field.
  private val Rank = SearchDocs.Rank
  private val Tie = "tie"
  private val HasVector = SearchDocs.HasVector
  private def ranked: BsonValue = conditional(typed(Rank, "missing"), Doc("$toLong" -> path(SearchEntry.Ordinal)),
    Doc("$toLong" -> call("$ifNull", path(Rank), Doc.long(Int.MaxValue.toLong + 1L))))
  /** The entries of the corpus that hold every word of `ordered`, each with its lexical score for them and the
    * publication of its session (`p`). The index is read by the first word; the other words and the scope are asked
    * of each entry that holds it, and the filter of the entry's scope document, which is joined once an entry: two
    * entries of one source and generation can differ in being held. */
  private def matching(corpus: Corpus, ordered: Vector[String]): List[BsonDocument] = List(
    stage("$match", Doc(((corpus.owned :: (SearchEntry.Words -> Doc("$all" -> Doc.texts(ordered))) :: corpus.scoped(SearchEntry.Source)))*)),
    stage("$project", Doc(SearchEntry.Source -> Yes, SearchEntry.Generation -> Yes, SearchEntry.Ordinal -> Yes, SearchEntry.Id -> Yes,
      Rank -> ranked, HasVector -> Yes, "score" -> score(ordered))),
    stage("$lookup", Doc("from" -> Doc.text(published.name), "localField" -> Doc.text(SearchEntry.Source), "foreignField" -> Doc.text("_id"), "as" -> Doc.text("p"),
      "pipeline" -> Doc.array((if (corpus.filtered.isEmpty) Nil else List(stage("$match", Doc(corpus.filtered*)))) :+ stage("$project", Doc((("_id" -> No) :: (Runs -> Yes) :: SearchPublication.shown.map(_ -> Yes))*))))),
    stage("$unwind", Doc.text("$p")),
    stage("$match", Doc("$expr" -> held(path("p." + Runs), path(SearchEntry.Generation), path(SearchEntry.Ordinal)))))

  /** A piece that represents its session in a page: the session's publication, the piece's key and its chunk's id,
    * and its score. */
  final case class Found(publication: SearchPublication, key: String, piece: UUID, score: Double)
  /** A page of a search: the count of the sessions found, and the page's hits in their order. */
  final case class Page(total: Int, hits: Vector[Found])

  /** A lexical search for a text with words: every session of the corpus with an entry that holds every word of
    * `ordered` (the words that differ, the one the index is read by first), by its best entry, of equal ones the one
    * of the lowest ordinal; the count is of them all, and the page is cut in the statement, in the port's order: the
    * score descending, then the session's id, whose text orders as its bytes. No candidate bound. */
  def lexical(corpus: Corpus, ordered: Vector[String], offset: Int, limit: Int): SearchStatement[Page] = {
    val shown = SearchPublication.shown.map(field => field -> path("p." + field))
    val pipeline = matching(corpus, ordered) ++ List(
      stage("$group", Doc("_id" -> path(SearchEntry.Source),
        "best" -> Doc("$top" -> Doc("sortBy" -> Doc("score" -> Doc.int(-1), Rank -> Yes, SearchEntry.Id -> Yes, "_id" -> Yes),
          "output" -> Doc.array(List(path("score"), path(Rank), path("_id"), path(SearchEntry.Id))))),
        "p" -> Doc("$first" -> Doc(shown*)), "unscored" -> Doc("$sum" -> conditional(call("$eq", path("score"), BsonNull.VALUE), One, Nought)))),
      stage("$set", Doc("score" -> element("best", 0))),
      stage("$facet", Doc("total" -> Doc.array(List(counted)),
        "unscored" -> Doc.array(List(stage("$match", Doc("unscored" -> Doc("$gt" -> Nought))), stage("$limit", Doc.int(1)), stage("$project", Doc("_id" -> Yes)))),
        "page" -> Doc.array(List(stage("$sort", Doc("score" -> Doc.int(-1), "_id" -> Yes)), stage("$skip", Doc.int(offset)), stage("$limit", Doc.int(limit)),
          stage("$project", Doc((shown ++ List("key" -> element("best", 2), "piece" -> element("best", 3), "score" -> Doc("$toDouble" -> path("score"))))*)))))))
    SearchStatement(words, pipeline, { found =>
      val row = one(words, found)
      if (listed(row, "unscored").nonEmpty) throw MongoFailure.stored(words.name, SearchEntry.Counts)
      Page(total(row), listed(row, "page").map(hit => Found(SearchPublication.of(Stored(published.name, hit.document)), hit.text("key"), id(hit, "piece"), hit.double("score"))))
    })
  }

  /** A lexical search for the empty text, which every piece matches with the score 0: the sessions of the corpus
    * that have a piece, by their ids, with their count; each by its piece of the lowest ordinal, whose key the
    * answer holds (the chunk's id is [[ids]]'). */
  def listing(corpus: Corpus, offset: Int, limit: Int): SearchStatement[(Int, Vector[(SearchPublication, String)])] = {
    val lowest = Doc("$first" -> Doc("$sortArray" -> Doc("input" -> path(Runs), "sortBy" -> Doc(RunFrom -> Yes))))
    val pipeline = List(
      stage("$match", corpus.documents(Runs + ".0" -> Doc("$exists" -> Doc.flag(true)))),
      stage("$facet", Doc("total" -> Doc.array(List(counted)), "page" -> Doc.array(List(
        stage("$sort", Doc("_id" -> Yes)), stage("$skip", Doc.int(offset)), stage("$limit", Doc.int(limit)),
        stage("$project", Doc((SearchPublication.shown.map(_ -> Yes) :+ ("first" -> lowest))*)),
        stage("$project", Doc((SearchPublication.shown.map(_ -> Yes) ++ List("g" -> path("first." + RunGeneration), "lo" -> path("first." + RunFrom)))*)))))))
    SearchStatement(published, pipeline, { found =>
      val row = one(published, found)
      total(row) -> listed(row, "page").map { hit =>
        val lowest = hit.int("lo")
        if (lowest < 0) throw MongoFailure.stored(published.name, Runs)
        SearchPublication.of(hit) -> PieceDocs.key(id(hit, "g"), lowest)
      }
    })
  }

  /** The documents under `keys`, each as `projection` shows it. */
  private def keyed(keys: Iterable[String], projection: BsonDocument): List[BsonDocument] = List(stage("$match", Doc("_id" -> among(keys))), stage("$project", projection))
  /** The chunks' ids of the entries under `keys`, each entry that there is. */
  def ids(keys: Vector[String]): SearchStatement[Map[String, UUID]] =
    SearchStatement(words, keyed(keys, Doc(SearchEntry.Id -> Yes)), found => rows(words, found).map(row => row.id -> id(row, SearchEntry.Id)).toMap)
  /** References absent from the legacy words, projected from the already selected membership keys. */
  def memberIds(keys: Vector[String]): SearchStatement[Map[String, UUID]] = SearchStatement(PieceDocs.collection,
    keyed(keys, Doc(SearchEntry.Id -> PieceDocs.chunkIdText)), found => rows(PieceDocs.collection, found).map(row => row.id -> id(row, SearchEntry.Id)).toMap)
  /** The publications of `sessions`, each that has a scope document. */
  def publications(sessions: Vector[UUID]): SearchStatement[Map[UUID, SearchPublication]] = SearchStatement(published,
    keyed(sessions.map(_.toString), Doc(SearchPublication.shown.map(_ -> Yes)*)), found => rows(published, found).map(SearchPublication.of).map(of => of.source -> of).toMap)

  // The semantic leg, and what a hybrid search adds to it.

  /** A piece that a leg of a ranked search found: its session, its key and its ordinal. */
  final case class Place(rank: Long, tie: String)
  object Place { given Ordering[Place] = Ordering.by(place => (place.rank, place.tie)) }
  final case class Candidate(session: UUID, key: String, ordinal: Place)
  /** The similarity that a statement answered as `s`, a zero without its sign. */
  private def similarity(row: Stored): Double = row.double("s") + 0.0
  /** The digits that a piece's key holds its ordinal in. */
  private val OrdinalDigits: Int = { val any = new UUID(0L, 0L); PieceDocs.key(any, 0).length - any.toString.length - Keys.Separator.length }
  /** A key's place for a number: its digits, zero-padded as [[Keys.number]] pads an ordinal. */
  private def padded(number: BsonValue): BsonDocument = {
    val text = Doc("$toString" -> number)
    call("$substrCP", call("$concat", Doc.text("0" * OrdinalDigits), text), Doc("$strLenCP" -> text), Doc.int(OrdinalDigits))
  }
  /** The semantic leg: the `size` pieces of the corpus nearest to `wanted`, each with its cosine similarity, the
    * nearest first, pieces of one similarity by session and ordinal. Exact: the statement goes from the corpus's
    * scope documents to the vectors of each of their runs, the keys from the run's first ordinal to below its end,
    * which the vectors' own index answers, and compares every one of them, so the window is complete or the
    * statement fails; a filter and a scope cut what it compares. */
  def window(corpus: Corpus, wanted: Array[Float], size: Int): SearchStatement[Vector[(Candidate, Double)]] = {
    def keyOf(ordinal: BsonValue): BsonDocument = call("$concat", path(Runs + "." + RunGeneration), Doc.text(Keys.Separator), padded(ordinal))
    val pipeline = List(
      stage("$match", corpus.documents()), stage("$project", Doc(Runs -> Yes)), stage("$unwind", path(Runs)),
      stage("$set", Doc("from" -> keyOf(path(Runs + "." + RunFrom)), "until" -> keyOf(path(Runs + "." + RunUntil)))),
      stage("$lookup", Doc("from" -> Doc.text(vectors.name), "let" -> Doc("from" -> path("from"), "until" -> path("until")), "as" -> Doc.text("e"), "pipeline" -> Doc.array(List(
        stage("$match", Doc("$expr" -> call("$and", call("$gte", path("_id"), Doc.text("$$from")), call("$lt", path("_id"), Doc.text("$$until"))))),
        stage("$project", Doc(Rank -> ranked, Tie -> call("$ifNull", path(SearchEntry.Id), path("_id")),
          "s" -> call("$similarityCosine", path(Embedding), Doc.vector(wanted)))))))),
      stage("$unwind", Doc.text("$e")),
      stage("$sort", Doc("e.s" -> Doc.int(-1), "_id" -> Yes, "e." + Rank -> Yes, "e." + Tie -> Yes)), stage("$limit", Doc.int(size)),
      stage("$project", Doc("key" -> path("e._id"), Rank -> path("e." + Rank), Tie -> path("e." + Tie), "s" -> path("e.s"))))
    SearchStatement(published, pipeline, found => rows(published, found).map(row => Candidate(id(row, "_id"), row.text("key"), Place(row.long(Rank), row.text(Tie))) -> similarity(row)))
  }
  /** The lexical leg of a hybrid search: the `size` entries of the corpus that hold every word of `ordered` and
    * match best, by their lexical scores and then by session and ordinal. */
  def leg(corpus: Corpus, ordered: Vector[String], size: Int): SearchStatement[Vector[(Candidate, Double)]] = SearchStatement(words,
    matching(corpus, ordered) ++ List(stage("$match", Doc(HasVector -> Doc("$ne" -> Doc.flag(false)))),
      stage("$sort", Doc("score" -> Doc.int(-1), SearchEntry.Source -> Yes, Rank -> Yes, SearchEntry.Id -> Yes)), stage("$limit", Doc.int(size)),
      stage("$project", Doc(SearchEntry.Source -> Yes, Rank -> Yes, SearchEntry.Id -> Yes, "score" -> Doc("$toDouble" -> path("score"))))),
    found => rows(words, found).map { row =>
      if (unscored(row)) throw MongoFailure.stored(words.name, SearchEntry.Counts)
      Candidate(id(row, SearchEntry.Source), row.id, Place(row.long(Rank), id(row, SearchEntry.Id).toString)) -> row.double("score")
    })
  /** The cosine similarity to `wanted` of the vectors under `keys`, each that there is. */
  def similarities(keys: Vector[String], wanted: Array[Float]): SearchStatement[Map[String, Double]] = SearchStatement(vectors,
    keyed(keys, Doc("s" -> call("$similarityCosine", path(Embedding), Doc.vector(wanted)))), found => rows(vectors, found).map(row => row.id -> similarity(row)).toMap)
  /** Of the entries under `keys`, each that there is: its lexical score for `needles` where it holds every one of
    * them, None where it does not. */
  def scores(keys: Vector[String], needles: Vector[String]): SearchStatement[Map[String, Option[Double]]] = SearchStatement(words,
    keyed(keys, Doc("holds" -> call("$setIsSubset", Doc.texts(needles), path(SearchEntry.Words)), "score" -> Doc("$toDouble" -> score(needles)))),
    found => rows(words, found).map { row =>
      row.id -> Option.when(row.flag("holds")) {
        if (unscored(row)) throw MongoFailure.stored(words.name, SearchEntry.Counts)
        row.double("score")
      }
    }.toMap)

  // Facets, the tag catalog, and the hints' published tags.

  private def facet(row: Stored): Facet = Facet(row.id, TagSearchPolicy.count(row.long("n")))
  /** The three fields of `facets` over the corpus, each its `most` values of the highest counts, by count
    * descending and then by value, with the [[Facts]] of the owners' whole corpus. A count is of sessions: a scope
    * document is a session and holds a tag once. */
  def facets(corpus: Corpus, most: Int): SearchStatement[(Vector[List[Facet]], Facts)] = {
    val highest = List(stage("$sort", Doc("n" -> Doc.int(-1), "_id" -> Yes)), stage("$limit", Doc.int(most)))
    def values(field: String): BsonValue = Doc.array(corpus.narrowing ++ List(stage("$match", Doc(field -> Doc("$ne" -> BsonNull.VALUE))),
      stage("$group", Doc("_id" -> path(field), "n" -> Doc("$sum" -> One)))) ++ highest)
    val tags = Doc.array(corpus.narrowing ++ List(stage("$project", Doc("tag" -> call("$concatArrays", path(Generated), path(Metadata)))), stage("$unwind", Doc.text("$tag")),
      stage("$group", Doc("_id" -> path("tag"), "n" -> Doc("$sum" -> One)))) ++ highest)
    val pipeline = List(stage("$match", Doc(corpus.owned)), taken(Profile, Current, Retired, Project, Branch, Start, Generated, Metadata),
      stage("$facet", Doc("facts" -> Doc.array(facts(folds = false)), "projects" -> values(Project), "branches" -> values(Branch), "tags" -> tags)))
    SearchStatement(published, pipeline, { found =>
      val row = one(published, found)
      val known = facts(listed(row, "facts"))
      Vector("projects", "branches", "tags").map(listed(row, _).toList.map(facet)) -> known
    })
  }
  /** A page of the tag catalog over the corpus: the tags whose fold holds `needle`, the fold of the query, after
    * `after`, the first `limit` in the order of their bytes, which is the order of their code points, each with the
    * count of the sessions that have it; with the [[Facts]] of the owners' whole corpus. A fold and a needle are
    * well-formed, so the place of the needle's bytes is the place of its code points. The empty needle asks no fold. */
  def tags(corpus: Corpus, needle: String, after: Option[String], limit: Int): SearchStatement[(List[Facet], Facts)] = {
    val asked = List(Option.when(needle.nonEmpty)(call("$gte", call("$indexOfBytes", element("pair", 1), Doc("$literal" -> Doc.text(needle))), Doc.int(0))),
      after.map(tag => call("$gt", element("pair", 0), Doc("$literal" -> Doc.text(tag))))).flatten
    val page = corpus.narrowing ++ List(stage("$project", Doc("pair" -> Doc("$zip" -> Doc("inputs" -> Doc.array(List(call("$concatArrays", path(Generated), path(Metadata)), path(Folds))))))),
      stage("$unwind", Doc.text("$pair"))) ++ (if (asked.isEmpty) Nil else List(stage("$match", Doc("$expr" -> Doc("$and" -> Doc.array(asked)))))) ++
      List(stage("$group", Doc("_id" -> element("pair", 0), "n" -> Doc("$sum" -> One))), stage("$sort", Doc("_id" -> Yes)), stage("$limit", Doc.int(limit)))
    val pipeline = List(stage("$match", Doc(corpus.owned)), taken(Profile, Current, Retired, Project, Branch, Start, Generated, Metadata, Folds),
      stage("$facet", Doc("facts" -> Doc.array(facts(folds = true)), "page" -> Doc.array(page))))
    SearchStatement(published, pipeline, { found =>
      val row = one(published, found)
      val known = facts(listed(row, "facts"))
      listed(row, "page").toList.map(facet) -> known
    })
  }
  /** The published generations' own tags of the owners' sources whose fold begins with `prefix`, a folded text: the
    * `limit` first that are 1 to `bytes` bytes long, by their folds and then by themselves, and whether another was
    * left out for its size; with the [[Facts]] of the owners' corpus. What the expression hints offer beside a head's
    * own tags. */
  def generated(owners: Vector[String], prefix: String, bytes: Int, limit: Int): SearchStatement[(Vector[String], Boolean, Facts)] = {
    val length = Doc("$strLenBytes" -> path("_id"))
    val fits = call("$and", call("$gte", length, Doc.int(1)), call("$lte", length, Doc.int(bytes)))
    val first = Doc("$topN" -> Doc("n" -> Doc.int(limit), "sortBy" -> Doc("unfit" -> Yes, "fold" -> Yes, "_id" -> Yes), "output" -> conditional(path("unfit"), BsonNull.VALUE, path("_id"))))
    val found = List(
      stage("$project", Doc("pair" -> Doc("$zip" -> Doc("inputs" -> Doc.array(List(path(Generated), call("$slice", path(Folds), size(Generated)))))))),
      stage("$unwind", Doc.text("$pair")),
      stage("$match", Doc("$expr" -> call("$eq", call("$indexOfBytes", element("pair", 1), Doc("$literal" -> Doc.text(prefix))), Doc.int(0)))),
      stage("$group", Doc("_id" -> element("pair", 0), "fold" -> Doc("$first" -> element("pair", 1)))),
      stage("$set", Doc("unfit" -> Doc("$not" -> Doc.array(List(fits))))),
      stage("$group", Doc("_id" -> BsonNull.VALUE, "omitted" -> Doc("$max" -> path("unfit")), "first" -> first)))
    val pipeline = List(stage("$match", Doc(Owner -> among(owners))), taken(Profile, Current, Retired, Generated, Metadata, Folds),
      stage("$facet", Doc("facts" -> Doc.array(facts(folds = true)), "tags" -> Doc.array(found))))
    SearchStatement(published, pipeline, { answered =>
      val row = one(published, answered)
      val known = facts(listed(row, "facts"))
      listed(row, "tags").headOption.fold((Vector.empty[String], false, known)) { tags =>
        (tags.array("first").collect { case tag: BsonString => tag.getValue }, tags.flag("omitted"), known)
      }
    })
  }

  // The sources of an owner: whether there is one, and those that a scope names by a producer's id.

  /** The sources of `owners` that were not removed. */
  private def owned(owners: Vector[String], more: (String, BsonValue)*): BsonDocument = stage("$match", Doc((List[(String, BsonValue)]("owner" -> among(owners), "tombstone" -> Doc.flag(false)) ++ more)*))
  /** Whether one of `owners` has a source, by the index of an owner's source keys. */
  def owning(owners: Vector[String]): SearchStatement[Boolean] =
    SearchStatement(Sources.collection, List(owned(owners), stage("$limit", Doc.int(1)), stage("$project", Doc("_id" -> Yes))), _.nonEmpty)
  /** The sources of `owners` whose identity carries one of `producers` as its producer's session id, published or
    * not, at most `most` of them, by the index of an owner's producers: each with the id it carries. */
  def carrying(owners: Vector[String], producers: List[String], most: Int): SearchStatement[Vector[(String, ProducerSession)]] = SearchStatement(Sources.collection,
    List(owned(owners, "producer" -> among(producers)), stage("$limit", Doc.int(most))),
    _.map(Sources.source).map(source => source.producer -> ProducerSession(source.id, source.owner, source.subagent)))

  // The rows of a page's hits: the pieces under their keys, by the projections and the readers of the pieces' own
  // documents ([[PieceDocs]]).

  private def pieces(unit: ReadUnit, keys: Vector[String], fields: Bson, within: Option[FiniteDuration]): Vector[Stored] =
    PieceDocs.collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", keys.asJava)).projected(fields), within)).map(Stored(PieceDocs.collection.name, _))
  /** What the rows `{"value"}` of the pieces under `keys` cost a read, each piece that there is, by a statement that
    * fetches no chunk. `within`: the statement's own time bound. */
  def costs(unit: ReadUnit, keys: Vector[String], within: Option[FiniteDuration]): Map[String, Long] = pieces(unit, keys, PieceDocs.costFields, within).map(row => row.id -> PieceDocs.cost(row)).toMap
  /** The chunks of the pieces under `keys`, each piece that there is. */
  def chunks(unit: ReadUnit, keys: Vector[String], within: Option[FiniteDuration]): Map[String, Chunk] = pieces(unit, keys, PieceDocs.chunkFields, within).map(row => row.id -> PieceDocs.chunk(row)).toMap
}

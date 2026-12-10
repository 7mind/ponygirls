package ponygirls.retrieval.mongodb

import org.bson.{BSONException, BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Reads, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexDoc, LexicalRule}
import scala.collection.mutable
import scala.concurrent.duration.*

/** Project only selection metadata, piece identities, postings and vectors, in the caller's snapshot. */
private[mongodb] final class RankingScan(index: MongoRetrieval, unit: ReadUnit, views: RetrievalViews,
  scope: RetrievalScope, time: ReadDeadline.Running) {
  import MongoRetrieval.{AdmissionAccounts, Chunks, Sources, Vectors}
  import RankingScan.*
  import RetrievalScopePlan.{keep, matching}

  private val budget = new SearchBudget(index.searchLimits)
  private val queries = index.queries
  private val sources = unit.in(Sources)
  private val plan = scopePlan(scope)
  private def scopePlan(selection: RetrievalScope): RetrievalScopePlan =
    new RetrievalScopePlan(queries, index.ns, selection.copy(among = None), index.searchLimits.scopeCommandBytes, () => within(), key =>
      first(unit.in(AdmissionAccounts), Query.id(key).projected(Doc("_id" -> Doc.int(1)))).nonEmpty)
  def checkScope(selection: RetrievalScope): Unit = time.run { scopePlan(selection); () }

  private def within(): Option[FiniteDuration] = time.remainingNanos.map { nanos =>
    // maxTimeMS has millisecond granularity; zero would remove the caller's server bound.
    val left = nanos.nanos
    if (left < 1.milli) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    left.min(unit.statementLimit)
  }
  private def first(from: Reads, query: Query): Option[BsonDocument] = {
    val found = time.run(from.first(query.copy(within = within())))
    found.foreach(budget.account)
    found
  }
  private def fetch(from: Reads, rows: Seq[BsonDocument]): Vector[BsonDocument] =
    budget.fetchRank(from, rows)(pipeline => time.run(from.aggregate(pipeline, within())))

  def checkRule(): Unit = { MongoRetrieval.checkRuleWith(unit, index.namespace, index.ns)(first); () }

  def selected(publications: Boolean, only: Option[RetrievalProfile], attributes: Set[AttributeKey], order: SourceOrder): Iterator[(Stored, Selected)] = {
    val field = if (publications) "pub" else "head"
    val owners = if (publications) "pub.owners" else "owners"
    val identity = if (publications) Vector("pub.id", "pub.version", "pub.job", "pub.profile", "pub.space", "pub.chunks") else Vector("head", "version")
    val preferences = index.preferences.toVector.flatMap(consent(_, owners))
    val fixed = Vector(Doc(s"$field.id" -> Exists)) ++ only.toVector.flatMap(p =>
      Vector(Doc("pub.profile" -> Doc.text(p.id)), Doc("pub.space" -> Doc.text(p.space.id))))
    val fields = identity ++ plan.localFields ++ (if (index.controlsIndexing) Vector("consent", "ownerCount") else Vector.empty)
    val projection = Doc(fields.distinct.map(_ -> Doc.int(1))*)
    if (attributes.nonEmpty && !plan.localFields.contains("attributes")) {
      projection.append("attributes", Doc("$filter" -> Doc("input" -> Doc.text("$attributes"),
        "cond" -> op("$in", Doc.text("$$this.k"), Doc.texts(attributes.map(_.value))))))
    }
    val runs = scope.among match {
      case None => Iterator.single(Vector.empty[BsonDocument])
      case Some(ids) => views.runs(ids.values.iterator.map(Keys.source(index.ns, _)).toVector.sorted).iterator
        .map(keys => Vector(queries.keyed(keys)))
    }
    runs.flatMap { run =>
      Iterator.unfold(Option.empty[String]) { after =>
        val seek = after.toVector.map(key => Doc("_id" -> Doc("$gt" -> Doc.text(key))))
        val predicate = plan.pipeline(fixed ++ run ++ seek)
        // Keep the seek sort compact even for large source documents and pipelines with admission joins.
        val keys = fetch(sources, predicate ++ Vector(keep("_id"), Doc("$sort" -> queries.byKey),
          Doc("$limit" -> Doc.int(RetrievalViews.ScopeKeysPerRead)))).map(Stored(Sources, _).id)
        keys.lastOption.map { last =>
          val rows = fetch(sources, Vector(matching(queries.keyed(keys))) ++ preferences :+ Doc("$project" -> projection))
            .map(Stored(Sources, _)).map(row => row.id -> row).toMap
          val page = keys.map(key => rows.getOrElse(key, throw MongoFailure.stored(Sources, "_id")))
          page -> Some(last)
        }
      }.flatten
    }.flatMap { row =>
      time.check()
      Option.when(plan.accepts(row) && index.preferences.forall(allows(row, _))) {
        val id = Keys.id(index.ns, row.id)
        val selected = if (publications) {
          val pub = row.nested("pub")
          val pin = pub.text("id")
          val publication = Publication(pin, pub.text("job"), pub.text("profile"), pub.text("space"))
          Selected(id, order.key(id), pub.text("version"), Some(publication), Head.of(pub.nested("chunks")))
        } else Selected(id, order.key(id), row.text("version"), None, Head.of(row.nested("head")))
        row -> selected
      }
    }
  }

  /** A lookup returns one scalar summary, not an array of owners. No owner keys are sent to the server. */
  private def consent(documents: PreferenceDocuments, owners: String): Vector[BsonDocument] = {
    def flag(field: String): BsonValue = op("$in", Doc("$type" -> Doc.text(field)), Doc.texts(Vector("bool", "null")))
    val valid = op("$and", flag("$choice"), flag("$override"),
      op("$eq", Doc("$type" -> Doc.text("$epoch")), Doc.text("long")), op("$gte", Doc.text("$epoch"), Doc.long(0L)))
    val enabled = Doc("$ifNull" -> Doc.array(Vector(Doc.text("$override"), Doc.text("$choice"), Doc.flag(documents.defaultEnabled))))
    val summary = Doc("$group" -> Doc("_id" -> BsonNull.VALUE,
      "allowed" -> Doc("$sum" -> op("$cond", op("$eq", enabled, Doc.flag(true)), Doc.long(1L), Doc.long(0L))),
      "held" -> Doc("$sum" -> Doc.long(1L)),
      "bad" -> Doc("$sum" -> op("$cond", valid, Doc.long(0L), Doc.long(1L)))))
    Vector(Doc("$lookup" -> Doc("from" -> Doc.text(documents.collection), "localField" -> Doc.text(owners),
      "foreignField" -> Doc.text("_id"), "pipeline" -> Doc.array(Vector(summary)), "as" -> Doc.text("consent"))),
      Doc("$set" -> Doc("ownerCount" -> Doc("$size" -> Doc.text(s"$$$owners")))))
  }
  private def allows(row: Stored, documents: PreferenceDocuments): Boolean = {
    val own = row.int("ownerCount")
    val summary = Fields.documents(row, "consent").headOption
    if (summary.exists(_.long("bad") != 0L)) throw MongoFailure.stored(documents.collection, "indexing preference")
    own > 0 && summary.fold(documents.defaultEnabled) { decisions =>
      val required = if (documents.defaultEnabled) decisions.long("held") else own.toLong
      decisions.long("allowed") == required
    }
  }

  /** Chunk slices are contiguous in manifest order, including across BSON batches. Decode the posting stream
    * only when a caller needs this piece's full plan. The identity is kept separately from the posting slices. */
  def pieces(head: Head, analysis: Boolean)(visit: (Int, String, () => LexDoc) => Unit): Unit = {
    val fields = Vector("pieces.n", "pieces.id") ++ Option.when(analysis)(s"pieces.${LexicalPages.Analysis}")
    var ordinal = -1
    var id = Option.empty[String]
    val parts = mutable.ArrayBuffer.empty[Stored]
    def stored(): Nothing = throw MongoFailure.stored(Chunks, "pieces")
    def finish(): Unit = id.foreach { key =>
      time.check()
      lazy val decoded = if (analysis) LexicalPages.analysis(LexicalPages.slices(parts.iterator, LexicalPages.Analysis)) else EmptyDoc
      visit(ordinal, key, () => decoded)
      parts.clear()
    }
    pages(Chunks, head.pages, fields, allowMissing = false).foreach { page =>
      Fields.documents(page, "pieces").foreach { piece =>
        time.check()
        val n = piece.int("n")
        if (piece.document.containsKey("id")) {
          finish()
          if (n != ordinal + 1 || n >= head.count) stored()
          ordinal = n
          id = Some(piece.text("id"))
        } else if (id.isEmpty || n != ordinal) stored()
        if (analysis && piece.document.containsKey(LexicalPages.Analysis)) parts += piece
      }
    }
    finish()
    if (ordinal + 1 != head.count) stored()
  }

  /** A dense array indexed by manifest ordinal. No qualifying universe is inferred from the vector pages. */
  def distances(selected: Selected, wanted: Array[Double]): Array[Double] = {
    val publication = selected.publication.getOrElse(throw new IllegalStateException("vector scan without a publication"))
    val distances = Array.fill(selected.head.count)(Double.NaN)
    val keys = Keys.vectorPages(publication.job, selected.head.count)
    pages(Vectors, keys, Vector("held.n", "held.v"), allowMissing = true).foreach { page =>
      val held = Fields.documents(page, "held")
      held.foreach { vector =>
        time.check()
        val n = vector.int("n")
        if (n < 0 || n >= distances.length || Keys.vectorPage(publication.job, Keys.firstOf(n)) != page.id || !distances(n).isNaN)
          throw MongoFailure.stored(Vectors, "held.n")
        distance(vector, wanted).foreach(d => distances(n) = d)
      }
    }
    distances
  }

  private def pages(collection: String, keys: Vector[String], fields: Vector[String], allowMissing: Boolean): Iterator[Stored] = {
    val from = unit.in(collection)
    keys.grouped(RetrievalViews.SearchPagesPerRead).flatMap { batch =>
      val found = fetch(from, Vector(matching(queries.keyed(batch)), keep(fields*))).iterator.map(Stored(collection, _)).map(p => p.id -> p).toMap
      batch.iterator.flatMap { key =>
        val page = found.get(key)
        if (page.isEmpty && !allowMissing) throw MongoFailure.stored(collection, "_id")
        page
      }
    }
  }
}

private[mongodb] object RankingScan {
  final case class Publication(id: String, job: String, profile: String, space: String) {
    def compatible(active: RetrievalProfile): Boolean = profile == active.id && space == active.space.id
  }
  final case class Selected(id: String, key: String, version: String, publication: Option[Publication], head: Head) {
    def pin: Option[String] = publication.map(_.id)
  }

  private val Exists = Doc("$exists" -> Doc.flag(true))
  private lazy val EmptyDoc = LexDoc(LexicalRule.id, Vector.empty)
  private def op(name: String, args: BsonValue*): BsonDocument = Doc(name -> Doc.array(args))

  /** Widen the actual stored binary32 components before multiplying or summing. Even the square of a finite
    * Float and the square of its smallest nonzero magnitude fit in Double. */
  def normal(vector: Array[Float]): Option[Array[Double]] = {
    val values = vector.map(_.toDouble)
    val squared = values.iterator.map(v => v * v).sum
    Option.when(squared > 0.0 && squared.isFinite) {
      val norm = math.sqrt(squared)
      values.map(_ / norm)
    }
  }
  private def distance(row: Stored, wanted: Array[Double]): Option[Double] = {
    val stored = try Some(row.vector("v")) catch {
      case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => None
      case _: BSONException | _: IllegalArgumentException => None
    }
    stored.filter(_.length == wanted.length).flatMap(normal).map { unit =>
      var (i, dot) = (0, 0.0)
      while (i < unit.length) { dot += unit(i) * wanted(i); i += 1 }
      1.0 - dot.max(-1.0).min(1.0)
    }
  }
}

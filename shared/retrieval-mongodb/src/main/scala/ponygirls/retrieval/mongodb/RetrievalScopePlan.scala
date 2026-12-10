package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonValue}
import ponygirls.mongodb.{Doc, Query, ReadUnit, Reads, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.AttributeFilter.{Equal, Leaf, Range, Step}
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** A pipeline over current source metadata. Exceptionally wide predicates are evaluated during a bounded
  * scan instead of embedding an oversized BSON command. Admission joins always run in MongoDB. */
private[mongodb] final class RetrievalScopePlan(queries: RetrievalQueries, ns: String, scope: RetrievalScope,
  within: () => Option[FiniteDuration], readerEnabled: String => Boolean) {
  def this(queries: RetrievalQueries, ns: String, scope: RetrievalScope, unit: ReadUnit, within: () => Option[FiniteDuration]) =
    this(queries, ns, scope, within, key => unit.in(MongoRetrieval.AdmissionAccounts).first(Query.id(key).copy(within = within())).nonEmpty)

  import RetrievalScopePlan.*

  private val (principals, reader) = scope.admission match {
    case labels: Principals =>
      Principals.check(labels)
      labels.values.foreach(RetrievalChecks.encodable)
      (labels.values, None)
    case SourceAdmission.Reader(account) =>
      SourceAdmission.checkKey(account)
      (Set.empty[String], Some(Keys.source(ns, account)))
  }
  private val now = Moment.code(scope.now)
  private val program = AttributeFilter.compile(scope.filters)
  private val basic = Vector(queries.namespace, Doc("eligible" -> Doc.flag(true)), Doc("head.id" -> Exists), queries.unexpired(now)) ++
    Option.when(!scope.includeArchived)(Doc("archived" -> Doc.flag(false))) ++ scope.among.map(ids => queries.keyed(ids.values.map(Keys.source(ns, _))))

  private val embeddedPrincipals = fits(principals.iterator)
  private val audience = Option.when(principals.nonEmpty && embeddedPrincipals)(Doc("audience" -> Doc("$in" -> Doc.texts(principals))))
  private val embeddedProgram = program.steps.size <= ProgramStages && program.roots.size <= ProgramStages && fits(program.steps.iterator.flatMap {
    case Step.Atom(Equal(_, value)) => Iterator.single(value.value)
    case Step.Atom(Range(_, from, to)) => (from.iterator ++ to.iterator).map(_.value)
    case _ => Iterator.empty
  })
  val local: Boolean = !embeddedProgram || !embeddedPrincipals
  private val stages = if (!embeddedProgram) Vector.empty else if (scope.filters.forall(_.isInstanceOf[Equal])) Vector.empty else {
    def ref(n: Int): BsonValue = {
      val result = Doc.text(s"$$scope${math.abs(n)}")
      if (n < 0) call("$not", result) else result
    }
    val steps = program.steps.zipWithIndex.map { (step, index) =>
      val predicate = step match {
        case Step.Atom(leaf) => atom(leaf)
        case Step.Both(left, right) => call("$and", ref(left), ref(right))
        case Step.Either(left, right) => call("$or", ref(left), ref(right))
      }
      Doc("$set" -> Doc(s"scope${index + 1}" -> predicate))
    }
    steps :+ matching(Doc("$expr" -> call("$and", program.roots.map(ref)*)))
  }
  private val equalities = if (embeddedProgram && scope.filters.forall(_.isInstanceOf[Equal])) scope.filters.distinct.collect { case Equal(key, value) =>
    Doc("attributes" -> Doc("$elemMatch" -> Doc("k" -> Doc.text(key.value), "v" -> Doc.text(value.value))))
  } else Vector.empty

  private lazy val enabled = reader.forall(readerEnabled)
  def pipeline(clauses: Seq[BsonDocument]): Vector[BsonDocument] =
    if (!enabled) Vector(matching(queries.keyed(Vector.empty)))
    else Vector(matching(queries.all(basic ++ audience ++ equalities ++ clauses))) ++ reader.toVector.flatMap(admission) ++ stages

  val localFields: Vector[String] = Vector.empty ++ Option.when(!embeddedPrincipals)("audience") ++ Option.when(!embeddedProgram)("attributes")
  def accepts(stored: Stored): Boolean =
    (embeddedPrincipals || stored.texts("audience").exists(principals)) && (embeddedProgram || {
      lazy val attributes = SourceDoc.attributes(stored).groupMap(_.key)(_.value)
      program.holds(leafHolds(_, attributes))
    })

  /** For the wide value scan, decide leaves by key before bringing raw source metadata into the process.
    * At most one page of identities is live. A single atom too wide for a command still has an exact
    * streaming metadata path; only the current document's needed keys are read. */
  def acceptKeys(sources: Reads, keys: Vector[String], check: () => Unit): Set[String] = {
    val keyed = queries.keyed(keys)
    val position = keys.iterator.zipWithIndex.toMap
    def matchingKeys(filter: BsonDocument): Iterator[Int] = {
      val matched = sources.aggregate(Vector(matching(queries.all(Vector(keyed, filter))), keep("_id")), within())
      check()
      matched.iterator.map(raw => position(Stored(sources.name, raw).id))
    }
    val audienceKeys = mutable.BitSet.empty
    if (embeddedPrincipals) audienceKeys ++= keys.indices
    else {
      var oversized = false
      principals.iterator.takeWhile(_ => audienceKeys.size < keys.size).foreach { label =>
        if (Encoded.utf8(label) <= LocalOperandBytes) audienceKeys ++= matchingKeys(Doc("audience" -> Doc.text(label)))
        else oversized = true
      }
      if (oversized && audienceKeys.size < keys.size) {
        sources.foreach(Query(keyed).projected(Doc("audience" -> Doc.int(1))).copy(within = within())) { raw =>
          check()
          val row = Stored(sources.name, raw)
          if (row.texts("audience").exists(principals)) audienceKeys += position(row.id)
        }
        check()
      }
    }
    if (embeddedProgram || audienceKeys.isEmpty) audienceKeys.iterator.map(keys).toSet
    else {
      val matches = new java.util.IdentityHashMap[Leaf, mutable.BitSet]()
      val fields = Set.newBuilder[String]
      program.steps.foreach {
        case Step.Atom(leaf) =>
          val sum = operands(leaf).map(value => Encoded.utf8(value).toLong).sum
          if (sum <= LocalOperandBytes) matches.put(leaf, mutable.BitSet.fromSpecific(matchingKeys(Doc("$expr" -> atom(leaf)))))
          else fields += attributeKey(leaf).value
        case _ => ()
      }
      val selected = fields.result()
      if (selected.isEmpty) audienceKeys.iterator.filter(i => program.holds(leaf => matches.get(leaf)(i))).map(keys).toSet
      else {
        val result = Set.newBuilder[String]
        val wanted = Doc("$filter" -> Doc("input" -> Doc.text("$attributes"), "cond" -> call("$in", Doc.text("$$this.k"), Doc.texts(selected))))
        sources.foreach(Query(queries.keyed(audienceKeys.iterator.map(keys).toVector)).projected(Doc("attributes" -> wanted)).copy(within = within())) { raw =>
          check()
          val row = Stored(sources.name, raw)
          lazy val byKey = SourceDoc.attributes(row).groupMap(_.key)(_.value)
          val index = position(row.id)
          if (program.holds { leaf =>
            val known = matches.get(leaf)
            if (known != null) known(index) else leafHolds(leaf, byKey)
          }) result += row.id
        }
        check()
        result.result()
      }
    }
  }

}

private[mongodb] object RetrievalScopePlan {
  private val ProgramStages = 256
  private val LiteralBytes = 2L * 1024 * 1024
  private val LocalOperandBytes = 8L * 1024 * 1024
  private val LiteralOverhead = 32
  private val Exists = Doc("$exists" -> Doc.flag(true))
  private def fits(literals: Iterator[String]): Boolean = {
    var bytes = 0L
    literals.forall { text =>
      bytes += Encoded.utf8(text).toLong + LiteralOverhead
      bytes <= LiteralBytes
    }
  }
  private def call(name: String, args: BsonValue*): BsonDocument = Doc(name -> Doc.array(args))
  private def literal(value: String): BsonDocument = Doc("$literal" -> Doc.text(value))
  def matching(filter: BsonDocument): BsonDocument = Doc("$match" -> filter)
  def keep(fields: String*): BsonDocument = Doc("$project" -> Doc(fields.map(_ -> Doc.int(1))*))

  def attributeKey(leaf: Leaf): AttributeKey = leaf match {
    case Equal(key, _) => key
    case Range(key, _, _) => key
  }
  private def operands(leaf: Leaf): Iterator[String] = leaf match {
    case Equal(_, value) => Iterator.single(value.value)
    case Range(_, from, to) => (from.iterator ++ to.iterator).map(_.value)
  }
  def leafHolds(leaf: Leaf, attributes: Map[AttributeKey, Vector[AttributeValue]]): Boolean = leaf match {
    case Equal(key, value) => attributes.get(key).exists(_.contains(value))
    case Range(key, from, to) => attributes.get(key).exists(_.exists(value =>
      from.forall(AttributeValue.byteOrder.lteq(_, value)) && to.forall(AttributeValue.byteOrder.lteq(value, _))))
  }

  private def atom(leaf: Leaf): BsonValue = {
    def has(key: AttributeKey, tests: Vector[BsonValue]): BsonValue =
      call("$anyElementTrue", Doc("$map" -> Doc("input" -> Doc.text("$attributes"), "in" ->
        call("$and", (call("$eq", Doc.text("$$this.k"), literal(key.value)) +: tests)*))))
    val value = Doc.text("$$this.v")
    leaf match {
      case Equal(key, expected) => has(key, Vector(call("$eq", value, literal(expected.value))))
      case Range(key, from, to) => has(key, from.map(x => call("$gte", value, literal(x.value))).toVector ++ to.map(x => call("$lte", value, literal(x.value))))
    }
  }

  /** One account record and at most one edge witness per source. A source with many groups never joins an
    * array of groups: its account index is walked until an exact reader edge is found. */
  private def admission(reader: String): Vector[BsonDocument] = {
    import MongoRetrieval.{AdmissionAccounts, AdmissionEdges}
    def lookup(collection: String, local: String, foreign: String, as: String, pipeline: Seq[BsonDocument]): BsonDocument =
      Doc("$lookup" -> Doc("from" -> Doc.text(collection), "localField" -> Doc.text(local), "foreignField" -> Doc.text(foreign),
        "as" -> Doc.text(as), "pipeline" -> Doc.array(pipeline)))
    val joined = Doc("$limit" -> Doc.int(1))
    val groupWitness = Vector(
      Doc("$set" -> Doc("readerEdge" -> call("$concat", literal(reader + "/"), Doc.text("$group")))),
      lookup(AdmissionEdges, "readerEdge", "_id", "shared", Vector.empty),
      matching(Doc("shared.0" -> Exists)), joined, keep("_id"))
    Vector(
      matching(Doc("admissionOwner" -> Doc("$type" -> Doc.text("string")))),
      lookup(AdmissionAccounts, "admissionOwner", "_id", "enabledOwner", Vector.empty),
      matching(Doc("enabledOwner.0" -> Exists)),
      // Do not walk the reader's own groups to decide self-admission.
      Doc("$set" -> Doc("otherOwner" -> call("$cond", call("$ne", Doc.text("$admissionOwner"), literal(reader)), Doc.text("$admissionOwner"), org.bson.BsonNull.VALUE))),
      lookup(AdmissionEdges, "otherOwner", "account", "commonGroup", groupWitness),
      matching(Doc("$or" -> Doc.array(Vector(Doc("admissionOwner" -> Doc.text(reader)), Doc("commonGroup.0" -> Exists)))))
    )
  }
}

package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonMaximumSizeExceededException, BsonValue}
import ponygirls.mongodb.{Doc, Query, ReadUnit, Reads, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.AttributeFilter.{Equal, Leaf, Range, Step}
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** A pipeline over current source metadata. Exceptionally wide predicates are evaluated during a bounded
  * scan instead of embedding an oversized BSON command. Admission joins always run in MongoDB.
  *
  * Direct serving refuses malformed contributing admission evidence as a store fault (a server-side conversion
  * failure); Manifest serving and the inventory name it stored-row. */
private[mongodb] final class RetrievalScopePlan(queries: RetrievalQueries, ns: String, scope: RetrievalScope,
  commandBytes: Option[Int], within: () => Option[FiniteDuration], readerEnabled: String => Boolean) {
  def this(queries: RetrievalQueries, ns: String, scope: RetrievalScope, commandBytes: Option[Int], unit: ReadUnit, within: () => Option[FiniteDuration]) =
    this(queries, ns, scope, commandBytes, within, key => unit.in(MongoRetrieval.AdmissionAccounts).first(Query.id(key).copy(within = within())).nonEmpty)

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
  private val prepared = new PreparedFilters(scope.filters)
  private val program = prepared.program
  private val basic = Vector(queries.namespace, Doc("eligible" -> Doc.flag(true)), Doc("head.id" -> Exists), queries.unexpired(now)) ++
    Option.when(!scope.includeArchived)(Doc("archived" -> Doc.flag(false)))
  private val joined = reader.toVector.flatMap(admission(ns, _))
  private def audience(operand: String => String): Option[BsonDocument] = Option.when(principals.nonEmpty)(
    Doc("audience" -> Doc("$in" -> Doc.texts(principals.iterator.map(operand).toVector))))
  private val embeddedPrincipals = fits(principals.iterator)
  private val embeddedProgram = prepared.embedded
  val local: Boolean = !embeddedProgram || !embeddedPrincipals

  commandBytes.foreach { limit =>
    // Embedded operands and their bounded structure fit the production envelope by construction.
    if (local || limit != SearchLimits.MaxScopeCommandBytes) {
      val predicate = matching(queries.all(basic ++ audience(Blank) ++ prepared.equalities(Blank)))
      preflight(limit, Vector(predicate) ++ joined ++ prepared.stages(Blank), principals.iterator ++ prepared.filterOperands)
    }
  }

  private val among = scope.among.map(ids => queries.keyed(ids.values.map(Keys.source(ns, _))))
  private val embedded = basic ++ among ++ (if (embeddedPrincipals) audience(identity) else None) ++
    (if (embeddedProgram) prepared.equalities(identity) else Vector.empty)
  private val embeddedStages = if (embeddedProgram) prepared.stages(identity) else Vector.empty
  private lazy val enabled = reader.forall(readerEnabled)
  def pipeline(clauses: Seq[BsonDocument]): Vector[BsonDocument] =
    if (!enabled) Vector(matching(queries.keyed(Vector.empty)))
    else Vector(matching(queries.all(embedded ++ clauses))) ++ joined ++ embeddedStages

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
  private val CommandMetadataBytes = 1024L
  private val LiteralBytes = 2L * 1024 * 1024
  private val LocalOperandBytes = 8L * 1024 * 1024
  private val LiteralOverhead = 32
  private val Exists = Doc("$exists" -> Doc.flag(true))
  private val Blank: String => String = _ => ""

  /** A membership clause's additional filter packet carries neither the shared predicate nor its principals. */
  def checkClause(filters: Vector[AttributeFilter], limit: Int): Unit = {
    val prepared = new PreparedFilters(filters)
    if (!prepared.embedded || limit != SearchLimits.MaxScopeCommandBytes) {
      val equalities = prepared.equalities(Blank)
      val predicate = if (equalities.isEmpty) Vector.empty else Vector(matching(Doc("$and" -> Doc.array(equalities))))
      preflight(limit, predicate ++ prepared.stages(Blank), prepared.filterOperands)
    }
  }

  private def preflight(limit: Int, stages: Vector[BsonDocument], operands: Iterator[String]): Unit = {
    val command = Doc("aggregate" -> Doc.text(MongoRetrieval.Sources), "pipeline" -> Doc.array(stages),
      "cursor" -> Doc(), "maxTimeMS" -> Doc.long(0L))
    def exceeded(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
    val framing = try Encoded.bytes(command) catch { case _: BsonMaximumSizeExceededException => exceeded() }
    var bytes = framing.toLong + CommandMetadataBytes
    def fitsCommand(text: String): Boolean = {
      bytes += Encoded.utf8(text)
      bytes <= limit
    }
    if (bytes > limit || !operands.forall(fitsCommand)) exceeded()
  }

  private final class PreparedFilters(filters: Vector[AttributeFilter]) {
    val program = AttributeFilter.compile(filters)
    private val direct = filters.forall(_.isInstanceOf[Equal])
    private val equalFilters = if (direct) filters.distinct.collect { case equal: Equal => equal } else Vector.empty
    private def programOperands: Iterator[String] = program.steps.iterator.collect { case Step.Atom(leaf) => leaf }.flatMap(operands)
    def filterOperands: Iterator[String] = if (direct) equalFilters.iterator.flatMap(operands) else programOperands
    def equalities(operand: String => String): Vector[BsonDocument] = equalFilters.map { case Equal(key, value) =>
      Doc("attributes" -> Doc("$elemMatch" -> Doc("k" -> Doc.text(key.value), "v" -> Doc.text(operand(value.value)))))
    }
    def stages(operand: String => String): Vector[BsonDocument] = if (direct) Vector.empty else {
      def ref(n: Int): BsonValue = {
        val result = Doc.text(s"$$scope${math.abs(n)}")
        if (n < 0) call("$not", result) else result
      }
      val steps = program.steps.zipWithIndex.map { (step, index) =>
        val predicate = step match {
          case Step.Atom(leaf) => atomWith(leaf, operand)
          case Step.Both(left, right) => call("$and", ref(left), ref(right))
          case Step.Either(left, right) => call("$or", ref(left), ref(right))
        }
        Doc("$set" -> Doc(s"scope${index + 1}" -> predicate))
      }
      steps :+ matching(Doc("$expr" -> call("$and", program.roots.map(ref)*)))
    }
    val embedded: Boolean = program.steps.size <= ProgramStages && program.roots.size <= ProgramStages && fits(programOperands)
  }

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

  private def atom(leaf: Leaf): BsonValue = atomWith(leaf, identity)
  private def atomWith(leaf: Leaf, operand: String => String): BsonValue = {
    def has(key: AttributeKey, tests: Vector[BsonValue]): BsonValue =
      call("$anyElementTrue", Doc("$map" -> Doc("input" -> Doc.text("$attributes"), "in" ->
        call("$and", (call("$eq", Doc.text("$$this.k"), literal(key.value)) +: tests)*))))
    val value = Doc.text("$$this.v")
    leaf match {
      case Equal(key, expected) => has(key, Vector(call("$eq", value, literal(operand(expected.value)))))
      case Range(key, from, to) => has(key, from.map(x => call("$gte", value, literal(operand(x.value)))).toVector ++
        to.map(x => call("$lte", value, literal(operand(x.value)))))
    }
  }

  /** One account record and at most one edge witness per source. A source with many groups never joins an
    * array of groups: its account index is walked until an exact reader edge is found. A source the reader owns
    * is admitted without walking any edge: no owner edge, and no stray one, is examined for it. Each owner edge the walk
    * examines must be able to name a group (text that has the shape of a canonical encoding); any other fails the
    * statement on the server, because the read cannot know that such an edge is unrelated. An edge whose group names
    * an existing edge of the reader is a candidate witness; before it grants, both ends are bound in this snapshot to
    * the account, group and key they state ([[MongoAdmissionEdgeCheck]]), and a pair that is not bound fails the
    * statement the same way. The refusal is a conversion that cannot succeed and that no document survives; it
    * is `store-fault` (server code 241) here, where Manifest serving and the inventory say `stored-row`.
    *
    * Stated limits, in each of which nothing is granted and the inventory names the row:
    *  - a well-formed owner edge whose fields name another group or account than its key is passed over for the
    *    readers its key names; it refuses only where the group its fields name is held by the reader;
    *  - this layout checks a group by shape (url-safe base64 without padding and stray bits), not as UTF-8;
    *  - the two layouts refuse with different codes. */
  private def admission(ns: String, reader: String): Vector[BsonDocument] = {
    import MongoRetrieval.{AdmissionAccounts, AdmissionEdges}
    def lookup(collection: String, local: String, foreign: String, as: String, pipeline: Seq[BsonDocument]): BsonDocument =
      Doc("$lookup" -> Doc("from" -> Doc.text(collection), "localField" -> Doc.text(local), "foreignField" -> Doc.text(foreign),
        "as" -> Doc.text(as), "pipeline" -> Doc.array(pipeline)))
    def is(left: BsonValue, right: BsonValue): BsonValue = call("$eq", left, right)
    def typed(field: String): BsonValue = is(call("$type", Doc.text(field)), Doc.text("string"))
    val joined = Doc("$limit" -> Doc.int(1))
    val account = Doc.text("$account")
    val group = Doc.text("$group")
    val readerEdge = Doc.text("$shared")
    val ends = call("$arrayElemAt", readerEdge, Doc.int(0))
    // The shape of a group: text that is the canonical encoding of a bounded key.
    val groupShaped = call("$and", typed("$group"), Doc("$regexMatch" -> Doc("input" -> group, "regex" -> Doc.text(MongoAdmissionEdgeCheck.CanonicalGroup))),
      call("$gte", call("$strLenBytes", group), Doc.int(1)), call("$lte", call("$strLenBytes", group), Doc.int(MongoAdmissionEdgeCheck.MaxEncodedGroup)))
    // The owner's edge: its account a string of this namespace, its group of that shape, and its key exactly their
    // concatenation. The reader's edge: its account the reader's and its group the same.
    val ownerBound = Doc("$cond" -> Doc.array(Vector(typed("$account"),
      call("$and", is(call("$indexOfBytes", account, literal(ns + "/")), Doc.int(0)), groupShaped,
        is(Doc.text("$_id"), call("$concat", account, literal("/"), group))),
      Doc.flag(false))))
    val readerBound = call("$and", is(Doc("$getField" -> Doc("field" -> Doc.text("account"), "input" -> ends)), literal(reader)),
      is(Doc("$getField" -> Doc("field" -> Doc.text("group"), "input" -> ends)), group))
    // Not a number, so the conversion fails (code 241) wherever it is evaluated. Its text varies by the row, so that
    // the server cannot fold it before any row is read, and it is never null: `$type` names every value, a missing
    // or null `_id` too, where `$toString` of one would be null and the refusal would silently drop the row.
    val refuse = Doc("$toInt" -> call("$concat", literal("malformed admission edge "), Doc("$type" -> Doc.text("$_id"))))
    def holds(condition: BsonValue): BsonDocument = matching(Doc("$expr" -> Doc("$cond" -> Doc.array(Vector(condition, Doc.flag(true), refuse)))))
    // A lookup by `localField` with a null value joins every edge whose account is missing or null. The owner is also
    // bound as a variable and compared first, so that a null owner makes the whole join match nothing and the server
    // reads no edge for it; a bound owner is joined by the account index as before.
    val onOwner = matching(Doc("$expr" -> call("$ne", Doc.text("$$owner"), org.bson.BsonNull.VALUE)))
    val groupWitness = Vector(
      holds(groupShaped),
      Doc("$set" -> Doc("readerEdge" -> Doc("$cond" -> Doc.array(Vector(typed("$group"),
        call("$concat", literal(reader + "/"), group), org.bson.BsonNull.VALUE))))),
      lookup(AdmissionEdges, "readerEdge", "_id", "shared", Vector.empty),
      matching(Doc("shared.0" -> Exists)),
      holds(call("$and", ownerBound, readerBound)),
      joined, keep("_id"))
    Vector(
      matching(Doc("admissionOwner" -> Doc("$type" -> Doc.text("string")))),
      lookup(AdmissionAccounts, "admissionOwner", "_id", "enabledOwner", Vector.empty),
      matching(Doc("enabledOwner.0" -> Exists)),
      // A source the reader owns has no other owner: `otherOwner` is null, and the lookup below examines no edge for it.
      Doc("$set" -> Doc("otherOwner" -> call("$cond", call("$ne", Doc.text("$admissionOwner"), literal(reader)), Doc.text("$admissionOwner"), org.bson.BsonNull.VALUE))),
      Doc("$lookup" -> Doc("from" -> Doc.text(AdmissionEdges), "localField" -> Doc.text("otherOwner"), "foreignField" -> Doc.text("account"),
        "let" -> Doc("owner" -> Doc.text("$otherOwner")), "as" -> Doc.text("commonGroup"), "pipeline" -> Doc.array(onOwner +: groupWitness))),
      matching(Doc("$or" -> Doc.array(Vector(Doc("admissionOwner" -> Doc.text(reader)), Doc("commonGroup.0" -> Exists)))))
    )
  }
}

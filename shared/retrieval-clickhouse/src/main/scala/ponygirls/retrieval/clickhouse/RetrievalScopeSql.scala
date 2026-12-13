package ponygirls.retrieval.clickhouse

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{Parameter, RequestLimits, SnapshotTable}
import ponygirls.retrieval.*

private[clickhouse] enum IdScope(val column: String, val values: Vector[String]) {
  case Keys(ids: Vector[String]) extends IdScope("substring(key, {skip:UInt64})", ids)
  case Generations(ids: Vector[String]) extends IdScope("JSONExtractString(body, 'generation')", ids)
  case AdmittedGenerations(ids: Vector[String]) extends IdScope("JSONExtractString(body, 'generation')", ids)
  case PackedAdmittedGenerations(ids: Vector[String]) extends IdScope("JSONExtractString(body, 'generation')", ids)
}

private[clickhouse] final case class Scope(admission: SourceAdmission, filters: AttributeFilter.Program, includeArchived: Boolean, now: String, among: Option[IdScope]) {
  def local(held: SourceRow): Boolean = admission match {
    case principals: Principals if filters.steps.isEmpty && among.isEmpty =>
      held.eligible && (includeArchived || !held.archived) && (held.expires.isEmpty || held.expires > now) &&
        principals.values.exists(label => held.terms.contains(SourceRow.principal(label)))
    case _ => throw new IllegalStateException("retrieval invariant: complex scope must be evaluated by the store")
  }
  def simple: Boolean = admission.isInstanceOf[Principals] && filters.steps.isEmpty && among.isEmpty
}
private[clickhouse] object Scope {
  def checked(query: RetrievalScope): Scope = {
    query.admission match {
      case labels: Principals =>
        Principals.check(labels)
        labels.values.foreach(RetrievalChecks.encodable)
      case SourceAdmission.Reader(account) => SourceAdmission.checkKey(account)
    }
    Scope(query.admission, AttributeFilter.compile(query.filters), query.includeArchived, Moment.code(query.now), None)
  }
}

/** Query operands only travel as parameters. Base64url avoids ClickHouse's array/string escapes and makes the
  * transport size predictable, including for NULs and UTF-8 endpoints. */
private[clickhouse] final class ScopeParameters(prefix: String, most: Long) {
  def this(prefix: String) = this(prefix, RequestLimits.server.lineBytes.toLong)
  private val parameters = List.newBuilder[(String, Parameter)]
  private var literalCount = 0
  private var literalBytes = 0L

  def literal(value: String): String = binary(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  def binary(value: Array[Byte]): String = {
    val encoded = java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(value)
    literalBytes += encoded.length
    ScopeParameters.checkBytes(literalBytes, most)
    val parts = if (encoded.isEmpty) "''" else encoded.grouped(RequestLimits.server.valueBytes).map { part =>
      val name = s"${prefix}_$literalCount"
      literalCount += 1
      parameters += name -> Parameter.Text(part)
      s"{$name:String}"
    }.mkString(", ")
    s"base64URLDecode(concat($parts, ''))"
  }
  def bytes: Long = literalBytes
  def result(): List[(String, Parameter)] = parameters.result()
}
private[clickhouse] object ScopeParameters {
  val RequestBound = "scoped retrieval exceeds the ClickHouse request bound"
  def checkBytes(bytes: Long, most: Long): Unit = RetrievalChecks(bytes <= most, "unavailable", RequestBound)
  /** These preflights fail before sending; neither a server failure nor a decoder failure is a fallback. */
  def exceedsRequestBound(error: IllegalArgumentException): Boolean = Option(error.getMessage).exists(message =>
    message.startsWith("requirement failed: ") && Seq("(http_max_field_value_size)", "(http_max_fields)", "(http_max_uri_size)", "(max_query_size)",
      "(http_max_multipart_form_data_size)").exists(message.endsWith))
  def bounded[A](work: => A): A = try work catch {
    case error: IllegalArgumentException if exceedsRequestBound(error) => throw RetrievalError("unavailable", RequestBound)
  }
}

private[clickhouse] final case class ScopeSql(predicate: String, tables: List[SnapshotTable], parameters: List[(String, Parameter)], operandBytes: Long) {
  /** The part of the target that varies across clause scopes. Scope supplies only ASCII base64url, numbers,
    * or their array syntax, so none of these values needs ClickHouse String escaping before URL encoding. */
  def parameterBytes: Long = parameters.iterator.map { (name, value) =>
    val text = value match {
      case Parameter.Text(v) => v
      case Parameter.Whole(n) => n.toString
    }
    s"&param_$name=".length.toLong + URLEncoder.encode(text, UTF_8).length
  }.sum
}
private[clickhouse] object ScopeSql {
  def plainArray(values: Iterable[String]): Parameter = {
    require(values.forall(_.matches(Names.Plain)), "a scope value of an array parameter needs escaping")
    Parameter.Text(values.iterator.map(value => s"'$value'").mkString("[", ",", "]"))
  }

  /** Reach the reader's groups by its key prefix, then semijoin the enabled account relation against the member
    * accounts of those groups. None of the owner ids are returned to, or supplied by, the caller. */
  def apply(scope: Scope, prefix: String): ScopeSql = scope.among match {
    // These identities came from a lookup with this whole scope in the current unit, not from caller input.
    case Some(ids: IdScope.AdmittedGenerations) =>
      if (ids.values.isEmpty) ScopeSql("0", Nil, Nil, 0L)
      else ScopeSql(s"${ids.column} IN {among:Array(String)}", Nil, List("among" -> plainArray(ids.values)), 0L)
    case Some(ids: IdScope.PackedAdmittedGenerations) => packedAdmitted(ids)
    case _ => scoped(scope, prefix)
  }

  private val Identity = Names.Plain.r
  private def packedAdmitted(ids: IdScope.PackedAdmittedGenerations): ScopeSql = {
    if (ids.values.isEmpty) ScopeSql("0", Nil, Nil, 0L)
    else {
      // A period cannot occur in a generation name, and costs just one URL byte. The fragments are fields,
      // not separate selections: reassemble one exact set, even when a field ends inside a name.
      val size = ids.values.iterator.map(_.length.toLong + 1L).sum - 1L
      ScopeParameters.checkBytes(size, RequestLimits.server.lineBytes.toLong)
      require(ids.values.forall(Identity.matches), "a head generation is not a plain identity")
      val fields = ids.values.mkString(".").grouped(RequestLimits.server.valueBytes).zipWithIndex.map { (part, i) =>
        s"rank_heads_$i" -> Parameter.Text(part)
      }.toList
      val joined = fields.map((name, _) => s"{$name:String}").mkString(", ")
      ScopeSql(s"${ids.column} IN (SELECT arrayJoin(splitByChar('.', concat($joined, ''))))", Nil, fields, size)
    }
  }

  private def scoped(scope: Scope, prefix: String): ScopeSql = {
    val parameters = List("archived" -> Parameter.Whole(if (scope.includeArchived) 1L else 0L), "now" -> Parameter.Text(scope.now))
    val (admission, tables, accounts) = scope.admission match {
      case labels: Principals =>
        ("hasAny(a1, {principals:Array(String)})", Nil, List("principals" -> plainArray(labels.values.toVector.map(SourceRow.principal).distinct.sorted)))
      case SourceAdmission.Reader(account) =>
        val encoded = Names.base64(account)
        val tables = List(SnapshotTable("enabled", Names.AdmissionEnabled, prefix), SnapshotTable("enabled_reader", Names.AdmissionEnabled, prefix + encoded),
          SnapshotTable("member_edges", Names.AdmissionMembership, prefix), SnapshotTable("reader_edges", Names.AdmissionMembership, prefix + encoded + "/"))
        val predicate = s"""{reader:String} IN (SELECT s1 FROM enabled_reader) AND
          |substring(arrayFirst(term -> startsWith(term, '${SourceRow.AdmissionTerm}'), a1), 2) IN
          |(SELECT s1 FROM enabled WHERE s1 = {reader:String} OR s1 IN
          |(SELECT s1 FROM member_edges WHERE s2 IN (SELECT s2 FROM reader_edges)))""".stripMargin
        (predicate, tables, List("reader" -> Parameter.Text(encoded)))
    }
    val (among, ids) = scope.among match {
      case None => ("1", Nil)
      case Some(selection) if selection.values.isEmpty => ("0", Nil)
      case Some(selection) => (s"${selection.column} IN {among:Array(String)}", List("among" -> plainArray(selection.values)))
    }
    val operands = new ScopeParameters("scope_operand")
    val filters = program(scope.filters, operands)
    val base = s"bitAnd(n1, ${SourceRow.Eligible}) = ${SourceRow.Eligible} AND ({archived:UInt8} = 1 OR bitAnd(n1, ${SourceRow.Archived}) = 0) AND (s2 = '' OR s2 > {now:String})"
    ScopeSql(s"$base AND $admission AND ($among) AND ($filters)", tables, parameters ++ accounts ++ ids ++ operands.result(), operands.bytes)
  }

  private def program(filter: AttributeFilter.Program, parameters: ScopeParameters): String = {
    import AttributeFilter.*
    def equal(key: AttributeKey, value: AttributeValue): String = parameters.literal(SourceRow.attribute(key, value.value))
    if (filter.steps.isEmpty) "1"
    else if (filter.roots.forall(_ > 0) && filter.steps.forall { case Step.Atom(_: Equal) => true; case _ => false }) {
      filter.steps.collect { case Step.Atom(atom: Equal) => atom }.distinct.map(atom => equal(atom.key, atom.value))
        .mkString("hasAll(a1, [", ", ", "])")
    } else {
      def at(ref: String): String = s"(flags[abs($ref)] != ($ref < 0))"
      val op = Vector.newBuilder[String]
      val values = Vector.newBuilder[String]
      def instruction(instruction: String, value: String): Unit = { op += instruction; values += s"toUInt8($value)" }
      filter.steps.foreach {
        case Step.Atom(Equal(key, value)) => instruction("(0, 0, 0)", s"has(a1, ${equal(key, value)})")
        case Step.Atom(Range(key, from, to)) =>
          val prefix = parameters.literal(SourceRow.attributePrefix(key))
          val checks = List(s"startsWith(term, $prefix)") ++ from.map(v => s"term >= ${equal(key, v)}") ++ to.map(v => s"term <= ${equal(key, v)}")
          instruction("(0, 0, 0)", s"arrayExists(term -> ${checks.mkString(" AND ")}, a1)")
        case Step.Both(left, right) => instruction(s"(1, $left, $right)", "0")
        case Step.Either(left, right) => instruction(s"(2, $left, $right)", "0")
      }
      // Make one final result slot for the outer conjunction, without inlining any references.
      val root = filter.roots.distinct.zipWithIndex.reduceLeft { case ((left, _), (right, index)) =>
        instruction(s"(1, $left, $right)", "0")
        (filter.steps.size + index, index)
      }._1
      val left = at("step.2")
      val right = at("step.3")
      val evaluated = s"arrayFold((flags, step, atom) -> arrayPushBack(flags, toUInt8(multiIf(step.1 = 0, atom, step.1 = 1, $left AND $right, $left OR $right))), " +
        op.result().mkString("[", ", ", "], ") + values.result().mkString("[", ", ", "], emptyArrayUInt8())")
      s"($evaluated[${math.abs(root)}] != ${if (root < 0) 1 else 0})"
    }
  }
}

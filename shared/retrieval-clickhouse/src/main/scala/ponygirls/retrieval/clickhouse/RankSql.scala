package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{Parameter, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.WordCandidates

/** The current head supplies scope; the selected corpus supplies consent, identity, and stage names. */
private[clickhouse] final class RankSql(index: ClickHouseRetrieval, scope: Scope, heads: Boolean, order: SourceOrder) {
  private val statements = index.statements
  private val in = ScopeSql(scope, statements.prefix)

  def vetoMask(positions: Long): Array[Byte] = {
    val octets = (positions + java.lang.Byte.SIZE - 1L) / java.lang.Byte.SIZE
    val encodedBytes = (4L * octets + 2L) / 3L
    ScopeParameters.checkBytes(in.operandBytes + encodedBytes, index.rankReadLimits.operandBytes)
    new Array[Byte](Math.toIntExact(octets))
  }
  private val sourceKey = order match {
    case SourceOrder.Encoded => "id"
    case SourceOrder.Utf8 => "base64URLDecode(id)"
  }
  private val source = "substring(key, {skip:UInt64})"
  private val pairs = index.manifest && scope.filters.steps.nonEmpty
  private val fromHeads = ManifestSql.heads("rank_heads", pairs)
  private val admitted = s"SELECT key, a1, a2, body, s1, n1 FROM $fromHeads WHERE ${in.predicate}"
  private val keys = s"SELECT key FROM $fromHeads WHERE ${in.predicate}"
  private val corpus = if (heads || index.manifest) s"($admitted)" else "rank_publications"
  private val pin = if (heads) "''" else "JSONExtractString(body, 'id')"
  private val origin = if (heads && !index.manifest) s"toUInt8(bitAnd(n1, ${SourceRow.ParkedHead}) != 0)" else "toUInt8(0)"
  private def chosen(embedded: Boolean): String = {
    val profile = if (index.manifest) "JSONExtractString(body, 'profile')" else "s2"
    val compatibility = if (embedded) s"$profile = {rank_profile:String} AND JSONExtractString(body, 'space') = {rank_space:String}" else "0"
    val vector = if (embedded && !index.manifest) "a1" else "emptyArrayString()"
    val count = if (index.manifest) "JSONExtractUInt(body, 'count')" else if (heads) "toUInt64(0)" else "toUInt64(n1)"
    val present = if (heads || index.manifest) "1" else s"key IN ($keys)"
    val root = if (index.manifest) "JSONExtractString(body, 'id')" else "s1"
    s"""(SELECT groupArray((id, $sourceKey, version, pin, chunk_stage, parked, vector_stages, compatible, piece_count)) FROM
       |  (SELECT $source AS id, JSONExtractString(body, 'version') AS version, $pin AS pin, $root AS chunk_stage, $origin AS parked,
       |    $vector AS vector_stages, toUInt8($compatibility) AS compatible, $count AS piece_count FROM $corpus
       |    WHERE $present AND ${statements.allowedOr("a2", "1")})) AS serving""".stripMargin
  }
  private def pieces(parked: Boolean): String = {
    val table = if (parked) Names.Parked.name else Names.Chunks.name
    val flag = if (parked) "1" else "0"
    s"""SELECT source, ordinal, chunk_id, terms, posting_data FROM $table
       | WHERE namespace = {namespace:String} AND (source, stage) IN
       | (SELECT z.1, z.5 FROM (SELECT arrayJoin(serving) AS z) WHERE z.6 = $flag)""".stripMargin
  }
  private val chunks = if (index.manifest) ManifestSql.payload(Names.ManifestChunks.name,
    "SELECT z.5 FROM (SELECT arrayJoin(serving) AS z)", vector = false, "chunk_id, terms, posting_data", ties = true)
    else pieces(false) + (if (heads) " UNION ALL " + pieces(true) else "")
  private val tables = SnapshotTable("rank_heads", statements.sourceKind, statements.prefix) :: in.tables ++ statements.preferenceTable.toList ++
    Option.when(!heads && !index.manifest)(SnapshotTable("rank_publications", Names.Publication, statements.prefix)).toList ++
    Option.when(index.manifest)(ManifestSql.ranges(statements.prefix)).toList ++ Option.when(pairs)(ManifestSql.metadata(statements.prefix)).toList
  private val pieceTie = if (index.manifest) s"tie_ordinal, ${ManifestSql.chunkIdTie("chunk_id")}" else "ordinal, chunk_id"
  private val tieColumn = if (index.manifest) ", tie_ordinal" else ""
  private val identity = s"source, source_key, version, pin, ordinal, chunk_id$tieColumn"
  private val refColumns = "source, version, pin, ordinal, chunk_id, toUInt8(matched), toUInt64(credit), toUInt8(isNotNull(distance)), ifNull(distance, 0.), score, toUInt32(place)"
  private val tie = s"source_key, $pieceTie"
  // An INNER ANY join can also discard multiple left-side witnesses of the same source.
  private val joinWitnesses = if (index.manifest) "ALL INNER JOIN" else "INNER JOIN"

  private def query(steps: List[String], output: String, parameters: List[(String, Parameter)]): SnapshotQuery = SnapshotQuery(
    s"SELECT * FROM (WITH ${(statements.marked ++ steps).mkString(",\n")}\n$output) SETTINGS join_use_nulls = 0, short_circuit_function_evaluation = 'enable'",
    tables, statements.common ++ in.parameters ++ parameters)

  private def analyzed(program: RankWords.Program): String = {
    val ops = if (program.needsPostings) "word_ops(term_offsets(c.terms, offsets(c.terms, c.posting_data)), c.posting_data)"
      else "word_ops(emptyArrayUInt64(), emptyArrayUInt64())"
    val stagedTie = if (index.manifest) ", c.tie_ordinal AS tie_ordinal" else ""
    s"""SELECT source, source_key, version, pin, ordinal, chunk_id$tieColumn, compatible,
       |  ops[${program.matched}] != 0 AS matched, if(matched, ops[${program.credit}], toInt64(0)) AS credit, ops[${program.veto}] != 0 AS veto
       |FROM (SELECT c.source AS source, h.2 AS source_key, h.3 AS version, h.4 AS pin, c.ordinal AS ordinal, c.chunk_id AS chunk_id,
       |  h.8 AS compatible$stagedTie, $ops AS ops FROM ($chunks) AS c $joinWitnesses (SELECT arrayJoin(serving) AS h) AS sv ON c.source = h.1)""".stripMargin
  }

  private def byBytes(from: String, data: String, total: String, leg: String, expected: String, stored: String): String = {
    // Base64url contributes no JSON escape expansion. Per-row array syntax is two quotes and a comma;
    // reserve framing for the scalar metadata and the envelope even when the answer is empty.
    s"""SELECT $total AS total, $leg AS leg, $expected AS expected, $stored AS stored, greatest({resume:UInt64}, kept[-1].1) AS next,
       |  kept.2 AS payload, available FROM
       | (SELECT arraySort(groupArrayIf((seq, payload_row), used <= {frame:UInt64})) AS kept, count() AS available FROM
       |  (SELECT seq, payload_row, sum(toUInt128(length(payload_row) + 3)) OVER (ORDER BY seq ROWS UNBOUNDED PRECEDING) AS used FROM
       |   (SELECT seq, base64URLEncode(formatRow('RowBinary', tuple($data))) AS payload_row
       |    FROM ($from) WHERE seq > {resume:UInt64})))""".stripMargin
  }

  private def frame(resume: Long, bytes: Long): List[(String, Parameter)] = {
    val digits = resume.toString
    val padded = "0" * (Long.MaxValue.toString.length - digits.length) + digits
    List("resume" -> Parameter.Text(padded), "frame" -> Parameter.Whole(bytes))
  }
  private def selectRefs(steps: List[String], request: RankRequest, resume: Long, bytes: Long,
    leg: String, expected: String, stored: String, parameters: List[(String, Parameter)]): SnapshotQuery = {
    val semantic = request.mode == RetrievalMode.Semantic
    val evidence = if (semantic) s"distance ASC, $pieceTie" else s"score DESC, $pieceTie"
    val page = request.page match {
      case RankPage.WholeWindow => ""
      case RankPage.Page(offset, limit) => s"WHERE source_place > $offset AND source_place <= ${offset.toLong + limit}"
    }
    val placed = s"""SELECT *, row_number() OVER (PARTITION BY source_key ORDER BY $evidence) AS place
       | FROM scored QUALIFY place <= ${request.perSource}""".stripMargin
    val stepsWithPage = steps ++ List(s"retained AS ($placed)",
      "groups AS (SELECT source_key, row_number() OVER (ORDER BY max(score) DESC, source_key) AS source_place FROM retained GROUP BY source_key)",
      s"source_page AS (SELECT * FROM groups $page)", "(SELECT count() FROM groups) AS source_total")
    val selected = s"""SELECT * EXCEPT source_place, (source_place - 1) * ${request.perSource} + place AS seq FROM
       | (SELECT r.*, p.source_place AS source_place FROM retained AS r $joinWitnesses source_page AS p USING source_key)""".stripMargin
    query(stepsWithPage, byBytes(selected, refColumns, "source_total", leg, expected, stored), parameters ++ frame(resume, bytes))
  }

  def lexical(request: RankRequest, program: RankWords.Program, resume: Long, bytes: Long): SnapshotQuery = {
    val bounded = request.policy == WordCandidates.BoundedPieces && request.plan.exists(_.effective)
    val matches = s"SELECT $identity, credit, matched FROM (${analyzed(program)}) WHERE matched"
    val selection = if (bounded) s"SELECT *, row_number() OVER (PARTITION BY source_key ORDER BY $pieceTie) AS piece_place FROM matches " +
      s"QUALIFY match_count <= ${WordCandidates.LexicalLimit} OR piece_place <= ${WordCandidates.PerSession}" else "SELECT * FROM matches"
    val steps = List(chosen(false), program.sql, s"matches AS ($matches)") ++
      Option.when(bounded)(s"(SELECT count() FROM (SELECT 1 FROM matches LIMIT ${WordCandidates.LexicalLimit + 1})) AS match_count").toList ++ List(
        s"scored AS (SELECT *, CAST(NULL, 'Nullable(Float64)') AS distance, toFloat64(credit) AS score FROM ($selection))")
    selectRefs(steps, request, resume, bytes, "0", "0", "0", program.parameters)
  }

  private def vectorSelection(request: RankRequest, program: RankWords.Program, wanted: Vector[Float], completed: Boolean): VectorSelection = {
    val profile = index.profile.getOrElse(throw new IllegalStateException("retrieval invariant: ranking without profile"))
    val table = index.vectors.get.name
    val operands = new ScopeParameters("rank_vector")
    val vector = operands.literal(wanted.iterator.map(java.lang.Float.toString).mkString("[", ",", "]"))
    val distances = if (index.manifest) {
      val origin = ManifestSql.vectorPayload(table, "SELECT z.5 FROM (SELECT arrayJoin(serving) AS z) WHERE z.8 = 1")
      s"SELECT source, ordinal, toNullable(least(2., greatest(0., d))) AS distance FROM (SELECT source, ordinal, cosineDistance(${ManifestSql.components("embedding")}, wanted) AS d FROM ($origin) WHERE length(embedding) = length(wanted)) WHERE isFinite(d)"
    } else s"""SELECT source, ordinal, toNullable(least(2., greatest(0., d))) AS distance FROM
       | (SELECT source, ordinal, cosineDistance(arrayMap(x -> toFloat64(x), embedding), wanted) AS d FROM $table
       |  WHERE namespace = {namespace:String} AND (source, stage) IN
       |  (SELECT z.1, arrayJoin(z.7) FROM (SELECT arrayJoin(serving) AS z) WHERE z.8 = 1)
       |  AND length(embedding) = length(wanted)) WHERE isFinite(d)""".stripMargin
    val hybrid = request.mode == RetrievalMode.Hybrid
    val wordLeg = hybrid && request.plan.exists(_.effective)
    val pieceRows = s"SELECT c.*, v.distance AS distance FROM (${analyzed(program)}) AS c LEFT JOIN distances AS v USING (source, ordinal)"
    val perSource = if (request.window == SemanticWindow.Sources) s" QUALIFY row_number() OVER (PARTITION BY source_key ORDER BY distance, $pieceTie) = 1" else ""
    val near = s"SELECT source, ordinal FROM (SELECT * FROM pieces WHERE isNotNull(distance)$perSource) ORDER BY distance, $tie LIMIT ${index.candidatesPerLeg}"
    val reach = if (request.reach == HybridReach.Embedded) " AND compatible" else ""
    val bounded = request.policy == WordCandidates.BoundedPieces
    val words = if (!wordLeg) Nil else {
      val rule = if (bounded) s"AND probe <= ${WordCandidates.HybridLimit}" else "AND credit > 0"
      Option.when(bounded)(s"(SELECT count() FROM (SELECT 1 FROM pieces WHERE matched$reach LIMIT ${WordCandidates.HybridLimit + 1})) AS probe").toList :+
        s"word_leg AS (SELECT source, ordinal FROM pieces WHERE matched$reach $rule ORDER BY credit DESC, $tie LIMIT ${index.candidatesPerLeg})"
    }
    val selected = if (wordLeg) "SELECT source, ordinal FROM vector_leg UNION ALL SELECT source, ordinal FROM word_leg" else "SELECT source, ordinal FROM vector_leg"
    val score = if (hybrid) {
      val k = CandidatePolicy.reciprocalRankConstant
      s"if(credit > 0, 1. / ($k + row_number() OVER (ORDER BY credit DESC, $tie)), 0.) + " +
        s"if(isNotNull(distance), 1. / ($k + row_number() OVER (PARTITION BY isNotNull(distance) ORDER BY distance, $tie)), 0.)"
    } else "1. - assumeNotNull(distance)"
    val steps = List(chosen(true), program.sql, s"arrayMap(x -> toFloat64(x), JSONExtract($vector, 'Array(Float32)')) AS wanted",
      s"distances AS ($distances)", s"pieces AS ($pieceRows)", s"vector_leg AS ($near)", "(SELECT count() FROM vector_leg) AS leg_count") ++ words ++ List(
        s"candidates AS (SELECT * FROM pieces WHERE (source, ordinal) IN ($selected))")
    val coverage = if (!completed) Nil else List(
      "arraySum(z -> if(z.8 = 1, z.9, toUInt64(0)), serving) AS manifest_count",
      "(SELECT count() FROM pieces WHERE compatible AND isNotNull(distance)) AS stored_count")
    VectorSelection(steps ++ coverage, score, if (completed) "manifest_count" else "0", if (completed) "stored_count" else "0",
      program.parameters ++ operands.result() ++ List("rank_profile" -> Parameter.Text(profile.id), "rank_space" -> Parameter.Text(profile.space.id)))
  }

  private final case class VectorSelection(steps: List[String], score: String, expected: String, stored: String, parameters: List[(String, Parameter)])

  def vectorRank(request: RankRequest, program: RankWords.Program, wanted: Vector[Float], resume: Long, bytes: Long,
    vetoes: Option[Array[Byte]]): SnapshotQuery = {
    val v = vectorSelection(request, program, wanted, request.scan == RankRequest.SemanticScan.Completed)
    val flags = new ScopeParameters("rank_veto", index.rankReadLimits.operandBytes - in.operandBytes)
    val (candidates, allowed) = vetoes.fold(("candidates", "NOT veto")) { packed =>
      val wire = flags.binary(packed)
      val keep = s"NOT bitTest(reinterpretAsUInt8(substring($wire, intDiv(pos, 8) + 1, 1)), modulo(pos, 8))"
      (s"(SELECT *, row_number() OVER (ORDER BY $tie) - 1 AS pos FROM candidates)", keep)
    }
    val steps = v.steps :+ s"scored AS (SELECT *, ${v.score} AS score FROM $candidates WHERE $allowed)"
    selectRefs(steps, request, resume, bytes, "leg_count", v.expected, v.stored, v.parameters ++ flags.result())
  }

  /** Exclusion batches see the identical post-leg union and report its dense bit positions, not independently
    * cut windows. A later selection applies the union of those masks before either fusion rank is numbered. */
  def vectorVetoes(request: RankRequest, program: RankWords.Program, wanted: Vector[Float], resume: Long, bytes: Long): SnapshotQuery = {
    val v = vectorSelection(request, program, wanted, completed = false)
    val rows = s"SELECT seq FROM (SELECT row_number() OVER (ORDER BY $tie) AS seq, veto FROM candidates) WHERE veto"
    query(v.steps :+ "(SELECT count() FROM candidates) AS union_count",
      byBytes(rows, "seq", "union_count", "leg_count", "0", "0"), v.parameters ++ frame(resume, bytes))
  }

  def members(program: RankWords.Program, resume: Long, bytes: Long, selection: MemberSelection): SnapshotQuery = {
    val predicate = selection match {
      case MemberSelection.Members if !heads => "matched AND NOT veto"
      case MemberSelection.Members | MemberSelection.Matches => "matched"
      case MemberSelection.Vetoes => "veto"
    }
    val noVeto = if (heads && selection == MemberSelection.Members) " AND countIf(veto) = 0" else ""
    val allPieces = !heads && selection != MemberSelection.Members
    val members = if (allPieces)
      s"""SELECT source, source_key, version, pin, (ordinal, chunk_id) AS best FROM (${analyzed(program)})
         | WHERE $predicate""".stripMargin
    else s"""SELECT source, source_key, version, pin, argMinIf((ordinal, chunk_id), (ordinal, chunk_id), $predicate) AS best
       | FROM (${analyzed(program)})
       | GROUP BY source, source_key, version, pin HAVING countIf($predicate) > 0$noVeto""".stripMargin
    val steps = List(chosen(false), program.sql, s"members AS ($members)")
    val rows = "SELECT *, row_number() OVER (ORDER BY source_key, best.1, best.2) AS seq FROM members"
    query(steps, byBytes(rows, "source, version, pin, best.1, best.2", "0", "0", "0", "0"),
      program.parameters ++ frame(resume, bytes))
  }
}

private[clickhouse] enum MemberSelection { case Members, Matches, Vetoes }

package chronicle

import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.ValueCorpus
import ManifestArchiveInterfaces.*
import ArchiveExpression.*
import ReadSources.Query

/** Raw head predicates and narrow fact relations. Nothing here searches a word, compares a vector,
  * or consults the shared index. UUIDs, integers and decimals have unambiguous array spellings. */
private[chronicle] final class PostgresManifestArchiveSql(archive: PostgresArchive,reader: String,page: Page) {
  import PostgresManifestArchiveSql.*
  private val query=page.query
  private val access=List[Sql.Param](reader,reader,reader)
  private def folded(s: String): String = s"(lower(($s) COLLATE \"pg_unicode_fast\") COLLATE \"C\")"
  private def equal(column: String,value: String): Query = Query(s"COALESCE(${folded(column)}=${folded("?")},false)",List(value))
  private def predicate(p: ArchivePredicate): Query = p match {
    case ArchivePredicate.User(value) => Query("c.owner COLLATE \"C\"=?",List(value))
    case ArchivePredicate.Tag(value) => Query(s"EXISTS(SELECT 1 FROM unnest(c.tags) t(tag) WHERE ${folded("t.tag")}=${folded("?")})",List(value))
    case ArchivePredicate.Project(value) => equal("c.metadata->>'project'",value)
    case ArchivePredicate.Branch(value) => equal("c.metadata->>'gitBranch'",value)
    case ArchivePredicate.Producer(value) => equal("c.metadata->>'producer'",value)
    case ArchivePredicate.Model(value) => equal("c.metadata->>'model'",value)
    case ArchivePredicate.Format(value) => equal("c.source->>'format'",value.toString)
    case ArchivePredicate.YoloProfile(value) => Query(s"COALESCE((${RecordedYoloProfile.sql("c.source")}) COLLATE \"C\"=?,false)",List(value))
    case ArchivePredicate.Agent(value) => Query(AgentKind.sql("c.source",value),Nil)
    case ArchivePredicate.Status(ArchiveStatus.Unscheduled) => Query("c.job_id IS NULL",Nil)
    case ArchivePredicate.Status(value) => Query("COALESCE(c.job_state=?,false)",List(value.toString))
    case ArchivePredicate.After(value) => Query("COALESCE(c.last_timestamp_order>=?::numeric,false)",List(ArchiveProjection.timestampOrder(value)))
    case ArchivePredicate.Before(value) => Query("COALESCE(c.last_timestamp_order<?::numeric,false)",List(ArchiveProjection.timestampOrder(value)))
  }
  private def expression(tree: ArchiveExpression,text: String => String): Query = {
    def binary(a: ArchiveExpression,b: ArchiveExpression,op: String): Query = {
      val (x,y)=(expression(a,text),expression(b,text))
      Query(s"(${x.sql} $op ${y.sql})",x.args++y.args)
    }
    tree match {
      case True => Query("true",Nil)
      case Text(name) => Query(text(name),Nil)
      case Field(p) => predicate(p)
      case And(a,b) => binary(a,b,"AND")
      case Or(a,b) => binary(a,b,"OR")
      case Not(inner) => val x=expression(inner,text); Query(s"NOT (${x.sql})",x.args)
    }
  }
  private def fieldOnly(tree: ArchiveExpression): Query = expression(tree,_ => throw DomainError("internal","text in Archive field statement"))
  private def needs(tree: ArchiveExpression)(matchField: ArchivePredicate => Boolean): Boolean = tree match {
    case Field(p) => matchField(p)
    case And(a,b) => needs(a)(matchField) || needs(b)(matchField)
    case Or(a,b) => needs(a)(matchField) || needs(b)(matchField)
    case Not(x) => needs(x)(matchField)
    case _ => false
  }
  private def tagged(trees: List[ArchiveExpression]): Boolean = trees.exists(t => needs(t) { case ArchivePredicate.Tag(_) => true; case _ => false })
  private def staged(trees: List[ArchiveExpression]): Boolean = trees.exists(t => needs(t) { case ArchivePredicate.Status(_) => true; case _ => false })
  private def tags(metadata: String,g: String): String =
    s"""ARRAY(SELECT tag FROM (SELECT jsonb_array_elements_text($metadata->'tags') COLLATE "C" AS tag
      UNION SELECT t.tag COLLATE "C" FROM ${GenerationRows.tags(s"$g.id",s"$g.lineage",s"$g.lineage_version")} t) values_at_head
      ORDER BY ${folded("tag")},tag COLLATE "C")"""
  private def jobJoin(s: String): String =
    s"""LEFT JOIN ch_owner_targets ot ON ot.owner=$s.owner LEFT JOIN ch_jobs j ON j.session_id=$s.id AND j.revision=$s.revision AND j.profile=ot.profile
      CROSS JOIN ${IndexedJobRead.effective("j",s"$s.owner",s"$s.indexing_allowed")} effective"""
  private val jobBits="j.id AS job_id,effective.state AS job_state"
  private def corpus(allTags: Boolean,status: Boolean): String = {
    val tagCol=if(allTags) s",${tags("i.metadata","g")} AS tags" else ""
    val tagJoin=if(allTags) "LEFT JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id AND s.indexing_allowed" else ""
    s"""readable AS MATERIALIZED(SELECT s.id,s.owner,s.revision,s.published,${archive.indexingAllowed} AS indexing_allowed FROM ch_sources s WHERE ${archive.visible}),
      corpus AS ${if(allTags) "MATERIALIZED" else ""}(SELECT s.*,i.metadata,i.source,i.last_timestamp_order,i.message_count$tagCol${if(status) s",$jobBits" else ""}
      FROM readable s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision
      $tagJoin ${if(status) jobJoin("s") else ""})"""
  }
  def ids(tree: ArchiveExpression): Query = {
    val where=fieldOnly(tree)
    Query(s"WITH ${corpus(tagged(List(tree)),staged(List(tree)))} SELECT c.id FROM corpus c WHERE ${where.sql} ORDER BY c.id",access++where.args)
  }
  private def column: String = query.sort match {
    case ArchiveSort.LastTimestamp => "c.last_timestamp_order"
    case ArchiveSort.MessageCount => "c.message_count::numeric"
    case ArchiveSort.Title => folded("c.metadata->>'title'")
    case ArchiveSort.Owner => folded("c.owner")
    case ArchiveSort.Project => folded("c.metadata->>'project'")
    case ArchiveSort.Branch => folded("c.metadata->>'gitBranch'")
    case ArchiveSort.Producer => folded("c.metadata->>'producer'")
    case ArchiveSort.Format => folded("c.source->>'format'")
    case ArchiveSort.Model => folded("c.metadata->>'model'")
    case ArchiveSort.Status => "c.job_state COLLATE \"C\""
    case ArchiveSort.Tags => folded("c.tags[1]")
  }
  def anchor(position: ArchiveCursor,revision: Int): Query = Query(s"""SELECT $column AS sort_value FROM
    (SELECT s.owner,i.metadata FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=?
     WHERE s.id=? AND ${archive.visible}) c""",List[Sql.Param](revision,position.id)++access)

  private def seek(position: Option[ArchiveCursor],ranked: Boolean): Query = position.fold(Query("true",Nil)) { p =>
    if(ranked) {
      val score=p.relevanceScore.getOrElse(throw DomainError("internal","missing ranked Archive cursor score"))
      p.last match {
        case None => Query("(relevance<?::numeric OR (relevance=?::numeric AND sort_key IS NULL AND id>?))",List(score,score,p.id))
        case Some(last) => Query("(relevance<?::numeric OR (relevance=?::numeric AND (sort_key<?::numeric OR sort_key IS NULL OR (sort_key=?::numeric AND id>?))))",List(score,score,last,last,p.id))
      }
    } else p.last match {
      case None => Query("sort_key IS NULL AND id>?",List(p.id))
      case Some(last) =>
        if(ArchiveRows.numeric(query.sort)) Check(last.matches("-?[0-9]{1,19}(\\.[0-9]{1,9})?"),"invalid","invalid numeric Archive cursor")
        val cast=if(ArchiveRows.numeric(query.sort)) "::numeric" else " COLLATE \"C\""
        val op=if(query.direction==SortDirection.Asc) ">" else "<"
        Query(s"(sort_key $op ?$cast OR (sort_key=?$cast AND id>?) OR sort_key IS NULL)",List(last,last,p.id))
    }
  }

  def browse(position: Option[ArchiveCursor]): Query = list(Facts(Vector.empty,Vector.empty),position,false)
  def list(facts: Facts,position: Option[ArchiveCursor],indexed: Boolean): Query = {
    val ranked=indexed && ArchiveExpression.relevanceOrdered(query,page.parsed)
    val tree=page.parsed.expression
    val allTags=query.sort==ArchiveSort.Tags || tagged(List(tree))
    val status=query.sort==ArchiveSort.Status || staged(List(tree))
    val flags=if(indexed) flagsOf(facts) else Vector.empty
    val scores=if(ranked) ManifestArchiveRules.listScores(page.parsed,facts).toVector else Vector.empty
    val membership=if(indexed) s"""flags AS (SELECT id,array_agg(term) AS terms,
      bool_or(head AND term=ANY(?::int[])) AS head_match,bool_or(piece AND term=ANY(?::int[])) AS piece_match
      FROM unnest(?::uuid[],?::int[],?::boolean[],?::boolean[]) f(id,term,head,piece) GROUP BY id),""" else ""
    val positive=array(ArchiveExpression.positiveTerms(page.parsed))
    val bindings=if(indexed) List[Sql.Param](positive,positive,array(flags.map(_.id)),array(flags.map(_.term)),array(flags.map(_.head)),array(flags.map(_.piece))) else Nil
    val rankSql=if(ranked) "scores AS (SELECT * FROM unnest(?::uuid[],?::numeric[]) f(id,score))," else ""
    val rankArgs=if(ranked) List[Sql.Param](array(scores.map((source,_) => uuid(source))),array(scores.map(_._2.toPlainString))) else Nil
    val where=if(indexed) expression(tree,n => s"COALESCE(${page.parsed.termIndex(n)}=ANY(f.terms),false)") else fieldOnly(tree)
    val key=if(ranked) "c.last_timestamp_order" else column
    val score=if(ranked) "coalesce(sc.score,0)" else "0::numeric"
    val fJoin=if(indexed) "LEFT JOIN flags f ON f.id=c.id AND c.indexing_allowed" else ""
    val sJoin=if(ranked) "LEFT JOIN scores sc ON sc.id=c.id AND c.indexing_allowed" else ""
    val (h,p)=if(indexed) ("coalesce(f.head_match,false)","coalesce(f.piece_match,false)") else ("false","false")
    val tagColumn=if(allTags) s",c.tags[1:${ArchiveRows.shownTags}] AS shown_tags" else ""
    val matched=s"""$membership$rankSql${corpus(allTags,status)}, matched AS MATERIALIZED(
      SELECT c.id,$key AS sort_key,$score AS relevance,$h AS head_match,$p AS piece_match$tagColumn
      FROM corpus c $fJoin $sJoin WHERE ${where.sql})"""
    selection(Query(matched,bindings++rankArgs++access++where.args),position,ranked,allTags,false)
  }
  def clauses(facts: Facts,clauses: List[ArchiveClause],position: Option[ArchiveCursor]): Query = {
    val head=flagsOf(Facts(facts.words,Vector.empty)).filter(_.head)
    val pieces=facts.candidates.groupMapReduce(c => uuid(c.ref.source))(c => ManifestArchiveRules.pieceScore(c.ref.score,uuid(c.ref.source),uuid(c.ref.chunkId)))((a,b) => a.max(b)).toVector
    val formulas=clauses.map(_.filter)
    val allTags=tagged(formulas)
    val flags=clauses.zipWithIndex.map { (clause,index) =>
      val filter=fieldOnly(clause.filter)
      Query(s"($index=ANY(f.terms) AND ${filter.sql})",filter.args)
    }
    val headMatch=if(flags.isEmpty) "false" else flags.map(_.sql).mkString("coalesce(("," OR ","),false)")
    val tagColumn=if(allTags) s",c.tags[1:${ArchiveRows.shownTags}] AS shown_tags" else ""
    val matched=s"""flags AS (SELECT id,array_agg(term) AS terms FROM unnest(?::uuid[],?::int[]) f(id,term) GROUP BY id),
      scores AS (SELECT * FROM unnest(?::uuid[],?::numeric[]) f(id,score)),${corpus(allTags,staged(formulas))},
      matched AS MATERIALIZED(SELECT c.id,c.last_timestamp_order AS sort_key,
        greatest(sc.score,CASE WHEN h.head_match THEN ?::numeric END) AS relevance,
        h.head_match,sc.id IS NOT NULL AS piece_match$tagColumn
      FROM corpus c LEFT JOIN flags f ON f.id=c.id LEFT JOIN scores sc ON sc.id=c.id
      CROSS JOIN LATERAL(SELECT $headMatch AS head_match OFFSET 0) h
      WHERE c.indexing_allowed AND (h.head_match OR sc.id IS NOT NULL))"""
    val args=List[Sql.Param](array(head.map(_.id)),array(head.map(_.term)),array(pieces.map(_._1)),array(pieces.map(_._2.toPlainString)))++
      access++List(ManifestArchiveRules.flatScore.toPlainString)++flags.flatMap(_.args)
    selection(Query(matched,args),position,true,allTags,true)
  }

  private def selection(matched: Query,position: Option[ArchiveCursor],ranked: Boolean,eagerTags: Boolean,clauses: Boolean): Query = {
    val cursor=seek(position,ranked)
    val direction=if(ranked || query.direction==SortDirection.Desc) "DESC" else "ASC"
    val order=(if(ranked) "relevance DESC," else "")+s"sort_key $direction NULLS LAST,id"
    val display=if(eagerTags) "p.shown_tags" else s"(${tags("i.metadata","g")})[1:${ArchiveRows.shownTags}]"
    // Lookahead is a key only for clauses. For a list it is also a charged row, but has no witnesses.
    Query(s"""WITH ${matched.sql}, sought AS MATERIALIZED(SELECT * FROM matched WHERE ${cursor.sql} ORDER BY $order LIMIT ?),
      positions AS (SELECT *,row_number() OVER(ORDER BY $order) AS page_no FROM sought),
      selected AS MATERIALIZED(SELECT p.page_no,p.id,p.sort_key::text AS sort_value,p.relevance::text AS score,p.head_match,p.piece_match,
        s.owner,s.revision,i.metadata,i.source,i.completion,i.redacted,i.last_timestamp,i.message_count,
        g.revision AS indexed_revision,g.id AS generation,g.passage_format AS published_format,
        $jobBits,effective.attempts AS job_attempts,j.error AS job_error,j.failure_stage,effective.completed_windows,effective.total_windows,
        $display AS tag_values
      FROM positions p JOIN readable s ON s.id=p.id JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision
      LEFT JOIN ch_generations g ON g.id=s.published AND g.session_id=s.id AND s.indexing_allowed ${jobJoin("s")}
      ${if(clauses) "WHERE p.page_no<=?" else ""})
      SELECT counted.total,(SELECT count(*) FROM sought)>? AS more,selected.*
      FROM (SELECT count(*) AS total FROM matched) counted LEFT JOIN selected ON true""",
      matched.args++cursor.args++List(query.limit+1)++Option.when(clauses)(query.limit)++List(query.limit))
  }
}

private[chronicle] object PostgresManifestArchiveSql {
  def array(values: IterableOnce[Any]): String = values.iterator.mkString("{",",","}")
  def mismatch(): Nothing = throw DomainError("projection","inconsistent Archive selection")
  def uuid(text: String): UUID = try {
    val id=UUID.fromString(text)
    if(id.toString!=text) mismatch()
    id
  } catch { case _: IllegalArgumentException => mismatch() }
  private case class Flag(id: UUID,term: Int,head: Boolean,piece: Boolean)
  private def flagsOf(facts: Facts): Vector[Flag] = {
    val words=facts.words.iterator.map(w => Flag(uuid(w.source),w.index,w.corpus==ValueCorpus.Heads,w.corpus==ValueCorpus.Publications))
    val candidates=facts.candidates.iterator.map(c => Flag(uuid(c.ref.source),c.index,false,true))
    (words++candidates).toVector.distinct
  }
}

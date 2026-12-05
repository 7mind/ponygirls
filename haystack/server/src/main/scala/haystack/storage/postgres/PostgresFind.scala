package haystack.storage.postgres

import haystack.domain.{DocumentCodec, ItemKey}
import haystack.query.*
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{RetrievalError, RetrievalReads, UnavailableReason}
import java.sql.{Connection, ResultSet}

/** One page of the unified search (`ItemRepository.find`) on the connection of one transaction that reads one state.
  * Closed templates only, as [[PostgresSearch]]: the query's literals, the keys and contributions of the nearest sets
  * and the position of a cursor are bound values.
  *
  * '''Statements.''' For each search text, where the mode reads nearest sets: the index's own statements for each
  * read of its ranking (`Nearest.read` over the index's reads on this connection: a page, then as many hits a read
  * as the input's bounds give), and for each page of a read that the set needs one statement that says of that
  * page's records whether the store holds them and whether they pass the text's context. Then one statement for
  * the page: the nearest sets are joined to the items as bound arrays, a search text is true by its words, by its
  * join or by either, and everything else of the query is compiled as the item search compiles it. In relevance order
  * that statement scores, counts and orders the whole selection and returns the summaries of one page of it; in a
  * column order it is the item search's statement over that selection. With evidence, one more statement reads, of
  * the page's records only, the beginning of each description and the stored texts of those that matched by their
  * words; no other statement reads a description or a stored text. */
private[storage] object PostgresFind {
  /** A piece of a statement with the values of its placeholders, in the order of its text. */
  private final case class Part(sql: String, values: Vector[Any])
  private object Part {
    def text(sql: String): Part = Part(sql, Vector.empty)
    def bound(value: Any): Part = Part("?", Vector(value))
    def join(parts: Seq[Part], separator: String): Part = Part(parts.map(_.sql).mkString(separator), parts.flatMap(_.values).toVector)
  }
  extension (context: StringContext) private def sql(parts: Part*): Part = Part(context.s(parts.map(_.sql)*), parts.flatMap(_.values).toVector)

  /** A node of the Browse language as the item search compiles it, over `items i` and `item_search s`. */
  private def browse(policy: Option[IndexingPolicy], node: AstNode): Part = {
    val context = new PostgresSearch.Context(policy)
    val compiled = PostgresSearch.node(node, context)
    Part(compiled, context.values.result())
  }
  private def strings(values: Vector[String]): Part = Part.bound(Sql.TextArray(values))
  private def wordsColumn(text: Int): String = s"lex_$text"
  private def nearestAlias(text: Int): String = s"n_$text"
  /** One code point more than an excerpt has code units: enough to say whether the description goes on. */
  private val DescriptionBeginning = s"left(i.document->>'description',${Evidence.Chars + 1})"

  /** The levels at which every statement of a transaction reads the state its first one saw. */
  private val SnapshotLevels = Set(Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_SERIALIZABLE)
  val NoSnapshotText = "find requires a repeatable-read transaction"

  /** What the store says of the published revisions of one page of hits of `text`, one row for each in their order:
    * whether it holds the revision (a current item of the key whose revision is not below it: revisions have no gap),
    * and whether that item passes the text's context. */
  private def verdicts(text: SearchText, published: Vector[PublishedRevision], policy: Option[IndexingPolicy]): Part = {
    val context = if (text.context.isEmpty) Part.text("TRUE") else browse(policy, AstNode.And(text.context))
    val revisions = strings(published.map(_.revision.toString))
    sql"""SELECT (i.project_id IS NOT NULL AND i.revision>=h.revision) AS present,$context AS passes
      FROM unnest(${strings(published.map(_.key.project))}::text[],${strings(published.map(_.key.item))}::text[],$revisions::bigint[]) WITH ORDINALITY AS h(project_id,item_id,revision,ord)
      LEFT JOIN items i ON i.project_id=h.project_id AND i.item_id=h.item_id
      LEFT JOIN item_search s ON s.project_id=i.project_id AND s.item_id=i.item_id ORDER BY h.ord"""
  }
  /** The nearest set of each search text, by number; none in a mode that reads none. */
  private def nearest(c: Connection, input: FindInput, index: Option[RetrievalReads], policy: Option[IndexingPolicy]): Vector[NearestSet] =
    if (!input.nearest) Vector.empty else {
      val view = index.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      input.plan.texts.map { text =>
        Nearest.read(view, text, input.vectors(text.number), input.plan.includeArchived, input.now, input.bounds, published =>
          if (published.isEmpty) Vector.empty else {
            val statement = verdicts(text, published, policy)
            Sql.rows(c, statement.sql, statement.values) { r =>
              if (!r.getBoolean("present")) ContextVerdict.Absent else if (r.getBoolean("passes")) ContextVerdict.Passes else ContextVerdict.Fails
            }
          })
      }
    }

  /** The statement of the page: `input.limit` rows after the input's position and one more, in the input's order.
    * `nearest`: the sets of [[nearest]]. In relevance order its first row carries `total` also where the page is
    * empty, and a row of the page has a key. */
  private def page(input: FindInput, nearest: Vector[NearestSet], policy: Option[IndexingPolicy]): Part = {
    val plan = input.plan
    val texts = plan.texts.map(_.number)
    val joins = Part.join(nearest.zipWithIndex.map { (set, text) =>
      val n = Part.text(nearestAlias(text))
      val contributions = strings(set.members.map(member => Score.text(Score.contribution(member.rank))))
      sql" LEFT JOIN unnest(${strings(set.members.map(_.key.project))}::text[],${strings(set.members.map(_.key.item))}::text[],$contributions::numeric[]) AS $n(project_id,item_id,contribution) ON $n.project_id=i.project_id AND $n.item_id=i.item_id"
    }, "")
    // The lateral names each search text's lexical condition: it stands once in the statement's text, so its
    // placeholders are bound once. PostgreSQL still expands it wherever the name is used.
    val words = if (!input.lexical) Part.text("") else {
      val columns = plan.texts.map(text => sql"${browse(policy, AstNode.And(text.atoms))} AS ${Part.text(wordsColumn(text.number))}")
      sql" CROSS JOIN LATERAL(SELECT ${Part.join(columns, ",")}) m"
    }
    def matches(text: Int): String =
      (Option.when(input.lexical)(s"m.${wordsColumn(text)}") ++ Option.when(input.nearest)(s"${nearestAlias(text)}.project_id IS NOT NULL")).mkString("(", " OR ", ")")
    def tree(node: FindNode): Part = node match {
      case FindNode.And(children) => sql"(${Part.join(children.map(tree), " AND ")})"
      case FindNode.Or(children) => sql"(${Part.join(children.map(tree), " OR ")})"
      case FindNode.Pred(pred) => browse(policy, AstNode.Pred(pred))
      case FindNode.Not(child) => browse(policy, AstNode.Not(child))
      case FindNode.Matches(text) => Part.text(matches(text))
    }
    val selection = sql"FROM items i LEFT JOIN item_search s USING(project_id,item_id)$joins$words WHERE ${tree(plan.tree)}"
    def flags(of: String): Part = Part.text(if (input.lexical) texts.map(text => s",$of.${wordsColumn(text)}").mkString else "")
    val summary = Part.text(PostgresSearch.summaryColumns)
    val limit = Part.bound(input.limit + 1)
    input.order match {
      case FindOrder.Column(sort) =>
        Search.validateSort(sort)
        val context = new PostgresSearch.Context(policy)
        val (following, order) = PostgresSearch.keyset(sort, input.after.collect { case FindPosition.Column(at) => at }, context)
        val after = following.fold(Part.text(""))(filter => Part(s" AND ($filter)", context.values.result()))
        val matched = flags("m")
        sql"SELECT $summary$matched $selection$after ORDER BY ${Part.text(order)} LIMIT $limit"
      case FindOrder.Relevance =>
        val byWords = Part.bound(Score.text(Score.contribution(Score.LexicalRank)))
        val score = Part.join(texts.flatMap { text =>
          Option.when(input.lexical)(sql"(CASE WHEN m.${Part.text(wordsColumn(text))} THEN $byWords::numeric ELSE 0::numeric END)") ++
            Option.when(input.nearest)(Part.text(s"COALESCE(${nearestAlias(text)}.contribution,0::numeric)"))
        }, "+")
        val after = input.after.collect { case at: FindPosition.Relevance => at }.fold(Part.text("")) { at =>
          val scoreAt = Part.bound(Score.text(at.score))
          val timeAt = Part.bound(at.modifiedAt.toString)
          sql""" WHERE score<$scoreAt::numeric OR (score=$scoreAt::numeric AND modified_at<$timeAt::timestamptz)
            OR (score=$scoreAt::numeric AND modified_at=$timeAt::timestamptz AND (project_id COLLATE "C",item_id COLLATE "C")>(${Part.bound(at.project)}::text COLLATE "C",${Part.bound(at.item)}::text COLLATE "C"))"""
        }
        val order = Part.text("""score DESC,modified_at DESC,project_id COLLATE "C",item_id COLLATE "C"""")
        val pageOrder = Part.text("""page.score DESC,page.modified_at DESC,page.project_id COLLATE "C",page.item_id COLLATE "C"""")
        val matched = flags("m")
        val matchedOfPage = flags("page")
        sql"""WITH selected AS MATERIALIZED(SELECT i.project_id,i.item_id,i.modified_at$matched,$score AS score $selection)
          SELECT counted.total,page.score$matchedOfPage,$summary
          FROM (SELECT count(*) AS total FROM selected) counted
          LEFT JOIN LATERAL(SELECT * FROM selected$after ORDER BY $order LIMIT $limit) page ON true
          LEFT JOIN items i ON i.project_id=page.project_id AND i.item_id=page.item_id
          ORDER BY $pageOrder"""
    }
  }

  /** A row of the page's statement: the summary, the score in relevance order, and the first search text the record
    * matches by its words. */
  private final case class Found(summary: SearchSummary, score: Option[BigDecimal], byWords: Option[Int]) {
    def key: ItemKey = ItemKey(summary.project, summary.item)
  }
  /** What evidence shows of a record beside its hit: the beginning of its description and, for one that matched by
    * its words, its stored text. */
  private final case class Shown(description: String, document: Option[String])
  private def shown(c: Connection, rows: Vector[Found]): Map[ItemKey, Shown] =
    if (rows.isEmpty) Map.empty
    else Sql.rows(c, s"SELECT i.project_id,i.item_id,$DescriptionBeginning,CASE WHEN k.by_words THEN i.document_text END FROM items i JOIN unnest(?::text[],?::text[],?::boolean[]) AS k(project_id,item_id,by_words) ON k.project_id=i.project_id AND k.item_id=i.item_id",
      Seq(Sql.TextArray(rows.map(_.key.project)), Sql.TextArray(rows.map(_.key.item)), Sql.TextArray(rows.map(_.byWords.nonEmpty.toString)))) { r =>
        ItemKey(r.getString(1), r.getString(2)) -> Shown(r.getString(3), Option(r.getString(4)))
      }.toMap

  /** `c`: the connection of a transaction at one snapshot; any other is refused before anything is read. `index`: the
    * reads of the index the items are projected into, on `c`; none for a repository that projects into none. `policy`:
    * what binds the free-text atoms to the accounts' indexing preferences, as in [[PostgresSearch]]. */
  def find(c: Connection, input: FindInput, index: Option[RetrievalReads], policy: Option[IndexingPolicy]): FindPage = {
    if (c.getAutoCommit || !SnapshotLevels(c.getTransactionIsolation)) throw new IllegalStateException(NoSnapshotText)
    val plan = input.plan
    val sets = nearest(c, input, index, policy)
    val members = sets.map(_.members.iterator.map(member => member.key -> member).toMap)
    val statement = page(input, sets, policy)
    val scored = input.order == FindOrder.Relevance
    def found(r: ResultSet): Found = Found(PostgresSearch.summary(r), Option.when(scored)(BigDecimal(r.getBigDecimal("score"))),
      if (input.lexical) plan.texts.map(_.number).find(text => r.getBoolean(wordsColumn(text))) else None)
    val (rows, total) = if (scored) {
      val read = Sql.rows(c, statement.sql, statement.values)(r => r.getLong("total") -> Option.when(r.getString("project_id") != null)(found(r)))
      (read.flatMap(_._2), Some(read.head._1))
    } else (Sql.rows(c, statement.sql, statement.values)(found), None)
    val onPage = rows.take(input.limit)
    val evidence = Option.when(input.evidence)(shown(c, onPage))
    FindPage(onPage.map { row =>
      val record = evidence.map(_(row.key))
      val byWords = for (of <- record; text <- row.byWords) yield Evidence.words(DocumentCodec.decodeStored(of.document.get), row.summary.revision, plan.texts(text))
      val byMeaning = record.flatMap(_ => members.iterator.flatMap(_.get(row.key)).nextOption()).map(Evidence.meaning)
      FindRow(row.summary, row.score, record.map(of => Evidence.description(of.description)), byWords.toVector ++ byMeaning)
    }, rows.length > input.limit, total, sets.map(_.pending).maxOption.getOrElse(0L))
  }
}

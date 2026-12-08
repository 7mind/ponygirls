package chronicle

import chronicle.api.{ArchiveQuery, ArchiveSort, SearchMode, SortDirection}
import io.circe.{Decoder, DecodingFailure}

/** The clauses of an Archive expression and the route of a request: OR.R24 and OR.R38 of
  * docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md (sections 6.1 and 6.2), over tests/archive-clauses.json,
  * whose expected values were written by hand from that text.
  *
  * An entry of the file: `expression`, as typed (its mode is its directive's); `preferRelevance`, `false` where the
  * request does not prefer relevance (absent: it does); `clauses`, the expected clauses in order, or `"none"` where the
  * conversion ends at the bound; `route`, `"clauses"` (those of `clauses`) or `"statements"`. A clause: `texts`, its
  * terms in order, each as its items; `excluded`, terms likewise (absent: none); `filter`, a typed expression of fields
  * (absent: none), compared as the tree it parses to. `holds` says what of the specification the entry is there for;
  * nothing reads it. */
class ArchiveClausesTest extends munit.FunSuite {
  import ArchiveExpression.{Not, Text, True}

  private final case class Entry(name: String, expression: String, preferRelevance: Boolean, clauses: Option[List[ArchiveClause]], route: ClauseRoute) {
    def clue: String = s"$name: «$expression»"
    def parsed: ParsedArchiveExpression = ArchiveExpression.parse(expression)
    def query: ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,ArchiveSearchPolicy.maximumPageSize,preferRelevance)
  }
  private given Decoder[TextTerm] = Decoder[List[String]].map(TextTerm(_))
  private given Decoder[ArchiveClause] = Decoder.instance { c =>
    for {
      texts <- c.get[List[TextTerm]]("texts")
      excluded <- c.get[Option[List[TextTerm]]]("excluded")
      filter <- c.get[Option[String]]("filter")
    } yield ArchiveClause(texts,excluded.toList.flatten.toSet,filter.fold[ArchiveExpression](True)(ArchiveExpression.parse(_).expression))
  }
  private given Decoder[Entry] = Decoder.instance { c =>
    val bound=Decoder[String].emap(value => Either.cond(value=="none",Option.empty[List[ArchiveClause]],s"clauses: $value"))
    for {
      name <- c.get[String]("name")
      expression <- c.get[String]("expression")
      preferRelevance <- c.get[Option[Boolean]]("preferRelevance")
      clauses <- c.get("clauses")(using Decoder[List[ArchiveClause]].map(Option(_)).or(bound))
      route <- c.get[String]("route").flatMap {
        case "clauses" => clauses.map(ClauseRoute.Clauses(_)).toRight(DecodingFailure(s"$name: the route by clauses of no clauses",c.history))
        case "statements" => Right(ClauseRoute.Statements)
        case other => Left(DecodingFailure(s"$name: route $other",c.history))
      }
    } yield Entry(name,expression,preferRelevance.getOrElse(true),clauses,route)
  }
  private val entries=io.circe.parser.decode[List[Entry]](java.nio.file.Files.readString(java.nio.file.Path.of("tests/archive-clauses.json"))).toTry.get

  entries.foreach { entry =>
    test(s"OR.R24 specified: the clauses of «${entry.name}»") {
      assertEquals(ArchiveClauses.of(entry.parsed),entry.clauses,entry.clue)
    }
    test(s"OR.R38 specified: the route of «${entry.name}»") {
      assertEquals(ArchiveClauses.route(entry.query,entry.parsed),entry.route,entry.clue)
    }
  }

  private def term(items: String*): TextTerm = TextTerm(items.toList)

  test("specified: a clause's text is the texts of its terms joined by one space; its items are every item of every term, in order, each once") {
    val clause=ArchiveClause(List(term("a","b c"),term("b c","d"),term("a")),Set(term("x")),True)
    assertEquals(clause.text,"a b c b c d a")
    assertEquals(clause.items,List("a","b c","d"))
    val textless=ArchiveClause(Nil,Set(term("x")),True)
    assertEquals(textless.text,"")
    assertEquals(textless.items,Nil)
  }

  test("specified: a clause that holds a text twice, or a text in its filter, is no clause: internal") {
    assertEquals(intercept[DomainError](ArchiveClause(List(term("a"),term("b"),term("a")),Set.empty,True)).code,"internal")
    assertEquals(intercept[DomainError](ArchiveClause(List(term("a")),Set.empty,Not(Text("b")))).code,"internal")
  }

  test("specified: an empty expression under a NOT, which the parser gives for no input, has no clauses: internal") {
    assertEquals(intercept[DomainError](ArchiveClauses.of(ParsedArchiveExpression(Not(True),SearchMode.Hybrid,Nil,True))).code,"internal")
  }
}

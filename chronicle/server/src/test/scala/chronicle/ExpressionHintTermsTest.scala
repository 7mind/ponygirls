package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant

/** The hint index reads an expression by the rule of the view it serves (owner decisions Q111 and Q112): for the
  * Archive target the operators are AND, OR and NOT in capitals, and the bounds count a run of items as one term unless
  * the expression says `mode:lexical`; for the Activity targets an operator is one in any letter case and every item
  * counts. What ArchiveExpression and ActivityExpression accept and refuse of these inputs is
  * ArchiveTermExpressionTest's. */
class ExpressionHintTermsTest extends munit.FunSuite {
  private val archive=ExpressionHintTarget.Archive()
  private val collectors=ExpressionHintTarget.ActivityCollectors()
  private val jobs=ExpressionHintTarget.ActivityJobs(ActivityJobScope.All,None)
  private val now=Instant.parse("2026-12-07T12:00:00Z")
  private def index(values: List[String]): ExpressionHintIndex = new CorpusExpressionHintIndex(new ExpressionHintStore {
    def read(reader: String,target: ExpressionHintTarget,field: Option[HintField],prefix: String,limit: Int): HintValues =
      HintValues(now,if(field.isEmpty) Nil else values.filter(value => value.nonEmpty && value.getBytes(UTF_8).length<=512 && value.startsWith(prefix)).take(limit),false)
  })
  private def request(marked: String,target: ExpressionHintTarget): ExpressionHintQuery = {
    val caret=marked.indexOf('¦')
    Check(caret>=0 && marked.indexOf('¦',caret+1)<0,"test","one fixture caret required")
    ExpressionHintQuery(target,marked.patch(caret,"",1),caret,20)
  }
  private def hints(marked: String,target: ExpressionHintTarget,values: List[String]=Nil): ExpressionHintsResult = index(values).hints("a",request(marked,target))
  private def accepted(expression: String,target: ExpressionHintTarget): Unit =
    try index(Nil).hints("a",ExpressionHintQuery(target,expression,expression.length,20)) catch { case DomainError(code,detail) => fail(s"refused ($code, $detail): ${expression.take(60)}") }
  private def refused(expression: String,target: ExpressionHintTarget): Unit =
    assertEquals(intercept[DomainError](index(Nil).hints("a",ExpressionHintQuery(target,expression,expression.length,20))).code,"invalid",expression.take(60))
  private def replaced(marked: String,target: ExpressionHintTarget,values: List[String]): String = {
    val q=request(marked,target); val r=index(values).hints("a",q)
    q.expression.substring(0,r.replaceStartUtf16)+r.hints.head.insertText+q.expression.substring(r.replaceEndUtf16)
  }
  private val distinct=(1 to 17).map(index => s"text$index").toList
  private val forty=(1 to 40).map(index => s"w$index").mkString(" ")
  /** Four words within the bound of a literal whose run is one character over the bound of a term's text. */
  private val overLong=List(512,512,512,510).zipWithIndex.map((length,index) => ('a'+index).toChar.toString*length).mkString(" ")

  test("specified: the Archive target counts a run as one term and one node, as the parser of its view does") {
    List(forty,List.fill(33)("x").mkString(" "),distinct.mkString(" "),"mode:semantic "+forty,distinct.take(16).mkString(" AND "),"NOT "+List.fill(31)("x").mkString(" AND ")+" AND x y z").foreach { expression =>
      accepted(expression,archive); ArchiveExpression.parse(expression)
    }
    List(distinct.mkString(" AND "),distinct.take(16).mkString(" OR ")+" OR text1 text2",overLong,"mode:semantic "+overLong,List.fill(33)("x").mkString(" AND "),"x "*129).foreach { expression =>
      refused(expression,archive); assertEquals(intercept[DomainError](ArchiveExpression.parse(expression)).code,"invalid",expression.take(60))
    }
  }
  test("specified: with mode:lexical the Archive target counts every item, as before") {
    List("mode:lexical "+forty,forty+" mode:lexical",List.fill(33)("x").mkString(" ")+" mode:lexical","mode:lexical "+distinct.mkString(" "),"mode:\"LEXICAL\" "+distinct.mkString(" ")).foreach { expression =>
      refused(expression,archive); assertEquals(intercept[DomainError](ArchiveExpression.parse(expression)).code,"invalid",expression.take(60))
    }
    List("mode:lexical "+overLong,"mode:lexical ("+distinct.take(16).mkString(" OR ")+" OR text1 text2)").foreach { expression =>
      accepted(expression,archive); ArchiveExpression.parse(expression)
    }
  }
  test("specified: the Activity targets count every item, as before") {
    for(target <- List(jobs,collectors); expression <- List(List.fill(33)("x").mkString(" "),distinct.mkString(" "),forty)) refused(expression,target)
    assertEquals(intercept[DomainError](ActivityExpression.jobs(forty)).code,"invalid")
    for(target <- List(jobs,collectors)) accepted(overLong,target)
  }
  test("specified: and, or and not in small letters are words to the Archive target and operators to the Activity targets") {
    // A mode is offered beside an `or` that is a word, and not under a written OR.
    assertEquals(hints("text or mode:¦",archive).hints.map(_.label),List("hybrid","lexical","semantic"))
    assertEquals(hints("text OR mode:¦",archive).hints,Nil)
    // A word after a field's colon is its value: the hint replaces it. An operator is not consumed.
    assertEquals(replaced("project:¦ and tag:keep",archive,List("new")),"project:\"new\" tag:keep")
    assertEquals(replaced("project:¦ AND tag:keep",archive,List("new")),"project:\"new\" AND tag:keep")
    assertEquals(replaced("project:¦ and tag:keep",jobs,List("new")),"project:\"new\" and tag:keep")
    assertEquals(replaced("project:¦ or tag:keep",jobs,List("new")),"project:\"new\" or tag:keep")
    assertEquals(ArchiveExpression.parse("project: and tag:keep").expression,ArchiveExpression.And(ArchiveExpression.Field(ArchivePredicate.Project("and")),ArchiveExpression.Field(ArchivePredicate.Tag("keep"))))
    // After a word that was an operator a binary operator is offered, as after any word.
    assertEquals(hints("cats and ¦",archive).hints.filter(_.kind==ExpressionHintKind.Operator).map(_.label),List("AND","NOT","OR"))
    assertEquals(hints("cats and ¦",jobs).hints.filter(_.kind==ExpressionHintKind.Operator).map(_.label),List("NOT"))
    // A negation in small letters does not hide the mode from the Archive target.
    assert(hints("not mo¦",archive).hints.exists(_.label=="mode"))
    assert(!hints("NOT mo¦",archive).hints.exists(_.label=="mode"))
  }
}

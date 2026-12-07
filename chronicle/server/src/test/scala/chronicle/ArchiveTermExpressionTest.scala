package chronicle

import chronicle.api.SearchMode

/** The operators and the terms of the expressions of the Archive and Search views (owner decisions Q111 and Q112):
  * `AND`, `OR` and `NOT` are operators only in capitals; what is typed together without a written operator or a group
  * is one term in the hybrid and semantic modes, and each item an operand of its own in `mode:lexical`. The Activity
  * views keep the rule they had: an operator in any letter case, every item an operand.
  *
  * A tree names a term in a text node: a term of one item by the item's text, a term of several by their texts joined
  * by U+0000, a character no item holds ([[run]]). */
class ArchiveTermExpressionTest extends munit.FunSuite {
  import ArchiveExpression.*

  private def parsed(input: String): ParsedArchiveExpression = ArchiveExpression.parse(input)
  private def tree(input: String): ArchiveExpression = parsed(input).expression
  /** The node of the term of these items. */
  private def run(items: String*): ArchiveExpression = Text(items.mkString("\u0000"))
  private def invalid(input: String): DomainError = {
    val error=intercept[DomainError](parsed(input))
    assertEquals(error.code,"invalid",input)
    error
  }
  private val project=Field(ArchivePredicate.Project("x"))
  private val tag=Field(ArchivePredicate.Tag("x"))
  private val sentence="which sessions worked on code quality reviews through lenses and subagents"

  test("specified: AND, OR and NOT are operators of an Archive expression only in capitals; in any other spelling, quoted or escaped they are words") {
    assertEquals(tree("cats AND dogs"),And(Text("cats"),Text("dogs")))
    assertEquals(tree("cats OR dogs"),Or(Text("cats"),Text("dogs")))
    assertEquals(tree("NOT x"),Not(Text("x")))
    assertEquals(tree("cats and dogs"),run("cats","and","dogs"))
    assertEquals(tree("cats And dogs"),run("cats","And","dogs"))
    assertEquals(tree("not x"),run("not","x"))
    assertEquals(tree("x or y"),run("x","or","y"))
    assertEquals(tree("x oR y"),run("x","oR","y"))
    assertEquals(tree("\"AND\""),Text("AND"))
    assertEquals(tree("\\AND"),Text("AND"))
    assertEquals(tree("x \"OR\" y"),run("x","OR","y"))
    assertEquals(tree("x N\\OT y"),run("x","NOT","y"))
    // A word that was an operator is an operand: nothing is missing after it.
    List("cats and","or","not","x and not").foreach(input => assert(parsed(input).textOperands.nonEmpty,input))
    List("cats AND","OR","NOT","x AND NOT").foreach(invalid)
    // The mode is no longer under an OR that is written in small letters.
    assertEquals((parsed("mode:lexical x or y").mode,tree("mode:lexical x or y")),(SearchMode.Lexical,And(And(Text("x"),Text("or")),Text("y"))))
    invalid("mode:lexical x OR y")
  }

  test("specified: an Activity expression reads AND, OR and NOT in any letter case, and every item as an operand, as before") {
    def jobs(input: String): BooleanExpression[ActivityJobPredicate] = ActivityExpression.jobs(input)
    def collectors(input: String): BooleanExpression[ActivityCollectorPredicate] = ActivityExpression.collectors(input)
    assertEquals(jobs("cats and dogs"),And(Text("cats"),Text("dogs")))
    assertEquals(jobs("cats AND dogs"),And(Text("cats"),Text("dogs")))
    assertEquals(jobs("cats And dogs"),And(Text("cats"),Text("dogs")))
    assertEquals(jobs("not x"),Not(Text("x")))
    assertEquals(jobs("x or y"),Or(Text("x"),Text("y")))
    assertEquals(jobs("\"AND\""),Text("AND"))
    assertEquals(jobs("\\AND"),Text("AND"))
    assertEquals(jobs("cats dogs"),And(Text("cats"),Text("dogs")))
    assertEquals(collectors("a b oR c d"),Or(And(Text("a"),Text("b")),And(Text("c"),Text("d"))))
    assertEquals(collectors("a nOt b c"),And(And(Text("a"),Not(Text("b"))),Text("c")))
    List("cats and","or","not","x and not").foreach(input => assertEquals(intercept[DomainError](jobs(input)).code,"invalid",input))
    // The bounds of an Activity expression count every item.
    assertEquals(intercept[DomainError](jobs((1 to 17).map(index => s"t$index").mkString(" "))).code,"invalid")
    assert(intercept[DomainError](collectors(List.fill(33)("x").mkString(" "))).detail.contains("node"))
  }

  test("specified: the items that stand together are one term in the default mode and in mode:semantic; a written operator or a group ends a run") {
    // The mode beside a group: a directive may not stand under an OR, and a group's content is read as the whole is.
    def both(input: String,expected: ArchiveExpression,texts: List[String]): Unit = List(input,s"mode:hybrid ($input)",s"($input) mode:semantic").foreach { typed =>
      assertEquals(tree(typed),expected,typed); assertEquals(parsed(typed).textOperands,texts,typed)
    }
    both("a b",run("a","b"),List("a b"))
    both("a b OR c d",Or(run("a","b"),run("c","d")),List("a b","c d"))
    both("a AND b",And(Text("a"),Text("b")),List("a","b"))
    both("a b AND c d",And(run("a","b"),run("c","d")),List("a b","c d"))
    both("a NOT b c",And(And(Text("a"),Not(Text("b"))),Text("c")),List("a","b","c"))
    both("NOT (a b)",Not(run("a","b")),List("a b"))
    both("NOT a b",And(Not(Text("a")),Text("b")),List("a","b"))
    both("a -b c",run("a","-b","c"),List("a -b c"))
    both("(a b) c",And(run("a","b"),Text("c")),List("a b","c"))
    both("a {b} c",And(And(Text("a"),Text("b")),Text("c")),List("a","b","c"))
    both("a\\ b c",run("a b","c"),List("a b c"))
    both("\\OR x",run("OR","x"),List("OR x"))
    both("x and y",run("x","and","y"),List("x and y"))
    both("x or y",run("x","or","y"),List("x or y"))
    both("do not x",run("do","not","x"),List("do not x"))
    both("a\tb\nc",run("a","b","c"),List("a b c"))
    both(sentence,run(sentence.split(' ').toSeq*),List(sentence))
  }

  test("specified: a field does not end a run and is not part of its text; the mode directive neither") {
    assertEquals(tree("a project:x b"),And(run("a","b"),project))
    assertEquals(parsed("a project:x b").textOperands,List("a b"))
    assertEquals(parsed("a project:x b").candidateFilter,project)
    assertEquals(tree("project:x a b"),And(project,run("a","b")))
    assertEquals(tree("a b project:x"),And(run("a","b"),project))
    assertEquals(tree("a project:x"),And(Text("a"),project))
    assertEquals(tree("(a b) AND tag:\"x\""),And(run("a","b"),tag))
    assertEquals(tree("a mode:hybrid b"),run("a","b"))
    assertEquals(tree("a mode:semantic b"),run("a","b"))
    assertEquals(parsed("a mode:semantic b").mode,SearchMode.Semantic)
    assertEquals(tree("a AND mode:semantic b"),And(Text("a"),Text("b")),"the written AND ends the run before the directive")
    assertEquals(tree("a project:x AND b"),And(And(Text("a"),project),Text("b")))
  }

  test("specified: a quoted item is one item of its run: a term is told from another by its items, not by its text") {
    assertEquals(tree("a \"b c\" d"),run("a","b c","d"))
    assertEquals(tree("a b c d"),run("a","b","c","d"))
    assertNotEquals(tree("a \"b c\" d"),tree("a b c d"))
    assertEquals(parsed("a \"b c\" d").textOperands,List("a b c d"))
    assertEquals(parsed("a b c d").textOperands,List("a b c d"))
    // One phrase alone is a term of one item, as it was; so is one word, quoted or not.
    assertEquals(tree("\"a b\""),Text("a b"))
    assertNotEquals(tree("\"a b\""),tree("a b"))
    assertEquals(tree("\"a\" OR a"),Or(Text("a"),Text("a")))
    assertEquals(tree("a \"b\" c"),tree("a b c"))
    // The texts to embed are distinct; the terms are told apart in the tree.
    val twice=parsed("(alpha beta) OR \"alpha beta\" OR (alpha beta)")
    assertEquals(twice.expression,Or(Or(run("alpha","beta"),Text("alpha beta")),run("alpha","beta")))
    assertEquals(twice.textOperands,List("alpha beta"))
    assertEquals(parsed("a b OR b a").textOperands,List("a b","b a"))
  }

  test("specified: in mode:lexical nothing merges: every item is an operand, as before") {
    assertEquals(tree("mode:lexical (a b OR c d)"),Or(And(Text("a"),Text("b")),And(Text("c"),Text("d"))))
    assertEquals(parsed("mode:lexical (a b OR c d)").textOperands,List("a","b","c","d"))
    assertEquals(tree("a \"b c\" d mode:lexical"),And(And(Text("a"),Text("b c")),Text("d")))
    assertEquals(tree("mode:lexical a project:x b"),And(And(Text("a"),project),Text("b")))
    assertEquals(tree("mode:lexical (a b) AND tag:\"x\""),And(And(Text("a"),Text("b")),tag))
    assertEquals(tree("mode:lexical a NOT b c"),And(And(Text("a"),Not(Text("b"))),Text("c")))
    assertEquals(parsed("mode:lexical "+sentence).textOperands,sentence.split(' ').toList)
    // The operators' spelling is the same in every mode: a word in small or mixed letters is a literal operand here.
    assertEquals(tree("mode:lexical AND A oR B"),And(And(Text("A"),Text("oR")),Text("B")))
    assertEquals(tree("MODE:LEXICAL AND (A oR B aNd nOt C)"),List("oR","B","aNd","nOt","C").foldLeft[ArchiveExpression](Text("A"))((left,word) => And(left,Text(word))))
    assertEquals(tree("mode:lexical (A OR B AND NOT C)"),Or(Text("A"),And(Text("B"),Not(Text("C")))))
  }

  test("specified: an expression whose every term has one item has the tree and the operands it had") {
    List("a","\"a b\"","a AND b","a OR b AND NOT c","NOT NOT a","(a OR b) AND (c OR NOT d)","a AND project:x","project:x AND a AND tag:x","a project:x","tag:x a","\"a b\" AND c OR \"d\"").foreach { expression =>
      // The mode beside a group: a directive may not stand under an OR.
      val literal=parsed(s"mode:lexical ($expression)")
      List(expression,s"mode:semantic ($expression)").foreach { typed =>
        assertEquals(parsed(typed).expression,literal.expression,typed)
        assertEquals(parsed(typed).textOperands,literal.textOperands,typed)
        assertEquals(parsed(typed).candidateFilter,literal.candidateFilter,typed)
      }
    }
  }

  test("specified: a run is one node and one term: a sentence of forty words is accepted in the default mode and in mode:semantic, and refused in mode:lexical as before") {
    val words=(1 to 40).map(index => s"w$index").toList
    List("","mode:semantic ").foreach { mode =>
      assertEquals(parsed(mode+words.mkString(" ")).textOperands,List(words.mkString(" ")),mode)
      assertEquals(tree(mode+words.mkString(" ")),run(words*),mode)
    }
    invalid("mode:lexical "+words.mkString(" "))
    // Sixty-four nodes: thirty-one terms of one word, a run, the thirty-one operators between them and one NOT.
    val most="NOT "+List.fill(31)("x").mkString(" AND ")+" AND x y z"
    assertEquals(parsed(most).textOperands,List("x","x y z"))
    assert(invalid("NOT "+most).detail.contains("node"))
    // NOT takes one operand; the words after it are a run.
    assertEquals(parsed("NOT NOT "+List.fill(32)("x").mkString(" ")).textOperands,List("x",List.fill(31)("x").mkString(" ")))
  }

  test("specified: at most sixteen distinct terms") {
    val terms=(1 to 16).map(index => s"t$index").toList
    assertEquals(parsed(terms.mkString(" AND ")).textOperands,terms)
    assertEquals(parsed(terms.mkString(" OR ")+" OR t1").textOperands,terms)
    assert(invalid((terms:+"t17").mkString(" AND ")).detail.contains("text operand"))
    invalid(terms.mkString(" AND ")+" AND NOT extra")
    // Sixteen distinct words and a run of two of them: seventeen terms in the default mode, sixteen operands in mode:lexical.
    invalid(terms.mkString(" OR ")+" OR t1 t2")
    assertEquals(parsed("mode:lexical ("+terms.mkString(" OR ")+" OR t1 t2)").textOperands,terms)
    // Seventeen distinct words that stand together are one term.
    assertEquals(parsed((terms:+"t17").mkString(" ")).textOperands,List((terms:+"t17").mkString(" ")))
    invalid("mode:lexical "+(terms:+"t17").mkString(" "))
  }

  test("specified: a term's text is at most 2,048 characters, the bound of an MCP query") {
    def words(lengths: Int*): String = lengths.zipWithIndex.map((length,index) => ('a'+index).toChar.toString*length).mkString(" ")
    val longest=words(511,511,511,512)
    assertEquals(longest.length,2048)
    assertEquals(parsed(longest).textOperands,List(longest))
    val over=words(512,512,512,510)
    assertEquals(over.length,2049)
    assert(invalid(over).detail.contains("term"))
    invalid("mode:semantic "+over)
    // Each item is within the bound of a literal: the same words are four operands in mode:lexical, and four terms with AND.
    assertEquals(parsed("mode:lexical "+over).textOperands.size,4)
    assertEquals(parsed(over.replace(" "," AND ")).textOperands.size,4)
    // An expression of exactly the expression's bound, eight words that stand together: within the bound of an
    // expression and of a literal, and one term over the term's bound, refused in that bound's words where the term begins.
    val eight=List.fill(8)("x"*511).mkString(" ")+" "
    assertEquals(eight.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,4096)
    assertEquals(invalid(eight).detail,"text term character limit exceeded at character 0")
    assertEquals(invalid("tag:x AND "+List.fill(5)("y"*500).mkString(" ")).detail,"text term character limit exceeded at character 10")
    assertEquals(parsed("mode:lexical "+List.fill(7)("x"*511).mkString(" ")).textOperands,List("x"*511))
  }

  test("specified: the terms of ONE item of each expression of the fixture shared with the web (tests/archive-one-item-terms.json): the texts a result's link may start Find with") {
    // The web reads a submitted expression a second time (web/src/expression.ts, oneItemTermTexts): a result's link
    // starts the conversation's Find only with the text of a term of one item. Both readings are held to this file.
    final case class Entry(kind: String, expression: String, oneItemTerms: List[String])
    given io.circe.Decoder[Entry] = io.circe.Decoder.forProduct3("kind","expression","oneItemTerms")(Entry.apply)
    val entries=io.circe.parser.decode[List[Entry]](java.nio.file.Files.readString(java.nio.file.Path.of("tests/archive-one-item-terms.json"))).toTry.get
    assert(entries.size>=36 && entries.map(_.expression).distinct.size==entries.size,"a few dozen expressions, each once")
    entries.foreach { entry =>
      val result=parsed(entry.expression)
      assertEquals(result.terms.filter(_.items.size==1).map(_.text).toSet,entry.oneItemTerms.toSet,s"${entry.kind}: «${entry.expression}»")
      assertEquals(entry.oneItemTerms.distinct,entry.oneItemTerms,s"«${entry.expression}»: each text once")
      // In mode:lexical every item is a term of its own.
      if(result.mode==SearchMode.Lexical) assertEquals(result.terms.map(_.items.size).distinct.filterNot(_==1),Nil,s"«${entry.expression}»: mode:lexical")
    }
    // The fixture has every mode, and terms of several items beside terms of one.
    assertEquals(entries.map(entry => parsed(entry.expression).mode).toSet,Set(SearchMode.Hybrid,SearchMode.Semantic,SearchMode.Lexical))
    assert(entries.exists(entry => parsed(entry.expression).terms.exists(_.items.size>1) && entry.oneItemTerms.nonEmpty))
  }
}

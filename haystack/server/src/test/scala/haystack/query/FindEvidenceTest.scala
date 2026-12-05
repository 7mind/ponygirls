package haystack.query

import munit.FunSuite
import ponygirls.losslessjson.LosslessJson as J
import ponygirls.retrieval.{ChunkProvenance, InputChunk, RetrievalHit}
import haystack.domain.{ItemDocument, ItemKey}

/** Blackbox-Atomic: the evidence of a find (`Evidence`): the `Words` entry's segment, excerpt and marks, the `Meaning`
  * entry of a hit, and the beginning of a description. */
class FindEvidenceTest extends FunSuite {
  private def json(text: String): J.Value = J.parse(text, J.StandardLimits).toOption.get
  private def document(title: String = "t", description: String = "d", tags: Vector[String] = Vector.empty, fields: String = "{}"): ItemDocument =
    ItemDocument(title, description, json(fields), "fact", "actual", "low", "cleared", Vector.empty, tags)
  private def text(query: String): SearchText = FindPlan.of(query, Parser.parseUnified(query)).texts.head
  private def words(document: ItemDocument, query: String): Evidence = Evidence.words(document, 7L, text(query))
  private def marked(entry: Evidence): Vector[String] = entry.marks.map(mark => entry.excerpt.substring(mark.start, mark.end))
  // U+1D49C, a letter outside the basic plane: two code units.
  private val Pair = "\ud835\udc9c"

  test("E1: the entry is for the segment that holds the most distinct words of the search text, the first such in the record's order") {
    val entry = words(document("Deploy notes", "The deploy failed twice, then the deploy passed"), "deploy failed")
    assertEquals(entry, Evidence(EvidenceKind.Words, "description", "/description", 7L, "The deploy failed twice, then the deploy passed", false, false,
      Vector(Mark(4, 10), Mark(11, 17), Mark(34, 40))))
    assertEquals(marked(entry), Vector("deploy", "failed", "deploy"))
    val first = words(document("Deploy failed", "deploy failed again", Vector("deploy failed")), "deploy \"failed\"")
    assertEquals((first.field, first.pointer, first.excerpt, first.marks), ("title", "/title", "Deploy failed", Vector(Mark(0, 6), Mark(7, 13))))
    // Repeating a word counts once: the description holds one distinct word three times, the tag two.
    val distinct = words(document("notes", "deploy deploy deploy", Vector("x", "failed deploy")), "deploy failed")
    assertEquals((distinct.field, distinct.pointer, distinct.excerpt), ("tags", "/tags/1", "failed deploy"))
  }
  test("E1: field and pointer are the projection's: a tag by its index, a string of fields by its RFC 6901 pointer") {
    val tag = words(document(tags = Vector("ops", "deploy", "nix")), "deploy")
    assertEquals((tag.field, tag.pointer, tag.excerpt, tag.marks, tag.revision), ("tags", "/tags/1", "deploy", Vector(Mark(0, 6)), 7L))
    val nested = words(document(fields = """{"count":3,"notes":{"a/b":["x",{"m~n":"the deploy failed here"}]},"z":"deploy"}"""), "deploy failed")
    assertEquals((nested.field, nested.pointer, nested.excerpt, marked(nested)), ("fields", "/notes/a~1b/1/m~0n", "the deploy failed here", Vector("deploy", "failed")))
    val whole = ItemDocument("t", "d", json("\"deploy failed\""), "fact", "actual", "low", "cleared", Vector.empty)
    assertEquals((words(whole, "deploy").field, words(whole, "deploy").pointer), ("fields", ""))
  }
  test("E1: the excerpt begins 60 units before the first marked word and has at most 240; the flags say what is cut") {
    val long = "a" * 100 + " deploy " + "b" * 300 + " deploy"
    val entry = words(document(description = long), "deploy")
    assertEquals(entry.excerpt, long.substring(41, 281))
    assertEquals((entry.cutBefore, entry.cutAfter, entry.marks), (true, true, Vector(Mark(60, 66))))
    val early = words(document(description = "x" * 30 + " deploy " + "y" * 300), "deploy")
    assertEquals((early.excerpt.length, early.cutBefore, early.cutAfter, early.marks), (240, false, true, Vector(Mark(31, 37))))
    val late = words(document(description = "x" * 300 + " deploy"), "deploy")
    assertEquals((late.excerpt, late.cutBefore, late.cutAfter, late.marks), (("x" * 300 + " deploy").substring(241), true, false, Vector(Mark(60, 66))))
    val exact = words(document(description = "deploy " + "y" * 233), "deploy")
    assertEquals((exact.excerpt.length, exact.cutBefore, exact.cutAfter), (240, false, false))
  }
  test("E1: a marked word that crosses the excerpt's end is marked as far as the excerpt goes, and words are marked whatever their case and form") {
    val crossing = words(document(description = "deploy " + "y" * 230 + " deployment deploy"), "deploy deployment")
    assertEquals((crossing.excerpt.length, crossing.marks, marked(crossing)), (240, Vector(Mark(0, 6), Mark(238, 240)), Vector("deploy", "de")))
    val forms = words(document(description = "DEPLOY the ｄｅｐｌｏｙ of Größe, not deployed"), "deploy GRÖSSE größe")
    assertEquals(marked(forms), Vector("DEPLOY", "ｄｅｐｌｏｙ", "Größe"))
  }
  test("E1: an excerpt never splits a surrogate pair: it begins one unit later and ends one unit earlier") {
    // The pair is at 39 and 40: 60 units before the word at 100 is its second unit.
    val before = "x" * 39 + Pair + "x" * 58 + " deploy " + "y" * 300
    val starts = words(document(description = before), "deploy")
    assertEquals(before.indexOf("deploy"), 100)
    assertEquals((starts.excerpt, starts.marks, starts.cutBefore), (before.substring(41, 281), Vector(Mark(59, 65)), true))
    // The excerpt begins at 0 and would end between the units at 239 and 240.
    val after = "deploy " + "y" * 232 + Pair + "z" * 20
    val ends = words(document(description = after), "deploy")
    assertEquals((ends.excerpt, ends.excerpt.length, ends.cutAfter), (after.substring(0, 239), 239, true))
    // A pair wholly inside is kept, and a word of such letters is marked as a whole.
    val inside = words(document(description = s"the $Pair$Pair deploy"), s"$Pair$Pair")
    assertEquals(marked(inside), Vector(Pair + Pair))
  }
  test("E1: a word that matches through a compatibility symbol is no run: the excerpt begins at the string's start without a mark") {
    val symbol = "x" * 100 + " Brand\u2122 notes " + "y" * 300
    assertEquals(Text.extractWords("Brand\u2122 notes"), Vector("brandtm", "notes"))
    val entry = words(document(title = "other", description = symbol), "brandtm")
    assertEquals((entry.field, entry.excerpt, entry.cutBefore, entry.cutAfter, entry.marks), ("description", symbol.substring(0, 240), false, true, Vector.empty))
  }

  private def member(text: String, provenance: ChunkProvenance, revision: Long): NearestMember =
    NearestMember(ItemKey("p", "a"), 2, revision, RetrievalHit("p:a", s"$revision/${"0" * 64}", "generation", Some("profile"), Some("space"), InputChunk("chunk", text, provenance), 0.25))
  test("E2: the Meaning entry is the hit's chunk, of the revision the hit is of") {
    val entry = Evidence.meaning(member("Staging deploys: how to roll back", ChunkProvenance("title", Some("/title"), Some(0), Some(33)), 3L))
    assertEquals(entry, Evidence(EvidenceKind.Meaning, "title", "/title", 3L, "Staging deploys: how to roll back", false, false, Vector.empty))
  }
  test("E2: a later chunk begins after its string's start, a long one goes on after the excerpt, a missing pointer is empty") {
    val chunk = "c" * 239 + Pair + "d" * 50
    val later = Evidence.meaning(member(chunk, ChunkProvenance("fields", Some("/notes/0"), Some(8192), Some(8192 + chunk.length)), 12L))
    assertEquals(later, Evidence(EvidenceKind.Meaning, "fields", "/notes/0", 12L, "c" * 239, true, true, Vector.empty))
    val whole = Evidence.meaning(member("e" * 240, ChunkProvenance("description", None, None, None), 1L))
    assertEquals((whole.pointer, whole.excerpt.length, whole.cutBefore, whole.cutAfter), ("", 240, false, false))
  }
  test("E2: the description's beginning: its first 240 units, and whether it goes on") {
    assertEquals(Evidence.description("Steps for the rollback."), DescriptionStart("Steps for the rollback.", false))
    assertEquals(Evidence.description("s" * 240), DescriptionStart("s" * 240, false))
    assertEquals(Evidence.description("s" * 241), DescriptionStart("s" * 240, true))
    assertEquals(Evidence.description("s" * 239 + Pair), DescriptionStart("s" * 239, true))
    assertEquals(Evidence.description("s" * 238 + Pair), DescriptionStart("s" * 238 + Pair, false))
    assertEquals(Evidence.description(""), DescriptionStart("", false))
  }
}

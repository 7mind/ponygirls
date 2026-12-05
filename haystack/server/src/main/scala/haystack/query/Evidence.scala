package haystack.query

import ponygirls.losslessjson.LosslessJson as J
import haystack.domain.ItemDocument

enum EvidenceKind { case Words, Meaning }
/** A half-open range of UTF-16 code units of an excerpt. */
final case class Mark(start: Int, end: Int)
/** Why a record was found: the place (`field` and `pointer`, as the projection names a chunk), the revision it is
  * of, and an excerpt with the ranges of the words that matched. */
final case class Evidence(kind: EvidenceKind, field: String, pointer: String, revision: Long, excerpt: String, cutBefore: Boolean, cutAfter: Boolean, marks: Vector[Mark])
/** The beginning of a record's description; `cut`: the description goes on. */
final case class DescriptionStart(text: String, cut: Boolean)

object Evidence {
  /** The most UTF-16 code units an excerpt has. */
  val Chars = 240
  /** How many code units of an excerpt precede the first marked word, where the string has them. */
  val Lead = 60
  private val run = "[\\p{L}\\p{N}\\p{M}]+".r
  private def splitsPair(text: String, at: Int): Boolean = at > 0 && at < text.length && Character.isHighSurrogate(text.charAt(at - 1)) && Character.isLowSurrogate(text.charAt(at))
  /** At most `Chars` code units of `text` from `start` on, one fewer where the end would split a surrogate pair. */
  private def window(text: String, start: Int): String = {
    val end = math.min(text.length, start + Chars)
    text.substring(start, if (splitsPair(text, end)) end - 1 else end)
  }
  private def pointer(path: Vector[String]): String = path.map(_.replace("~", "~0").replace("/", "~1")).mkString("/", "/", "")
  /** The record's segments in their order, each with the field and pointer of the projection's chunks of it. */
  private def segments(document: ItemDocument): Vector[(String, String, String)] = {
    val out = Vector.newBuilder[(String, String, String)]
    out += (("title", "/title", document.title))
    out += (("description", "/description", document.description))
    document.tags.zipWithIndex.foreach((tag, index) => out += (("tags", s"/tags/$index", tag)))
    def leaves(value: J.Value, path: Vector[String]): Unit = value match {
      case s: J.Str => out += (("fields", if (path.isEmpty) "" else pointer(path), s.value))
      case a: J.Arr => a.values.zipWithIndex.foreach((v, index) => leaves(v, path :+ index.toString))
      case o: J.Obj => o.fields.foreach((key, v) => leaves(v, path :+ key))
      case _ => ()
    }
    leaves(document.fields, Vector.empty)
    out.result()
  }

  /** The `Words` entry of a record that the search text matches by its words: the first segment that holds the most
    * distinct words of the text's atoms, shown from `Lead` code units before its first marked word. */
  def words(document: ItemDocument, revision: Long, text: SearchText): Evidence = {
    val wanted = text.atoms.flatMap {
      case AstNode.Text(words, _) => words
      case AstNode.Phrase(words, _) => words
      case other => throw new IllegalArgumentException("not a text atom: " + other.getClass.getSimpleName)
    }.toSet
    val (field, at, string) = segments(document).maxBy((_, _, segment) => Text.extractWords(segment).toSet.count(wanted))
    val marked = run.findAllMatchIn(string).filter(found => Text.extractWords(found.matched).exists(wanted)).map(found => found.start -> found.end).toVector
    val from = math.max(0, marked.headOption.fold(0)(_._1) - Lead)
    val start = if (splitsPair(string, from)) from + 1 else from
    val excerpt = window(string, start)
    val end = start + excerpt.length
    val marks = marked.collect { case (a, b) if a < end && b > start => Mark(math.max(a, start) - start, math.min(b, end) - start) }
    Evidence(EvidenceKind.Words, field, at, revision, excerpt, start > 0, end < string.length, marks)
  }

  /** The `Meaning` entry of a record of a nearest set: the chunk of its hit, of the revision the hit is of. */
  def meaning(member: NearestMember): Evidence = {
    val chunk = member.hit.chunk
    val excerpt = window(chunk.text, 0)
    Evidence(EvidenceKind.Meaning, chunk.provenance.field, chunk.provenance.pointer.getOrElse(""), member.revision, excerpt,
      chunk.provenance.start.exists(_ > 0), excerpt.length < chunk.text.length, Vector.empty)
  }

  def description(description: String): DescriptionStart = {
    val text = window(description, 0)
    DescriptionStart(text, text.length < description.length)
  }
}

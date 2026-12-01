package haystack.storage

import haystack.retrieval.ProjectionPolicy
import java.util.Locale
import ponygirls.retrieval.InputChunk
import scala.util.Random

/** Documents for the cases that hold what a commit projects against what start-up projects: generated from a seed, and
  * each written as a client may write it, so that its text differs from its canonical text (`LosslessJson.encode`) in
  * everything that encoding decides. The members of every object, at every depth and of the document itself, are
  * written in a shuffled order, and the canonical text has them in the order of their keys' UTF-16 code units; a
  * character of a string or of a key is written as itself or as one of its escapes, with either case of the
  * hexadecimal digits, and one beyond U+FFFF as itself or as its two surrogate escapes; white space stands between
  * tokens. A number is written in one of the forms a number has, since the encoding keeps a number's token; a key is
  * never written twice in an object, since the parser refuses that before a document is accepted. */
private[storage] object GeneratedDocuments {
  sealed trait Node
  final case class Text(value: String) extends Node
  /** A number, `true`, `false` or `null`, as it is written. */
  final case class Token(written: String) extends Node
  final case class Items(values: Vector[Node]) extends Node
  /** An object: its members in the order they are written in. */
  final case class Members(written: Vector[(String, Node)]) extends Node

  /** A leaf of a projection: the field it belongs to, its pointer and its whole text. */
  type Leaf = (String, String, String)
  /** `json`: the document as a request sends it. `written`: the approved text of the document when every string of
    * `fields` is approved and the metadata too, as a walk in the order of `json` meets it. `stored`: the same in the
    * order of the canonical text. A string that is empty is no leaf: it has no chunk. */
  final case class Document(json: String, written: Vector[Leaf], stored: Vector[Leaf])

  /** The policy the generated documents are projected under: the metadata and every string of `fields`, in chunks small
    * enough that most strings have several. */
  val Policy: ProjectionPolicy = ProjectionPolicy("generated-documents-every-field", true, Vector(""), 16)

  /** Keys that the order of the canonical text tells apart from other orders: digits that order as text and not as
    * numbers, letters of both cases, a key that is a prefix of another, the empty key, the characters a pointer
    * escapes, characters an escape may spell, a composed letter and its decomposed form, and a character beyond U+FFFF
    * beside one of U+E000, which order one way by UTF-16 code units and the other way by code points. */
  private val Keys = Vector("a", "b", "c", "B", "Z", "aa", "ab", "a0", "10", "9", "2", "", " ", "/", "~", "a/b", "m~n", "~1", "\"", "\\", "\t", "\u0001",
    "\u00e9", "e\u0301", "\u00ff", "\u043a\u043b\u044e\u0447", "\u9375", "\ue000", "\ud83d\ude00", "\ud835\udc9c")
  private val Pieces = Vector("alpha", "bravo charlie", "delta-echo", "quote \" and backslash \\", "a/slash", "tab\tand\nline", "caf\u00e9 na\u00efve", "e\u0301 decomposed",
    "\u65e5\u672c\u8a9e\u306e\u30c6\u30ad\u30b9\u30c8", "\u0442\u0435\u043a\u0441\u0442", "pair \ud83d\ude00 here", "\ud835\udc9c\ud835\udcb7\ud835\udcb8", "control \u0001 unit", "~tilde~", "0", " ")
  private val Numbers = Vector("0", "-0", "1", "1.0", "1e0", "1E+2", "0.10", "-12.5e-3", "9007199254740993", "1.2300E+00004")
  private val Tags = Vector("tag one", "\u00e9tiquette", "\u6807\u7b7e", "t\ud83d\ude00g", "Mixed-Case", "9")
  private val Short = Map('\b' -> "\\b", '\f' -> "\\f", '\n' -> "\\n", '\r' -> "\\r", '\t' -> "\\t")
  private val Space = Vector("", "", "", " ", "  ", "\n", "\t", "\r\n")

  /** One string in ten is empty. */
  private def text(random: Random): String = if (random.nextInt(10) == 0) "" else Vector.fill(1 + random.nextInt(4))(Pieces(random.nextInt(Pieces.size))).mkString(" ")
  private def members(random: Random, depth: Int, most: Int): Members = Members(random.shuffle(Keys).take(random.nextInt(most + 1)).map(_ -> node(random, depth + 1)))
  private def node(random: Random, depth: Int): Node = random.nextInt(if (depth >= 3) 5 else 10) match {
    case 0 | 1 | 2 | 3 => Text(text(random))
    case 4 => Token((Numbers ++ Vector("true", "false", "null"))(random.nextInt(Numbers.size + 3)))
    case 5 | 6 => Items(Vector.fill(random.nextInt(4))(node(random, depth + 1)))
    case _ => members(random, depth, 5)
  }

  /** A string as a client may write it. */
  private def spelled(random: Random, value: String): String = {
    val out = new java.lang.StringBuilder("\"")
    def escaped(unit: Int): Unit = { val digits = f"$unit%04x"; out.append("\\u").append(if (random.nextBoolean()) digits else digits.toUpperCase(Locale.ROOT)); () }
    var at = 0
    while (at < value.length) {
      val point = value.codePointAt(at)
      if (point >= 0x10000) { if (random.nextInt(3) == 0) Character.toChars(point).foreach(unit => escaped(unit.toInt)) else out.appendCodePoint(point) }
      else point.toChar match {
        case '"' => if (random.nextBoolean()) out.append("\\\"") else escaped(point)
        case '\\' => if (random.nextBoolean()) out.append("\\\\") else escaped(point)
        case '/' => random.nextInt(3) match { case 0 => out.append('/'); case 1 => out.append("\\/"); case _ => escaped(point) }
        case control if control < ' ' => Short.get(control).filter(_ => random.nextBoolean()).fold(escaped(point))(short => { out.append(short); () })
        case other => if (random.nextInt(8) == 0) escaped(point) else out.append(other)
      }
      at += Character.charCount(point)
    }
    out.append('"').toString
  }
  private def space(random: Random): String = Space(random.nextInt(Space.size))
  private def between(random: Random, open: Char, parts: Vector[String], close: Char): String =
    parts.map(part => space(random) + part + space(random)).mkString(open.toString, ",", if (parts.isEmpty) space(random) + close else close.toString)
  private def written(random: Random, node: Node): String = node match {
    case Text(value) => spelled(random, value)
    case Token(token) => token
    case Items(values) => between(random, '[', values.map(written(random, _)), ']')
    case Members(members) => between(random, '{', members.map((key, value) => spelled(random, key) + space(random) + ":" + space(random) + written(random, value)), '}')
  }

  private def pointer(path: Vector[String]): String = if (path.isEmpty) "" else path.map(_.replace("~", "~0").replace("/", "~1")).mkString("/", "/", "")
  /** The strings of `fields` with their pointers; `ordered` gives the members of an object in the order of the walk. */
  private def leaves(node: Node, path: Vector[String], ordered: Vector[(String, Node)] => Vector[(String, Node)]): Vector[Leaf] = node match {
    case Text(value) => if (value.isEmpty) Vector.empty else Vector(("fields", pointer(path), value))
    case Token(_) => Vector.empty
    case Items(values) => values.zipWithIndex.flatMap((value, index) => leaves(value, path :+ index.toString, ordered))
    case Members(members) => ordered(members).flatMap((key, value) => leaves(value, path :+ key, ordered))
  }

  /** The document of `seed`: the same one at every call. */
  def document(seed: Long): Document = {
    val random = new Random(seed)
    val title = "generated " + seed + " " + text(random)
    val description = "described " + text(random)
    val tags = random.shuffle(Tags).take(random.nextInt(4))
    // Mostly an object, as documents have; `fields` may be any value.
    val fields = if (random.nextInt(8) == 0) node(random, 0) else members(random, 0, 6)
    val links = Vector("see-also" -> "p:other", "motivated-by" -> "q:%2Fkey").take(random.nextInt(3))
    val named = Vector(
      "title" -> spelled(random, title), "description" -> spelled(random, description), "fields" -> written(random, fields),
      "type" -> spelled(random, "fact"), "status" -> spelled(random, "actual"), "importance" -> spelled(random, "low"), "human-attention" -> spelled(random, "cleared"),
      "links" -> between(random, '[', links.map((kind, target) => between(random, '[', Vector(spelled(random, kind), spelled(random, target)), ']')), ']'),
      "tags" -> between(random, '[', tags.map(spelled(random, _)), ']'))
    val json = space(random) + between(random, '{', random.shuffle(named).map((name, value) => spelled(random, name) + space(random) + ":" + space(random) + value), '}') + space(random)
    val metadata = Vector(("title", "/title", title), ("description", "/description", description)) ++ tags.zipWithIndex.map((tag, index) => ("tags", s"/tags/$index", tag))
    // String's own order is the order of its UTF-16 code units, which is the canonical text's order of keys.
    Document(json, metadata ++ leaves(fields, Vector.empty, identity), metadata ++ leaves(fields, Vector.empty, _.sortBy(_._1)))
  }

  /** The leaves a projection's chunks hold, in the chunks' order: the chunks of a leaf follow each other from its first
    * character on without a gap, or this fails. */
  def leavesOf(chunks: List[InputChunk]): Vector[Leaf] = chunks.foldLeft(Vector.empty[(Leaf, Int)]) { (read, chunk) =>
    val (field, at, start, end) = (chunk.provenance.field, chunk.provenance.pointer.getOrElse(throw new AssertionError("a chunk without a pointer")),
      chunk.provenance.start.getOrElse(throw new AssertionError("a chunk without a start")), chunk.provenance.end.getOrElse(throw new AssertionError("a chunk without an end")))
    if (end - start != chunk.text.length) throw new AssertionError(s"the chunk of $field $at from $start to $end holds ${chunk.text.length} characters")
    read.lastOption match {
      case Some(((`field`, `at`, text), reached)) if start == reached && start > 0 => read.init :+ ((field, at, text + chunk.text) -> end)
      case _ if start == 0 => read :+ ((field, at, chunk.text) -> end)
      case _ => throw new AssertionError(s"the chunk of $field $at from $start does not follow the chunk before it")
    }
  }.map(_._1)
}

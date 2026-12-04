package manure

import io.circe.Json

/** One key of an artifact's values with its value: the JSON text as it was sent, never re-encoded. */
final case class ValueEntry(key: String, json: String)

/** What one edit changes: the keys it sets and the keys it removes, applied together. */
final case class ValueChange(set: Vector[ValueEntry], remove: Vector[String])

/** What a store keeps of an artifact's values beside the values themselves: whether they may be written, the number
  * of edits accepted so far (which is the revision of the last one), the time of the last one, and the bytes of the
  * stored history, which [[Limits.maxEditHistoryBytes]] bounds. An artifact that was never opened for editing has
  * none ([[Editing.none]]).
  */
final case class Editing(artifactId: String, editable: Boolean, revision: Long, updatedAt: Option[Double], historyBytes: Long)
object Editing:
  def none(artifactId: String): Editing = Editing(artifactId,false,0L,None,0L)

/** One accepted edit. `author` is the user id of the manager who made it, or of the signed-in reader of an internal
  * artifact; nobody for an edit through a public or an external artifact's content. */
final case class Edit(artifactId: String, revision: Long, createdAt: Double, author: Option[String], change: ValueChange)

/** An artifact's values as a reader is given them, in the order of the keys. */
final case class ArtifactValues(artifactId: String, editable: Boolean, revision: Long, updatedAt: Option[Double], entries: Vector[ValueEntry])

/** The rules of values and edits that need no store. The values are beside the artifact, never in its manifest,
  * its files or its search projection; an edit never changes the artifact itself.
  */
object EditRules:
  val MaxKeyScalars = 128
  /** Nesting of arrays and objects in one value. A reader's JSON parser meets nothing deeper. */
  val MaxValueDepth = 64
  /** The keys and values of the changes one page of the history holds, in bytes: a page ends before the edit that
    * would take it beyond, and holds at least one edit, which alone can be somewhat larger (it sets at most
    * `Limits.maxValuesBytes` and removes at most `Limits.maxValueKeys` keys). The history of one artifact is many
    * times this. */
  val PageBytes = 1048576L
  /** A key: 1 to [[MaxKeyScalars]] Unicode scalars, none a control character (U+0000 to U+001F, U+007F to U+009F). */
  def key(value: String): Unit =
    Require(value.nonEmpty && value.codePointCount(0,value.length) <= MaxKeyScalars && !value.exists(Character.isISOControl(_)),"bad-envelope")
    try Exact.utf8(value) catch case _: java.nio.charset.CharacterCodingException => throw DomainError("bad-envelope")
  private def nestedWithin(text: String,maximum: Int): Boolean =
    var depth = 0; var deepest = 0; var inString = false; var escaped = false; var i = 0
    while i < text.length do
      val c = text.charAt(i)
      if inString then
        if escaped then escaped = false
        else if c == '\\' then escaped = true
        else if c == '"' then inString = false
      else if c == '"' then inString = true
      else if c == '[' || c == '{' then { depth += 1; deepest = math.max(deepest,depth) }
      else if c == ']' || c == '}' then depth -= 1
      i += 1
    deepest <= maximum
  /** A value: one JSON value as text, of at most `limits.maxValueBytes` bytes (`too-large` beyond), nested no deeper
    * than [[MaxValueDepth]], no object with a key twice. The answer is its size in bytes. */
  def json(value: String,limits: Limits): Long =
    val bytes = try Exact.utf8(value) catch case _: java.nio.charset.CharacterCodingException => throw DomainError("bad-envelope")
    Require(bytes.length <= limits.maxValueBytes,"too-large")
    Require(nestedWithin(value,MaxValueDepth),"bad-envelope")
    CurrentWire.parse(value)
    bytes.length.toLong
  /** What an entry counts against `limits.maxValuesBytes`: the bytes of its key and of its value. */
  def size(entry: ValueEntry): Long = Exact.utf8(entry.key).length.toLong + Exact.utf8(entry.json).length
  /** The bytes of the keys and values a change names. */
  def size(change: ValueChange): Long = change.set.map(size).sum + change.remove.map(key => Exact.utf8(key).length.toLong).sum
  /** The leading edits that are one page: as many as stay within [[PageBytes]], and the first whatever its size. */
  def page(edits: Vector[Edit]): Vector[Edit] =
    val sizes = edits.map(edit => size(edit.change)).scanLeft(0L)(_ + _).tail
    edits.take(math.max(1,sizes.takeWhile(_ <= PageBytes).size))
  /** The checks of a change that need no stored value: it sets or removes something, every key and value is well
    * formed, no key is named twice. To set more keys than an artifact can have, or to remove more, is `too-large`:
    * neither is ever needed, and it bounds what one edit makes a store do. Whether the values fit after the change
    * is [[applied]]'s to judge, so a change may replace every key of a full artifact by another. */
  def validate(change: ValueChange,limits: Limits): Unit =
    Require(change.set.nonEmpty || change.remove.nonEmpty,"bad-envelope")
    Require(change.set.size <= limits.maxValueKeys && change.remove.size <= limits.maxValueKeys,"too-large")
    val keys = change.set.map(_.key) ++ change.remove
    keys.foreach(key)
    Require(keys.distinct.size == keys.size,"bad-envelope")
    change.set.foreach(entry => json(entry.json,limits))
  /** The values after `change`, in the order of the keys (unsigned UTF-8 bytes); `too-large` when they are more keys
    * or more bytes than an artifact may hold. */
  def applied(current: Vector[ValueEntry],change: ValueChange,limits: Limits): Vector[ValueEntry] =
    val replaced = change.set.map(_.key).toSet ++ change.remove
    val next = (current.filterNot(entry => replaced(entry.key)) ++ change.set).sortWith((a,b) => Exact.compare(a.key,b.key) < 0)
    Require(next.size <= limits.maxValueKeys && next.map(size).sum <= limits.maxValuesBytes,"too-large")
    next
  /** A change as the history stores it. This is the stored form, independent of the wire model. */
  def encode(change: ValueChange): String = Json.obj(
    "set" -> Json.fromValues(change.set.map(entry => Json.arr(Json.fromString(entry.key),Json.fromString(entry.json)))),
    "remove" -> Json.fromValues(change.remove.map(Json.fromString))).noSpaces
  def decode(text: String): ValueChange =
    val c = io.circe.parser.parse(text).getOrElse(throw DomainError("unavailable")).hcursor
    val set = c.get[Vector[(String,String)]]("set").getOrElse(throw DomainError("unavailable"))
    val remove = c.get[Vector[String]]("remove").getOrElse(throw DomainError("unavailable"))
    ValueChange(set.map((key,json) => ValueEntry(key,json)),remove)

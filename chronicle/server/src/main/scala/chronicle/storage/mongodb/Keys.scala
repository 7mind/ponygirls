package chronicle.storage.mongodb

import chronicle.TextOrder
import com.mongodb.client.model.Filters
import java.util.{Locale, UUID}
import org.bson.conversions.Bson

/** How the `_id` of a document is written where its key has several components: the components joined by `/`, each
  * written so that it holds none. So a key has one reading, and the keys that begin with some components' values are
  * exactly the keys of those values ([[Keys.under]]), whatever a user's id or a tag holds. A key of one component is
  * the component as it is and is not written by these: a user's id, a UUID in its canonical form.
  *
  * Keys order by their UTF-8 bytes, as the server orders text. A number inside a key is zero-padded, in the digits
  * `0` to `9` whatever the locale of the process, so keys order as the numbers do and every process writes and reads
  * the same key. A text that holds `%` or `/` is written otherwise than it is, so keys order as their texts do only
  * among texts that hold neither: what a read orders by is a field of its own. */
private[mongodb] object Keys {
  /** A component as a key holds it: written by one of the forms below, and by nothing else. */
  opaque type Part = String
  val Separator = "/"
  /** The order in which the server orders text, and so the keys and every text a read sorts by: by UTF-8 bytes, which
    * is the order of code points. */
  val textOrder: Ordering[String] = TextOrder.codePoints
  /** The first text after every text that begins with the separator: the separator's character is followed by this one. */
  private val Beyond = (Separator.head + 1).toChar.toString
  /** The digits that hold every `Int` and every `Long` from 0. */
  private val IntDigits = 10
  private val LongDigits = 19
  /** Any text: `%` as `%25`, `/` as `%2F`, every other character as it is. */
  def text(value: String): Part = value.replace("%", "%25").replace("/", "%2F")
  /** A UUID in its canonical form: 36 characters, lower case. */
  def id(value: UUID): Part = value.toString
  /** A whole number from 0, zero-padded to the digits of the largest `Int`. */
  def number(value: Int): Part = padded(value.toLong, IntDigits)
  /** A whole number from 0, zero-padded to the digits of the largest `Long`. */
  def number(value: Long): Part = padded(value, LongDigits)
  private def padded(value: Long, digits: Int): String = {
    require(value >= 0, "a number of a key is not negative")
    String.format(Locale.ROOT, "%0" + digits + "d", java.lang.Long.valueOf(value))
  }
  /** The key of these components, in their order. */
  def of(first: Part, second: Part, more: Part*): String = (first +: second +: more).mkString(Separator)
  /** The documents whose keys begin with these components and go on: a filter on `_id`, which the collection's own
    * index answers. */
  def under(first: Part, more: Part*): Bson = {
    val leading = (first +: more).mkString(Separator)
    Filters.and(Filters.gte("_id", leading + Separator), Filters.lt("_id", leading + Beyond))
  }
}

package chronicle

import io.circe.{Json,JsonNumber}

/** The budget of one read: what a read port takes in place of a backend handle, in words that hold for any backend. A
  * read is [[ReadBudget.unrestricted]] (a browser's request) or [[ReadBudget.admitted]] (a tool invocation, whose reads
  * share one [[ReadAdmission]]). A store that is given an admitted budget guarantees, whatever its backend:
  *
  *  - Charged before delivery. What the read selects is measured inside the store and charged to the admission before
  *    any of it leaves the store. A selected row costs [[ReadBudget.bytes]]; a value the read derives instead of
  *    selecting (a view, a count, a page's references) costs [[JsonUtf8Size]] of the JSON its port names. Both numbers
  *    are limits fixed by the port (owner decision Q254): what a port names as a row or a derived value costs the
  *    same on every backend. Where a read must select rows that only its backend's layout has (the page of an archive
  *    search, the locator of a context read, the admission of a semantic leg), its port says so: the measure and the
  *    bound are the port's, the rows the backend's, and one store charges the same read of the same state the same.
  *  - Nothing over budget. When the admission refuses a charge, the read fails with the admission's error
  *    (`read-budget`) and returns nothing: no partial page, and no row of the refused selection was fetched.
  *  - The row bound. A selection that the store hands out row by row states its bound, at most
  *    [[ReadBudget.maximumSelectedRows]]; one that holds more rows than its bound fails with `read-budget` before any
  *    row leaves the store.
  *  - The deadline class. A statement of an admitted read is ended after 5 seconds, in place of the limit the store is
  *    configured with, and the read then fails as [[StorageFailureClass.DeadlineExceeded]]; an unrestricted read runs
  *    under the configured limit. A read whose port sets a deadline of its own (Find, context, archive search) keeps
  *    that one in both classes.
  *
  * For an unrestricted budget nothing is charged and `admit` does not evaluate its argument, so the store does no
  * measuring work for it. What a port limits by its own rule, for every caller, is that port's matter (Find's locators
  * and a context read's sources are measured and bounded for a browser as well). */
sealed trait ReadBudget {
  /** Charges `bytes` to the read's admission, which refuses what exceeds it; `bytes` is evaluated only for an admitted
    * read. */
  def admit(bytes: => Long): Unit
}
object ReadBudget {
  /** A read that nothing is charged for. */
  case object Unrestricted extends ReadBudget {
    def admit(bytes: => Long): Unit = ()
  }
  /** A read charged to `admission`, in the admitted deadline class. */
  final case class Admitted(admission: ReadAdmission) extends ReadBudget {
    def admit(bytes: => Long): Unit = admission.consume(bytes)
  }
  val unrestricted: ReadBudget = Unrestricted
  def admitted(admission: ReadAdmission): ReadBudget = Admitted(admission)

  /** The most rows one selection of an admitted read may hold. */
  val maximumSelectedRows = 300

  /** The byte measure of the read budget: what one selected row costs. A limit fixed by the port (owner decision Q254):
    * every backend charges exactly this number for a row, and PostgreSQL computes the same number inside the store, as
    * `octet_length(convert_to(to_jsonb(row)::text,'UTF8'))` (ReadBudgetPostgresTest holds the two equal).
    *
    * `row` is the row as a JSON object with one member per selected column, named as the column: a number column is a
    * number, a boolean column a boolean, a stored JSON value that value, an array an array, an absent value `null`, and
    * any other column (a text, an id) a string. Its cost is the length in UTF-8 bytes of this text of it:
    *
    *  - an object is `{`, its members separated by `, ` (a comma and a space), and `}`; a member is its key as a string,
    *    `: ` (a colon and a space) and its value; an array is `[`, its elements separated by `, `, and `]`; an empty
    *    object is `{}` and an empty array `[]`. The order of an object's members does not change the length;
    *  - `null`, `true` and `false` are these words;
    *  - a number is written in full, without an exponent: `-` if it is below zero, its integer digits (`0` if it has
    *    none), and, if its text has fraction digits once its exponent is applied, `.` and all of them: as many as the
    *    mantissa has, less the exponent, never fewer than none. So `1E3` is `1000`, `1.50e1` is `15.0`, `1e-2` is `0.01`,
    *    `1.0E-5` is `0.000010`, and zero has no sign (`-0.0` is `0.0`);
    *  - a string is `"`, its characters and `"`. `"` and `\` take two bytes (`\"`, `\\`), as do U+0008, U+0009, U+000A,
    *    U+000C and U+000D (`\b`, `\t`, `\n`, `\f`, `\r`); any other character below U+0020 takes six (`\u00XX`); every
    *    other character takes its UTF-8 bytes, unescaped: `/`, U+007F, U+0080 to U+009F, U+2028 and U+2029 among them.
    *
    * This is not the wire's compact form, which [[JsonUtf8Size]] measures: that one has no space after `:` and `,`,
    * writes U+007F to U+009F as `\u00XX` and a number as its producer wrote it. A string that is not well-formed
    * Unicode (an unpaired surrogate) and a number no decimal text can hold are refused (`read-budget`): no store holds
    * either. Nor does a store hold U+0000 (SnapshotProjection.text); it would count as the other controls. */
  def bytes(row: Json): Long = row.fold(
    4L,
    boolean => if(boolean) 4L else 5L,
    number,
    string,
    values => 2L + values.iterator.map(bytes).sum + 2L*(values.size-1).max(0),
    fields => 2L + fields.toIterable.iterator.map { case (key,item) => string(key)+2L+bytes(item) }.sum + 2L*(fields.size-1).max(0)
  )

  private def number(value: JsonNumber): Long = {
    val decimal=try new java.math.BigDecimal(value.toString) catch { case _: NumberFormatException => throw DomainError("read-budget","invalid source number") }
    val fraction=math.max(decimal.scale,0).toLong
    val point=if(fraction==0) 0L else 1L+fraction
    if(decimal.signum==0) 1L+point
    else (if(decimal.signum<0) 1L else 0L)+math.max(decimal.precision.toLong-decimal.scale,1L)+point
  }

  private def string(value: String): Long = {
    var bytes=2L
    var index=0
    while(index<value.length) {
      val char=value.charAt(index)
      if(Character.isHighSurrogate(char)) {
        Check(index+1<value.length && Character.isLowSurrogate(value.charAt(index+1)),"read-budget","invalid source Unicode")
        bytes+=4L; index+=2
      } else {
        Check(!Character.isLowSurrogate(char),"read-budget","invalid source Unicode")
        bytes+= (char match {
          case '"' | '\\' | '\b' | '\f' | '\n' | '\r' | '\t' => 2L
          case control if control<0x20 => 6L
          case ascii if ascii<0x80 => 1L
          case two if two<0x800 => 2L
          case _ => 3L
        })
        index+=1
      }
    }
    bytes
  }
}

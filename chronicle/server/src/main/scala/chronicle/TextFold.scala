package chronicle

/** The case fold of the archive's text and the place of a literal under it: stored data and a matching rule that the
  * storage ports fix (owner decision Q254), so that every backend stores the same fragments and gives a literal the same
  * answer.
  *
  * [[fold]] is what PostgreSQL 18 computes as `lower(text COLLATE pg_unicode_fast)`, and [[position]] what it computes as
  * `strpos` of two such folds: PostgreSQL's behaviour was the definition, and this object states it without PostgreSQL.
  * The PostgreSQL adapters go on computing both in SQL. TextFoldPostgresTest holds their expressions equal to this object
  * (every scalar value alone and on each side of a capital sigma, generated texts, the fragments an ingest stores), and
  * TextFoldTest holds this object to fixed values without a store. Another backend folds with this object, or holds a
  * function of its own equal to it in the same way.
  *
  * What it defines: the fragments an ingest stores (ArchiveProjection.fragments of the fold of each message text and
  * metadata value) and Find's match (SessionMessageSearchPolicy.matches). */
object TextFold {
  private val capitalSigma=0x03a3
  private val smallSigma=0x03c3
  private val finalSmallSigma=0x03c2
  private val capitalIWithDotAbove=0x0130
  private val smallIWithDotAbove="i\u0307"
  /** The case-ignorable code points that no general category names: Word_Break MidLetter, MidNumLet and Single_Quote. */
  private val caseIgnorablePunctuation=Set(0x0027,0x002e,0x003a,0x00b7,0x0387,0x055f,0x05f4,0x2018,0x2019,0x2024,0x2027,0xfe13,0xfe52,0xfe55,0xff07,0xff0e,0xff1a)

  /** The fold of `text`: its lowercase by the Unicode Standard, version 16.0 (the full case mapping of the standard's
    * default case conversion, with no tailoring to a language), which is the folds of its code points in the text's order.
    *
    *  - U+0130 (capital I with dot above) folds to the two code points U+0069 U+0307. It is the only code point whose
    *    fold is not one code point, so a fold has one code point more than its text for each U+0130 of the text.
    *  - U+03A3 (capital sigma) folds to U+03C2 (final small sigma) where the standard's condition Final_Sigma holds, and
    *    to U+03C3 (small sigma) elsewhere. The condition is read on the whole text as it was given, not on a word of it
    *    and not on its fold. It holds when both of these do: going back from the sigma past every case-ignorable code
    *    point, the next code point exists and is cased; going forward from the sigma past every case-ignorable code
    *    point, the next code point does not exist or is not cased.
    *    Case-ignorable is a code point of General_Category Mn, Me, Cf, Lm or Sk, and each of the seventeen of Word_Break
    *    MidLetter, MidNumLet or Single_Quote: U+0027, U+002E, U+003A, U+00B7, U+0387, U+055F, U+05F4, U+2018, U+2019,
    *    U+2024, U+2027, U+FE13, U+FE52, U+FE55, U+FF07, U+FF0E, U+FF1A. Cased is a code point with the property Lowercase
    *    or Uppercase, or of General_Category Lt, that is not case-ignorable: a code point with both properties (U+0345
    *    and the modifier letters such as U+02B0, 267 code points) is passed and never counts as cased. A sigma is cased:
    *    of the two of `ΣΣ` the second is final and the first is not.
    *  - Every other code point folds to its simple lowercase mapping, and to itself when it has none (a digit, a small
    *    letter, an ideograph, an unassigned code point). 1,460 scalar values do not fold to themselves.
    *
    * So the fold is not Unicode's case folding (`ß` stays `ß` and is not `ss`; U+03C2 and U+03C3 stay two letters), not a
    * normalization (a combining sequence is folded code point by code point: `É` folds to `é` and `E` U+0301 to `e`
    * U+0301, two different folds), and knows no language (`I` folds to `i` and U+0131 to itself in any text; `I` U+0307
    * folds to `i` U+0307). A fold folds to itself, and so does every slice of a fold cut between two code points (a
    * stored fragment).
    *
    * No store holds U+0000 (archived as six characters, SnapshotProjection.text) or an unpaired surrogate (refused at
    * ingest, UploadValidation.scalar), and PostgreSQL has no fold of either to compare with. Here each stays as it is and
    * is neither cased nor case-ignorable.
    *
    * The mappings and the properties are read from `java.lang.Character`, which follows Unicode 16.0 in the JDK that
    * builds and runs the server (25), as PostgreSQL 18's built-in provider does (`unicode_version()`). TextFoldTest holds
    * them to a digest of every code point's fold, alone and beside a sigma: a JDK or a PostgreSQL of another Unicode
    * version fails that test or TextFoldPostgresTest instead of changing what is stored and matched. */
  def fold(text: String): String = {
    val folded=new java.lang.StringBuilder(text.length)
    var index=0
    while(index<text.length) {
      val point=text.codePointAt(index)
      val next=index+Character.charCount(point)
      if(point==capitalSigma) folded.appendCodePoint(if(finalSigma(text,index,next)) finalSmallSigma else smallSigma)
      else if(point==capitalIWithDotAbove) folded.append(smallIWithDotAbove)
      else folded.appendCodePoint(Character.toLowerCase(point))
      index=next
    }
    folded.toString
  }

  /** Where `query` first occurs in `text` under the fold: PostgreSQL's `strpos(fold(text), fold(query))`. The fold of the
    * query is sought as a whole in the fold of the text, code point by code point. Each of the two is folded on its own,
    * so a capital sigma that ends the query is folded as final and occurs at no sigma of the text that a cased letter
    * follows; nothing is normalized.
    *
    * The result is 0 when the folded query does not occur. Otherwise it is the position of the first occurrence, counted
    * from 1 in code points of the fold of the text: a character outside the Basic Multilingual Plane counts once, not as
    * its two UTF-16 units, and each U+0130 of the text before the occurrence counts twice, as its fold. The empty query
    * occurs at 1 in every text, the empty text included. A query whose fold is longer than the text's does not occur.
    *
    * Find answers only whether a message matches (SessionMessageSearchPolicy.matches). The position itself is observable
    * where a literal's place in a message is: the archive index's literal evidence is computed from the position less
    * one and from the length of the folded query in code points (ArchiveSearch.literalSelection).
    *
    * An unpaired surrogate, which no store holds, is a code point of its own here: no occurrence begins or ends between
    * the two units of a surrogate pair. */
  def position(text: String,query: String): Int = {
    val folded=fold(text); val sought=fold(query)
    var at=folded.indexOf(sought)
    while(at>=0 && (insidePair(folded,at) || insidePair(folded,at+sought.length))) at=folded.indexOf(sought,at+1)
    if(at<0) 0 else folded.codePointCount(0,at)+1
  }

  /** Final_Sigma for the capital sigma of `text` at the units from `start` to `end`. */
  private def finalSigma(text: String,start: Int,end: Int): Boolean = {
    var before=start
    while(before>0 && caseIgnorable(text.codePointBefore(before))) before-=Character.charCount(text.codePointBefore(before))
    var after=end
    while(after<text.length && caseIgnorable(text.codePointAt(after))) after+=Character.charCount(text.codePointAt(after))
    before>0 && cased(text.codePointBefore(before)) && !(after<text.length && cased(text.codePointAt(after)))
  }
  private def caseIgnorable(point: Int): Boolean = {
    val category=Character.getType(point)
    category==Character.NON_SPACING_MARK || category==Character.ENCLOSING_MARK || category==Character.FORMAT || category==Character.MODIFIER_LETTER ||
      category==Character.MODIFIER_SYMBOL || caseIgnorablePunctuation.contains(point)
  }
  /** Asked only of a code point that is not case-ignorable. */
  private def cased(point: Int): Boolean = Character.isLowerCase(point) || Character.isUpperCase(point) || Character.isTitleCase(point)
  /** Whether `index` lies between the two units of a surrogate pair of `text`. */
  private def insidePair(text: String,index: Int): Boolean =
    index>0 && index<text.length && Character.isHighSurrogate(text.charAt(index-1)) && Character.isLowSurrogate(text.charAt(index))
}

package chronicle

import scala.collection.immutable.BitSet

/** The word rule of the archive's and the MCP search's text: how a text is cut into words, into the parts of its
  * mixed-case names, where typed words stand in a text, and how an MCP query is rewritten term by term. It stands beside
  * [[TextFold]] because it is the same kind of thing: a rule that stored lists and typed operands must share, stated once
  * without a store, on the fold that TextFold defines.
  *
  * The classes are those of PostgreSQL 18's regular expressions under `COLLATE "pg_unicode_fast"` (`[[:alnum:]]`,
  * `[[:digit:]]`, `[[:upper:]]`, `[[:lower:]]`), so that a store can compute [[words]] and [[parts]] of stored text in SQL
  * and be held equal to this object. Nothing here stems or knows a stop word: that is each store's.
  *
  * The classes are read from `java.lang.Character`, which follows Unicode 16.0 in the JDK that builds and runs the server.
  * WordRuleTest holds them to a digest of every code point: a JDK of another Unicode version fails that test instead of
  * changing what is stored and matched. */
object WordRule {
  private val space=' '
  private val quote='"'
  private val dash='-'
  private val operatorOr="or"
  private val spellingsOfOr=Set("or","Or","oR","OR")
  /** The characters at which PostgreSQL's `websearch_to_tsquery` separates the items of a query: U+0009 to U+000D and
    * U+0020, and no other (a no-break space, a line separator and the controls from U+001C to U+001F do not). */
  private val itemSeparators=Set[Int](0x0009,0x000a,0x000b,0x000c,0x000d,0x0020)
  private val capitalIWithDotAbove=0x0130
  private val foldOfCapitalIWithDotAbove=2

  /** Whether a code point belongs to a word: it has the Unicode property Alphabetic or is of General_Category Nd. Every
    * other code point separates words. This is PostgreSQL's class `[[:alnum:]]` under `pg_unicode_fast`; it is not
    * "categories L and N" (a superscript digit or a fraction separates; a dependent vowel sign and a circled letter
    * belong to a word). */
  def wordCharacter(codePoint: Int): Boolean = Character.isAlphabetic(codePoint) || decimalDigit(codePoint)

  /** The words of `text`: the longest runs of word characters of `TextFold.fold(text)`, in order. A change between
    * letters and digits does not cut (`sha256` is one word). The fold is taken of the whole text and normalizes nothing:
    * a combining mark that is not Alphabetic separates, and U+0130, whose fold is `i` and U+0307, ends a word after
    * its `i`. A word has no longest length here. */
  def words(text: String): List[String] = located(text,noSpaces).map(_.word)

  /** `text` with one U+0020 put between two adjacent code points `a` and `b` when `a` is Lowercase or of category Nd
    * and `b` is Uppercase (`archiveIndex`, `sha256Sum`), or when both are Uppercase and the code point after `b` is
    * Lowercase (`HTTPServer` gives `HTTP Server`). Lowercase and Uppercase are the Unicode properties
    * (`Character.isLowerCase`, `Character.isUpperCase`); a titlecase letter is neither. */
  def spaced(text: String): String = spacing(text).text

  /** The parts of `text`: the words of [[spaced]] `text`, so the fold is taken of the whole spaced text. `ArchiveIndex`
    * gives `archive`, `index`, and `K8S` gives `k8`, `s`; the compound is what [[words]] gives. */
  def parts(text: String): List[String] = words(spaced(text))

  /** Where the words of `operand` stand in `text`, as a span of the text's UTF-8 bytes. A list of words stands where it
    * equals adjacent words of the text or adjacent parts of the text, as folded words; its span runs from the first
    * byte of the code point whose fold holds the first character of the first word to the last byte of the code point
    * whose fold holds the last character of the last word (a U+0130 is taken whole). The result is where
    * `words(operand)` stand, of several places the one that starts first and of those the longest; only when they stand
    * nowhere, where `parts(operand)` stand, chosen the same way. None when neither stands anywhere, and for an operand
    * without a word.
    *
    * An unpaired surrogate, which no store holds, counts three bytes, as in [[TextFold.occurrence]]. */
  def place(text: String,operand: String): Option[TextFold.Occurrence] = {
    val plain=located(text,noSpaces).toVector
    val cased={ val spacedText=spacing(text); located(spacedText.text,spacedText.put).toVector }
    def standing(sought: List[String]): Option[TextFold.Occurrence] =
      if(sought.isEmpty) None else List(plain,cased).flatMap(first(_,sought)).minByOption(found => (found.start,-found.end))
    standing(words(operand)).orElse(standing(parts(operand)))
  }

  /** An MCP query text rewritten for `websearch_to_tsquery`, so that each term is cut as stored text is. The text is
    * read left to right as items: a quoted phrase (from a `"` to the next `"` or to the end), or a run of characters
    * that are neither item separators nor `"`. A run that is `or` in any ASCII case becomes `or`. Of any other run the
    * leading `-` characters stay, and what follows them, when anything does, becomes `"`, its [[words]] joined by single
    * spaces, `"`. A phrase becomes `"`, its words joined by single spaces, `"`. The items are joined by single spaces.
    * So an item without a word becomes `""`, after its dashes when it is a run, and a run of dashes alone stays as it
    * is. No cut at a change of case on this side.
    *
    * The item separators are the six characters U+0009 to U+000D and U+0020, because they are the ones that separate
    * items in PostgreSQL's parser: the rewrite changes how a term is cut and nothing else about the query. Every other
    * character, a no-break space and any other space that Unicode or Java names too, belongs to its run or to its
    * phrase and is cut by [[words]]: `-alpha` U+00A0 `beta` is one negated phrase here as it is one negated item there.
    * The characters `! & | ( ) :` are no syntax on this side: inside a run they separate its words as any other
    * character that is no word character does (`fn(arg)` becomes `"fn arg"`). */
  def websearch(text: String): String = {
    val items=List.newBuilder[String]
    var index=0
    while(index<text.length) {
      val point=text.codePointAt(index)
      if(itemSeparators.contains(point)) index+=Character.charCount(point)
      else if(point==quote) {
        val closing=text.indexOf(quote,index+1)
        val end=if(closing<0) text.length else closing
        items+=phrase(text.substring(index+1,end))
        index=end+1
      } else {
        var end=index
        while(end<text.length && !itemSeparators.contains(text.codePointAt(end)) && text.charAt(end)!=quote) end+=Character.charCount(text.codePointAt(end))
        val run=text.substring(index,end)
        val term=run.dropWhile(_==dash)
        val dashes=run.substring(0,run.length-term.length)
        items+=(if(spellingsOfOr.contains(run)) operatorOr else if(term.isEmpty) dashes else dashes+phrase(term))
        index=end
      }
    }
    items.result().mkString(space.toString)
  }

  /** A word of a text, and the UTF-8 bytes of that text from `start` up to `end`, not including it, that hold the code
    * points whose folds hold the word. */
  private final case class Located(word: String,start: Int,end: Int)
  /** A text after [[spaced]], and the units of it that are the spaces put. */
  private final case class Spacing(text: String,put: BitSet)
  private val noSpaces=BitSet.empty

  /** The words of `source` with their bytes in the text that `source` is the spacing of: a unit of `put` is a space
    * that the text does not have and counts no byte. The fold of a text is the folds of its code points in order, one
    * code point each and two for U+0130 ([[TextFold.fold]]); the walk reads them side by side. */
  private def located(source: String,put: BitSet): List[Located] = {
    val folded=TextFold.fold(source)
    val found=List.newBuilder[Located]
    val word=new java.lang.StringBuilder
    var index=0; var foldedIndex=0; var bytes=0; var start=0; var end=0
    while(index<source.length) {
      val point=source.codePointAt(index)
      val width=if(put.contains(index)) 0 else utf8Bytes(point)
      var left=if(point==capitalIWithDotAbove) foldOfCapitalIWithDotAbove else 1
      while(left>0) {
        val character=folded.codePointAt(foldedIndex)
        if(wordCharacter(character)) {
          if(word.length==0) start=bytes
          word.appendCodePoint(character); end=bytes+width
        } else if(word.length>0) { found+=Located(word.toString,start,end); word.setLength(0) }
        foldedIndex+=Character.charCount(character); left-=1
      }
      bytes+=width; index+=Character.charCount(point)
    }
    if(word.length>0) found+=Located(word.toString,start,end)
    found.result()
  }

  private def spacing(text: String): Spacing = {
    val spaced=new java.lang.StringBuilder(text.length)
    val put=BitSet.newBuilder
    var index=0
    while(index<text.length) {
      val a=text.codePointAt(index)
      val next=index+Character.charCount(a)
      spaced.appendCodePoint(a)
      if(next<text.length) {
        val b=text.codePointAt(next)
        val after=next+Character.charCount(b)
        val afterSmallOrDigit=Character.isLowerCase(a) || decimalDigit(a)
        val beforeSmall=Character.isUpperCase(a) && after<text.length && Character.isLowerCase(text.codePointAt(after))
        if(Character.isUpperCase(b) && (afterSmallOrDigit || beforeSmall)) { put+=spaced.length; spaced.append(space) }
      }
      index=next
    }
    Spacing(spaced.toString,put.result())
  }

  /** The first place where `sought`, which has a word, equals adjacent words of `cut`. */
  private def first(cut: Vector[Located],sought: List[String]): Option[TextFold.Occurrence] = {
    val at=cut.map(_.word).indexOfSlice(sought)
    if(at<0) None else Some(TextFold.Occurrence(cut(at).start,cut(at+sought.length-1).end))
  }
  private def phrase(text: String): String = words(text).mkString(quote.toString,space.toString,quote.toString)
  private def decimalDigit(point: Int): Boolean = Character.getType(point)==Character.DECIMAL_DIGIT_NUMBER
  private def utf8Bytes(point: Int): Int = if(point<=0x7f) 1 else if(point<=0x7ff) 2 else if(point<=0xffff) 3 else 4
}

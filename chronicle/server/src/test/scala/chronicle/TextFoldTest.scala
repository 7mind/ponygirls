package chronicle

import java.security.MessageDigest

/** The texts that pin the case fold ([[TextFold.fold]]) and the place of a literal under it ([[TextFold.position]]), each
  * with the value the definition gives it: the value PostgreSQL 18.7 returned for it. TextFoldTest holds the two functions
  * to these values without a store; TextFoldPostgresTest holds PostgreSQL's expressions to the same values. */
private[chronicle] object TextFoldCorpus {
  /** A text and its fold. */
  final case class Folded(label: String,text: String,fold: String)
  /** A text, a query and where the query first occurs in the text under the fold: from 1 in code points, 0 nowhere. */
  final case class Placed(label: String,text: String,query: String,position: Int)

  val folds: List[Folded] = List(
    Folded("the empty text","",""),
    Folded("ASCII","Plain TEXT 123 %_\\","plain text 123 %_\\"),
    Folded("Latin-1 capitals","ÉCOLE ÀÇÑ","école àçñ"),
    Folded("a small sharp s stays and a capital one folds to it","Straße STRA\u1e9eE","straße straße"),
    Folded("Greek and Cyrillic","Αλφα БЕТА","αλφα бета"),
    Folded("the Kelvin, Angstrom and Ohm signs fold to letters","\u212a\u212b\u2126","kåω"),
    Folded("titlecase letters","\u01c5\u01c8\u1f88","\u01c6\u01c9\u1f80"),
    Folded("small letters of another block than their capitals (Cherokee, Georgian)","\u13a0\u1c90","\uab70\u10d0"),
    Folded("letters outside the BMP (Deseret, Adlam, Warang Citi)","\ud801\udc00\ud83a\udd00\ud806\udca0","\ud801\udc28\ud83a\udd22\ud806\udcc0"),
    Folded("capitals added by Unicode 16.0","\ud803\udd50\ua7dc\u1c89\ua7cb\ua7cc\ua7da","\ud803\udd70\u019b\u1c8a\u0264\ua7cd\ua7db"),
    Folded("what has no mapping stays","0123 \u4e2d\u6587 \ud83d\ude00 \ue000 \u0378 \uffff \u017f \u0149 \u00aa","0123 \u4e2d\u6587 \ud83d\ude00 \ue000 \u0378 \uffff \u017f \u0149 \u00aa"),
    Folded("controls stay","A\tB\nC\u0001D\u007fE\u0085","a\tb\nc\u0001d\u007fe\u0085"),
    Folded("the capital I with dot above folds to two code points","\u0130","i\u0307"),
    Folded("each capital I with dot above","\u0130stanbul \u0130\u0130","i\u0307stanbul i\u0307i\u0307"),
    Folded("a plain capital I and a dotless i know no language","I \u0131 I\u0307 ISTANBUL","i \u0131 i\u0307 istanbul"),
    Folded("a combining sequence is folded code point by code point","E\u0301 É A\u030a Å","e\u0301 é a\u030a å"),
    Folded("a sigma alone","Σ","σ"),
    Folded("a sigma after a cased letter, at the end","ΑΣ","ας"),
    Folded("a sigma before a cased letter","ΣΑ","σα"),
    Folded("a sigma between cased letters","ΑΣΑ","ασα"),
    Folded("the sigmas of three words","ΟΔΟΣ ΤΗΣ ΣΟΦΙΑΣ","οδος της σοφιας"),
    Folded("a sigma is cased for the next one","ΣΣ ΑΣΣ ΣΣΣ","σς ασς σσς"),
    Folded("small sigmas stay as they are","αςα ασ σςΣ","αςα ασ σςς"),
    Folded("an apostrophe is passed before and after a sigma","Α'Σ ΑΣ'Α ΑΣ' 'Σ","α'ς ασ'α ας' 'σ"),
    Folded("each of the seventeen punctuation characters is passed","Α'Σ Α.Σ Α:Σ Α\u00b7Σ Α\u0387Σ Α\u055fΣ Α\u05f4Σ Α\u2018Σ Α\u2019Σ Α\u2024Σ Α\u2027Σ Α\ufe13Σ Α\ufe52Σ Α\ufe55Σ Α\uff07Σ Α\uff0eΣ Α\uff1aΣ","α'ς α.ς α:ς α\u00b7ς α\u0387ς α\u055fς α\u05f4ς α\u2018ς α\u2019ς α\u2024ς α\u2027ς α\ufe13ς α\ufe52ς α\ufe55ς α\uff07ς α\uff0eς α\uff1aς"),
    Folded("a digit, a hyphen, an underscore and a space before a sigma are not passed","Α1Σ Α-Σ Α_Σ Α Σ","α1σ α-σ α_σ α σ"),
    Folded("a digit, a hyphen and an underscore after a sigma are not passed","ΑΣ1Α ΑΣ-Α ΑΣ_Α","ας1α ας-α ας_α"),
    Folded("a mark, a soft hyphen and a joiner are passed","Α\u0301Σ ΑΣ\u0301Α Α\u00adΣ ΑΣ\u200dΑ","α\u0301ς ασ\u0301α α\u00adς ασ\u200dα"),
    Folded("a modifier letter is passed and is not cased","\u02b0Σ ΑΣ\u02b0 Α\u02b0Σ ΑΣ\u02b0Α","\u02b0σ ας\u02b0 α\u02b0ς ασ\u02b0α"),
    Folded("the combining ypogegrammeni is passed and is not cased","\u0345Σ ΑΣ\u0345 ΑΣ\u0345Α","\u0345σ ας\u0345 ασ\u0345α"),
    Folded("a circumflex and a grave accent are passed","Α^Σ ΑΣ`Α","α^ς ασ`α"),
    Folded("cased letters outside the BMP","\ud801\udc00Σ ΑΣ\ud801\udc00","\ud801\udc28ς ασ\ud801\udc28"),
    Folded("a format character outside the BMP is passed","Α\udb40\udc01Σ ΑΣ\udb40\udc01Α","α\udb40\udc01ς ασ\udb40\udc01α"),
    Folded("an emoji is not passed","Α\ud83d\ude00Σ ΑΣ\ud83d\ude00Α","α\ud83d\ude00σ ας\ud83d\ude00α"),
    Folded("a Latin letter is cased for a sigma","aΣ Σa","aς σa"),
    Folded("the capital I with dot above and a titlecase letter are cased","\u0130Σ ΑΣ\u0130 \u01c5Σ","i\u0307ς ασi\u0307 \u01c6ς"),
    Folded("a line break ends a sigma's context","Α\nΣ ΑΣ\nΑ","α\nσ ας\nα"))

  val places: List[Placed] = List(
    Placed("the empty query in the empty text","","",1),
    Placed("the empty query in a text","abc","",1),
    Placed("a query in the empty text","","a",0),
    Placed("a query longer than the text","ab","abc",0),
    Placed("the text itself","abc","ABC",1),
    Placed("the first of two occurrences","abcABC","Bc",2),
    Placed("no occurrence","abc","d",0),
    Placed("after two characters outside the BMP","\ud83d\ude00\ud83d\ude00x","X",3),
    Placed("a character outside the BMP","a\ud83d\ude00b\ud83d\ude00","\ud83d\ude00B",2),
    Placed("after a capital I with dot above, which counts twice","\u0130x","X",3),
    Placed("a capital I with dot above contains a small i","\u0130stanbul","i",1),
    Placed("a capital I with dot above contains its dot","\u0130stanbul","\u0307",2),
    Placed("a small i does not contain a capital I with dot above","istanbul","\u0130",0),
    Placed("a query longer than the text whose fold is as long","i\u0307","\u0130",1),
    Placed("a mark alone inside a combining sequence","e\u0301","\u0301",2),
    Placed("a precomposed letter does not contain its base","é","e",0),
    Placed("a combining sequence does not contain the precomposed letter","e\u0301","É",0),
    Placed("a sharp s is not two s","Straße","SS",0),
    Placed("two s are not a sharp s","STRASSE","ß",0),
    Placed("the Kelvin sign is a k","kelvin","\u212a",1),
    Placed("LIKE's special characters are literal","literal %_\\ α\ud83d\ude42","%_\\ Α",9),
    Placed("a word with its final sigma","ΟΔΟΣ","οδος",1),
    Placed("the same word in capitals","ΟΔΟΣ ΤΗΣ","ΟΔΟΣ",1),
    Placed("a query's last sigma is final and the text's is not","ΟΔΟΣΤΗΣ","ΟΔΟΣ",0),
    Placed("a small sigma occurs where a cased letter follows","ΟΔΟΣΤΗΣ","οδοσ",1),
    Placed("a capital sigma alone is a small one and occurs at no final one","ΟΔΟΣ","Σ",0),
    Placed("a final sigma","ΟΔΟΣ","ς",4),
    Placed("a sigma after a digit is not final","Α1Σ","σ",3),
    Placed("a sigma after a digit is not final, so no final one occurs","Α1Σ","ς",0),
    Placed("a sigma before an underscore is final","ΟΣ_ΑΒ","ς_",2),
    Placed("a sigma before an underscore is final, so no other occurs","ΟΣ_ΑΒ","σ",0),
    Placed("a sigma after a modifier letter alone is not final","\u02b0Σ","σ",2))

  /** A code point as a text of its own: an unpaired surrogate as its one unit. */
  def text(point: Int): String = new String(Character.toChars(point))
  /** The four texts that show how the sigma rule takes a code point: alone before a capital sigma, between a cased
    * letter and one, alone after one that follows a cased letter, and between such a one and a cased letter. The sigma
    * is final in the first two for a cased code point, in the second and the third for one the rule passes, and in the
    * last two for any other. */
  def besideSigma(point: String): List[String] = List(point+"Σ","Α"+point+"Σ","ΑΣ"+point,"ΑΣ"+point+"Α")
  /** The number of scalar values: every code point but the surrogates, U+0000 among them. */
  val scalarValues=Character.MAX_CODE_POINT+1-(Character.MAX_SURROGATE-Character.MIN_SURROGATE+1)
  /** The scalar values that do not fold to themselves in Unicode 16.0. */
  val foldedScalarValues=1460
}

/** The definition of the case fold and of a literal's place under it, pinned without a store. */
final class TextFoldTest extends munit.FunSuite {
  import TextFoldCorpus.*
  test("BA specified: every text of the corpus folds to the value the definition gives it") {
    assertEquals(folds.map(entry => entry.label -> TextFold.fold(entry.text)),folds.map(entry => entry.label -> entry.fold))
  }
  test("BA specified: every query of the corpus occurs where the definition places it") {
    assertEquals(places.map(entry => entry.label -> TextFold.position(entry.text,entry.query)),places.map(entry => entry.label -> entry.position))
  }
  test("BA specified: a fold folds to itself, and has one code point more than its text for each capital I with dot above") {
    (folds.map(_.text)++places.flatMap(entry => List(entry.text,entry.query))).foreach { text =>
      val folded=TextFold.fold(text)
      assertEquals(TextFold.fold(folded),folded,text)
      assertEquals(folded.codePointCount(0,folded.length),text.codePointCount(0,text.length)+text.count(_=='\u0130'),text)
    }
  }
  test("BA specified: every code point folds as in Unicode 16.0, alone and on each side of a capital sigma") {
    val digest=MessageDigest.getInstance("SHA-256")
    def record(value: String): Unit = {
      val units=new Array[Byte](2+2*value.length)
      units(0)=(value.length>>8).toByte; units(1)=value.length.toByte
      value.indices.foreach { index => units(2+2*index)=(value.charAt(index)>>8).toByte; units(3+2*index)=value.charAt(index).toByte }
      digest.update(units)
    }
    var folded=0; var passed=0; var cased=0
    val unstable=List.newBuilder[String]
    (0 to Character.MAX_CODE_POINT).foreach { point =>
      val alone=TextFold.fold(text(point))
      val beside=besideSigma(text(point)).map(TextFold.fold)
      if(alone!=text(point)) folded+=1
      if(TextFold.fold(alone)!=alone || alone.codePointCount(0,alone.length)!=(if(point==0x130) 2 else 1)) unstable+=s"U+${point.toHexString}"
      // By the first two texts: cased when the sigma is final after the code point alone, passed when it is final only
      // with a cased letter before the code point.
      if(beside(0).endsWith("ς")) cased+=1 else if(beside(1).endsWith("ς")) passed+=1
      (alone::beside).foreach(record)
    }
    assertEquals(unstable.result(),List.empty[String],"a fold of one code point folds to itself and is one code point, two for U+0130")
    assertEquals((folded,passed,cased),(foldedScalarValues,2749,4311))
    assertEquals(digest.digest().map(byte => f"${byte & 255}%02x").mkString,"da6fedb07ac52910fdbc8940acfdec4c71935956f65854c67335cc0ba649f498")
  }
  test("BA specified: what no store holds stays as it is: U+0000 and an unpaired surrogate are neither cased nor passed") {
    assertEquals(TextFold.fold("A\u0000B"),"a\u0000b")
    assertEquals(TextFold.fold("\ud800 \udc00 A\ud800B\udc00"),"\ud800 \udc00 a\ud800b\udc00")
    List("\u0000","\ud800","\udc00").foreach { point =>
      assertEquals(besideSigma(point).map(TextFold.fold),List(point+"σ","α"+point+"σ","ας"+point,"ας"+point+"α"))
    }
    assertEquals(TextFold.position("a\u0000b","\u0000B"),2)
  }
  test("BA specified: an unpaired surrogate is a code point of its own: it occurs at no half of a pair") {
    assertEquals(TextFold.position("\ud83d\ude00","\ude00"),0)
    assertEquals(TextFold.position("\ud83d\ude00","\ud83d"),0)
    assertEquals(TextFold.position("\ud83d\ude00\ude00","\ude00"),2)
    assertEquals(TextFold.position("\ud83d\ud83d\ude00","\ud83d"),1)
    assertEquals(TextFold.position("\ud83d\ude00x\ud83d","\ud83d"),3)
  }
  test("BA specified: Find's rule is the place of the literal as the archive stores text, and its name is the wire's") {
    assertEquals(SessionMessageSearchPolicy.matchingPolicy,"normalized-message-text/pg-lower-strpos/v1")
    places.foreach(entry => assertEquals(SessionMessageSearchPolicy.matches(entry.text,entry.query),entry.position>0,entry.label))
    val stored=SnapshotProjection.text("A\u0000B")
    assertEquals(stored,"A\\u0000B")
    assert(SessionMessageSearchPolicy.matches(stored,"\u0000"))
    assert(SessionMessageSearchPolicy.matches(stored,"a\u0000b"))
    assert(!SessionMessageSearchPolicy.matches(stored,"\u0000\u0000"))
  }
}

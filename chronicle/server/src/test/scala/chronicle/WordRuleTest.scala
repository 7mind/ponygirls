package chronicle

import java.security.MessageDigest
import TextFold.Occurrence

/** The definition of the word rule ([[WordRule]]), pinned without a store: the examples of the word-search specification
  * as fixed values, and the classes of every code point as a digest. */
final class WordRuleTest extends munit.FunSuite {
  /** A code point as a text of its own: an unpaired surrogate as its one unit. */
  private def text(point: Int): String = new String(Character.toChars(point))
  private def cut(texts: List[String]): List[(String,List[String],List[String])] = texts.map(text => (text,WordRule.words(text),WordRule.parts(text)))
  private def placed(cases: List[(String,String,Option[Occurrence])]): List[(String,String,Option[Occurrence])] =
    cases.map((text,operand,_) => (text,operand,WordRule.place(text,operand)))
  private def rewritten(cases: List[(String,String)]): List[(String,String)] = cases.map((text,_) => text -> WordRule.websearch(text))

  test("specified: a word character is a code point that is Alphabetic or a decimal digit") {
    val word=List[Int]('a','Z','0','9',0x00e9,0x0416,0x03c2,0x4e2d,0x0660,0x0966,0x1d7ce,0x093f,0x24b6,0x10400,0x10428)
    val separator=List[Int]('_','-','.','/',' ','\n',0x0301,0x0307,0x00b2,0x00bd,0x2460,0x1f600,0x0000,0xd800,0xdc00)
    assertEquals(word.filterNot(WordRule.wordCharacter),List.empty[Int])
    assertEquals(separator.filter(WordRule.wordCharacter),List.empty[Int])
  }

  test("specified: a word is a longest run of word characters of the folded text") {
    val cases=List(
      "deploy/team-services/gateway_deploy.py" -> List("deploy","team","services","gateway","deploy","py"),
      "sha256" -> List("sha256"),
      "k8s" -> List("k8s"),
      "e907de146" -> List("e907de146"),
      "v2" -> List("v2"),
      "sha256 k8s e907de146 v2" -> List("sha256","k8s","e907de146","v2"),
      "cafe\u0301s" -> List("cafe","s"),
      "ArchiveIndex" -> List("archiveindex"),
      "  --Plain, TEXT!  " -> List("plain","text"),
      "x\u00b2y" -> List("x","y"),
      "\u24b6" -> List("\u24d0"))
    assertEquals(cases.map((text,_) => text -> WordRule.words(text)),cases)
  }

  test("specified: a space is put before a capital after a small letter or a digit, and before the last of several capitals that a small letter follows") {
    val cases=List(
      "archiveIndex" -> "archive Index",
      "sha256Sum" -> "sha256 Sum",
      "HTTPServer" -> "HTTP Server",
      "ArchiveIndex" -> "Archive Index",
      "PostgresArchiveIndex.scala" -> "Postgres Archive Index.scala",
      "UTF8String" -> "UTF8 String",
      "K8S" -> "K8 S",
      "aBCd" -> "a B Cd",
      "ABc" -> "A Bc",
      "AB" -> "AB",
      "ABC" -> "ABC",
      "AB1" -> "AB1",
      "a B" -> "a B",
      "archiveindex" -> "archiveindex",
      "ARCHIVEINDEX" -> "ARCHIVEINDEX",
      "sha256" -> "sha256",
      "" -> "",
      "АрхивИндекс" -> "Архив Индекс",
      "ΑρχείοΕυρετήριο" -> "Αρχείο Ευρετήριο",
      "\u0660A\u0966B\ud835\udfceC" -> "\u0660 A\u0966 B\ud835\udfce C",
      "\ud801\udc28\ud801\udc00" -> "\ud801\udc28 \ud801\udc00",
      "\ud801\udc00\ud801\udc00\ud801\udc28" -> "\ud801\udc00 \ud801\udc00\ud801\udc28",
      "\u4e2dA a\u4e2d" -> "\u4e2dA a\u4e2d")
    assertEquals(cases.map((text,_) => text -> WordRule.spaced(text)),cases)
  }

  test("specified: a titlecase letter is neither a capital nor a small letter and cuts nowhere") {
    List("a\u01c5","\u01c5A","A\u01c5a","AA\u01c5","a\u01c5A\u01c5a").foreach(text => assertEquals(WordRule.spaced(text),text))
    assertEquals(WordRule.parts("a\u01c5A"),List("a\u01c6a"))
  }

  test("specified: a titlecase letter before a capital that a small letter follows is no first of several capitals") {
    assertEquals(WordRule.spaced("\u01c5Ab"),"\u01c5Ab")
  }

  test("specified: the parts are the words of the spaced text, and the words keep the compound") {
    val cases=List(
      ("ArchiveIndex",List("archiveindex"),List("archive","index")),
      ("HTTPServer",List("httpserver"),List("http","server")),
      ("UTF8String",List("utf8string"),List("utf8","string")),
      ("K8S",List("k8s"),List("k8","s")),
      ("archiveIndex",List("archiveindex"),List("archive","index")),
      ("sha256Sum",List("sha256sum"),List("sha256","sum")),
      ("archiveindex",List("archiveindex"),List("archiveindex")),
      ("ARCHIVEINDEX",List("archiveindex"),List("archiveindex")),
      ("sha256",List("sha256"),List("sha256")))
    assertEquals(cut(cases.map(_._1)),cases)
    cases.foreach((text,_,_) => assertEquals(WordRule.parts(text),WordRule.words(WordRule.spaced(text)),text))
  }

  test("specified: the fold is applied before the cut, to the whole text or to the whole spaced text") {
    val cases=List(
      ("\u0130stanbul",List("i","stanbul"),List("i","stanbul")),
      ("ΟΔΟΣ ΤΗΣ",List("οδος","της"),List("οδος","της")),
      ("ΟΔΟΣ.Name",List("οδοσ","name"),List("οδοσ","name")),
      ("αΣ",List("ας"),List("α","σ")))
    assertEquals(cut(cases.map(_._1)),cases)
  }

  test("specified: the words and the parts of each typed and stored form") {
    val cases=List(
      ("ArchiveIndex",List("archiveindex"),List("archive","index")),
      ("archiveindex",List("archiveindex"),List("archiveindex")),
      ("Archive Index",List("archive","index"),List("archive","index")),
      ("chronicle.ArchiveIndex",List("chronicle","archiveindex"),List("chronicle","archive","index")),
      ("chronicle.archiveindex",List("chronicle","archiveindex"),List("chronicle","archiveindex")),
      ("PostgresArchiveIndex",List("postgresarchiveindex"),List("postgres","archive","index")),
      ("ArchiveIndex.scala",List("archiveindex","scala"),List("archive","index","scala")),
      ("archive_index",List("archive","index"),List("archive","index")),
      ("ARCHIVEINDEX",List("archiveindex"),List("archiveindex")),
      ("the archive of an index",List("the","archive","of","an","index"),List("the","archive","of","an","index")),
      ("index archive",List("index","archive"),List("index","archive")),
      ("chive",List("chive"),List("chive")),
      ("gateway_deploy.py",List("gateway","deploy","py"),List("gateway","deploy","py")),
      ("deploy/team-services/gateway_deploy.py",List("deploy","team","services","gateway","deploy","py"),List("deploy","team","services","gateway","deploy","py")),
      ("gateway deploy py",List("gateway","deploy","py"),List("gateway","deploy","py")),
      ("gateway deploy notes py",List("gateway","deploy","notes","py"),List("gateway","deploy","notes","py")),
      ("py gateway deploy",List("py","gateway","deploy"),List("py","gateway","deploy")),
      ("mygateway",List("mygateway"),List("mygateway")),
      ("toString",List("tostring"),List("to","string")),
      ("to_string",List("to","string"),List("to","string")))
    assertEquals(cut(cases.map(_._1)),cases)
  }

  test("specified: a text without a word has no word and no part, and a word has no longest length") {
    assertEquals(cut(List("","->","!="," \n\t","\u0301")),List("","->","!="," \n\t","\u0301").map(text => (text,List.empty[String],List.empty[String])))
    val long="a"*4096
    assertEquals(WordRule.words(s"x $long y"),List("x",long,"y"))
  }

  test("specified: letters, marks and digits of every script are cut by their Unicode properties") {
    val cases=List(
      ("АрхивИндекс",List("архивиндекс"),List("архив","индекс")),
      ("ΑρχείοΕυρετήριο",List("αρχείοευρετήριο"),List("αρχείο","ευρετήριο")),
      ("\u4e2d\u65e5 \u4e2dA",List("\u4e2d\u65e5","\u4e2da"),List("\u4e2d\u65e5","\u4e2da")),
      ("e\u0301 \u0915\u093f\u0924\u093e\u092c",List("e","\u0915\u093f\u0924\u093e\u092c"),List("e","\u0915\u093f\u0924\u093e\u092c")),
      ("\u0660\u0966\ud835\udfce",List("\u0660\u0966\ud835\udfce"),List("\u0660\u0966\ud835\udfce")),
      ("\ud801\udc28\ud801\udc00",List("\ud801\udc28\ud801\udc28"),List("\ud801\udc28","\ud801\udc28")))
    assertEquals(cut(cases.map(_._1)),cases)
  }

  test("specified: every code point is a word character, a capital and a small letter as in Unicode 16.0") {
    val digest=MessageDigest.getInstance("SHA-256")
    var words=0; var capitals=0; var smalls=0
    val unruled=List.newBuilder[String]
    (0 to Character.MAX_CODE_POINT).foreach { point =>
      val character=text(point)
      val word=WordRule.wordCharacter(point)
      // By the rule's three places: a capital is cut off after a small letter, a small letter cuts two capitals before
      // it, and a small letter or a digit is cut off before a capital.
      val capital=WordRule.spaced("a"+character)!="a"+character
      val small=WordRule.spaced("AA"+character)!="AA"+character
      val beforeCapital=WordRule.spaced(character+"A")!=character+"A"
      if(capital!=Character.isUpperCase(point) || small!=Character.isLowerCase(point) ||
        beforeCapital!=(Character.isLowerCase(point) || Character.getType(point)==Character.DECIMAL_DIGIT_NUMBER)) unruled+=s"U+${point.toHexString}"
      if(word) words+=1
      if(capital) capitals+=1
      if(small) smalls+=1
      digest.update(((if(word) 1 else 0)|(if(capital) 2 else 0)|(if(small) 4 else 0)).toByte)
    }
    assertEquals(unruled.result(),List.empty[String],"the cuts of a code point are those of Character.isUpperCase, Character.isLowerCase and the category Nd")
    assertEquals((words,capitals,smalls),(143519,WordRuleTest.capitals,WordRuleTest.smalls))
    assertEquals(digest.digest().map(byte => f"${byte & 255}%02x").mkString,WordRuleTest.classes)
  }

  test("specified: what no store holds separates words and cuts nowhere: U+0000 and an unpaired surrogate") {
    val cases=List(
      ("a\u0000B",List("a","b"),List("a","b")),
      ("a\ud800B",List("a","b"),List("a","b")),
      ("a\udc00B\ud800",List("a","b"),List("a","b")),
      ("\ud800",List.empty[String],List.empty[String]))
    assertEquals(cut(cases.map(_._1)),cases)
    cases.foreach((text,_,_) => assertEquals(WordRule.spaced(text),text))
    assertEquals(WordRule.spaced("\ud801aB"),"\ud801a B")
  }

  test("specified: the place of the typed forms in a path, in a camel-case name and in a sentence") {
    val path="src/chronicle/ArchiveIndex.scala"
    val name="see PostgresArchiveIndex.scala"
    val sentence="The chronicle archive index is rebuilt"
    val cases=List(
      (path,"ArchiveIndex",Some(Occurrence(14,26))),
      (path,"archiveindex",Some(Occurrence(14,26))),
      (path,"Archive Index",Some(Occurrence(14,26))),
      (path,"chronicle.ArchiveIndex",Some(Occurrence(4,26))),
      (path,"chronicle.archiveindex",Some(Occurrence(4,26))),
      (name,"ArchiveIndex",Some(Occurrence(12,24))),
      (name,"archiveindex",None),
      (name,"Archive Index",Some(Occurrence(12,24))),
      (name,"chronicle.ArchiveIndex",None),
      (name,"chronicle.archiveindex",None),
      (sentence,"ArchiveIndex",Some(Occurrence(14,27))),
      (sentence,"archiveindex",None),
      (sentence,"Archive Index",Some(Occurrence(14,27))),
      (sentence,"chronicle.ArchiveIndex",Some(Occurrence(4,27))),
      (sentence,"chronicle.archiveindex",None),
      ("deploy/team-services/gateway_deploy.py","gateway_deploy.py",Some(Occurrence(21,38))),
      ("gateway deploy py","gateway_deploy.py",Some(Occurrence(0,17))),
      ("ARCHIVEINDEX","ArchiveIndex",Some(Occurrence(0,12))),
      ("archive_index","ArchiveIndex",Some(Occurrence(0,13))))
    assertEquals(placed(cases),cases)
  }

  test("specified: where the words stand twice, the place is the one that starts first, in the words or in the parts of the text") {
    val cases=List(
      ("gateway deploy, then gateway deploy again","gateway_deploy",Some(Occurrence(0,14))),
      ("deploy gateway deploy gateway","gateway deploy",Some(Occurrence(7,21))),
      ("fooBar foo bar","foo bar",Some(Occurrence(0,6))),
      ("foo bar fooBar","foo bar",Some(Occurrence(0,7))),
      ("foobar fooBar","FOOBAR",Some(Occurrence(0,6))))
    assertEquals(placed(cases),cases)
  }

  test("specified: the parts of an operand are placed only when its words stand nowhere") {
    val cases=List(
      ("to string and toString","toString",Some(Occurrence(14,22))),
      ("to string","toString",Some(Occurrence(0,9))),
      ("foo bar fooBar","fooBar",Some(Occurrence(8,14))),
      ("to string and toString","to_string",Some(Occurrence(0,9))))
    assertEquals(placed(cases),cases)
  }

  test("specified: a place is counted in UTF-8 bytes and takes whole the code point whose fold holds its first or its last character") {
    val cases=List(
      ("\u00e9 \u0130stanbul","\u0130stanbul",Some(Occurrence(3,12))),
      ("\u00e9 \u0130stanbul","i stanbul",Some(Occurrence(3,12))),
      ("\u00e9 \u0130stanbul","i",Some(Occurrence(3,5))),
      ("\u00e9 \u0130stanbul","\u00c9 I",Some(Occurrence(0,5))),
      ("\u00e9 \u0130stanbul","stanbul",Some(Occurrence(5,12))),
      ("\u00e9 \u0130stanbul","istanbul",None),
      ("a\u0130 b","ai",Some(Occurrence(0,3))),
      ("\ud83d\ude00 gateway \u4e2d\u65e5","Gateway",Some(Occurrence(5,12))),
      ("\ud83d\ude00 gateway \u4e2d\u65e5","\u4e2d\u65e5",Some(Occurrence(13,19))),
      ("\u0000 gateway","gateway",Some(Occurrence(2,9))))
    assertEquals(placed(cases),cases)
  }

  test("specified: an unpaired surrogate counts three bytes in a place, as in TextFold.occurrence") {
    assertEquals(WordRule.place("\ud800 gateway","gateway"),Some(Occurrence(4,11)))
    assertEquals(WordRule.place("\ud800 gateway","gateway"),TextFold.occurrence("\ud800 gateway","gateway"))
  }

  test("specified: a capital sigma is placed as the fold of the whole text and of the whole operand reads it") {
    val cases=List(
      ("ΟΔΟΣ ΤΗΣ","οδος",Some(Occurrence(0,8))),
      ("ΟΔΟΣ ΤΗΣ","ΟΔΟΣ",Some(Occurrence(0,8))),
      ("ΟΔΟΣ ΤΗΣ","της",Some(Occurrence(9,15))),
      ("ΟΔΟΣ ΤΗΣ","οδοσ",None),
      ("ΟΔΟΣ.Name","ΟΔΟΣ",None),
      ("ΟΔΟΣ.Name","οδοσ",Some(Occurrence(0,8))))
    assertEquals(placed(cases),cases)
  }

  test("specified: a match by stem, a part of a word, words apart or in another order and an operand without a word have no place") {
    val cases=List[(String,String,Option[Occurrence])](
      ("the gateways are down","gateway",None),
      ("ArchiveIndex","chive",None),
      ("the archive of an index","ArchiveIndex",None),
      ("index archive","ArchiveIndex",None),
      ("gateway deploy notes py","gateway_deploy.py",None),
      ("py gateway deploy","gateway_deploy.py",None),
      ("mygateway","gateway_deploy.py",None),
      ("a -> b","->",None),
      ("a -> b","",None),
      ("","gateway",None),
      ("->","gateway",None))
    assertEquals(placed(cases),cases)
  }

  test("specified: a term becomes the phrase of its words, and the items are joined by single spaces") {
    val cases=List(
      "gateway_deploy.py" -> "\"gateway deploy py\"",
      "-flake.lock terraform" -> "-\"flake lock\" \"terraform\"",
      "statement_timeout OR lock_timeout" -> "\"statement timeout\" or \"lock timeout\"",
      "terraform" -> "\"terraform\"",
      "archive index" -> "\"archive\" \"index\"",
      "  archive \t index\n" -> "\"archive\" \"index\"",
      "ArchiveIndex" -> "\"archiveindex\"",
      "flake.lock" -> "\"flake lock\"",
      "Gr\u00f6\u00dfe_\u00c4nderung" -> "\"gr\u00f6\u00dfe \u00e4nderung\"",
      "АрхивИндекс \u4e2d\u65e5.py" -> "\"архивиндекс\" \"\u4e2d\u65e5 py\"",
      "" -> "",
      " \t\n" -> "")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: an item without a word becomes the empty phrase") {
    val cases=List(
      "!=" -> "\"\"",
      "..." -> "\"\"",
      "a != b" -> "\"a\" \"\" \"b\"",
      "->" -> "-\"\"",
      "\"\"" -> "\"\"",
      "\"...\"" -> "\"\"",
      "\u0000 \ud800" -> "\"\" \"\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: the leading dashes of a term are kept, and a dash inside a term separates its words") {
    val cases=List(
      "-terraform" -> "-\"terraform\"",
      "--dry-run" -> "--\"dry run\"",
      "---a1" -> "---\"a1\"",
      "a-x1" -> "\"a x1\"",
      "kubectl-get-pods" -> "\"kubectl get pods\"",
      "read-only" -> "\"read only\"",
      "for-each" -> "\"for each\"",
      "a1-" -> "\"a1\"",
      "-" -> "-",
      "--" -> "--",
      "a1 - b1" -> "\"a1\" - \"b1\"",
      "- - a1" -> "- - \"a1\"",
      "a1 -" -> "\"a1\" -",
      "-a1 b1" -> "-\"a1\" \"b1\"",
      "-_a1" -> "-\"a1\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: a term that is or in any ASCII case is the operator, first, last and alone too, and no other spelling is") {
    val cases=List(
      "a1 OR b1" -> "\"a1\" or \"b1\"",
      "a1 or b1" -> "\"a1\" or \"b1\"",
      "a1 Or b1 oR c1" -> "\"a1\" or \"b1\" or \"c1\"",
      "a1 b1 or c1 d1" -> "\"a1\" \"b1\" or \"c1\" \"d1\"",
      "OR a1" -> "or \"a1\"",
      "a1 OR" -> "\"a1\" or",
      "OR" -> "or",
      "or or" -> "or or",
      "a1 or -b1" -> "\"a1\" or -\"b1\"",
      "or. a1" -> "\"or\" \"a1\"",
      "orb ORB" -> "\"orb\" \"orb\"",
      "-or a1" -> "-\"or\" \"a1\"",
      "a1_or_b1" -> "\"a1 or b1\"",
      "\"a1 or b1\"" -> "\"a1 or b1\"",
      "\"OR\"" -> "\"or\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: a quoted phrase runs to the next quote or to the end and becomes the phrase of its words") {
    val cases=List(
      "\"flake.lock: read-only\"" -> "\"flake lock read only\"",
      "\"Archive   Index\" terraform" -> "\"archive index\" \"terraform\"",
      "\"-a1 --b1\"" -> "\"a1 b1\"",
      "a1 -\"b1 c1\"" -> "\"a1\" - \"b1 c1\"",
      "-\"\" a1" -> "- \"\" \"a1\"",
      "\"a1 b1" -> "\"a1 b1\"",
      "a1\" b1" -> "\"a1\" \"b1\"",
      "\"" -> "\"\"",
      "a1 \"b1\" \"c1" -> "\"a1\" \"b1\" \"c1\"",
      "foo\"bar.baz\"qux" -> "\"foo\" \"bar baz\" \"qux\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: the six characters that separate items in PostgreSQL's parser separate items: U+0009 to U+000D and U+0020") {
    val cases=WordRuleTest.itemSeparators.map(point => s"alpha${text(point)}beta" -> "\"alpha\" \"beta\"")++List(
      WordRuleTest.itemSeparators.map(text).mkString("alpha","","beta") -> "\"alpha\" \"beta\"",
      "\r\n alpha\tbeta \n" -> "\"alpha\" \"beta\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: every other space character belongs to its run, whose words form one phrase") {
    val cases=WordRuleTest.otherSpaces.map(point => s"alpha${text(point)}beta" -> "\"alpha beta\"")++List(
      "-alpha\u00a0beta gamma" -> "-\"alpha beta\" \"gamma\"",
      "alpha\u00a0 beta\u3000gamma" -> "\"alpha\" \"beta gamma\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: inside a quoted phrase every space character separates words") {
    val cases=(WordRuleTest.itemSeparators++WordRuleTest.otherSpaces).map(point => s"\"alpha${text(point)}beta\" gamma" -> "\"alpha beta\" \"gamma\"")
    assertEquals(rewritten(cases),cases)
  }

  test("specified: the characters ! & | ( ) : are no syntax: inside a run they separate its words") {
    val cases=List(
      "fn(arg)" -> "\"fn arg\"",
      "key:value" -> "\"key value\"",
      "std::vector" -> "\"std vector\"",
      "a|b" -> "\"a b\"",
      "a&b" -> "\"a b\"",
      "a!b" -> "\"a b\"",
      "(alpha" -> "\"alpha\"",
      "alpha & beta" -> "\"alpha\" \"\" \"beta\"",
      "-alpha(beta) gamma" -> "-\"alpha beta\" \"gamma\"")
    assertEquals(rewritten(cases),cases)
  }
}

private object WordRuleTest {
  /** The characters at which PostgreSQL's `websearch_to_tsquery` separates items. */
  val itemSeparators=List(0x0009,0x000a,0x000b,0x000c,0x000d,0x0020)
  /** Space characters and controls at which it does not. */
  val otherSpaces=List(0x00a0,0x2007,0x202f,0x3000,0x2028,0x0085,0x001c,0x001f)
  /** The code points with the property Uppercase and with the property Lowercase in Unicode 16.0. */
  val capitals=1978
  val smalls=2569
  /** SHA-256 over one byte a code point, from U+0000 to U+10FFFF: 1 for a word character, 2 for Uppercase, 4 for Lowercase. */
  val classes="02b2afc2c52979fe9d651511c32bdaf4b65e8faa2dfdb7037f08ec13f54a6802"
}

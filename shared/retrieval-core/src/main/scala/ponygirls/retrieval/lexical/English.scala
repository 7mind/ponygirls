package ponygirls.retrieval.lexical

/** Port of snowball's algorithms/english.sbl at dfa0d1823b8dfed6ae4f16cdd04b523f281d245b.
  * See Snowball-LICENSE. Analysis calls this only on lower-case ASCII letters. */
private[lexical] object English {
  private val exceptions=Map("skis" -> "ski", "skies" -> "sky", "idly" -> "idl", "gently" -> "gentl",
    "ugly" -> "ugli", "early" -> "earli", "only" -> "onli", "singly" -> "singl",
    "sky" -> "sky", "news" -> "news", "howe" -> "howe", "atlas" -> "atlas", "cosmos" -> "cosmos", "bias" -> "bias", "andes" -> "andes")
  private val regions=Vector("gener","commun","arsen","past","univers","later","emerg","organ","inter")
  private val ingExceptions=Set("inn","out","cann","herr","earr","even")
  private val eedExceptions=Set("proc","exc","succ")
  private val doubled=Set("bb","dd","ff","gg","mm","nn","pp","rr","tt")
  private val step2=Map("tional"->"tion", "enci"->"ence", "anci"->"ance", "abli"->"able", "entli"->"ent",
    "izer"->"ize", "ization"->"ize", "ational"->"ate", "ation"->"ate", "ator"->"ate", "alism"->"al",
    "aliti"->"al", "alli"->"al", "fulness"->"ful", "ousli"->"ous", "ousness"->"ous", "iveness"->"ive",
    "iviti"->"ive", "biliti"->"ble", "bli"->"ble", "ogist"->"og", "ogi"->"og", "fulli"->"ful", "lessli"->"less", "li"->"")
  private val step3=Map("tional"->"tion", "ational"->"ate", "alize"->"al", "icate"->"ic", "iciti"->"ic",
    "ical"->"ic", "ful"->"", "ness"->"", "ative"->"")
  private def longestFirst(xs: Iterable[String]): Vector[String] = xs.toVector.sortBy(x => -x.length)
  private val second=longestFirst(step2.keys)
  private val third=longestFirst(step3.keys)
  private val fourth=longestFirst(Vector("al","ance","ence","er","ic","able","ible","ant","ement","ment","ent","ism","ate","iti","ous","ive","ize","ion"))
  private val firstA=Vector("sses","ied","ies","us","ss","s")
  private val firstB=Vector("eedly","ingly","edly","eed","ing","ed")
  private def vowel(c: Char): Boolean = "aeiouy".contains(c)
  private def region(word: String, from: Int): Int = {
    var i=from
    while(i<word.length && !vowel(word(i))) i+=1
    while(i<word.length && vowel(word(i))) i+=1
    if(i==word.length) i else i+1
  }
  private def short(word: String): Boolean = {
    val n=word.length
    (n==2 && vowel(word(0)) && !vowel(word(1))) || word.endsWith("past") ||
      (n>=3 && !vowel(word(n-3)) && vowel(word(n-2)) && !vowel(word.last) && !"wxY".contains(word.last))
  }

  def stem(input: String): String = exceptions.getOrElse(input, if(input.length<3) input else {
    val marked=new java.lang.StringBuilder(input.stripPrefix("'"))
    var i=0
    while(i<marked.length) {
      if(marked.charAt(i)=='y' && (i==0 || vowel(marked.charAt(i-1)))) marked.setCharAt(i,'Y')
      i+=1
    }
    var w=marked.toString
    val r1=regions.find(w.startsWith).fold(region(w,0))(_.length)
    val r2=region(w,r1)
    Vector("'s'","'s","'").find(w.endsWith).foreach(s => w=w.dropRight(s.length))
    firstA.find(w.endsWith).foreach { suffix =>
      val base=w.dropRight(suffix.length)
      suffix match {
        case "sses" => w=base+"ss"
        case "ied" | "ies" => w=base+(if(base.length>=2) "i" else "ie")
        case "s" if base.dropRight(1).exists(vowel) => w=base
        case _ => ()
      }
    }
    firstB.find(w.endsWith).foreach { suffix =>
      val base=w.dropRight(suffix.length)
      if(suffix.startsWith("eed")) {
        if(base.length>=r1 && !eedExceptions(base)) w=base+"ee"
      } else if(suffix=="ing" && base.length==2 && !vowel(base.head) && base.last=='y') w=base.head.toString+"ie"
      else if(!(suffix=="ing" && ingExceptions(base)) && base.exists(vowel)) {
        w=base
        if(w.endsWith("at") || w.endsWith("bl") || w.endsWith("iz")) w+="e"
        else if(doubled(w.takeRight(2))) {
          if(!(w.length==3 && "aeo".contains(w.head))) w=w.dropRight(1)
        } else if(w.length==r1 && short(w)) w+="e"
      }
    }
    if(w.length>2 && (w.last=='Y' || w.last=='y') && !vowel(w(w.length-2))) w=w.dropRight(1)+"i"
    second.find(w.endsWith).foreach { s =>
      val base=w.dropRight(s.length)
      if(base.length>=r1 && (s!="ogi" || base.endsWith("l")) && (s!="li" || "cdeghkmnrt".contains(base.last))) w=base+step2(s)
    }
    third.find(w.endsWith).foreach { s =>
      val base=w.dropRight(s.length)
      if(base.length>=r1 && (s!="ative" || base.length>=r2)) w=base+step3(s)
    }
    fourth.find(w.endsWith).foreach { s =>
      val base=w.dropRight(s.length)
      if(base.length>=r2 && (s!="ion" || base.endsWith("s") || base.endsWith("t"))) w=base
    }
    val end=w.length-1
    if(w.endsWith("e") && (end>=r2 || (end>=r1 && !short(w.dropRight(1))))) w=w.dropRight(1)
    else if(w.endsWith("ll") && end>=r2) w=w.dropRight(1)
    w.replace('Y','y')
  })
}

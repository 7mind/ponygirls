package ponygirls.retrieval.lexical

final case class ByteSpan(start: Long, end: Long) {
  require(start>=0 && end>=start)
}
enum Stream { case Plain, Parts }

/** A virtual space has no source bytes but interrupts both word runs and Final_Sigma context. */
private[lexical] object Words {
  final case class Token(text: String, span: ByteSpan)
  private val ignorablePunctuation=Set(0x0027,0x002e,0x003a,0x00b7,0x0387,0x055f,0x05f4,0x2018,0x2019,0x2024,0x2027,0xfe13,0xfe52,0xfe55,0xff07,0xff0e,0xff1a)
  def alphabetic(cp: Int): Boolean = Character.isAlphabetic(cp)
  def digit(cp: Int): Boolean = Character.getType(cp)==Character.DECIMAL_DIGIT_NUMBER
  def upper(cp: Int): Boolean = Character.isUpperCase(cp)
  def lower(cp: Int): Boolean = Character.isLowerCase(cp)
  private def ignored(cp: Int): Boolean = Character.getType(cp) match {
    case Character.NON_SPACING_MARK | Character.ENCLOSING_MARK | Character.FORMAT | Character.MODIFIER_LETTER | Character.MODIFIER_SYMBOL => true
    case _ => ignorablePunctuation(cp)
  }
  private def cased(cp: Int): Boolean = upper(cp) || lower(cp) || Character.isTitleCase(cp)
  private def split(text: String, i: Int, stream: Stream): Boolean = {
    if(stream==Stream.Plain || i==0 || i==text.length) false else {
      val cp=text.codePointAt(i)
      val prev=text.codePointBefore(i)
      val next=i+Character.charCount(cp)
      upper(cp) && (lower(prev) || digit(prev) || (upper(prev) && next<text.length && lower(text.codePointAt(next))))
    }
  }
  private def followingCased(text: String, from: Int, stream: Stream): Boolean = {
    var i=from
    while(i<text.length && !split(text,i,stream)) {
      val cp=text.codePointAt(i)
      if(!ignored(cp)) return cased(cp)
      i+=Character.charCount(cp)
    }
    false
  }
  private def walk(text: String, stream: Stream)(emit: (Int,Long,Long) => Unit): Unit = {
    var beforeCased=false; var i=0; var bytes=0L
    while(i<text.length) {
      if(split(text,i,stream)) { emit(' ',bytes,bytes); beforeCased=false }
      val cp=text.codePointAt(i); val next=i+Character.charCount(cp)
      val end=bytes+(if(cp<=0x7f) 1 else if(cp<=0x7ff) 2 else if(cp<=0xffff) 3 else 4)
      if(cp==0x130) { emit('i',bytes,end); emit(0x307,bytes,end) }
      else if(cp==0x3a3 && beforeCased && !followingCased(text,next,stream)) emit(0x3c2,bytes,end)
      else emit(Character.toLowerCase(cp),bytes,end)
      if(!ignored(cp)) beforeCased=cased(cp)
      bytes=end; i=next
    }
  }
  def fold(text: String): String = {
    val out=new java.lang.StringBuilder
    walk(text,Stream.Plain)((cp,_,_) => out.appendCodePoint(cp))
    out.toString
  }
  def tokens(text: String, stream: Stream): Vector[Token] = {
    val out=Vector.newBuilder[Token]; val word=new java.lang.StringBuilder
    var start=0L; var end=0L
    def finish(): Unit = if(word.length>0) { out+=Token(word.toString,ByteSpan(start,end)); word.setLength(0) }
    walk(text,stream) { (cp,at,until) =>
      if(alphabetic(cp) || digit(cp)) {
        if(word.length==0) start=at
        word.appendCodePoint(cp); end=until
      } else finish()
    }
    finish(); out.result()
  }
  def place(text: String, item: String): Option[ByteSpan] = {
    val cuts=Stream.values.map(tokens(text,_))
    def first(stream: Stream): Option[ByteSpan] = {
      val sought=tokens(item,stream).map(_.text)
      if(sought.isEmpty) None else cuts.iterator.flatMap { cut =>
        val at=cut.map(_.text).indexOfSlice(sought)
        Option.when(at>=0)(ByteSpan(cut(at).span.start,cut(at+(sought.length-1)).span.end))
      }.minByOption(s => (s.start,-s.end))
    }
    first(Stream.Plain).orElse(first(Stream.Parts))
  }
}

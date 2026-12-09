package ponygirls.retrieval.lexical

import java.nio.charset.StandardCharsets.UTF_8
import java.util.HexFormat
import java.security.MessageDigest
import scala.collection.mutable
import scala.util.Using
import ponygirls.retrieval.RetrievalChecks

/** An exact scalar string; only its complete bytes, never the prefilter key, decide equality. */
final case class Term(text: String) {
  require(text.nonEmpty && text.codePoints().noneMatch(cp => cp>=Character.MIN_SURROGATE && cp<=Character.MAX_SURROGATE))
  /** Complete UTF-8 in bounded, independently decodable slices, even when its byte length exceeds Int.MaxValue. */
  def utf8Chunks: Iterator[Array[Byte]] = Iterator.unfold(0) { start =>
    if(start==text.length) None else {
      val next=start+(text.length-start).min(Term.ChunkUnits)
      val end=if(Character.isHighSurrogate(text.charAt(next-1))) next-1 else next
      Some((text.substring(start,end).getBytes(UTF_8),end))
    }
  }
  def prefilterKey: Array[Byte] = {
    val digest=MessageDigest.getInstance("SHA-256")
    utf8Chunks.foreach(digest.update)
    digest.digest()
  }
}
object Term {
  private val ChunkUnits=8192
  // For scalar text unsigned UTF-8 has exactly code-point order. Compare without re-encoding on every sort comparison.
  given Ordering[Term] with {
    def compare(a: Term, b: Term): Int = {
      var i=0
      while(i<a.text.length && i<b.text.length) {
        val x=a.text.codePointAt(i); val y=b.text.codePointAt(i)
        if(x!=y) return Integer.compare(x,y)
        i+=Character.charCount(x)
      }
      Integer.compare(a.text.length,b.text.length)
    }
  }
}
final case class Position(segment: Int, ordinal: Int) { require(segment>=0 && ordinal>=0) }
final case class Posting(term: Term, frequency: Long, plain: Vector[Position], parts: Vector[Position]) {
  require(frequency>0 && frequency>=plain.size.max(parts.size) && frequency<=plain.size.toLong+parts.size,
    "frequency outside posting bounds")
  private def ordered(ps: Vector[Position]): Boolean = ps.iterator.zip(ps.iterator.drop(1)).forall { (a,b) =>
    a.segment<b.segment || (a.segment==b.segment && a.ordinal<b.ordinal)
  }
  require(ordered(plain) && ordered(parts),"positions must be strictly increasing")
  def positions(stream: Stream): Vector[Position] = if(stream==Stream.Plain) plain else parts
}
final case class LexDoc(rule: RuleId, postings: Vector[Posting]) {
  require(postings.iterator.zip(postings.iterator.drop(1)).forall((a,b) => summon[Ordering[Term]].lt(a.term,b.term)),
    "posting terms must be strictly increasing")
  private[lexical] lazy val dictionary: Map[Term,Posting] = postings.iterator.map(p => p.term -> p).toMap
}

private[lexical] object Analysis {
  val stopDigest="b3f772a000465cb76e23adb03b47073c591c156fad8f7af09c8b8e80d6bd8eac"
  private lazy val stops = {
    val bytes=Using.resource(getClass.getResourceAsStream("/ponygirls/retrieval/lexical/english.stop"))(_.readAllBytes())
    require(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))==stopDigest,"wrong English stop list")
    new String(bytes,UTF_8).linesIterator.toSet
  }
  def retained(word: String): Option[Term] = Option.unless(stops(word)) {
    Term(if(word.forall(c => c>='a' && c<='z')) English.stem(word) else word)
  }
  def analyze(segments: IndexedSeq[String], rule: RuleId): LexDoc = {
    RetrievalChecks(segments.iterator.map(_.length.toLong).sum<=Int.MaxValue,"invalid","lexical segments exceed length bound")
    class Entry {
      var frequency=0L
      val plain=Vector.newBuilder[Position]; val parts=Vector.newBuilder[Position]
    }
    val postings=mutable.Map.empty[Term,Entry]
    segments.iterator.zipWithIndex.foreach { (text,segment) =>
      val plainSpans=mutable.Map.empty[ByteSpan,Term]
      Stream.values.foreach { stream =>
        Words.tokens(text,stream).iterator.zipWithIndex.foreach { (token,ordinal) =>
          retained(token.text).foreach { term =>
            val p=postings.getOrElseUpdate(term,new Entry)
            if(stream==Stream.Plain || !plainSpans.get(token.span).contains(term)) p.frequency=Math.incrementExact(p.frequency)
            val pos=Position(segment,ordinal)
            if(stream==Stream.Plain) { plainSpans.update(token.span,term); p.plain+=pos } else p.parts+=pos
          }
        }
      }
    }
    LexDoc(rule,postings.iterator.map { (t,p) => Posting(t,p.frequency,p.plain.result(),p.parts.result()) }.toVector.sortBy(_.term))
  }
}

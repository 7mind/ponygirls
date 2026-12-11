package ponygirls.retrieval.lexical

import java.security.MessageDigest
import java.util.HexFormat
import ponygirls.retrieval.RetrievalChecks

object RuleIdentity {
  val descriptor=Vector(
    "ponygirls-lexical/1",
    "unicode=16.0.0;full-default-lower=da6fedb07ac52910fdbc8940acfdec4c71935956f65854c67335cc0ba649f498",
    "Alphabetic=494466a488213d63c98681c9b78e127438c4e8e17ac6bf8ae5ffd455c0706f75",
    "Nd=ab88e3ee0246b07c1571f120d76c05ca84af0f0da81e1b6de44fbdba68b1ec90",
    "Uppercase=1129d48b343db6f60700ed5ca191f813784019d9694fd66e339d35b65a71e58d",
    "Lowercase=e615ec618973e10af91e19bfe11287d791487761ce2771aae563fe6d605eb7b5",
    "streams=plain,mixed-case-parts;word=Alphabetic|Nd;position=before-stop;segments=ordered-v1",
    s"stop=english;sha256=${Analysis.stopDigest}",
    "stem=ascii-lower-snowball-english;definition-sha256=ab7e9160a0b86d22cc43886a042986021b23bf1a24a1656c597f92b127154dc9",
    "syntax=web-v1,archive-items-v1;gaps=relative-within-stream;listing=empty-web;negative=complement",
    "credit=distinct-segment-span;prefer-plain;distinct-positive-terms;max-matched-clause/v1",
    "policy=all-positive|bounded-200000-8-10000-inclusive/v1;exclusions=after-union-before-ranks/v1",
    "ties=source-base64url|source-uuid,ordinal,piece/v1;codecs=uint,plain-binary64,archive-decimal20-half-up/v1"
  ).mkString("","\n","\n")
  lazy val id: RuleId = {
    Words.requireUnicode16()
    RuleId("ponygirls-lexical",1,RetrievalChecks.hash(descriptor))
  }

  /** Count, then length-prefixed UTF-16 code units, all big endian. Lossless even for unpaired surrogates. */
  def segmentsDigest(segments: IndexedSeq[String]): String = {
    val digest=MessageDigest.getInstance("SHA-256")
    def int(n: Int): Unit = { digest.update((n>>>24).toByte); digest.update((n>>>16).toByte); digest.update((n>>>8).toByte); digest.update(n.toByte) }
    int(segments.length)
    segments.foreach { s => int(s.length); s.foreach { c => digest.update((c>>>8).toByte); digest.update(c.toByte) } }
    HexFormat.of().formatHex(digest.digest())
  }
}

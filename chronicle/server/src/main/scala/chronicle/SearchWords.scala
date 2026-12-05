package chronicle

import chronicle.api.Chunk

/** The lexical language `words` of search, the rule of the backends that define their own language by words (owner
  * decision Q254: which pieces a non-empty text matches is each backend's): the in-memory index, which is the port's
  * reference, and the storage on ClickHouse, which stores a piece's words and asks its statements for them. PostgreSQL
  * has its own language (`websearch_to_tsquery`) and does not use this object.
  *
  * A word is a longest run of letters and digits (Unicode categories L and N) of a text's fold ([[TextFold.fold]]);
  * everything else separates words. A piece's document is its text, its summary and its tags ([[document]]). A piece
  * matches a text when every word of the text is a word of its document; its lexical score is the number of its
  * document's words that are words of the text. No stemming, no stop words, no syntax: quotes, `OR` and `-` are
  * separators or words. The empty text matches every piece with score 0; a text without a word matches none. */
object SearchWords {
  /** A piece's document: what the lexical leg of search reads of it. */
  def document(chunk: Chunk): String = s"${chunk.text} ${chunk.summary} ${chunk.tags.mkString(" ")}"
  def of(text: String): Vector[String] = TextFold.fold(text).split("[^\\p{L}\\p{N}]+").toVector.filter(_.nonEmpty)
  final class Query(text: String) {
    private val wanted=of(text).toSet
    /** The score of a document that matches, None for one that does not. */
    def score(document: String): Option[Double] =
      if(text.isEmpty) Some(0.0) else if(wanted.isEmpty) None else { val held=of(document); Option.when(wanted.subsetOf(held.toSet))(held.count(wanted).toDouble) }
  }
  def query(text: String): Query = new Query(text)
}

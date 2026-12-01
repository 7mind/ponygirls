package chronicle

/** The order of two texts wherever a storage port fixes one (owner decision Q254): by code point. A page order and the
  * place of a cursor are limits and identities of a read, so every backend orders the same texts the same way.
  *
  * [[codePoints]] compares two texts code point by code point from their starts; where one ends first, it is the lesser.
  * It is the order of the texts' UTF-8 bytes read as unsigned numbers, which PostgreSQL computes under `COLLATE "C"` in
  * a UTF-8 database and, as measured over every scalar value, under `pg_unicode_fast` too (the collation of the
  * archive's folded sort keys). It is not the order of UTF-16 units, in which `String.compareTo` and `Ordering.String`
  * compare: there a character outside the Basic Multilingual Plane, two surrogates, comes before U+E000 to U+FFFF; here
  * it comes after them. Nothing is folded or normalized: a capital letter differs from its small one, a combining
  * sequence from its composed form.
  *
  * Used for: the tags of a tag page and its cursor (TagSearchPolicy), facet values of equal count (SearchPolicy), the
  * text keys of the archive's columns and the tags of an archive row (ArchiveRows). It is also the order that
  * ExpressionHintStore.read states for hint values and [[ActivityIndex]] for its text sort keys and its collectors'
  * ids. No production code calls this function for those: PostgresExpressionHintStore and PostgresActivity order in
  * SQL, and the in-memory sides, which are test sources, call it (the hint store of ExpressionHintsTest,
  * ActivityEvaluation). SearchRulesPostgresTest holds PostgreSQL's orders equal to this one: the two collations, and
  * the orders of the tag catalog, the facets, the archive, the hint values and Activity's pages. */
object TextOrder {
  val codePoints: Ordering[String] = new Ordering[String] {
    def compare(left: String,right: String): Int = {
      val shared=math.min(left.length,right.length)
      var index=0
      while(index<shared && left.charAt(index)==right.charAt(index)) index+=1
      if(index==shared) Integer.compare(left.length,right.length) else {
        // The first units that differ belong to the code points that decide; after an equal high surrogate, to its pair.
        val paired=index>0 && Character.isHighSurrogate(left.charAt(index-1)) && Character.isLowSurrogate(left.charAt(index)) && Character.isLowSurrogate(right.charAt(index))
        val start=if(paired) index-1 else index
        Integer.compare(left.codePointAt(start),right.codePointAt(start))
      }
    }
  }
  /** The order of two optional texts in which an absent one is the last, whatever `ordering` says of the present ones. */
  def absentLast(ordering: Ordering[String]): Ordering[Option[String]] = new Ordering[Option[String]] {
    def compare(left: Option[String],right: Option[String]): Int = (left,right) match {
      case (Some(a),Some(b)) => ordering.compare(a,b)
      case (Some(_),None) => -1
      case (None,Some(_)) => 1
      case (None,None) => 0
    }
  }
}

package ponygirls.retrieval.postgres

import ponygirls.retrieval.{RankRequest,RetrievalProfile}

private[postgres] object ManifestAnnScan {
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}
  import ManifestAnnIndex.{expression,predicate}

  // One origin may be reached by several current installs or by none. Resolve and admit the logical
  // slot before counting it. Keeping the token test in the range probe permits a hashed membership plan.
  private def ranges(admission: String): String = s"""CROSS JOIN LATERAL (
    SELECT r.token AS publication,r.first+(ch.slot-r.part_first) AS ordinal
    FROM pony_retrieval_mf_ranges r WHERE r.namespace=ch.namespace AND r.part=ch.part
      AND ch.slot>=r.part_first AND ch.slot<r.part_first+r.count
      $admission
    OFFSET 0
  ) logical"""
  private val membership="AND r.token IN (SELECT publication FROM admitted) IS TRUE"
  private def references(entry: String): String = s"ch.namespace=$entry.namespace AND ch.$EntryId=$entry.id"
  private val ties="source_key,tie_ordinal NULLS LAST,chunk_key"

  /** `base` selects the unique current, admitted, compatible install tokens (`publication`) in `ns`,
    * with their binary `source_key` for the request's order. It carries the same scope and owner consent
    * as the exact rank. An entry itself carries no authority.
    */
  def entryScan(ns: String,base: RetrievalPlan,request: RankRequest,binding: RetrievalProfile,wanted: VectorText,L: Int): RetrievalPlan = {
    val dims=binding.space.dimensions
    val distance=s"${expression(dims,"e.embedding")} <=> ${expression(dims,"(SELECT embedding FROM ann_wanted)")}"
    val chunkKey=ManifestEncoding.chunkTieKey("ch.chunk_id")
    // As in the exact leg, use the inline float32 components with float8 accumulation and clamp roundoff.
    val inlineDistance=s"""CASE WHEN vector_dims(ch.embedding)=$dims THEN
      (SELECT 1::float8-greatest(-1::float8,least(1::float8,dot/denom)) FROM (
        SELECT sum(a::float8*b::float8) AS dot,sqrt(sum(a::float8*a::float8)*sum(b::float8*b::float8)) AS denom
        FROM unnest(ch.embedding::real[],(SELECT embedding::real[] FROM ann_wanted)) ab(a,b)
      ) norm WHERE denom>0) END"""
    // The limit sits above admission so a rejected entry asks the index for another TID. Only the bounded
    // hits get an ID tiebreaker; adding it to the outer scan would change the index's ordering requirement.
    RetrievalPlan(s"""WITH ann_wanted AS MATERIALIZED(SELECT ?::vector AS embedding),
      admitted AS MATERIALIZED(${base.sql}),
      hits AS MATERIALIZED (
        SELECT e.namespace,e.id,$distance AS distance,n.matches FROM $Entries e
        CROSS JOIN LATERAL (
          SELECT count(*)::integer AS matches FROM (
            SELECT 1 FROM pony_retrieval_mf_pieces ch ${ranges(membership)} WHERE ${references("e")} LIMIT $L
          ) bounded
        ) n
        WHERE e.namespace=? AND e.profile=? AND e.space=? AND ${predicate(dims,"e.embedding")} AND n.matches>0
        ORDER BY distance LIMIT $L
      ), quotas AS (
        SELECT namespace,id,least(matches,greatest(0,$L::bigint-coalesce(sum(matches) OVER (
          ORDER BY distance,id ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
        ),0))) AS slots FROM hits
      ), resolved AS MATERIALIZED (
        SELECT q.id,q.slots,logical.publication,logical.ordinal,ch.embedding,$chunkKey AS chunk_key,
          CASE WHEN ch.legacy_tie THEN ch.tie_ordinal ELSE logical.ordinal END AS tie_ordinal
        FROM quotas q CROSS JOIN LATERAL (SELECT pieces.* FROM pony_retrieval_mf_pieces pieces
          WHERE pieces.namespace=q.namespace AND pieces.$EntryId=q.id OFFSET 0) ch
        ${ranges("")} WHERE q.slots>0
      ), picked AS MATERIALIZED (
        SELECT * FROM (SELECT resolved.*,s.source_key,row_number() OVER (PARTITION BY id ORDER BY $ties) AS place
          FROM resolved JOIN admitted s USING(publication)) numbered WHERE place<=slots
      ) SELECT publication,ordinal FROM picked ch ORDER BY $inlineDistance,$ties""",
      List(wanted)++base.args++List(ns,binding.id,binding.space.id))
  }
}
